package dev.droidive.runtime.session

import dev.droidive.core.domain.ConnectionId
import dev.droidive.core.domain.DelegationId
import dev.droidive.core.domain.MeasurementMode
import dev.droidive.core.domain.PricingCatalogs
import dev.droidive.core.domain.RateClass
import dev.droidive.core.domain.SessionId
import dev.droidive.core.domain.Speaker
import dev.droidive.core.domain.TaskRevision
import dev.droidive.core.domain.TurnId
import dev.droidive.core.domain.TurnStatus
import dev.droidive.core.domain.UsageCategory
import dev.droidive.core.domain.UsageObservation
import dev.droidive.core.domain.UsageUnit
import dev.droidive.core.domain.VoiceCommand
import dev.droidive.core.domain.VoiceCommandParser
import dev.droidive.core.domain.VoicePhase
import dev.droidive.core.protocol.VoiceEvent
import dev.droidive.core.protocol.VoiceSessionConfig
import java.math.BigDecimal
import java.time.Instant

enum class DelegationCapability {
    NONE,
    READ_ONLY,
    EXECUTION,
}

sealed interface SessionCommand {
    data object FlushPlayback : SessionCommand
    data object InterruptProviderOutput : SessionCommand
    data class PlayAudio(val pcm: ByteArray, val turnId: TurnId?) : SessionCommand {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is PlayAudio) return false
            return pcm.contentEquals(other.pcm) && turnId == other.turnId
        }

        override fun hashCode(): Int {
            var result = pcm.contentHashCode()
            result = 31 * result + (turnId?.hashCode() ?: 0)
            return result
        }
    }
    data object InhibitDispatch : SessionCommand
    data object ClearDispatchInhibition : SessionCommand
    data object CancelTask : SessionCommand
    data object InvalidateApprovals : SessionCommand
    data object StopSession : SessionCommand
    data class StartTask(
        val delegationId: DelegationId,
        val goal: String,
        val userTurnId: TurnId?,
        val revision: TaskRevision,
    ) : SessionCommand
    data class InspectScreen(val delegationId: DelegationId, val userTurnId: TurnId?) : SessionCommand
    data class ReplyToUser(val text: String, val kind: String) : SessionCommand
    data class UserTurnFinalized(val turnId: TurnId, val text: String) : SessionCommand
    data class RecordUsage(val observation: UsageObservation) : SessionCommand
    data class ScheduleReconnect(val attempt: Int, val delayMs: Long) : SessionCommand
    data class CloseSession(val reason: String) : SessionCommand
}

data class DelegationState(
    val delegationId: DelegationId,
    val userTurnId: TurnId?,
    val revision: TaskRevision,
    val capability: DelegationCapability,
    val cancelled: Boolean = false,
    val completed: Boolean = false,
)

data class ExecutionResultDelivery(
    val delegationId: DelegationId,
    val revision: TaskRevision,
    val spokenSummary: String,
    val verified: Boolean,
    val uncertain: Boolean = false,
    val usage: List<UsageObservation> = emptyList(),
)

data class VoiceProcessState(
    val sessionId: SessionId,
    val connectionId: ConnectionId,
    val generation: Long,
    val model: String,
    val voicePhase: VoicePhase = VoicePhase.LISTENING,
    val taskRevision: TaskRevision = TaskRevision(0),
    val dispatchInhibited: Boolean = false,
    val activeAssistantTurn: TurnId? = null,
)

/**
 * Processes normalized voice provider events into deterministic client-side decisions. The
 * processor owns interruption, cancellation, delegation correlation, obsolete-result rejection,
 * and usage conversion. Provider-specific event names stay outside this layer.
 */
