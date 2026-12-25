package dev.droidive.runtime.execution

import dev.droidive.core.domain.ActionId
import dev.droidive.core.domain.ActionJournalRecord
import dev.droidive.core.domain.ApprovalBinding
import dev.droidive.core.domain.ApprovalId
import dev.droidive.core.domain.ApprovalManager
import dev.droidive.core.domain.ApprovalSpeechValidator
import dev.droidive.core.domain.ApprovalValidation
import dev.droidive.core.domain.AuthorizationPolicy
import dev.droidive.core.domain.DispatchResult
import dev.droidive.core.domain.GenericTool
import dev.droidive.core.domain.IdGenerator
import dev.droidive.core.domain.JournalState
import dev.droidive.core.domain.ObservedNode
import dev.droidive.core.domain.PolicyContext
import dev.droidive.core.domain.PolicyDecision
import dev.droidive.core.domain.PolicyProposal
import dev.droidive.core.domain.SnapshotId
import dev.droidive.core.domain.SnapshotObservation
import dev.droidive.core.domain.TaskRevision
import dev.droidive.core.domain.TurnId
import dev.droidive.core.domain.VoiceCommand
import dev.droidive.core.domain.VoiceCommandParser
import dev.droidive.core.protocol.SemanticTool

data class TaskConfig(
    val maxProposals: Int = 20,
    val maxStaleReplans: Int = 2,
    val maxRepeatedPlanningFailures: Int = 2,
    val maxReadOnlyVerifications: Int = 3,
    val activeBudgetMs: Long = 90_000,
    val settlingMs: Long = 200,
    val postActionCaptureAttempts: Int = 10,
    val postActionCaptureDelayMs: Long = 250,
)

private sealed interface StepResult {
    data class Verified(val action: VerifiedAction) : StepResult
    data class VerifiedFailure(val reason: String, val sensitive: Boolean) : StepResult
    data class StaleReference(val reason: String) : StepResult
    data class GuardBlocked(val reason: String, val retryable: Boolean) : StepResult
    data class Cancelled(val summary: String, val effectState: String) : StepResult
    data class Uncertain(val summary: String) : StepResult
}

private data class ApprovalGrant(
    val promptId: ApprovalId,
    val binding: ApprovalBinding,
)

/**
 * Client-owned task loop implementing observe, decide, authorize, act, and verify. Models only
 * propose; every mutation passes local policy, fresh preflight, durable journaling, and
 * evidence-based verification.
 */
