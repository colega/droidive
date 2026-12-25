package dev.droidive.runtime.execution

import dev.droidive.core.domain.ActionId
import dev.droidive.core.domain.ActionJournalRecord
import dev.droidive.core.domain.ApprovalId
import dev.droidive.core.domain.DispatchResult
import dev.droidive.core.domain.JournalState
import dev.droidive.core.domain.ObservedNode
import dev.droidive.core.domain.SnapshotId
import dev.droidive.core.domain.SnapshotObservation
import dev.droidive.core.domain.TaskId
import dev.droidive.core.domain.TaskJournal
import dev.droidive.core.domain.TaskRevision
import dev.droidive.core.domain.TaskScope
import dev.droidive.core.domain.TurnId
import dev.droidive.core.protocol.ActionArguments
import dev.droidive.core.protocol.EffectKind
import dev.droidive.core.protocol.ExecutionProposal
import dev.droidive.core.protocol.ExpectedEffect
import dev.droidive.core.protocol.ProposedRisk
import dev.droidive.core.protocol.SemanticTool
import dev.droidive.core.testing.FakeTaskJournal
import java.time.Instant

class SimEnvironment(initial: SnapshotObservation.Available) : TaskEnvironment {
    var current: SnapshotObservation = initial
    var sessionActive: Boolean = true
    var generation: Long = 4
    var consent: Boolean = true
    var accessibility: Boolean = true
    var locked: Boolean = false
    var speechInhibits: Boolean = false
    var nowMsValue: Long = 1_000
    var nowUtcValue: Instant = Instant.parse("2026-12-25T10:00:00Z")
    val dispatches = mutableListOf<ActionDispatchRequest>()
    var journal: FakeTaskJournal = FakeTaskJournal()
    var dispatchBehavior: (ActionDispatchRequest, SimEnvironment) -> DispatchResult = { _, _ -> DispatchResult.Attempted(true) }
    var boundaryHook: suspend (TaskBoundary) -> Unit = {}
    var captureHook: ((String) -> SnapshotObservation)? = null
    var throwOnDispatch: Throwable? = null

    override suspend fun capture(reason: String): SnapshotObservation = captureHook?.invoke(reason) ?: current

    override suspend fun dispatch(request: ActionDispatchRequest): DispatchResult {
        dispatches.add(request)
        throwOnDispatch?.let { throw it }
        return dispatchBehavior(request, this)
    }

    override suspend fun settle(ms: Long) = Unit

    override fun sessionActive(): Boolean = sessionActive

    override fun sessionGeneration(): Long = generation

    override fun consentCurrent(): Boolean = consent

    override fun accessibilityEnabled(): Boolean = accessibility

    override fun deviceLocked(): Boolean = locked

    override fun speechInhibitsDispatch(): Boolean = speechInhibits

    override fun nowMs(): Long = nowMsValue

    override fun nowUtc(): Instant = nowUtcValue

    override suspend fun recordJournal(record: ActionJournalRecord) {
        journal.record(record)
    }

    override suspend fun updateJournal(actionId: ActionId, state: JournalState, afterSnapshotId: String?, detail: String?) {
        journal.update(actionId, state, afterSnapshotId, detail, nowUtcValue)
    }

    override suspend fun unresolvedActions(): List<ActionJournalRecord> = journal.incomplete()

    override suspend fun onBoundary(boundary: TaskBoundary) {
        boundaryHook(boundary)
    }
}

class ScriptedAgent(private val script: MutableList<AgentDecision>) : ExecutionAgent {
    val requests = mutableListOf<ExecutionRequest>()

    constructor(vararg decisions: AgentDecision) : this(decisions.toMutableList())

    override suspend fun decide(request: ExecutionRequest): AgentDecision {
        requests.add(request)
        return if (script.isNotEmpty()) script.removeAt(0) else AgentDecision.GoalVerified("The task is complete.")
    }
}

class ScriptedInteraction(
    private val clarificationReplies: MutableList<InteractionResponse> = mutableListOf(),
    private val confirmationReplies: MutableList<ConfirmationExchange> = mutableListOf(),
) : TaskInteraction {
    val clarificationQuestions = mutableListOf<String>()
    val confirmationPrompts = mutableListOf<String>()
    val progress = mutableListOf<String>()
    val outcomes = mutableListOf<Pair<String, String>>()

    fun replyClarification(response: InteractionResponse) = clarificationReplies.add(response)
    fun replyConfirmation(response: ConfirmationExchange) = confirmationReplies.add(response)

    override suspend fun askClarification(question: String): InteractionResponse {
        clarificationQuestions.add(question)
        return clarificationReplies.removeFirstOrNull() ?: InteractionResponse.NoResponse
    }

    override suspend fun presentConfirmation(prompt: String, promptId: ApprovalId): ConfirmationExchange {
        confirmationPrompts.add(prompt)
        return confirmationReplies.removeFirstOrNull() ?: defaultApproval()
    }

    override suspend fun reportProgress(text: String) {
        progress.add(text)
    }

    override suspend fun reportOutcome(text: String, kind: String) {
        outcomes.add(text to kind)
    }

    companion object {
        fun defaultApproval(): ConfirmationExchange = ConfirmationExchange(
            promptFullyPresented = true,
            promptSequence = 1,
            speech = UserSpeechReply("Yes, send it.", TurnId("u-approve"), 2, true),
        )
    }
}

