package dev.droidive.runtime.execution

import dev.droidive.core.domain.ActionId
import dev.droidive.core.domain.ActionJournalRecord
import dev.droidive.core.domain.ApprovalId
import dev.droidive.core.domain.DispatchResult
import dev.droidive.core.domain.EffectIntent
import dev.droidive.core.domain.GenericTool
import dev.droidive.core.domain.JournalState
import dev.droidive.core.domain.ObservedNode
import dev.droidive.core.domain.PolicyEffect
import dev.droidive.core.domain.PolicyEffectKind
import dev.droidive.core.domain.RiskClass
import dev.droidive.core.domain.SnapshotObservation
import dev.droidive.core.domain.TaskId
import dev.droidive.core.domain.TaskJournal
import dev.droidive.core.domain.TaskRevision
import dev.droidive.core.domain.TaskScope
import dev.droidive.core.domain.TurnId
import dev.droidive.core.protocol.ActionArguments
import dev.droidive.core.protocol.EffectKind
import dev.droidive.core.protocol.ExecutionProposal
import dev.droidive.core.protocol.ProposedRisk
import dev.droidive.core.protocol.SemanticTool
import java.time.Instant

enum class UserSpeechKind { FINAL, INTERRUPTION, NO_RESPONSE }

data class UserSpeechReply(
    val text: String,
    val turnId: TurnId,
    val sequence: Int,
    val finalized: Boolean = true,
)

data class ConfirmationExchange(
    val promptFullyPresented: Boolean,
    val promptSequence: Int,
    val speech: UserSpeechReply?,
)

sealed interface InteractionResponse {
    data class Speech(val reply: UserSpeechReply) : InteractionResponse
    data object Cancelled : InteractionResponse
    data object NoResponse : InteractionResponse
}

interface TaskInteraction {
    suspend fun askClarification(question: String): InteractionResponse
    suspend fun presentConfirmation(prompt: String, promptId: ApprovalId): ConfirmationExchange
    suspend fun reportProgress(text: String)
    suspend fun reportOutcome(text: String, kind: String)
}

data class ExecutionRequest(
    val taskId: TaskId,
    val revision: TaskRevision,
    val goal: String,
    val scope: TaskScope,
    val snapshot: SnapshotObservation?,
    val verifiedActions: List<String> = emptyList(),
    val clarifications: List<String> = emptyList(),
    val feedback: String? = null,
    val advisoryMemories: List<String> = emptyList(),
    val awaitingVerification: Boolean = false,
)

sealed interface AgentDecision {
    data class Action(val proposal: ExecutionProposal) : AgentDecision
    data class Clarification(val question: String) : AgentDecision
    data class Defer(val reason: String) : AgentDecision
    data class GoalVerified(val summary: String, val evidence: List<String> = emptyList()) : AgentDecision
    data class Failed(val reason: String) : AgentDecision
}

interface ExecutionAgent {
    suspend fun decide(request: ExecutionRequest): AgentDecision
}

data class ActionDispatchRequest(
    val actionId: ActionId,
    val proposal: ExecutionProposal,
    val snapshot: SnapshotObservation.Available,
    val target: ObservedNode?,
    val nodeRef: String?,
)

enum class TaskBoundary {
    BEFORE_OBSERVE,
    AFTER_OBSERVE,
    BEFORE_AGENT,
    AFTER_AGENT,
    BEFORE_APPROVAL,
    AFTER_PROMPT,
    BEFORE_PREFLIGHT,
    BEFORE_JOURNAL,
    AFTER_JOURNAL,
    BEFORE_DISPATCH,
    AFTER_DISPATCH,
    BEFORE_VERIFY,
    AFTER_VERIFY,
}