class VoiceSessionProcessor(
    private val sessionId: SessionId,
    private val initialConnectionId: ConnectionId,
    private val generation: Long,
    private val config: VoiceSessionConfig = VoiceSessionConfig(),
    private val capability: DelegationCapability = DelegationCapability.NONE,
    private val provider: String = "openai",
    private val usageModel: String? = null,
    private val pricingVersion: String? = PricingCatalogs.PUBLISHED_VERSION,
) {
    var connectionId: ConnectionId = initialConnectionId
        private set
    var voicePhase: VoicePhase = VoicePhase.LISTENING
        private set
    var taskRevision: TaskRevision = TaskRevision(0)
        private set
    var dispatchInhibited: Boolean = false
        private set
    private var activeAssistantTurn: TurnId? = null
    private val interruptedTurns = mutableSetOf<TurnId>()
    private val playedTurns = mutableSetOf<TurnId>()
    private val fragmentCounters = mutableMapOf<String, Int>()
    private val delegations = LinkedHashMap<DelegationId, DelegationState>()
    private val finalizedUserTurns = mutableListOf<Pair<TurnId, String>>()
    private val userFragments = mutableMapOf<TurnId, StringBuilder>()
    private var lastUserTurnId: TurnId? = null
    private var lastObservation: SnapshotObservationForPrompt? = null

    private data class SnapshotObservationForPrompt(val turnId: TurnId?, val text: String)

    fun state(): VoiceProcessState = VoiceProcessState(
        sessionId = sessionId,
        connectionId = connectionId,
        generation = generation,
        model = config.model,
        voicePhase = voicePhase,
        taskRevision = taskRevision,
        dispatchInhibited = dispatchInhibited,
        activeAssistantTurn = activeAssistantTurn,
    )

    fun onReconnected(newConnectionId: ConnectionId): List<SessionCommand> {
        connectionId = newConnectionId
        // A reconnect never restores approvals or auto-replays pending speech.
        dispatchInhibited = false
        activeAssistantTurn = null
        return emptyList()
    }

    fun onVoiceEvent(event: VoiceEvent): List<SessionCommand> {
        val commands = mutableListOf<SessionCommand>()
        // Late events from an obsolete connection are discarded.
        if (event.connectionId != connectionId.value) return commands

        when (event) {
            is VoiceEvent.SessionReady -> {
                voicePhase = VoicePhase.LISTENING
            }

            is VoiceEvent.UserSpeechStarted -> {
                lastUserTurnId = event.turnId
                userFragments[event.turnId] = StringBuilder()
                val assistantSpeaking = voicePhase == VoicePhase.SPEAKING || activeAssistantTurn != null
                dispatchInhibited = true
                commands.add(SessionCommand.InhibitDispatch)
                commands.add(SessionCommand.InvalidateApprovals)
                if (assistantSpeaking) {
                    activeAssistantTurn?.let { interruptedTurns.add(it) }
                    activeAssistantTurn = null
                    voicePhase = VoicePhase.INTERRUPTING
                    commands.add(SessionCommand.FlushPlayback)
                    commands.add(SessionCommand.InterruptProviderOutput)
                }
            }

            is VoiceEvent.UserTextDelta -> {
                val builder = userFragments.getOrPut(event.turnId) { StringBuilder() }
                builder.append(event.text)
            }

            is VoiceEvent.UserTurnComplete -> {
                val text = userFragments.remove(event.turnId)?.toString().orEmpty().trim()
                if (text.isNotEmpty()) {
                    finalizedUserTurns.add(event.turnId to text)
                    lastUserTurnId = event.turnId
                    commands.add(SessionCommand.UserTurnFinalized(event.turnId, text))
                }
                voicePhase = if (activeAssistantTurn != null) VoicePhase.SPEAKING else VoicePhase.LISTENING
                when (VoiceCommandParser.parseFinalUserUtterance(text)) {
                    VoiceCommand.STOP_SESSION -> {
                        commands.add(SessionCommand.StopSession)
                    }
                    VoiceCommand.CANCEL_TASK -> {
                        cancelCurrentTask()
                        commands.add(SessionCommand.CancelTask)
                        commands.add(SessionCommand.InvalidateApprovals)
                        commands.add(SessionCommand.ReplyToUser(stoppedSummary(), "cancelled"))
                    }
                    else -> {
                        dispatchInhibited = false
                        commands.add(SessionCommand.ClearDispatchInhibition)
                    }
                }
            }

            is VoiceEvent.AssistantOutputStarted -> {
                activeAssistantTurn = event.turnId
                interruptedTurns.remove(event.turnId)
                voicePhase = VoicePhase.SPEAKING
            }

            is VoiceEvent.AssistantTextDelta -> {
                // Text fragments are persisted by the transcript sink via normalized event forwarding.
                // An interrupted assistant turn keeps its already-delivered text but no new audio plays.
                if (interruptedTurns.contains(event.turnId)) {
                    // Ignore late text from an interrupted turn after a new user utterance.
                }
            }

            is VoiceEvent.AssistantAudioDelta -> {
                val turnId = event.turnId
                if (turnId != null && interruptedTurns.contains(turnId)) {
                    // Obsolete audio is dropped and never resumes.
                } else if (voicePhase != VoicePhase.INTERRUPTING) {
                    if (turnId != null) playedTurns.add(turnId)
                    commands.add(SessionCommand.PlayAudio(event.pcm, turnId))
                }
            }

            is VoiceEvent.AssistantTurnComplete -> {
                if (event.turnId == activeAssistantTurn) {
                    activeAssistantTurn = null
                }
                if (interruptedTurns.contains(event.turnId)) {
                    voicePhase = VoicePhase.LISTENING
                } else if (activeAssistantTurn == null) {
                    voicePhase = VoicePhase.LISTENING
                }
            }

            is VoiceEvent.DelegationRequested -> {
                val associated = event.associatedUserTurnId
                    ?: finalizedUserTurns.lastOrNull()?.first
                    ?: lastUserTurnId
                val goal = finalizedUserTurns.lastOrNull { it.first == associated }?.second
                    ?: finalizedUserTurns.lastOrNull()?.second
                    ?: ""
                val delegation = DelegationState(
                    delegationId = DelegationId(event.delegationId),
                    userTurnId = associated,
                    revision = taskRevision,
                    capability = capability,
                )
                delegations[delegation.delegationId] = delegation
                when (capability) {
                    DelegationCapability.NONE -> commands.add(
                        SessionCommand.ReplyToUser("I can't control other applications in this phase.", "capability_denied")
                    )
                    DelegationCapability.READ_ONLY -> commands.add(
                        SessionCommand.InspectScreen(delegation.delegationId, associated)
                    )
                    DelegationCapability.EXECUTION -> commands.add(
                        SessionCommand.StartTask(delegation.delegationId, goal, associated, taskRevision)
                    )
                }
            }

            is VoiceEvent.Commentary -> {
                commands.add(SessionCommand.ReplyToUser(event.text, "commentary"))
            }

            is VoiceEvent.UsageUpdated -> {
                appendUsageCommands(commands, event)
            }

            is VoiceEvent.ProviderError -> {
                commands.add(SessionCommand.InhibitDispatch)
                if (!event.recoverable || event.category == "AUTHENTICATION" || event.category == "MALFORMED_CREDENTIAL") {
                    commands.add(SessionCommand.CloseSession(event.category))
                } else {
                    commands.add(SessionCommand.FlushPlayback)
                }
            }

            is VoiceEvent.SessionClosed -> {
                event.activeSeconds?.let { seconds ->
                    commands.add(
                        SessionCommand.RecordUsage(
                            usageObservation(
                                sourceEventId = "closed-${event.connectionId}",
                                sourceEventType = "session.closed",
                                category = UsageCategory.VOICE_DURATION,
                                quantity = BigDecimal(seconds),
                                rateClass = RateClass.ACTIVE_AUDIO,
                                final = true,
                                eventAtMs = event.atMs,
                            )
                        )
                    )
                }
            }
        }
        return commands
    }

    fun startNewTaskRevision(goal: String): TaskRevision {
        taskRevision = taskRevision.next()
        finalizedUserTurns.add(TurnId("task-${taskRevision.value}") to goal)
        return taskRevision
    }

    fun cancelCurrentTask() {
        taskRevision = taskRevision.next()
        delegations.replaceAll { _, state -> state.copy(cancelled = true) }
        dispatchInhibited = true
    }

    /**
     * Applies a delegated execution result. Results from cancelled or obsolete revisions are
     * discarded, while any separately billable usage is still retained.
     */
    fun onExecutionResult(result: ExecutionResultDelivery): List<SessionCommand> {
        val commands = mutableListOf<SessionCommand>()
        result.usage.forEach { commands.add(SessionCommand.RecordUsage(it)) }
        val delegation = delegations[result.delegationId]
        val obsolete = delegation == null ||
            delegation.cancelled ||
            delegation.completed ||
            result.revision != delegation.revision ||
            result.revision != taskRevision
        if (obsolete) return commands
        delegations[result.delegationId] = delegation!!.copy(completed = true)
        commands.add(SessionCommand.ReplyToUser(result.spokenSummary, if (result.uncertain) "uncertain" else "task_result"))
        return commands
    }

    private fun appendUsageCommands(commands: MutableList<SessionCommand>, event: VoiceEvent.UsageUpdated) {
        event.activeSeconds?.let { seconds ->
            commands.add(
                SessionCommand.RecordUsage(
                    usageObservation(
                        sourceEventId = event.sourceEventId,
                        sourceEventType = event.sourceEventType,
                        category = UsageCategory.VOICE_DURATION,
                        quantity = BigDecimal(seconds),
                        rateClass = RateClass.ACTIVE_AUDIO,
                        final = event.final,
                        eventAtMs = event.atMs,
                        providerSessionId = event.providerSessionId,
                    )
                )
            )
        }
        event.standbySeconds?.let { seconds ->
            commands.add(
                SessionCommand.RecordUsage(
                    usageObservation(
                        sourceEventId = event.sourceEventId,
                        sourceEventType = event.sourceEventType,
                        category = UsageCategory.VOICE_DURATION,
                        quantity = BigDecimal(seconds),
                        rateClass = RateClass.STANDBY_AUDIO,
                        final = event.final,
                        eventAtMs = event.atMs,
                        providerSessionId = event.providerSessionId,
                    )
                )
            )
        }
    }

    private fun usageObservation(
        sourceEventId: String,
        sourceEventType: String,
        category: UsageCategory,
        quantity: BigDecimal,
        rateClass: RateClass,
        final: Boolean,
        eventAtMs: Long,
        providerSessionId: String? = null,
    ): UsageObservation = UsageObservation(
        sessionId = sessionId,
        connectionId = connectionId,
        provider = provider,
        providerSessionId = providerSessionId ?: connectionId.value,
        providerResponseId = null,
        sourceEventId = sourceEventId,
        sourceEventType = sourceEventType,
        measurementMode = MeasurementMode.CUMULATIVE,
        category = category,
        model = usageModel ?: config.model,
        unit = UsageUnit.SECOND,
        quantity = quantity,
        rateClass = rateClass,
        pricingVersion = pricingVersion,
        final = final,
        observedAtUtc = Instant.now(),
    )

    private fun stoppedSummary(): String = "Stopped. Nothing was sent."

    fun isAssistantTurnInterrupted(turnId: TurnId): Boolean = interruptedTurns.contains(turnId)

    fun delegationState(id: DelegationId): DelegationState? = delegations[id]

    fun lastFinalUserUtterance(): String? = finalizedUserTurns.lastOrNull()?.second
}
