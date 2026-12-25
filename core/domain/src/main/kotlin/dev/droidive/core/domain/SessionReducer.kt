package dev.droidive.core.domain

data class SessionStateModel(
    val sessionId: SessionId? = null,
    val generation: Long = 0,
    val phase: SessionPhase = SessionPhase.IDLE,
    val voice: VoicePhase = VoicePhase.SILENT,
    val taskState: TaskState = TaskState.IDLE,
    val route: AudioRoute = AudioRoute.BUILT_IN_SPEAKER,
    val reconnectAttempt: Int = 0,
    val speechInhibitsDispatch: Boolean = false,
    val pendingApproval: Boolean = false,
    val failureReason: String? = null,
) {
    val capturePermitted: Boolean
        get() = phase == SessionPhase.ACTIVE && voice != VoicePhase.SILENT
}

sealed interface SessionEvent {
    data object StartRequested : SessionEvent
    data class CapabilityCheckFailed(val reason: String) : SessionEvent
    data class CapabilityCheckPassed(val sessionId: SessionId, val generation: Long) : SessionEvent
    data object Connected : SessionEvent
    data class ConnectionLost(val reason: String) : SessionEvent
    data class RetryScheduled(val attempt: Int, val delayMs: Long) : SessionEvent
    data object RetryExhausted : SessionEvent
    data object SpeechStarted : SessionEvent
    data object SpeechInterpreted : SessionEvent
    data class TaskChanged(val state: TaskState, val pendingApproval: Boolean = false) : SessionEvent
    data class AudioRouteChanged(val route: AudioRoute) : SessionEvent
    data object TemporaryAudioLoss : SessionEvent
    data object AudioResumed : SessionEvent
    data object PermanentAudioLoss : SessionEvent
    data object StopRequested : SessionEvent
    data object ResourcesReleased : SessionEvent
}

sealed interface SessionEffect {
    data object AcquireAudioFocus : SessionEffect
    data object ReleaseAudioFocus : SessionEffect
    data object StartCapture : SessionEffect
    data object StopCapture : SessionEffect
    data object FlushPlayback : SessionEffect
    data class ConnectTransport(val sessionId: SessionId, val generation: Long) : SessionEffect
    data class CloseTransport(val graceful: Boolean) : SessionEffect
    data class ScheduleReconnect(val attempt: Int, val delayMs: Long) : SessionEffect
    data class InvalidateTaskWork(val reason: String) : SessionEffect
    data class ShowBlocked(val reason: String) : SessionEffect
}

data class SessionTransition(
    val state: SessionStateModel,
    val effects: List<SessionEffect>,
)

/**
 * Pure session lifecycle reducer. Capture and playback commands are only produced while the
 * session is under explicit active ownership.
 */
object SessionReducer {
    val retryDelaysMs: List<Long> = listOf(500L, 1_000L, 2_000L, 4_000L, 8_000L)