interface TaskEnvironment {
    suspend fun capture(reason: String): SnapshotObservation
    suspend fun dispatch(request: ActionDispatchRequest): DispatchResult
    suspend fun settle(ms: Long)
    fun sessionActive(): Boolean
    fun sessionGeneration(): Long
    fun consentCurrent(): Boolean
    fun accessibilityEnabled(): Boolean
    fun deviceLocked(): Boolean
    fun speechInhibitsDispatch(): Boolean
    fun nowMs(): Long
    fun nowUtc(): Instant
    suspend fun recordJournal(record: ActionJournalRecord)
    suspend fun updateJournal(actionId: ActionId, state: JournalState, afterSnapshotId: String? = null, detail: String? = null)
    suspend fun unresolvedActions(): List<ActionJournalRecord> = emptyList()
    suspend fun onBoundary(boundary: TaskBoundary) {}
}

/**
 * Process-restart reconciliation. Potentially applied actions are never retried automatically; the
 * caller must check the current interface or involve the user before a new sensitive attempt.
 */
object TaskRecovery {
    suspend fun reconcileIncomplete(journal: dev.droidive.core.domain.TaskJournal, nowUtc: Instant): List<ActionJournalRecord> {
        val incomplete = journal.incomplete()
        for (record in incomplete) {
            if (record.state == JournalState.DISPATCHING || record.state == JournalState.VERIFYING) {
                journal.update(
                    record.actionId,
                    JournalState.OUTCOME_UNCERTAIN,
                    afterSnapshotId = record.afterSnapshotId,
                    detail = "Potentially applied before process restart; requires read-only verification and explicit user involvement before any new sensitive attempt.",
                    atUtc = nowUtc,
                )
            }
        }
        return journal.incomplete()
    }
}

sealed interface TaskOutcome {
    data class Succeeded(val summary: String) : TaskOutcome
    data class Failed(val reason: String) : TaskOutcome
    data class Cancelled(val summary: String, val effectState: String) : TaskOutcome
    data class Deferred(val reason: String) : TaskOutcome
    data class Uncertain(val summary: String) : TaskOutcome
}

sealed interface VerificationOutcome {
    data class VerifiedSuccess(
        val spokenSummary: String,
        val evidence: List<String>,
        val deliveryStatus: String? = null,
    ) : VerificationOutcome

    data class VerifiedFailure(val reason: String, val evidence: List<String>) : VerificationOutcome
    data class Uncertain(val reason: String) : VerificationOutcome
}

data class VerifiedAction(
    val actionId: ActionId,
    val tool: GenericTool,
    val summary: String,
    val deliveryStatus: String? = null,
)

/**
 * Thread-safe task revision and cancellation guard. The session coordinator may revise or cancel
 * a task concurrently with planning and dispatch boundaries.
 */
class TaskGuard(initialRevision: TaskRevision) {
    private var revision: TaskRevision = initialRevision
    private var cancelled: Boolean = false

    @Synchronized
    fun currentRevision(): TaskRevision = revision

    @Synchronized
    fun revise(): TaskRevision {
        revision = revision.next()
        return revision
    }

    @Synchronized
    fun cancel() {
        cancelled = true
    }

    @Synchronized
    fun isCancelled(): Boolean = cancelled

    @Synchronized
    fun snapshot(): GuardSnapshot = GuardSnapshot(revision, cancelled)
}

data class GuardSnapshot(val revision: TaskRevision, val cancelled: Boolean)

data class TaskRequest(
    val taskId: TaskId,
    val revision: TaskRevision,
    val goal: String,
    val scope: TaskScope,
    val advisoryMemories: List<String> = emptyList(),
)

/**
 * Maps a user utterance into a bounded task scope. Drafting never silently becomes sending.
 */
object TaskIntentPlanner {
    private val sendWords = Regex("(?i)\\b(send|post|publish|share|submit|delete|remove|buy|purchase|pay|transfer)\\b")
    private val draftWords = Regex("(?i)\\b(write|draft|prepare|compose|type|message|note|tell|let .* know)\\b")
    private val readWords = Regex("(?i)\\b(read|what|describe|look at|show me|find|where|check|is)\\b")