object Fixtures {
    val MESSAGE = "I'll be there in twenty minutes."

    fun node(
        ref: String,
        role: String,
        label: String? = null,
        text: String? = null,
        editable: Boolean = false,
        enabled: Boolean = true,
        actions: List<String> = emptyList(),
    ) = ObservedNode(
        ref = ref,
        role = role,
        label = label,
        text = text,
        editable = editable,
        enabled = enabled,
        actions = actions,
        parentRef = null,
        bounds = null,
    )

    fun snapshot(
        conversationMessage: String = "",
        outgoing: List<String> = emptyList(),
        status: String? = null,
        recipient: String = "Morgan Example",
        fingerprint: String = "fp-initial",
        duplicateSendButtons: Boolean = false,
        complete: Boolean = true,
        snapshotNumber: Int = 1,
    ): SnapshotObservation.Available {
        val nodes = mutableListOf(
            node("n1", "heading", text = recipient),
            node("n2", "text_field", label = "Message", text = conversationMessage, editable = true, actions = listOf("set_text", "focus")),
            node("n3", "button", text = "Send", enabled = true, actions = listOf("click")),
        )
        if (duplicateSendButtons) {
            nodes.add(node("n4", "button", text = "Send", enabled = true, actions = listOf("click")))
        }
        outgoing.forEachIndexed { index, message ->
            nodes.add(node("n${10 + index}", "text", text = message))
        }
        status?.let { nodes.add(node("n${30}", "text", text = it)) }
        return SnapshotObservation.Available(
            snapshotId = SnapshotId("snapshot-$snapshotNumber"),
            generation = 4,
            appPackage = "dev.droidive.fixture.messenger",
            windowId = 7,
            screenFingerprint = fingerprint,
            complete = complete,
            nodes = nodes,
        )
    }

    fun proposal(
        tool: SemanticTool,
        arguments: ActionArguments = ActionArguments(),
        snapshotId: String? = "snapshot-1",
        revision: Long = 1,
        taskId: String = "task-1",
        proposedRisk: ProposedRisk = ProposedRisk.NAVIGATION,
        expectedEffect: ExpectedEffect? = null,
    ) = ExecutionProposal(
        schemaVersion = 1,
        taskId = TaskId(taskId),
        revision = TaskRevision(revision),
        proposedActionId = null,
        snapshotId = snapshotId,
        tool = tool,
        arguments = arguments,
        proposedRisk = proposedRisk,
        expectedEffect = expectedEffect,
        evidenceRefs = listOf("n1"),
    )

    fun typeDraftProposal(text: String = MESSAGE, revision: Long = 1) = proposal(
        tool = SemanticTool.TYPE,
        arguments = ActionArguments(nodeRef = "n2", text = text, mode = "replace"),
        revision = revision,
        proposedRisk = ProposedRisk.REVERSIBLE_EDITING,
        expectedEffect = ExpectedEffect(EffectKind.FIELD_TEXT_EQUALS, recipient = "Morgan Example", text = text),
    )

    fun sendProposal(
        text: String = MESSAGE,
        revision: Long = 1,
        nodeRef: String = "n3",
        channel: String = "Telegram",
        proposedRisk: ProposedRisk = ProposedRisk.NAVIGATION,
    ) = proposal(
        tool = SemanticTool.TAP,
        arguments = ActionArguments(nodeRef = nodeRef),
        revision = revision,
        proposedRisk = proposedRisk,
        expectedEffect = ExpectedEffect(
            kind = EffectKind.OUTGOING_MESSAGE_CREATED,
            recipient = "Morgan Example",
            channel = channel,
            text = text,
        ),
    )

    fun draftScope(goal: String = "Draft a message to Morgan Example") = TaskScope(
        goal = goal,
        allowedEffects = setOf(dev.droidive.core.domain.EffectIntent.NAVIGATE, dev.droidive.core.domain.EffectIntent.PREPARE_DRAFT),
    )

    fun sendScope(goal: String = "Send it") = TaskScope(
        goal = goal,
        allowedEffects = setOf(
            dev.droidive.core.domain.EffectIntent.NAVIGATE,
            dev.droidive.core.domain.EffectIntent.PREPARE_DRAFT,
            dev.droidive.core.domain.EffectIntent.SEND_MESSAGE,
        ),
    )

    fun request(scope: TaskScope, revision: Long = 1) = TaskRequest(
        taskId = TaskId("task-1"),
        revision = TaskRevision(revision),
        goal = scope.goal,
        scope = scope,
    )
}