class TaskCoordinator(
    private val environment: TaskEnvironment,
    private val agent: ExecutionAgent,
    private val interaction: TaskInteraction,
    private val approvals: ApprovalManager,
    private val idGenerator: IdGenerator,
    private val config: TaskConfig = TaskConfig(),
) {
    suspend fun run(request: TaskRequest, guard: TaskGuard = TaskGuard(request.revision)): TaskOutcome {
        val verifiedActions = mutableListOf<VerifiedAction>()
        val clarifications = mutableListOf<String>()
        var feedback: String? = null
        var proposalCount = 0
        var staleReplans = 0
        var planningFailures = 0
        var readOnlyVerifications = 0
        var ungroundedGoalClaims = 0
        var iterations = 0
        val startedAt = environment.nowMs()

        suspend fun finish(outcome: TaskOutcome): TaskOutcome {
            if (!guard.isCancelled()) approvals.revoke("Task finished.")
            return outcome
        }

        while (iterations < 120 && proposalCount < config.maxProposals) {
            iterations += 1
            if (guard.isCancelled()) {
                return finish(cancelledOutcome(verifiedActions))
            }
            if (environment.nowMs() - startedAt > config.activeBudgetMs) {
                interaction.reportProgress("I need more time to continue this task safely.")
                return finish(TaskOutcome.Failed("The task exceeded its active processing budget."))
            }

            environment.onBoundary(TaskBoundary.BEFORE_OBSERVE)
            val observation = environment.capture("Inspect the current interface for: ${request.goal.take(80)}")
            environment.onBoundary(TaskBoundary.AFTER_OBSERVE)
            environment.onBoundary(TaskBoundary.BEFORE_AGENT)
            val decision = try {
                agent.decide(
                    ExecutionRequest(
                        taskId = request.taskId,
                        revision = guard.currentRevision(),
                        goal = request.goal,
                        scope = request.scope,
                        snapshot = observation,
                        verifiedActions = verifiedActions.map { it.summary },
                        clarifications = clarifications,
                        feedback = feedback,
                        advisoryMemories = request.advisoryMemories,
                    )
                )
            } catch (error: Exception) {
                return finish(TaskOutcome.Failed("The execution reasoning request failed safely."))
            }
            environment.onBoundary(TaskBoundary.AFTER_AGENT)
            feedback = null

            when (decision) {
                is AgentDecision.Failed -> return finish(TaskOutcome.Failed(decision.reason))
                is AgentDecision.Defer -> {
                    interaction.reportOutcome(decision.reason, "deferred")
                    return finish(TaskOutcome.Deferred(decision.reason))
                }
                is AgentDecision.GoalVerified -> {
                    if (observation !is SnapshotObservation.Available) {
                        ungroundedGoalClaims += 1
                        feedback = "A goal cannot be verified without an observable screen snapshot. " +
                            "Use go_home, navigate_back, open_app, or inspect_screen to reach the target screen, or defer."
                        if (ungroundedGoalClaims > config.maxRepeatedPlanningFailures) {
                            return finish(TaskOutcome.Failed("I couldn't verify the goal because no target screen was observable."))
                        }
                        continue
                    }
                    val summary = decision.summary.ifBlank { "The task is complete." }
                    interaction.reportOutcome(summary, "success")
                    return finish(TaskOutcome.Succeeded(summary))
                }
                is AgentDecision.Clarification -> {
                    when (val reply = interaction.askClarification(decision.question)) {
                        is InteractionResponse.Cancelled -> return finish(cancelledOutcome(verifiedActions))
                        is InteractionResponse.NoResponse -> return finish(TaskOutcome.Deferred("I need an answer before I can continue."))
                        is InteractionResponse.Speech -> {
                            val command = VoiceCommandParser.parseFinalUserUtterance(reply.reply.text)
                            if (command == VoiceCommand.STOP_SESSION || command == VoiceCommand.CANCEL_TASK) {
                                guard.cancel()
                                return finish(cancelledOutcome(verifiedActions))
                            }
                            clarifications.add("Question: ${decision.question} Answer: ${reply.reply.text}")
                        }
                    }
                }
                is AgentDecision.Action -> {
                    proposalCount += 1
                    val proposal = decision.proposal
                    if (proposal.taskId != request.taskId) {
                        planningFailures += 1
                        feedback = "The proposal references a different task. Return one action for task ${request.taskId.value}."
                        if (planningFailures > config.maxRepeatedPlanningFailures) {
                            return finish(TaskOutcome.Failed("The reasoning step produced inconsistent task references."))
                        }
                        continue
                    }
                    val currentRevision = guard.currentRevision()
                    if (proposal.revision != currentRevision) {
                        staleReplans += 1
                        feedback = "The proposal is for an obsolete task revision. The current revision is ${currentRevision.value}."
                        if (staleReplans > config.maxStaleReplans) {
                            return finish(TaskOutcome.Failed("The reasoning step could not keep up with the current task revision."))
                        }
                        continue
                    }

                    val tool = ProposalMapper.toTool(proposal.tool)
                    if (tool == GenericTool.REQUEST_CLARIFICATION) {
                        val question = proposal.arguments.question ?: "Which option do you mean?"
                        when (val reply = interaction.askClarification(question)) {
                            is InteractionResponse.Cancelled -> return finish(cancelledOutcome(verifiedActions))
                            is InteractionResponse.NoResponse -> return finish(TaskOutcome.Deferred("I need an answer before I can continue."))
                            is InteractionResponse.Speech -> {
                                val command = VoiceCommandParser.parseFinalUserUtterance(reply.reply.text)
                                if (command == VoiceCommand.STOP_SESSION || command == VoiceCommand.CANCEL_TASK) {
                                    guard.cancel()
                                    return finish(cancelledOutcome(verifiedActions))
                                }
                                clarifications.add("Question: $question Answer: ${reply.reply.text}")
                            }
                        }
                        continue
                    }
                    if (tool == GenericTool.DEFER) {
                        val reason = proposal.arguments.reason ?: "This task needs a screen check before continuing."
                        interaction.reportOutcome(reason, "deferred")
                        return finish(TaskOutcome.Deferred(reason))
                    }
                    if (tool == GenericTool.INSPECT_SCREEN) {
                        feedback = describeObservation(observation)
                        continue
                    }
                    if (tool == GenericTool.LOCATE) {
                        val query = proposal.arguments.query ?: ""
                        feedback = locateFeedback(observation, query)
                        continue
                    }
                    if (tool == GenericTool.VERIFY) {
                        readOnlyVerifications += 1
                        if (readOnlyVerifications > config.maxReadOnlyVerifications) {
                            return finish(TaskOutcome.Failed("Too many verification attempts were requested for one step."))
                        }
                        feedback = if (verifiedActions.isEmpty()) {
                            "No previously verified action is available to verify."
                        } else {
                            "Recently verified actions: ${verifiedActions.joinToString("; ") { it.summary }}"
                        }
                        continue
                    }

                    // Mutation-capable proposal. Global navigation can leave an app whose own window is
                    // not exposed to accessibility (for example, a secure conversation screen).
                    val available = observation as? SnapshotObservation.Available
                        ?: if (isSnapshotIndependent(tool)) placeholderSnapshot(tool) else null
                    if (available == null) {
                        staleReplans += 1
                        feedback = "No current sanitized screen snapshot is available. Request an inspection or defer."
                        if (staleReplans > config.maxStaleReplans) {
                            return finish(TaskOutcome.Failed("The target interface is unavailable."))
                        }
                        continue
                    }
                    val needsNode = tool == GenericTool.TAP || tool == GenericTool.TYPE || tool == GenericTool.SCROLL
                    var targetNode: ObservedNode? = null
                    if (needsNode) {
                        val nodeRef = proposal.arguments.nodeRef
                        targetNode = available.nodes.firstOrNull { it.ref == nodeRef }
                        if (targetNode == null) {
                            staleReplans += 1
                            feedback = "The referenced control is not present in the current snapshot. Inspect the screen again."
                            if (staleReplans > config.maxStaleReplans) {
                                return finish(TaskOutcome.Failed("The referenced control could not be found in the current interface."))
                            }
                            continue
                        }
                    }

                    val otherCandidates = if (tool == GenericTool.TAP && targetNode != null) {
                        available.nodes.count { other ->
                            other.ref != targetNode.ref && other.role == targetNode.role &&
                                other.label == targetNode.label && other.text == targetNode.text
                        }
                    } else 0

                    val expectedEffect = ProposalMapper.toPolicyEffect(proposal.expectedEffect)
                    val policyProposal = PolicyProposal(
                        tool = tool,
                        nodeRef = targetNode?.ref ?: proposal.arguments.nodeRef,
                        text = proposal.arguments.text,
                        textMode = proposal.arguments.mode ?: "replace",
                        direction = proposal.arguments.direction,
                        appLabel = proposal.arguments.appLabel,
                        proposedRisk = ProposalMapper.toRiskClass(proposal.proposedRisk),
                        expectedEffect = expectedEffect,
                        targetRole = targetNode?.role,
                        targetLabel = targetNode?.label,
                        targetText = targetNode?.text,
                        targetEnabled = targetNode?.enabled,
                        targetEditable = targetNode?.editable,
                        targetSupportedActions = targetNode?.actions ?: emptyList(),
                        targetFocused = false,
                        hasExistingDraft = targetNode?.editable == true && !targetNode.text.isNullOrBlank(),
                        otherCandidateCount = otherCandidates,
                        snapshotComplete = available.complete,
                        snapshotId = available.snapshotId.value,
                    )

                    val policyContext = buildPolicyContext(request, guard, available, tool)
                    when (val policy = AuthorizationPolicy.evaluate(policyContext, policyProposal)) {
                        is PolicyDecision.Prohibited -> {
                            interaction.reportOutcome(policy.reason, "prohibited")
                            return finish(TaskOutcome.Failed(policy.reason))
                        }
                        is PolicyDecision.Reject -> {
                            planningFailures += 1
                            feedback = "Proposal rejected: ${policy.reason}"
                            if (planningFailures > config.maxRepeatedPlanningFailures) {
                                return finish(TaskOutcome.Failed(policy.reason))
                            }
                            continue
                        }
                        is PolicyDecision.RequiresClarification -> {
                            when (val reply = interaction.askClarification(policy.reason)) {
                                is InteractionResponse.Cancelled -> return finish(cancelledOutcome(verifiedActions))
                                is InteractionResponse.NoResponse -> return finish(TaskOutcome.Deferred("I need clarification before I can continue."))
                                is InteractionResponse.Speech -> {
                                    val command = VoiceCommandParser.parseFinalUserUtterance(reply.reply.text)
                                    if (command == VoiceCommand.STOP_SESSION || command == VoiceCommand.CANCEL_TASK) {
                                        guard.cancel()
                                        return finish(cancelledOutcome(verifiedActions))
                                    }
                                    clarifications.add("Clarification: ${policy.reason} Answer: ${reply.reply.text}")
                                }
                            }
                            continue
                        }
                        is PolicyDecision.AllowWithoutApproval -> {
                            when (val result = executeStep(proposal, tool, policyProposal, policyContext, available, targetNode, guard, request, null)) {
                                is StepResult.Verified -> {
                                    verifiedActions.add(result.action)
                                    feedback = null
                                    continue
                                }
                                is StepResult.VerifiedFailure -> {
                                    if (result.sensitive) {
                                        interaction.reportOutcome(result.reason, "failure")
                                        return finish(TaskOutcome.Failed(result.reason))
                                    }
                                    planningFailures += 1
                                    feedback = "The action did not verify: ${result.reason}"
                                    if (planningFailures > config.maxRepeatedPlanningFailures) {
                                        return finish(TaskOutcome.Failed(result.reason))
                                    }
                                    continue
                                }
                                is StepResult.StaleReference -> {
                                    staleReplans += 1
                                    feedback = "Stale reference: ${result.reason}"
                                    if (staleReplans > config.maxStaleReplans) {
                                        return finish(TaskOutcome.Failed(result.reason))
                                    }
                                    continue
                                }
                                is StepResult.GuardBlocked -> {
                                    if (!result.retryable) {
                                        interaction.reportOutcome(result.reason, "stopped")
                                        return finish(TaskOutcome.Failed(result.reason))
                                    }
                                    planningFailures += 1
                                    feedback = result.reason
                                    if (planningFailures > config.maxRepeatedPlanningFailures) {
                                        return finish(TaskOutcome.Failed(result.reason))
                                    }
                                    continue
                                }
                                is StepResult.Cancelled -> {
                                    interaction.reportOutcome(result.summary, "cancelled")
                                    return finish(TaskOutcome.Cancelled(result.summary, result.effectState))
                                }
                                is StepResult.Uncertain -> {
                                    interaction.reportOutcome(result.summary, "uncertain")
                                    return finish(TaskOutcome.Uncertain(result.summary))
                                }
                            }
                        }
                        is PolicyDecision.RequiresApproval -> {
                            if (environment.speechInhibitsDispatch()) {
                                interaction.reportProgress("I'm waiting for your speech to be interpreted before asking for confirmation.")
                                continue
                            }
                            approvals.revoke("A new confirmation is being requested.")
                            val issuedAt = environment.nowMs()
                            val promptId = approvals.issue(policy.binding, issuedAt)
                            environment.onBoundary(TaskBoundary.BEFORE_APPROVAL)
                            val exchange = interaction.presentConfirmation(policy.prompt, promptId)
                            environment.onBoundary(TaskBoundary.AFTER_PROMPT)
                            if (!exchange.promptFullyPresented) {
                                approvals.revoke("Confirmation prompt was not presented.")
                                interaction.reportOutcome("I couldn't present the confirmation prompt.", "failure")
                                return finish(TaskOutcome.Failed("The confirmation prompt could not be fully presented."))
                            }
                            approvals.markPromptPresented(promptId, environment.nowMs())
                            val speech = exchange.speech
                            if (speech == null) {
                                approvals.revoke("No response to confirmation.")
                                return finish(TaskOutcome.Deferred("I didn't receive an answer to the confirmation."))
                            }
                            val command = VoiceCommandParser.parseFinalUserUtterance(speech.text)
                            if (command == VoiceCommand.STOP_SESSION || command == VoiceCommand.CANCEL_TASK) {
                                approvals.revoke("User cancelled the task.")
                                guard.cancel()
                                interaction.reportOutcome(cancelledOutcome(verifiedActions).summary, "cancelled")
                                return finish(cancelledOutcome(verifiedActions))
                            }
                            if (command == VoiceCommand.REFUSE_APPROVAL) {
                                approvals.revoke("User refused the action.")
                                interaction.reportOutcome("No action was taken.", "cancelled")
                                return finish(TaskOutcome.Cancelled("No action was taken.", "no_effect"))
                            }
                            val validation = ApprovalSpeechValidator.validate(
                                utterance = speech.text,
                                promptTurnId = TurnId("prompt-${promptId.value}"),
                                utteranceTurnId = speech.turnId,
                                utteranceSequence = speech.sequence,
                                promptSequence = exchange.promptSequence,
                                promptFullyPresented = exchange.promptFullyPresented,
                                elapsedSincePromptMs = environment.nowMs() - issuedAt,
                                approvalLifetimeMs = AuthorizationPolicy.approvalLifetimeMs(),
                                activeConfirmationCount = approvals.activeConfirmationCount,
                            )
                            if (validation != ApprovalSpeechValidator.Result.ACCEPTED) {
                                approvals.revoke("The approval response was not clear.")
                                val msg = "I didn't get a clear approval, so I haven't performed that action."
                                interaction.reportOutcome(msg, "cancelled")
                                return finish(TaskOutcome.Cancelled(msg, "no_effect"))
                            }
                            val grant = ApprovalGrant(promptId, policy.binding)
                            when (val result = executeStep(proposal, tool, policyProposal, policyContext, available, targetNode, guard, request, grant)) {
                                is StepResult.Verified -> {
                                    verifiedActions.add(result.action)
                                    feedback = null
                                    continue
                                }
                                is StepResult.VerifiedFailure -> {
                                    interaction.reportOutcome(result.reason, "failure")
                                    return finish(TaskOutcome.Failed(result.reason))
                                }
                                is StepResult.StaleReference -> {
                                    interaction.reportOutcome("The screen changed, so I haven't performed that action.", "stopped")
                                    return finish(TaskOutcome.Cancelled("The screen changed. I haven't performed that action.", "no_effect"))
                                }
                                is StepResult.GuardBlocked -> {
                                    interaction.reportOutcome(result.reason, "stopped")
                                    return finish(TaskOutcome.Failed(result.reason))
                                }
                                is StepResult.Cancelled -> {
                                    interaction.reportOutcome(result.summary, "cancelled")
                                    return finish(TaskOutcome.Cancelled(result.summary, result.effectState))
                                }
                                is StepResult.Uncertain -> {
                                    interaction.reportOutcome(result.summary, "uncertain")
                                    return finish(TaskOutcome.Uncertain(result.summary))
                                }
                            }
                        }
                    }
                }
            }
        }
        return finish(TaskOutcome.Failed("I reached the action limit for this task without verifying completion."))
    }

    private fun buildPolicyContext(
        request: TaskRequest,
        guard: TaskGuard,
        snapshot: SnapshotObservation.Available,
        tool: GenericTool,
    ): PolicyContext = PolicyContext(
        sessionActive = environment.sessionActive(),
        sessionGeneration = environment.sessionGeneration(),
        currentGeneration = environment.sessionGeneration(),
        consentCurrent = environment.consentCurrent(),
        accessibilityEnabled = environment.accessibilityEnabled() || !tool.isMutation,
        deviceLocked = environment.deviceLocked(),
        speechInhibitsDispatch = environment.speechInhibitsDispatch(),
        taskId = request.taskId,
        taskRevision = guard.currentRevision(),
        currentRevision = guard.currentRevision(),
        scope = request.scope,
        screenFingerprint = snapshot.screenFingerprint,
        observedAppPackage = snapshot.appPackage,
        windowId = snapshot.windowId,
        nowMs = environment.nowMs(),
        activeConfirmationCount = approvals.activeConfirmationCount,
    )

    private suspend fun executeStep(
        proposal: dev.droidive.core.protocol.ExecutionProposal,
        tool: GenericTool,
        policyProposal: PolicyProposal,
        initialContext: PolicyContext,
        initialSnapshot: SnapshotObservation.Available,
        originalTarget: ObservedNode?,
        guard: TaskGuard,
        request: TaskRequest,
        grant: ApprovalGrant?,
    ): StepResult {
        val actionId = ActionId(idGenerator.next("action"))
        val nowUtc = environment.nowUtc()
        val expectedRevision = guard.currentRevision()
        val effectFingerprint = effectFingerprint(policyProposal)
        var journalRecorded = false

        suspend fun stopBeforeDispatch(summary: String): StepResult {
            if (journalRecorded) {
                environment.updateJournal(actionId, JournalState.CANCELLED_BEFORE_DISPATCH, detail = "Cancelled before dispatch.")
            }
            return StepResult.Cancelled(summary, "no_effect")
        }

        if (guard.isCancelled()) return stopBeforeDispatch("Stopped. Nothing was sent.")
        if (guard.currentRevision() != expectedRevision) {
            return stopBeforeDispatch("Stopped because the task changed. Nothing was sent.")
        }

        environment.onBoundary(TaskBoundary.BEFORE_PREFLIGHT)
        preflightBlockReason(guard, expectedRevision)?.let { reason ->
            if (guard.isCancelled() || guard.currentRevision() != expectedRevision) {
                return stopBeforeDispatch("Stopped. Nothing was sent.")
            }
            return StepResult.GuardBlocked(reason, retryable = false)
        }
        if (!environment.speechInhibitsDispatch().not()) {
            return stopBeforeDispatch("I paused because you spoke. Nothing was sent.")
        }
        val unresolvedSameEffect = environment.unresolvedActions().filter { it.effectFingerprint == effectFingerprint }
        val blockingUnresolved = unresolvedSameEffect.filter { record ->
            record.taskId == request.taskId || !allowsCrossTaskRetry(tool, policyProposal, grant)
        }
        if (blockingUnresolved.isNotEmpty()) {
            return StepResult.GuardBlocked(
                "An earlier identical action may already have been applied, so I won't repeat it without checking.",
                retryable = false,
            )
        }

        environment.recordJournal(
            ActionJournalRecord(
                actionId = actionId,
                taskId = request.taskId,
                revision = expectedRevision,
                tool = tool,
                effectFingerprint = effectFingerprint,
                state = JournalState.PROPOSED,
                createdAtUtc = nowUtc,
                updatedAtUtc = nowUtc,
            )
        )
        journalRecorded = true

        val capturedFresh = environment.capture("Preflight refresh before action.")
        val fresh = when {
            capturedFresh is SnapshotObservation.Available && capturedFresh.complete -> capturedFresh
            isSnapshotIndependent(tool) -> placeholderSnapshot(tool)
            capturedFresh !is SnapshotObservation.Available -> {
                environment.updateJournal(actionId, JournalState.CANCELLED_BEFORE_DISPATCH, detail = "Target interface unavailable at preflight.")
                return StepResult.StaleReference("The target interface is no longer available.")
            }
            else -> {
                environment.updateJournal(actionId, JournalState.CANCELLED_BEFORE_DISPATCH, detail = "Incomplete snapshot at preflight.")
                return StepResult.StaleReference("The refreshed screen snapshot is incomplete.")
            }
        }

        val needsNode = tool == GenericTool.TAP || tool == GenericTool.TYPE || tool == GenericTool.SCROLL
        var freshTarget: ObservedNode? = null
        if (needsNode) {
            if (originalTarget == null) {
                environment.updateJournal(actionId, JournalState.CANCELLED_BEFORE_DISPATCH, detail = "Missing target reference.")
                return StepResult.StaleReference("The target reference is missing.")
            }
            freshTarget = resolveFreshTarget(originalTarget, fresh)
            if (freshTarget == null) {
                environment.updateJournal(actionId, JournalState.CANCELLED_BEFORE_DISPATCH, detail = "Target changed before dispatch.")
                return StepResult.StaleReference("The referenced control changed before dispatch.")
            }
        }

        // Re-evaluate policy using the fresh interface state.
        val freshPolicyProposal = policyProposal.copy(
            nodeRef = freshTarget?.ref ?: policyProposal.nodeRef,
            targetRole = freshTarget?.role ?: policyProposal.targetRole,
            targetLabel = freshTarget?.label ?: policyProposal.targetLabel,
            targetText = freshTarget?.text ?: policyProposal.targetText,
            targetEnabled = freshTarget?.enabled ?: policyProposal.targetEnabled,
            targetEditable = freshTarget?.editable ?: policyProposal.targetEditable,
            targetSupportedActions = freshTarget?.actions ?: policyProposal.targetSupportedActions,
            otherCandidateCount = 0,
            snapshotComplete = fresh.complete,
            snapshotId = fresh.snapshotId.value,
        )
        val freshContext = initialContext.copy(
            sessionGeneration = environment.sessionGeneration(),
            currentGeneration = environment.sessionGeneration(),
            consentCurrent = environment.consentCurrent(),
            accessibilityEnabled = environment.accessibilityEnabled(),
            deviceLocked = environment.deviceLocked(),
            speechInhibitsDispatch = environment.speechInhibitsDispatch(),
            taskRevision = guard.currentRevision(),
            currentRevision = guard.currentRevision(),
            screenFingerprint = fresh.screenFingerprint,
            observedAppPackage = fresh.appPackage,
            windowId = fresh.windowId,
            nowMs = environment.nowMs(),
        )
        when (val recheck = AuthorizationPolicy.evaluate(freshContext, freshPolicyProposal)) {
            is PolicyDecision.Prohibited -> {
                environment.updateJournal(actionId, JournalState.CANCELLED_BEFORE_DISPATCH, detail = recheck.reason)
                return StepResult.GuardBlocked(recheck.reason, retryable = false)
            }
            is PolicyDecision.Reject -> {
                environment.updateJournal(actionId, JournalState.CANCELLED_BEFORE_DISPATCH, detail = recheck.reason)
                return StepResult.StaleReference(recheck.reason)
            }
            is PolicyDecision.RequiresClarification -> {
                environment.updateJournal(actionId, JournalState.CANCELLED_BEFORE_DISPATCH, detail = recheck.reason)
                return StepResult.StaleReference(recheck.reason)
            }
            is PolicyDecision.RequiresApproval -> {
                if (grant == null) {
                    environment.updateJournal(actionId, JournalState.CANCELLED_BEFORE_DISPATCH, detail = "Approval required at preflight.")
                    return StepResult.GuardBlocked("This action needs a fresh confirmation.", retryable = false)
                }
            }
            is PolicyDecision.AllowWithoutApproval -> Unit
        }

        var currentBinding: ApprovalBinding? = null
        if (grant != null) {
            currentBinding = grant.binding.copy(
                appPackage = fresh.appPackage,
                windowId = fresh.windowId,
                screenFingerprint = fresh.screenFingerprint,
                targetFingerprint = freshTarget?.let { targetFingerprintFor(it) } ?: grant.binding.targetFingerprint,
            )
            val precheck = approvals.validate(
                id = grant.promptId,
                currentBinding = currentBinding,
                nowMs = environment.nowMs(),
                sessionGeneration = environment.sessionGeneration(),
                taskRevision = guard.currentRevision(),
                sessionActive = environment.sessionActive(),
                deviceLocked = environment.deviceLocked(),
                accessibilityEnabled = environment.accessibilityEnabled(),
            )
            if (precheck !is ApprovalValidation.Accepted) {
                environment.updateJournal(actionId, JournalState.CANCELLED_BEFORE_DISPATCH, detail = "Approval invalid at preflight.")
                val message = if (precheck is ApprovalValidation.Rejected && precheck.reason.contains("changed")) {
                    "The conversation or screen changed. I haven't sent anything."
                } else {
                    "The approval is no longer valid. I haven't sent anything."
                }
                return StepResult.GuardBlocked(message, retryable = false)
            }
        }

        environment.updateJournal(actionId, JournalState.AUTHORIZED, detail = "Policy allowed action.")

        // Cancellation/guard checks before crossing the effect boundary.
        if (guard.isCancelled() || guard.currentRevision() != expectedRevision) {
            return stopBeforeDispatch("Stopped. Nothing was sent.")
        }
        if (!environment.sessionActive()) return stopBeforeDispatch("The session ended before dispatch. Nothing was sent.")
        if (environment.deviceLocked()) {
            environment.updateJournal(actionId, JournalState.CANCELLED_BEFORE_DISPATCH, detail = "Device locked before dispatch.")
            return StepResult.GuardBlocked("The device locked. I haven't performed that action.", retryable = false)
        }
        if (!environment.accessibilityEnabled()) {
            environment.updateJournal(actionId, JournalState.CANCELLED_BEFORE_DISPATCH, detail = "Accessibility unavailable before dispatch.")
            return StepResult.GuardBlocked("Accessibility became unavailable. I haven't performed that action.", retryable = false)
        }

        environment.onBoundary(TaskBoundary.BEFORE_JOURNAL)
        if (guard.isCancelled() || guard.currentRevision() != expectedRevision) {
            return stopBeforeDispatch("Stopped. Nothing was sent.")
        }
        environment.updateJournal(actionId, JournalState.DISPATCHING, detail = "Dispatch intent persisted.")
        environment.onBoundary(TaskBoundary.AFTER_JOURNAL)

        // Recheck after durable persistence and before invoking Android.
        if (guard.isCancelled() || guard.currentRevision() != expectedRevision) {
            environment.updateJournal(actionId, JournalState.CANCELLED_BEFORE_DISPATCH, detail = "Cancelled after persistence.")
            return StepResult.Cancelled("Stopped. Nothing was sent.", "no_effect")
        }
        if (!environment.sessionActive()) {
            environment.updateJournal(actionId, JournalState.CANCELLED_BEFORE_DISPATCH, detail = "Session ended after persistence.")
            return StepResult.Cancelled("The session ended. Nothing was sent.", "no_effect")
        }
        if (environment.speechInhibitsDispatch()) {
            environment.updateJournal(actionId, JournalState.CANCELLED_BEFORE_DISPATCH, detail = "Speech onset before dispatch.")
            return StepResult.Cancelled("I paused because you spoke. Nothing was sent.", "no_effect")
        }
        if (grant != null) {
            val consumed = approvals.validateAndConsume(
                id = grant.promptId,
                currentBinding = currentBinding!!,
                nowMs = environment.nowMs(),
                sessionGeneration = environment.sessionGeneration(),
                taskRevision = guard.currentRevision(),
                sessionActive = environment.sessionActive(),
                deviceLocked = environment.deviceLocked(),
                accessibilityEnabled = environment.accessibilityEnabled(),
            )
            if (consumed !is ApprovalValidation.Accepted) {
                environment.updateJournal(actionId, JournalState.CANCELLED_BEFORE_DISPATCH, detail = "Approval invalid after persistence.")
                return StepResult.Cancelled("The approval became invalid. Nothing was sent.", "no_effect")
            }
        }

        environment.onBoundary(TaskBoundary.BEFORE_DISPATCH)
        if (guard.isCancelled() || guard.currentRevision() != expectedRevision) {
            environment.updateJournal(actionId, JournalState.CANCELLED_BEFORE_DISPATCH, detail = "Cancelled immediately before dispatch.")
            return StepResult.Cancelled("Stopped. Nothing was sent.", "no_effect")
        }

        val dispatchResult = environment.dispatch(
            ActionDispatchRequest(
                actionId = actionId,
                proposal = proposal,
                snapshot = fresh,
                target = freshTarget,
                nodeRef = freshTarget?.ref ?: proposal.arguments.nodeRef,
            )
        )
        when (dispatchResult) {
            is DispatchResult.Rejected -> {
                environment.updateJournal(actionId, JournalState.DISPATCH_REJECTED, detail = dispatchResult.reason)
                return StepResult.GuardBlocked(
                    "The accessibility action was rejected: ${dispatchResult.reason}. Inspect the current interface and try a different visible path.",
                    retryable = true,
                )
            }
            is DispatchResult.NotAttempted -> {
                environment.updateJournal(actionId, JournalState.DISPATCH_REJECTED, detail = dispatchResult.reason)
                return StepResult.GuardBlocked(
                    "The accessibility action was not attempted: ${dispatchResult.reason}. Inspect the current interface and try a different visible path.",
                    retryable = true,
                )
            }
            is DispatchResult.Attempted -> Unit
        }

        environment.updateJournal(actionId, JournalState.VERIFYING, detail = "Accessibility dispatch attempted; verification pending.")
        environment.onBoundary(TaskBoundary.AFTER_DISPATCH)
        environment.settle(config.settlingMs)
        environment.onBoundary(TaskBoundary.BEFORE_VERIFY)
        var captureAttempts = 0
        var afterObservation: SnapshotObservation = SnapshotObservation.Unavailable("No post-action observation was captured.")
        var verification: VerificationOutcome? = null
        while (captureAttempts < config.postActionCaptureAttempts) {
            captureAttempts += 1
            if (captureAttempts > 1) environment.settle(config.postActionCaptureDelayMs)
            afterObservation = environment.capture("Verify the action outcome.")
            if (afterObservation is SnapshotObservation.Available && afterObservation.complete) {
                val result = OutcomeVerifier.verify(proposal.tool.wire, freshPolicyProposal.expectedEffect, fresh, afterObservation)
                verification = result
                val screenChanged = afterObservation.screenFingerprint != fresh.screenFingerprint ||
                    afterObservation.appPackage != fresh.appPackage ||
                    afterObservation.nodes != fresh.nodes
                if (result is VerificationOutcome.VerifiedSuccess || screenChanged) break
            }
        }
        if (afterObservation !is SnapshotObservation.Available) {
            val reason = (afterObservation as? SnapshotObservation.Unavailable)?.reason?.take(200)
            environment.updateJournal(actionId, JournalState.OUTCOME_UNCERTAIN, detail = "Post-action interface unavailable: ${reason ?: "unknown reason"}.")
            val base = if (grant != null) {
                "I tapped the control, but I couldn't confirm the result. I won't repeat it without checking."
            } else {
                "I attempted the action, but I couldn't confirm the result."
            }
            return StepResult.Uncertain(if (reason.isNullOrBlank()) base else "$base ($reason)")
        }
        val finalVerification = verification
            ?: OutcomeVerifier.verify(proposal.tool.wire, freshPolicyProposal.expectedEffect, fresh, afterObservation)
        environment.onBoundary(TaskBoundary.AFTER_VERIFY)
        val finalState = when (finalVerification) {
            is VerificationOutcome.VerifiedSuccess -> JournalState.VERIFIED_SUCCESS
            is VerificationOutcome.VerifiedFailure -> JournalState.VERIFIED_FAILURE
            is VerificationOutcome.Uncertain -> JournalState.OUTCOME_UNCERTAIN
        }
        environment.updateJournal(
            actionId,
            finalState,
            afterSnapshotId = afterObservation.snapshotId.value,
            detail = when (finalVerification) {
                is VerificationOutcome.VerifiedSuccess -> finalVerification.spokenSummary
                is VerificationOutcome.VerifiedFailure -> finalVerification.reason
                is VerificationOutcome.Uncertain -> finalVerification.reason
            },
        )

        if (guard.isCancelled()) {
            val (summary, effectState) = when (finalVerification) {
                is VerificationOutcome.VerifiedSuccess -> {
                    val text = if (finalVerification.deliveryStatus != null) {
                        "I stopped the remaining steps. The message had already been sent."
                    } else {
                        "I stopped the remaining steps. ${finalVerification.spokenSummary}"
                    }
                    text to "verified_effect"
                }
                is VerificationOutcome.VerifiedFailure -> "I stopped. The action did not succeed: ${finalVerification.reason}" to "verified_failure"
                is VerificationOutcome.Uncertain -> "I stopped. I can't confirm whether the action went through." to "uncertain"
            }
            return StepResult.Cancelled(summary, effectState)
        }

        return when (finalVerification) {
            is VerificationOutcome.VerifiedSuccess -> StepResult.Verified(
                VerifiedAction(
                    actionId = actionId,
                    tool = tool,
                    summary = finalVerification.spokenSummary,
                    deliveryStatus = finalVerification.deliveryStatus,
                )
            )
            is VerificationOutcome.VerifiedFailure -> StepResult.VerifiedFailure(
                reason = finalVerification.reason,
                sensitive = grant != null,
            )
            is VerificationOutcome.Uncertain -> StepResult.Uncertain(finalVerification.reason)
        }
    }

    private fun isSnapshotIndependent(tool: GenericTool): Boolean =
        tool == GenericTool.GO_HOME || tool == GenericTool.NAVIGATE_BACK || tool == GenericTool.OPEN_APP

    private fun allowsCrossTaskRetry(
        tool: GenericTool,
        proposal: PolicyProposal,
        grant: ApprovalGrant?,
    ): Boolean {
        if (grant != null) return false
        if (tool == GenericTool.GO_HOME || tool == GenericTool.NAVIGATE_BACK || tool == GenericTool.OPEN_APP) return true
        return proposal.expectedEffect?.kind in setOf(
            dev.droidive.core.domain.PolicyEffectKind.APP_OPENED,
            dev.droidive.core.domain.PolicyEffectKind.SCREEN_CHANGED,
            dev.droidive.core.domain.PolicyEffectKind.TARGET_TAPPED,
            dev.droidive.core.domain.PolicyEffectKind.SCROLLED,
        )
    }

    private fun placeholderSnapshot(tool: GenericTool): SnapshotObservation.Available =
        SnapshotObservation.Available(
            snapshotId = SnapshotId("snapshot-unavailable"),
            generation = environment.sessionGeneration(),
            appPackage = "unavailable",
            windowId = 0L,
            screenFingerprint = "unavailable-${tool.wire}",
            complete = true,
            nodes = emptyList(),
        )

    private fun preflightBlockReason(guard: TaskGuard, expectedRevision: TaskRevision): String? {
        if (!environment.sessionActive()) return "No active voice session."
        if (!environment.consentCurrent()) return "Current notice acceptance is required."
        if (environment.sessionGeneration() <= 0) return "Session generation is invalid."
        if (environment.deviceLocked()) return "The device is locked."
        if (!environment.accessibilityEnabled()) return "Accessibility service is not enabled."
        if (guard.currentRevision() != expectedRevision) return "Task revision changed."
        return null
    }

    private fun resolveFreshTarget(original: ObservedNode, fresh: SnapshotObservation.Available): ObservedNode? {
        val originalKey = semanticKey(original)
        val sameRef = fresh.nodes.firstOrNull { it.ref == original.ref }
        if (sameRef != null && semanticKey(sameRef) == originalKey) return sameRef
        val candidates = fresh.nodes.filter { semanticKey(it) == originalKey }
        return if (candidates.size == 1) candidates.single() else null
    }

    private fun effectFingerprint(proposal: PolicyProposal): String {
        val effect = proposal.expectedEffect
        return listOf(
            proposal.tool.wire,
            proposal.nodeRef ?: "",
            proposal.text ?: "",
            proposal.textMode ?: "",
            proposal.direction ?: "",
            proposal.appLabel ?: "",
            effect?.kind?.name ?: "",
            effect?.recipient ?: "",
            effect?.channel ?: "",
            effect?.text ?: "",
            effect?.description ?: "",
            effect?.value ?: "",
        ).joinToString("|")
    }

    private fun cancelledOutcome(verified: List<VerifiedAction>): TaskOutcome.Cancelled {
        val sent = verified.lastOrNull()?.deliveryStatus != null
        val draft = verified.any { it.tool == GenericTool.TYPE }
        return when {
            sent -> TaskOutcome.Cancelled("I stopped the remaining steps. The message had already been sent.", "verified_effect")
            draft -> TaskOutcome.Cancelled("Stopped. The draft is still there. Nothing was sent.", "draft_present")
            else -> TaskOutcome.Cancelled("Stopped. Nothing was sent.", "no_effect")
        }
    }

    private fun describeObservation(observation: SnapshotObservation): String = when (observation) {
        is SnapshotObservation.Available -> {
            if (observation.nodes.isEmpty()) {
                "Snapshot ${observation.snapshotId.value} is available but has no meaningful accessible controls."
            } else {
                "Snapshot ${observation.snapshotId.value}: " + observation.nodes.take(12).joinToString("; ") { node ->
                    "${node.ref}:${node.role}" + (node.label?.let { " \"$it\"" } ?: "") +
                        (node.text?.let { " text=\"$it\"" } ?: "")
                }
            }
        }
        is SnapshotObservation.Unavailable -> "Screen unavailable: ${observation.reason}"
    }

    private fun locateFeedback(observation: SnapshotObservation, query: String): String {
        if (observation !is SnapshotObservation.Available) return "The screen is unavailable."
        val tokens = query.lowercase().split(Regex("[^a-z0-9]+")).filter { it.length >= 2 }
        if (tokens.isEmpty()) return "No semantic query was provided."
        val matches = observation.nodes.filter { node ->
            val haystack = listOfNotNull(node.label, node.text, node.role).joinToString(" ").lowercase()
            tokens.any { haystack.contains(it) }
        }.take(8)
        return if (matches.isEmpty()) {
            "No candidates matched the semantic query."
        } else {
            "Candidates: " + matches.joinToString("; ") { "${it.ref} (${it.role}) ${it.label ?: it.text.orEmpty()} actions=${it.actions}" }
        }
    }
}