    fun scopeFor(goal: String, explicitSendIntent: Boolean = false): TaskScope {
        val allowed = mutableSetOf(EffectIntent.NAVIGATE)
        if (explicitSendIntent || sendWords.containsMatchIn(goal)) {
            allowed.add(EffectIntent.SEND_MESSAGE)
            allowed.add(EffectIntent.DELETE_CONTENT)
            allowed.add(EffectIntent.PUBLISH)
            allowed.add(EffectIntent.PURCHASE)
            allowed.add(EffectIntent.TRANSFER)
            allowed.add(EffectIntent.SUBMIT)
            allowed.add(EffectIntent.OTHER_SENSITIVE)
            allowed.add(EffectIntent.PREPARE_DRAFT)
        } else if (draftWords.containsMatchIn(goal)) {
            allowed.add(EffectIntent.PREPARE_DRAFT)
        } else if (readWords.containsMatchIn(goal)) {
            // Read-only navigation only.
        } else {
            allowed.add(EffectIntent.PREPARE_DRAFT)
        }
        return TaskScope(goal = goal, allowedEffects = allowed)
    }
}

object ProposalMapper {
    fun toPolicyEffect(effect: dev.droidive.core.protocol.ExpectedEffect?): PolicyEffect? = effect?.let {
        PolicyEffect(
            kind = when (it.kind) {
                EffectKind.FIELD_TEXT_EQUALS -> PolicyEffectKind.FIELD_TEXT_EQUALS
                EffectKind.SCREEN_CHANGED -> PolicyEffectKind.SCREEN_CHANGED
                EffectKind.TARGET_TAPPED -> PolicyEffectKind.TARGET_TAPPED
                EffectKind.OUTGOING_MESSAGE_CREATED -> PolicyEffectKind.OUTGOING_MESSAGE_CREATED
                EffectKind.APP_OPENED -> PolicyEffectKind.APP_OPENED
                EffectKind.SCROLLED -> PolicyEffectKind.SCROLLED
                EffectKind.DRAFT_PREPARED -> PolicyEffectKind.DRAFT_PREPARED
                EffectKind.DELIVERY_STATUS -> PolicyEffectKind.DELIVERY_STATUS
                EffectKind.NONE -> PolicyEffectKind.NONE
                EffectKind.OTHER -> PolicyEffectKind.OTHER
            },
            recipient = it.recipient,
            channel = it.channel,
            text = it.text,
            description = it.description,
            value = it.value,
        )
    }

    fun toRiskClass(risk: ProposedRisk): RiskClass = when (risk) {
        ProposedRisk.NAVIGATION -> RiskClass.NAVIGATION
        ProposedRisk.REVERSIBLE_EDITING -> RiskClass.REVERSIBLE_EDITING
        ProposedRisk.SENSITIVE_ACTION -> RiskClass.SENSITIVE_ACTION
        ProposedRisk.UNKNOWN_ACTION -> RiskClass.UNKNOWN_ACTION
    }

    fun toTool(tool: SemanticTool): GenericTool = when (tool) {
        SemanticTool.INSPECT_SCREEN -> GenericTool.INSPECT_SCREEN
        SemanticTool.LOCATE -> GenericTool.LOCATE
        SemanticTool.OPEN_APP -> GenericTool.OPEN_APP
        SemanticTool.TAP -> GenericTool.TAP
        SemanticTool.TYPE -> GenericTool.TYPE
        SemanticTool.SCROLL -> GenericTool.SCROLL
        SemanticTool.NAVIGATE_BACK -> GenericTool.NAVIGATE_BACK
        SemanticTool.GO_HOME -> GenericTool.GO_HOME
        SemanticTool.VERIFY -> GenericTool.VERIFY
        SemanticTool.REQUEST_CLARIFICATION -> GenericTool.REQUEST_CLARIFICATION
        SemanticTool.DEFER -> GenericTool.DEFER
    }
}

fun semanticKey(node: ObservedNode): String =
    "${node.role}|${node.label ?: ""}|${node.text ?: ""}|${node.actions.sorted().joinToString(",")}"

fun targetFingerprintFor(node: ObservedNode): String =
    "${node.label ?: ""}|${node.role}|${node.actions.sorted()}"
