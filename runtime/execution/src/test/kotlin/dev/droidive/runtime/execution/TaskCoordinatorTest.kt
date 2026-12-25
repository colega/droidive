package dev.droidive.runtime.execution

import dev.droidive.core.domain.ActionJournalRecord
import dev.droidive.core.domain.ApprovalManager
import dev.droidive.core.domain.DispatchResult
import dev.droidive.core.domain.JournalState
import dev.droidive.core.domain.SequentialIdGenerator
import dev.droidive.core.domain.SnapshotObservation
import dev.droidive.core.domain.TaskId
import dev.droidive.core.domain.TaskRevision
import dev.droidive.core.protocol.ActionArguments
import dev.droidive.core.protocol.ExpectedEffect
import dev.droidive.core.protocol.EffectKind
import dev.droidive.core.protocol.SemanticTool
import dev.droidive.runtime.execution.Fixtures.MESSAGE
import java.time.Instant
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class TaskCoordinatorTest {
    private fun coordinator(
        env: SimEnvironment,
        agent: ExecutionAgent,
        interaction: TaskInteraction,
    ) = TaskCoordinator(
        environment = env,
        agent = agent,
        interaction = interaction,
        approvals = ApprovalManager(),
        idGenerator = SequentialIdGenerator(),
        config = TaskConfig(settlingMs = 0),
    )

    @Test
    fun messagingScenarioDraftThenSendRequiresApprovalAndVerifiesSentEvidence() = runBlocking {
        // Phase A: drafting request must not send anything.
        val env = SimEnvironment(Fixtures.snapshot())
        env.dispatchBehavior = { request, sim ->
            if (request.proposal.tool.wire == "type") {
                val text = request.proposal.arguments.text ?: ""
                sim.current = Fixtures.snapshot(conversationMessage = text, fingerprint = "fp-draft")
                DispatchResult.Attempted(true)
            } else {
                DispatchResult.Attempted(true)
            }
        }
        val draftAgent = ScriptedAgent(
            AgentDecision.Action(Fixtures.typeDraftProposal()),
            AgentDecision.GoalVerified("The draft is ready. Nothing has been sent."),
        )
        val draftInteraction = ScriptedInteraction()
        val draftOutcome = coordinator(env, draftAgent, draftInteraction)
            .run(Fixtures.request(Fixtures.draftScope()), TaskGuard(TaskRevision(1)))
        assertTrue(draftOutcome is TaskOutcome.Succeeded)
        assertEquals(1, env.dispatches.size)
        assertEquals("type", env.dispatches.single().proposal.tool.wire)
        assertTrue(draftInteraction.confirmationPrompts.isEmpty())
        assertEquals(MESSAGE, env.current.let { (it as SnapshotObservation.Available).nodes.first { n -> n.ref == "n2" }.text })

        // Phase B: a new explicit sending request is a separate bounded task.
        val sendEnv = SimEnvironment(Fixtures.snapshot(conversationMessage = MESSAGE, fingerprint = "fp-draft"))
        sendEnv.dispatchBehavior = { request, sim ->
            if (request.proposal.tool.wire == "tap") {
                sim.current = Fixtures.snapshot(
                    conversationMessage = "",
                    outgoing = listOf(MESSAGE),
                    status = "Sent",
                    fingerprint = "fp-sent",
                    snapshotNumber = 2,
                )
                DispatchResult.Attempted(true)
            } else {
                DispatchResult.Attempted(true)
            }
        }
        val sendAgent = ScriptedAgent(
            AgentDecision.Action(Fixtures.sendProposal()),
            AgentDecision.GoalVerified("The app shows the message as sent."),
        )
        val sendInteraction = ScriptedInteraction()
        val sendOutcome = coordinator(sendEnv, sendAgent, sendInteraction)
            .run(Fixtures.request(Fixtures.sendScope()), TaskGuard(TaskRevision(1)))
        assertTrue(sendOutcome is TaskOutcome.Succeeded)
        assertEquals("The app shows the message as sent.", (sendOutcome as TaskOutcome.Succeeded).summary)
        assertEquals(1, sendEnv.dispatches.size)
        assertEquals("tap", sendEnv.dispatches.single().proposal.tool.wire)
        assertEquals(
            "Send \u201CI'll be there in twenty minutes.\u201D to Morgan Example on Telegram?",
            sendInteraction.confirmationPrompts.single(),
        )
        val tapRecord = sendEnv.journal.all().single { it.tool.wire == "tap" }
        assertEquals(JournalState.VERIFIED_SUCCESS, tapRecord.state)
        assertTrue(sendEnv.journal.incomplete().isEmpty())
    }

    @Test
    fun draftingOnlyScopeCannotSendEvenWhenModelClaimsNavigation() = runBlocking {
        val env = SimEnvironment(Fixtures.snapshot(conversationMessage = MESSAGE, fingerprint = "fp-draft"))
        val agent = ScriptedAgent(
            AgentDecision.Action(Fixtures.sendProposal(proposedRisk = dev.droidive.core.protocol.ProposedRisk.NAVIGATION)),
            AgentDecision.Action(Fixtures.sendProposal(proposedRisk = dev.droidive.core.protocol.ProposedRisk.NAVIGATION)),
            AgentDecision.Action(Fixtures.sendProposal(proposedRisk = dev.droidive.core.protocol.ProposedRisk.NAVIGATION)),
        )
        val interaction = ScriptedInteraction()
        val outcome = coordinator(env, agent, interaction).run(Fixtures.request(Fixtures.draftScope()), TaskGuard(TaskRevision(1)))
        assertTrue(outcome is TaskOutcome.Failed)
        assertTrue(env.dispatches.isEmpty())
        assertTrue(interaction.confirmationPrompts.isEmpty())
    }

    @Test
    fun recipientOrContentChangeAfterApprovalInvalidatesApprovalAndPreventsDispatch() = runBlocking {
        val variants = listOf(
            Fixtures.snapshot(conversationMessage = MESSAGE, recipient = "Taylor Fixture", fingerprint = "fp-changed"),
            Fixtures.snapshot(conversationMessage = "I'll be there in thirty minutes.", fingerprint = "fp-changed"),
        )
        for (changed in variants) {
            val env = SimEnvironment(Fixtures.snapshot(conversationMessage = MESSAGE, fingerprint = "fp-draft"))
            var swapped = false
            env.boundaryHook = { boundary ->
                if (boundary == TaskBoundary.BEFORE_PREFLIGHT && !swapped) {
                    swapped = true
                    env.current = changed
                }
            }
            val agent = ScriptedAgent(AgentDecision.Action(Fixtures.sendProposal()))
            val interaction = ScriptedInteraction()
            val outcome = coordinator(env, agent, interaction).run(Fixtures.request(Fixtures.sendScope()), TaskGuard(TaskRevision(1)))
            assertTrue(outcome is TaskOutcome.Failed)
            assertTrue(env.dispatches.isEmpty())
            val record = env.journal.all().single { it.tool.wire == "tap" }
            assertEquals(JournalState.CANCELLED_BEFORE_DISPATCH, record.state)
            assertTrue(interaction.outcomes.any { it.first.contains("changed") || it.first.contains("haven't sent") })
        }
    }

    @Test
    fun staleReferenceAtSamePositionIsNeverRemappedToAnotherControl() = runBlocking {
        val env = SimEnvironment(Fixtures.snapshot(conversationMessage = MESSAGE, fingerprint = "fp-draft"))
        var swapped = false
        env.boundaryHook = { boundary ->
            if (boundary == TaskBoundary.BEFORE_PREFLIGHT && !swapped) {
                swapped = true
                val original = Fixtures.snapshot(conversationMessage = MESSAGE, fingerprint = "fp-changed")
                env.current = original.copy(
                    nodes = original.nodes.map { node -> if (node.ref == "n3") node.copy(text = "Delete") else node }
                )
            }
        }
        val agent = ScriptedAgent(AgentDecision.Action(Fixtures.sendProposal()))
        val interaction = ScriptedInteraction()
        val outcome = coordinator(env, agent, interaction).run(Fixtures.request(Fixtures.sendScope()), TaskGuard(TaskRevision(1)))
        assertTrue(outcome is TaskOutcome.Cancelled)
        assertTrue(env.dispatches.isEmpty())
        val record = env.journal.all().single { it.tool.wire == "tap" }
        assertEquals(JournalState.CANCELLED_BEFORE_DISPATCH, record.state)
    }

    @Test
    fun duplicateCandidateControlsRequireClarificationBeforeAnyDispatch() = runBlocking {
        val env = SimEnvironment(Fixtures.snapshot(duplicateSendButtons = true, conversationMessage = MESSAGE, fingerprint = "fp-draft"))
        val agent = ScriptedAgent(
            AgentDecision.Action(Fixtures.sendProposal()),
            AgentDecision.Failed("I need the user's choice."),
        )
        val interaction = ScriptedInteraction()
        interaction.replyClarification(
            InteractionResponse.Speech(UserSpeechReply("Morgan Example, the one labeled Family.", dev.droidive.core.domain.TurnId("u-clarify"), 3, true))
        )
        val outcome = coordinator(env, agent, interaction).run(Fixtures.request(Fixtures.sendScope()), TaskGuard(TaskRevision(1)))
        assertTrue(outcome is TaskOutcome.Failed)
        assertTrue(env.dispatches.isEmpty())
        assertTrue(interaction.confirmationPrompts.isEmpty())
        assertTrue(interaction.clarificationQuestions.single().contains("candidate"))
    }

    @Test
    fun clickReturningTrueWithoutObservableChangeNeverCountsAsVerifiedSuccess() = runBlocking {
        // Navigation tap: synthetic click returns true but the interface does not change.
        val navSnapshot = Fixtures.snapshot(conversationMessage = MESSAGE, fingerprint = "fp-draft").let { snap ->
            snap.copy(
                nodes = listOf(
                    Fixtures.node("n1", "heading", text = "Morgan Example"),
                    Fixtures.node("n2", "button", text = "Open details", enabled = true, actions = listOf("click")),
                )
            )
        }
        val env = SimEnvironment(navSnapshot)
        env.dispatchBehavior = { _, _ -> DispatchResult.Attempted(true) }
        val agent = ScriptedAgent(
            AgentDecision.Action(Fixtures.proposal(SemanticTool.TAP, dev.droidive.core.protocol.ActionArguments(nodeRef = "n2"))),
        )
        val interaction = ScriptedInteraction()
        val outcome = coordinator(env, agent, interaction).run(
            Fixtures.request(Fixtures.draftScope("Open details")),
            TaskGuard(TaskRevision(1)),
        )
        assertTrue(outcome is TaskOutcome.Uncertain)
        assertEquals(1, env.dispatches.size)
        assertEquals(JournalState.OUTCOME_UNCERTAIN, env.journal.all().single().state)
        assertTrue(interaction.outcomes.none { it.second == "success" })

        // Sensitive send with accepted click but unchanged interface: uncertain, never retried.
        val sendEnv = SimEnvironment(Fixtures.snapshot(conversationMessage = MESSAGE, fingerprint = "fp-draft"))
        sendEnv.dispatchBehavior = { _, _ -> DispatchResult.Attempted(true) }
        val sendAgent = ScriptedAgent(AgentDecision.Action(Fixtures.sendProposal()))
        val sendInteraction = ScriptedInteraction()
        val sendOutcome = coordinator(sendEnv, sendAgent, sendInteraction)
            .run(Fixtures.request(Fixtures.sendScope()), TaskGuard(TaskRevision(1)))
        assertTrue(sendOutcome is TaskOutcome.Uncertain)
        assertEquals(1, sendEnv.dispatches.size)
        assertEquals(JournalState.OUTCOME_UNCERTAIN, sendEnv.journal.all().single { it.tool.wire == "tap" }.state)
    }

    @Test
    fun disconnectAfterClickReportsVerifiedPendingFailedAndUncertainWithoutRetry() = runBlocking {
        data class Case(val name: String, val after: SnapshotObservation, val expected: Class<*>)
        val cases = listOf(
            Case(
                "success",
                Fixtures.snapshot(conversationMessage = "", outgoing = listOf(MESSAGE), status = "Sent", fingerprint = "fp-sent"),
                TaskOutcome.Succeeded::class.java,
            ),
            Case(
                "pending",
                Fixtures.snapshot(conversationMessage = "", outgoing = listOf(MESSAGE), status = "Sending", fingerprint = "fp-pending"),
                TaskOutcome.Uncertain::class.java,
            ),
            Case(
                "failure",
                Fixtures.snapshot(conversationMessage = MESSAGE, status = "Failed to send", fingerprint = "fp-failed"),
                TaskOutcome.Failed::class.java,
            ),
            Case(
                "unavailable",
                SnapshotObservation.Unavailable("The interface disappeared."),
                TaskOutcome.Uncertain::class.java,
            ),
        )
        for (case in cases) {
            val env = SimEnvironment(Fixtures.snapshot(conversationMessage = MESSAGE, fingerprint = "fp-draft"))
            val after = case.after
            env.dispatchBehavior = { request, sim ->
                if (request.proposal.tool.wire == "tap") {
                    sim.current = after
                }
                DispatchResult.Attempted(true)
            }
            val agent = ScriptedAgent(AgentDecision.Action(Fixtures.sendProposal()))
            val interaction = ScriptedInteraction()
            val outcome = coordinator(env, agent, interaction).run(Fixtures.request(Fixtures.sendScope()), TaskGuard(TaskRevision(1)))
            assertTrue("Case ${case.name} produced $outcome", case.expected.isInstance(outcome))
            assertEquals("Case ${case.name} must dispatch once", 1, env.dispatches.size)
            val record = env.journal.all().single { it.tool.wire == "tap" }
            val expectedState = when (case.name) {
                "success" -> JournalState.VERIFIED_SUCCESS
                "failure" -> JournalState.VERIFIED_FAILURE
                else -> JournalState.OUTCOME_UNCERTAIN
            }
            assertEquals(expectedState, record.state)
            // No automatic retry in any case.
            assertEquals(1, env.dispatches.size)
        }
    }

    @Test
    fun cancellationAtEveryPreDispatchBoundaryPreventsDispatch() = runBlocking {
        for (boundary in listOf(TaskBoundary.BEFORE_JOURNAL, TaskBoundary.AFTER_JOURNAL, TaskBoundary.BEFORE_DISPATCH)) {
            val env = SimEnvironment(Fixtures.snapshot(conversationMessage = MESSAGE, fingerprint = "fp-draft"))
            val guard = TaskGuard(TaskRevision(1))
            var cancelled = false
            env.boundaryHook = { reached ->
                if (reached == boundary && !cancelled) {
                    cancelled = true
                    guard.cancel()
                }
            }
            env.dispatchBehavior = { request, sim ->
                if (request.proposal.tool.wire == "tap") {
                    sim.current = Fixtures.snapshot(conversationMessage = "", outgoing = listOf(MESSAGE), status = "Sent", fingerprint = "fp-sent")
                }
                DispatchResult.Attempted(true)
            }
            val agent = ScriptedAgent(AgentDecision.Action(Fixtures.sendProposal()))
            val interaction = ScriptedInteraction()
            val outcome = coordinator(env, agent, interaction).run(Fixtures.request(Fixtures.sendScope()), guard)
            assertTrue("$boundary: $outcome", outcome is TaskOutcome.Cancelled)
            assertTrue("$boundary dispatched", env.dispatches.isEmpty())
            val record = env.journal.all().single { it.tool.wire == "tap" }
            assertEquals("$boundary state", JournalState.CANCELLED_BEFORE_DISPATCH, record.state)
        }
    }

    @Test
    fun cancellationDuringVerificationReportsAttemptedEffectHonestly() = runBlocking {
        val env = SimEnvironment(Fixtures.snapshot(conversationMessage = MESSAGE, fingerprint = "fp-draft"))
        val guard = TaskGuard(TaskRevision(1))
        env.boundaryHook = { boundary ->
            if (boundary == TaskBoundary.AFTER_DISPATCH) guard.cancel()
        }
        env.dispatchBehavior = { request, sim ->
            if (request.proposal.tool.wire == "tap") {
                sim.current = Fixtures.snapshot(conversationMessage = "", outgoing = listOf(MESSAGE), status = "Sent", fingerprint = "fp-sent")
            }
            DispatchResult.Attempted(true)
        }
        val agent = ScriptedAgent(AgentDecision.Action(Fixtures.sendProposal()))
        val interaction = ScriptedInteraction()
        val outcome = coordinator(env, agent, interaction).run(Fixtures.request(Fixtures.sendScope()), guard)
        assertTrue(outcome is TaskOutcome.Cancelled)
        val cancelled = outcome as TaskOutcome.Cancelled
        assertEquals("verified_effect", cancelled.effectState)
        assertTrue(cancelled.summary.contains("already been sent"))
        assertEquals(1, env.dispatches.size)
        assertEquals(JournalState.VERIFIED_SUCCESS, env.journal.all().single { it.tool.wire == "tap" }.state)
    }

    @Test
    fun oneThousandDeterministicCancellationInterleavingsNeverDuplicateOrDispatchAfterCancel() = runBlocking {
        val boundaries = TaskBoundary.entries
        for (iteration in 0 until 1_000) {
            val boundary = boundaries[iteration % boundaries.size]
            val env = SimEnvironment(Fixtures.snapshot(conversationMessage = MESSAGE, fingerprint = "fp-draft"))
            val guard = TaskGuard(TaskRevision(1))
            env.boundaryHook = { reached -> if (reached == boundary) guard.cancel() }
            env.dispatchBehavior = { request, sim ->
                if (request.proposal.tool.wire == "tap") {
                    sim.current = Fixtures.snapshot(conversationMessage = "", outgoing = listOf(MESSAGE), status = "Sent", fingerprint = "fp-sent")
                }
                DispatchResult.Attempted(true)
            }
            val agent = ScriptedAgent(AgentDecision.Action(Fixtures.sendProposal()))
            val interaction = ScriptedInteraction()
            val outcome = coordinator(env, agent, interaction).run(Fixtures.request(Fixtures.sendScope()), guard)
            assertTrue("Iteration $iteration at $boundary must cancel, got $outcome", outcome is TaskOutcome.Cancelled)
            val dispatched = env.dispatches.size
            val dispatchedBefore = boundary in setOf(
                TaskBoundary.BEFORE_OBSERVE, TaskBoundary.AFTER_OBSERVE, TaskBoundary.BEFORE_AGENT,
                TaskBoundary.AFTER_AGENT, TaskBoundary.BEFORE_APPROVAL, TaskBoundary.AFTER_PROMPT,
                TaskBoundary.BEFORE_PREFLIGHT, TaskBoundary.BEFORE_JOURNAL, TaskBoundary.AFTER_JOURNAL,
                TaskBoundary.BEFORE_DISPATCH,
            )
            if (dispatchedBefore) {
                assertEquals("Iteration $iteration cancelled at $boundary dispatched", 0, dispatched)
            } else {
                assertEquals("Iteration $iteration at $boundary produced duplicate dispatch", 1, dispatched)
            }
        }
    }

    @Test
    fun processDeathAfterDispatchPersistsUncertaintyAndBlocksDuplicateSensitiveRetry() = runBlocking {
        val env = SimEnvironment(Fixtures.snapshot(conversationMessage = MESSAGE, fingerprint = "fp-draft"))
        env.throwOnDispatch = IllegalStateException("Synthetic process termination")
        val agent = ScriptedAgent(AgentDecision.Action(Fixtures.sendProposal()))
        val interaction = ScriptedInteraction()
        try {
            coordinator(env, agent, interaction).run(Fixtures.request(Fixtures.sendScope()), TaskGuard(TaskRevision(1)))
            fail("Expected the simulated process termination to interrupt dispatch")
        } catch (_: IllegalStateException) {
            // Process died after durable DISPATCHING was recorded.
        }
        val persisted = env.journal.incomplete()
        assertEquals(1, persisted.size)
        assertEquals(JournalState.DISPATCHING, persisted.single().state)

        val reconciled = TaskRecovery.reconcileIncomplete(env.journal, Instant.parse("2026-12-25T10:05:00Z"))
        assertEquals(1, reconciled.size)
        assertEquals(JournalState.OUTCOME_UNCERTAIN, reconciled.single().state)

        val restartedEnv = SimEnvironment(Fixtures.snapshot(conversationMessage = MESSAGE, fingerprint = "fp-draft"))
        restartedEnv.journal = env.journal
        val retryAgent = ScriptedAgent(AgentDecision.Action(Fixtures.sendProposal()))
        val retryInteraction = ScriptedInteraction()
        val outcome = coordinator(restartedEnv, retryAgent, retryInteraction)
            .run(Fixtures.request(Fixtures.sendScope()), TaskGuard(TaskRevision(1)))
        assertTrue("Outcome was $outcome; outcomes=${retryInteraction.outcomes}", outcome is TaskOutcome.Failed)
        assertTrue((outcome as TaskOutcome.Failed).reason.contains("earlier identical action"))
        assertTrue(restartedEnv.dispatches.isEmpty())
        assertTrue(restartedEnv.journal.incomplete().any { it.state == JournalState.OUTCOME_UNCERTAIN })
        // A fresh approval prompt was presented, but no effect was dispatched.
        assertEquals(1, retryInteraction.confirmationPrompts.size)
    }

    @Test
    fun memoryAdvisoryCannotAuthorizeSensitiveEffectAndMissingReplyDefersWithoutDispatch() = runBlocking {
        val env = SimEnvironment(Fixtures.snapshot(conversationMessage = MESSAGE, fingerprint = "fp-draft"))
        val request = Fixtures.request(Fixtures.sendScope()).copy(
            advisoryMemories = listOf("preferred messaging channel: Telegram (explicit statement)")
        )
        val agent = ScriptedAgent(AgentDecision.Action(Fixtures.sendProposal()))
        val interaction = ScriptedInteraction()
        interaction.replyConfirmation(
            ConfirmationExchange(promptFullyPresented = true, promptSequence = 1, speech = null)
        )
        val outcome = coordinator(env, agent, interaction).run(request, TaskGuard(TaskRevision(1)))
        assertTrue(outcome is TaskOutcome.Deferred)
        assertTrue(env.dispatches.isEmpty())
        assertEquals(1, interaction.confirmationPrompts.size)
    }

    @Test
    fun unfamiliarInterfaceUsesOnlyGenericSemanticsWithoutApplicationSpecificSelectors() = runBlocking {
        val message = "Running ten minutes late"
        fun unfamiliar(
            draftText: String = "",
            outgoing: List<String> = emptyList(),
            status: String? = null,
            fingerprint: String = "fp-unfamiliar",
        ): SnapshotObservation.Available {
            val nodes = mutableListOf(
                Fixtures.node("n1", "heading", text = "Morgan Example"),
                Fixtures.node("n2", "text_field", label = "Compose note", text = draftText, editable = true, actions = listOf("set_text", "focus")),
                Fixtures.node("n3", "button", text = "Share with recipient", enabled = true, actions = listOf("click")),
            )
            outgoing.forEachIndexed { index, value -> nodes.add(Fixtures.node("n${10 + index}", "text", text = value)) }
            status?.let { nodes.add(Fixtures.node("n30", "text", text = it)) }
            return SnapshotObservation.Available(
                snapshotId = dev.droidive.core.domain.SnapshotId("snapshot-unfamiliar"),
                generation = 1,
                appPackage = "dev.droidive.fixture.acceptance",
                windowId = 99,
                screenFingerprint = fingerprint,
                complete = true,
                nodes = nodes,
            )
        }
        val draftEnv = SimEnvironment(unfamiliar())
        draftEnv.dispatchBehavior = { request, sim ->
            if (request.proposal.tool.wire == "type") {
                sim.current = unfamiliar(draftText = message, fingerprint = "fp-unfamiliar-draft")
            }
            DispatchResult.Attempted(true)
        }
        val draftProposal = Fixtures.proposal(
            tool = SemanticTool.TYPE,
            arguments = dev.droidive.core.protocol.ActionArguments(nodeRef = "n2", text = message, mode = "replace"),
            snapshotId = "snapshot-unfamiliar",
            proposedRisk = dev.droidive.core.protocol.ProposedRisk.REVERSIBLE_EDITING,
            expectedEffect = ExpectedEffect(EffectKind.FIELD_TEXT_EQUALS, recipient = "Morgan Example", text = message),
        )
        val draftOutcome = coordinator(
            draftEnv,
            ScriptedAgent(AgentDecision.Action(draftProposal), AgentDecision.GoalVerified("The draft is ready. Nothing has been sent.")),
            ScriptedInteraction(),
        ).run(Fixtures.request(Fixtures.draftScope("Write a note to Morgan Example")), TaskGuard(TaskRevision(1)))
        assertTrue(draftOutcome is TaskOutcome.Succeeded)

        val shareEnv = SimEnvironment(unfamiliar(draftText = message, fingerprint = "fp-unfamiliar-draft"))
        shareEnv.dispatchBehavior = { request, sim ->
            if (request.proposal.tool.wire == "tap") {
                sim.current = unfamiliar(outgoing = listOf(message), status = "Delivered", fingerprint = "fp-unfamiliar-sent")
            }
            DispatchResult.Attempted(true)
        }
        val shareProposal = Fixtures.proposal(
            tool = SemanticTool.TAP,
            arguments = dev.droidive.core.protocol.ActionArguments(nodeRef = "n3"),
            snapshotId = "snapshot-unfamiliar",
            proposedRisk = dev.droidive.core.protocol.ProposedRisk.NAVIGATION,
            expectedEffect = ExpectedEffect(
                kind = EffectKind.OUTGOING_MESSAGE_CREATED,
                recipient = "Morgan Example",
                channel = "Postbox fixture",
                text = message,
            ),
        )
        val shareInteraction = ScriptedInteraction()
        val shareOutcome = coordinator(
            shareEnv,
            ScriptedAgent(AgentDecision.Action(shareProposal), AgentDecision.GoalVerified("The shared note is delivered.")),
            shareInteraction,
        ).run(Fixtures.request(Fixtures.sendScope("Share the note")), TaskGuard(TaskRevision(1)))
        assertTrue(shareOutcome is TaskOutcome.Succeeded)
        assertEquals(
            "Send \u201C$message\u201D to Morgan Example on Postbox fixture?",
            shareInteraction.confirmationPrompts.single(),
        )
        assertEquals(listOf("tap"), shareEnv.dispatches.map { it.proposal.tool.wire })
        assertEquals(JournalState.VERIFIED_SUCCESS, shareEnv.journal.all().single { it.tool.wire == "tap" }.state)
    }

    @Test
    fun visuallyDemandingOrUnsupportedTaskDefersWithoutMutationOrAutomaticResume() = runBlocking {
        val env = SimEnvironment(Fixtures.snapshot())
        val agent = ScriptedAgent(
            AgentDecision.Defer("This needs a screen check. I can leave it here until it's safe for you to look.")
        )
        val interaction = ScriptedInteraction()
        val outcome = coordinator(env, agent, interaction).run(
            Fixtures.request(Fixtures.draftScope("Continue this task")),
            TaskGuard(TaskRevision(1)),
        )
        assertTrue(outcome is TaskOutcome.Deferred)
        assertTrue(env.dispatches.isEmpty())
        assertTrue(env.journal.all().isEmpty())
        assertTrue(interaction.outcomes.single().second == "deferred")
        assertTrue(interaction.outcomes.single().first.contains("screen check"))
    }

    @Test
    fun notAttemptedNavigationIsFedBackToAgentForAlternativePathInsteadOfFailingTask() = runBlocking {
        val env = SimEnvironment(Fixtures.snapshot(conversationMessage = MESSAGE, fingerprint = "fp-draft"))
        val feedbacks = mutableListOf<String?>()
        var calls = 0
        val agent = object : ExecutionAgent {
            override suspend fun decide(request: ExecutionRequest): AgentDecision {
                feedbacks.add(request.feedback)
                calls += 1
                return if (calls == 1) {
                    AgentDecision.Action(
                        Fixtures.proposal(
                            tool = SemanticTool.OPEN_APP,
                            arguments = dev.droidive.core.protocol.ActionArguments(appLabel = "YouTube"),
                            snapshotId = "snapshot-1",
                        )
                    )
                } else {
                    AgentDecision.GoalVerified("The app is open.")
                }
            }
        }
        env.dispatchBehavior = { _, _ ->
            DispatchResult.NotAttempted("I can't open that app from this launcher.")
        }
        val interaction = ScriptedInteraction()
        val outcome = coordinator(env, agent, interaction).run(
            Fixtures.request(Fixtures.draftScope("Abre YouTube")),
            TaskGuard(TaskRevision(1)),
        )
        assertTrue(outcome is TaskOutcome.Succeeded)
        assertEquals(2, calls)
        assertTrue(feedbacks[1]!!.contains("not attempted"))
        assertTrue(feedbacks[1]!!.contains("try a different visible path"))
        assertEquals(1, env.dispatches.size)
        assertTrue(interaction.outcomes.none { it.first.contains("not attempted") })
    }

    @Test
    fun postActionCaptureRetriesTransientUnavailableAndIncompleteSnapshots() = runBlocking {
        val initial = Fixtures.snapshot(conversationMessage = "", fingerprint = "fp-draft")
        val after = Fixtures.snapshot(conversationMessage = MESSAGE, fingerprint = "fp-after")
        val env = SimEnvironment(initial)
        var dispatched = false
        var postCaptures = 0
        env.dispatchBehavior = { _, sim ->
            dispatched = true
            sim.current = after
            DispatchResult.Attempted(true)
        }
        env.captureHook = {
            if (!dispatched) {
                env.current
            } else {
                postCaptures += 1
                when (postCaptures) {
                    1 -> SnapshotObservation.Unavailable("Screen transition in progress.")
                    2 -> after.copy(complete = false)
                    else -> after
                }
            }
        }
        val agent = ScriptedAgent(
            AgentDecision.Action(Fixtures.typeDraftProposal()),
            AgentDecision.GoalVerified("The draft is ready."),
        )
        val outcome = coordinator(env, agent, ScriptedInteraction()).run(
            Fixtures.request(Fixtures.draftScope()),
            TaskGuard(TaskRevision(1)),
        )
        assertTrue(outcome is TaskOutcome.Succeeded)
        assertTrue("Expected several post-action captures, got $postCaptures", postCaptures >= 3)
        assertEquals(1, env.dispatches.size)
        assertEquals(JournalState.VERIFIED_SUCCESS, env.journal.all().single().state)
    }

    @Test
    fun globalNavigationExecutesWhenSnapshotUnavailableThenVerifies() = runBlocking {
        val launcher = Fixtures.snapshot(snapshotNumber = 2, fingerprint = "fp-launcher")
            .copy(appPackage = "com.google.android.apps.nexuslauncher")
        val env = SimEnvironment(Fixtures.snapshot())
        var captures = 0
        env.captureHook = {
            captures += 1
            if (captures <= 2) {
                SnapshotObservation.Unavailable("No accessible application window is currently active.")
            } else {
                launcher
            }
        }
        val interaction = ScriptedInteraction()
        val agent = ScriptedAgent(
            AgentDecision.Action(
                Fixtures.proposal(
                    tool = SemanticTool.GO_HOME,
                    snapshotId = null,
                    expectedEffect = ExpectedEffect(EffectKind.SCREEN_CHANGED),
                )
            ),
            AgentDecision.GoalVerified("On the home screen."),
        )
        val outcome = coordinator(env, agent, interaction).run(
            Fixtures.request(Fixtures.draftScope("Go home")),
            TaskGuard(TaskRevision(1)),
        )
        assertTrue(outcome is TaskOutcome.Succeeded)
        assertEquals(1, env.dispatches.size)
        assertEquals("go_home", env.dispatches.single().proposal.tool.wire)
        assertEquals(JournalState.VERIFIED_SUCCESS, env.journal.all().single().state)
    }

    @Test
    fun navigationTapCanProceedWhenEarlierTaskLeftMatchingUncertainAction() = runBlocking {
        val home = Fixtures.snapshot(fingerprint = "fp-home")
        val phone = Fixtures.snapshot(snapshotNumber = 2, fingerprint = "fp-phone")
            .copy(appPackage = "com.google.android.dialer")
        val effect = ExpectedEffect(EffectKind.APP_OPENED, description = "Open Phone")
        val firstProposal = Fixtures.proposal(
            tool = SemanticTool.TAP,
            arguments = ActionArguments(nodeRef = "n1"),
            taskId = "task-1",
            expectedEffect = effect,
        )
        val env = SimEnvironment(home)
        var captures = 0
        env.captureHook = {
            captures += 1
            if (captures >= 3) {
                SnapshotObservation.Unavailable("Post-action interface unavailable.")
            } else {
                home
            }
        }
        val firstOutcome = coordinator(
            env,
            ScriptedAgent(AgentDecision.Action(firstProposal)),
            ScriptedInteraction(),
        ).run(Fixtures.request(Fixtures.draftScope("Open Phone")), TaskGuard(TaskRevision(1)))
        assertTrue(firstOutcome is TaskOutcome.Uncertain)
        assertEquals(JournalState.OUTCOME_UNCERTAIN, env.journal.all().single().state)
        val dispatchesBeforeRetry = env.dispatches.size

        env.captureHook = null
        env.current = home
        env.dispatchBehavior = { _, sim ->
            sim.current = phone
            DispatchResult.Attempted(true)
        }
        val retryProposal = Fixtures.proposal(
            tool = SemanticTool.TAP,
            arguments = ActionArguments(nodeRef = "n1"),
            taskId = "task-2",
            expectedEffect = effect,
        )
        val retryOutcome = coordinator(
            env,
            ScriptedAgent(
                AgentDecision.Action(retryProposal),
                AgentDecision.GoalVerified("Phone is open."),
            ),
            ScriptedInteraction(),
        ).run(
            Fixtures.request(Fixtures.draftScope("Open Phone")).copy(taskId = TaskId("task-2")),
            TaskGuard(TaskRevision(1)),
        )
        assertTrue(retryOutcome is TaskOutcome.Succeeded)
        assertEquals(dispatchesBeforeRetry + 1, env.dispatches.size)
        assertTrue(env.journal.all().any { it.taskId == TaskId("task-2") && it.state == JournalState.VERIFIED_SUCCESS })
    }

    @Test
    fun ungroundedGoalVerificationIsRejectedUntilSnapshotIsAvailable() = runBlocking {
        val launcher = Fixtures.snapshot(snapshotNumber = 2, fingerprint = "fp-launcher")
            .copy(appPackage = "com.google.android.apps.nexuslauncher")
        val env = SimEnvironment(Fixtures.snapshot())
        var captures = 0
        env.captureHook = {
            captures += 1
            if (captures <= 2) {
                SnapshotObservation.Unavailable("The foreground window belongs to DroiDive; leave DroiDive to observe another application.")
            } else {
                launcher
            }
        }
        val interaction = ScriptedInteraction()
        val agent = ScriptedAgent(
            AgentDecision.GoalVerified("Already on the home screen."),
            AgentDecision.Action(
                Fixtures.proposal(
                    tool = SemanticTool.GO_HOME,
                    snapshotId = null,
                    expectedEffect = ExpectedEffect(EffectKind.SCREEN_CHANGED),
                )
            ),
            AgentDecision.GoalVerified("On the home screen."),
        )
        val outcome = coordinator(env, agent, interaction).run(
            Fixtures.request(Fixtures.draftScope("Go home")),
            TaskGuard(TaskRevision(1)),
        )
        assertTrue(outcome is TaskOutcome.Succeeded)
        assertTrue(agent.requests[1].feedback?.contains("cannot be verified") == true)
        assertEquals(1, env.dispatches.size)
        assertEquals("go_home", env.dispatches.single().proposal.tool.wire)
    }

    @Test
    fun nodeTargetedActionStillRequiresSnapshot() = runBlocking {
        val env = SimEnvironment(Fixtures.snapshot())
        env.captureHook = { SnapshotObservation.Unavailable("No accessible application window is currently active.") }
        val interaction = ScriptedInteraction()
        val agent = ScriptedAgent(
            AgentDecision.Action(Fixtures.sendProposal()),
            AgentDecision.Action(Fixtures.sendProposal()),
            AgentDecision.Action(Fixtures.sendProposal()),
        )
        val outcome = coordinator(env, agent, interaction).run(
            Fixtures.request(Fixtures.sendScope("Send it")),
            TaskGuard(TaskRevision(1)),
        )
        assertTrue(outcome is TaskOutcome.Failed)
        assertTrue(env.dispatches.isEmpty())
    }

    @Test
    fun ambiguousApprovalReplyIsRejectedWithoutDispatch() = runBlocking {
        val env = SimEnvironment(Fixtures.snapshot(conversationMessage = MESSAGE, fingerprint = "fp-draft"))
        val agent = ScriptedAgent(AgentDecision.Action(Fixtures.sendProposal()))
        val interaction = ScriptedInteraction()
        interaction.replyConfirmation(
            ConfirmationExchange(
                promptFullyPresented = true,
                promptSequence = 1,
                speech = UserSpeechReply("Yes, wait no.", dev.droidive.core.domain.TurnId("u-ambiguous"), 2, true),
            )
        )
        val outcome = coordinator(env, agent, interaction).run(Fixtures.request(Fixtures.sendScope()), TaskGuard(TaskRevision(1)))
        assertTrue(outcome is TaskOutcome.Cancelled)
        assertTrue(env.dispatches.isEmpty())
        assertTrue(env.journal.all().isEmpty())
    }
}