    fun reduce(state: SessionStateModel, event: SessionEvent): SessionTransition {
        // Cancellation has priority over every other event.
        if (event is SessionEvent.StopRequested && state.phase != SessionPhase.IDLE && state.phase != SessionPhase.STOPPING) {
            val stopped = state.copy(
                phase = SessionPhase.STOPPING,
                voice = VoicePhase.SILENT,
                pendingApproval = false,
                speechInhibitsDispatch = true,
                generation = state.generation + 1,
            )
            val effects = buildList {
                add(SessionEffect.StopCapture)
                add(SessionEffect.FlushPlayback)
                add(SessionEffect.InvalidateTaskWork("Session stopped by user."))
                add(SessionEffect.CloseTransport(graceful = true))
                add(SessionEffect.ReleaseAudioFocus)
            }
            return SessionTransition(stopped, effects)
        }

        return when (event) {
            SessionEvent.StartRequested -> {
                if (state.phase != SessionPhase.IDLE && state.phase != SessionPhase.BLOCKED) {
                    SessionTransition(state, emptyList())
                } else {
                    SessionTransition(state.copy(phase = SessionPhase.CHECKING, failureReason = null), emptyList())
                }
            }

            is SessionEvent.CapabilityCheckFailed -> {
                val blocked = state.copy(
                    phase = SessionPhase.BLOCKED,
                    voice = VoicePhase.SILENT,
                    failureReason = event.reason,
                )
                SessionTransition(blocked, listOf(SessionEffect.ShowBlocked(event.reason)))
            }

            is SessionEvent.CapabilityCheckPassed -> {
                if (state.phase != SessionPhase.CHECKING) {
                    SessionTransition(state, emptyList())
                } else {
                    val connecting = state.copy(
                        sessionId = event.sessionId,
                        generation = event.generation,
                        phase = SessionPhase.CONNECTING,
                        voice = VoicePhase.SILENT,
                        reconnectAttempt = 0,
                        speechInhibitsDispatch = false,
                        pendingApproval = false,
                        failureReason = null,
                    )
                    SessionTransition(
                        connecting,
                        listOf(SessionEffect.AcquireAudioFocus, SessionEffect.ConnectTransport(event.sessionId, event.generation)),
                    )
                }
            }

            SessionEvent.Connected -> {
                if (state.phase == SessionPhase.CONNECTING || state.phase == SessionPhase.RECONNECTING) {
                    val active = state.copy(phase = SessionPhase.ACTIVE, voice = VoicePhase.LISTENING, reconnectAttempt = 0)
                    SessionTransition(active, listOf(SessionEffect.StartCapture))
                } else {
                    SessionTransition(state, emptyList())
                }
            }

            is SessionEvent.ConnectionLost -> {
                if (state.phase != SessionPhase.ACTIVE) {
                    SessionTransition(state, emptyList())
                } else {
                    val reconnecting = state.copy(
                        phase = SessionPhase.RECONNECTING,
                        voice = VoicePhase.SILENT,
                        speechInhibitsDispatch = true,
                        pendingApproval = false,
                        reconnectAttempt = 1,
                        failureReason = event.reason,
                    )
                    SessionTransition(
                        reconnecting,
                        listOf(
                            SessionEffect.StopCapture,
                            SessionEffect.FlushPlayback,
                            SessionEffect.CloseTransport(graceful = false),
                            SessionEffect.InvalidateTaskWork("Connection lost before dispatch."),
                            SessionEffect.ScheduleReconnect(1, retryDelaysMs.first()),
                        ),
                    )
                }
            }

            is SessionEvent.RetryScheduled -> {
                if (state.phase != SessionPhase.RECONNECTING) {
                    SessionTransition(state, emptyList())
                } else if (event.attempt > retryDelaysMs.size) {
                    SessionTransition(state, listOf(SessionEffect.CloseTransport(graceful = true)))
                } else {
                    val updated = state.copy(reconnectAttempt = event.attempt)
                    SessionTransition(
                        updated,
                        listOf(SessionEffect.ConnectTransport(state.sessionId ?: SessionId("unset"), state.generation)),
                    )
                }
            }

            SessionEvent.RetryExhausted -> {
                if (state.phase != SessionPhase.RECONNECTING) {
                    SessionTransition(state, emptyList())
                } else {
                    val stopping = state.copy(phase = SessionPhase.STOPPING, voice = VoicePhase.SILENT)
                    SessionTransition(
                        stopping,
                        listOf(
                            SessionEffect.StopCapture,
                            SessionEffect.CloseTransport(graceful = false),
                            SessionEffect.ReleaseAudioFocus,
                        ),
                    )
                }
            }

            SessionEvent.SpeechStarted -> {
                if (state.phase != SessionPhase.ACTIVE) {
                    SessionTransition(state, emptyList())
                } else if (state.voice == VoicePhase.SPEAKING || state.voice == VoicePhase.INTERRUPTING) {
                    val interrupting = state.copy(
                        voice = VoicePhase.INTERRUPTING,
                        speechInhibitsDispatch = true,
                        pendingApproval = false,
                    )
                    SessionTransition(
                        interrupting,
                        listOf(
                            SessionEffect.FlushPlayback,
                            SessionEffect.InvalidateTaskWork("User speech interrupted pending approval."),
                        ),
                    )
                } else {
                    SessionTransition(
                        state.copy(voice = VoicePhase.LISTENING, speechInhibitsDispatch = true),
                        emptyList(),
                    )
                }
            }

            SessionEvent.SpeechInterpreted -> {
                if (state.phase != SessionPhase.ACTIVE) {
                    SessionTransition(state, emptyList())
                } else {
                    val voice = if (state.voice == VoicePhase.INTERRUPTING) VoicePhase.LISTENING else state.voice
                    SessionTransition(state.copy(voice = voice, speechInhibitsDispatch = false), emptyList())
                }
            }

            is SessionEvent.TaskChanged -> {
                if (state.phase != SessionPhase.ACTIVE && state.phase != SessionPhase.STOPPING && state.phase != SessionPhase.RECONNECTING) {
                    SessionTransition(state, emptyList())
                } else {
                    SessionTransition(state.copy(taskState = event.state, pendingApproval = event.pendingApproval), emptyList())
                }
            }

            is SessionEvent.AudioRouteChanged -> {
                val privacySensitive = state.route == AudioRoute.BLUETOOTH && event.route == AudioRoute.BUILT_IN_SPEAKER
                val effects = if (privacySensitive) listOf(SessionEffect.FlushPlayback) else emptyList()
                val updated = state.copy(
                    route = event.route,
                    speechInhibitsDispatch = state.speechInhibitsDispatch || privacySensitive,
                )
                SessionTransition(updated, effects)
            }

            SessionEvent.TemporaryAudioLoss -> {
                if (state.phase != SessionPhase.ACTIVE) {
                    SessionTransition(state, emptyList())
                } else {
                    SessionTransition(
                        state.copy(phase = SessionPhase.SUSPENDED, voice = VoicePhase.SILENT, speechInhibitsDispatch = true),
                        listOf(SessionEffect.StopCapture, SessionEffect.FlushPlayback),
                    )
                }
            }

            SessionEvent.AudioResumed -> {
                if (state.phase != SessionPhase.SUSPENDED) {
                    SessionTransition(state, emptyList())
                } else {
                    SessionTransition(
                        state.copy(phase = SessionPhase.ACTIVE, voice = VoicePhase.LISTENING, speechInhibitsDispatch = true),
                        listOf(SessionEffect.StartCapture),
                    )
                }
            }

            SessionEvent.PermanentAudioLoss -> {
                if (state.phase == SessionPhase.IDLE || state.phase == SessionPhase.STOPPING) {
                    SessionTransition(state, emptyList())
                } else {
                    val stopping = state.copy(
                        phase = SessionPhase.STOPPING,
                        voice = VoicePhase.SILENT,
                        pendingApproval = false,
                        speechInhibitsDispatch = true,
                        failureReason = "Audio focus was permanently lost.",
                    )
                    SessionTransition(
                        stopping,
                        listOf(
                            SessionEffect.StopCapture,
                            SessionEffect.FlushPlayback,
                            SessionEffect.InvalidateTaskWork("Audio focus lost."),
                            SessionEffect.CloseTransport(graceful = true),
                            SessionEffect.ReleaseAudioFocus,
                        ),
                    )
                }
            }

            SessionEvent.StopRequested -> {
                // Already idle or stopping: no effects.
                SessionTransition(state, emptyList())
            }

            SessionEvent.ResourcesReleased -> {
                if (state.phase != SessionPhase.STOPPING && state.phase != SessionPhase.BLOCKED) {
                    SessionTransition(state, emptyList())
                } else {
                    SessionTransition(
                        SessionStateModel(generation = state.generation, route = state.route),
                        emptyList(),
                    )
                }
            }
        }
    }
}
