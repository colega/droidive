package dev.droidive.core.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionReducerTest {
    private fun startToActive(generation: Long = 7): SessionStateModel {
        var state = SessionStateModel()
        state = SessionReducer.reduce(state, SessionEvent.StartRequested).state
        state = SessionReducer.reduce(state, SessionEvent.CapabilityCheckPassed(SessionId("s1"), generation)).state
        state = SessionReducer.reduce(state, SessionEvent.Connected).state
        return state
    }

    @Test
    fun manualStartConnectsAndCapturesOnlyWhileActive() {
        val idle = SessionStateModel()
        assertFalse(idle.capturePermitted)
        val checking = SessionReducer.reduce(idle, SessionEvent.StartRequested).state
        assertEquals(SessionPhase.CHECKING, checking.phase)
        assertFalse(checking.capturePermitted)
        val connecting = SessionReducer.reduce(checking, SessionEvent.CapabilityCheckPassed(SessionId("s1"), 1))
        assertEquals(SessionPhase.CONNECTING, connecting.state.phase)
        assertTrue(connecting.effects.contains(SessionEffect.ConnectTransport(SessionId("s1"), 1)))
        assertTrue(connecting.effects.contains(SessionEffect.AcquireAudioFocus))
        assertFalse(connecting.state.capturePermitted)
        val active = SessionReducer.reduce(connecting.state, SessionEvent.Connected)
        assertEquals(SessionPhase.ACTIVE, active.state.phase)
        assertEquals(VoicePhase.LISTENING, active.state.voice)
        assertTrue(active.state.capturePermitted)
        assertTrue(active.effects.contains(SessionEffect.StartCapture))
    }

    @Test
    fun capabilityFailureBlocksWithoutCapture() {
        val blocked = SessionReducer.reduce(
            SessionStateModel().copy(phase = SessionPhase.CHECKING),
            SessionEvent.CapabilityCheckFailed("Microphone permission is required."),
        )
        assertEquals(SessionPhase.BLOCKED, blocked.state.phase)
        assertFalse(blocked.state.capturePermitted)
        assertTrue(blocked.effects.contains(SessionEffect.ShowBlocked("Microphone permission is required.")))
    }

    @Test
    fun explicitStopHasPriorityFromEveryNonIdleState() {
        val states = listOf(
            SessionStateModel(phase = SessionPhase.CHECKING),
            SessionStateModel(phase = SessionPhase.CONNECTING),
            startToActive(),
            SessionStateModel(phase = SessionPhase.RECONNECTING),
            SessionStateModel(phase = SessionPhase.SUSPENDED),
            SessionStateModel(phase = SessionPhase.BLOCKED),
        )
        for (state in states) {
            val transition = SessionReducer.reduce(state, SessionEvent.StopRequested)
            assertEquals(SessionPhase.STOPPING, transition.state.phase)
            assertEquals(VoicePhase.SILENT, transition.state.voice)
            assertFalse(transition.state.capturePermitted)
            assertTrue(transition.effects.contains(SessionEffect.StopCapture))
            assertTrue(transition.effects.contains(SessionEffect.FlushPlayback))
            assertTrue(transition.effects.contains(SessionEffect.InvalidateTaskWork("Session stopped by user.")))
            assertTrue(transition.effects.contains(SessionEffect.CloseTransport(graceful = true)))
            assertTrue(transition.effects.contains(SessionEffect.ReleaseAudioFocus))
        }
        val idle = SessionReducer.reduce(SessionStateModel(), SessionEvent.StopRequested)
        assertEquals(SessionPhase.IDLE, idle.state.phase)
        assertTrue(idle.effects.isEmpty())
    }

    @Test
    fun speechOnsetDuringAssistantSpeechInterruptsAndInvalidatesApproval() {
        val active = startToActive().copy(voice = VoicePhase.SPEAKING, pendingApproval = true, speechInhibitsDispatch = false)
        val transition = SessionReducer.reduce(active, SessionEvent.SpeechStarted)
        assertEquals(VoicePhase.INTERRUPTING, transition.state.voice)
        assertTrue(transition.state.speechInhibitsDispatch)
        assertFalse(transition.state.pendingApproval)
        assertTrue(transition.effects.contains(SessionEffect.FlushPlayback))
        assertTrue(transition.effects.contains(SessionEffect.InvalidateTaskWork("User speech interrupted pending approval.")))
        val listening = startToActive()
        val atListening = SessionReducer.reduce(listening, SessionEvent.SpeechStarted)
        assertEquals(VoicePhase.LISTENING, atListening.state.voice)
        assertTrue(atListening.state.speechInhibitsDispatch)
        assertFalse(atListening.effects.contains(SessionEffect.FlushPlayback))
        val interpreted = SessionReducer.reduce(transition.state, SessionEvent.SpeechInterpreted)
        assertEquals(VoicePhase.LISTENING, interpreted.state.voice)
        assertFalse(interpreted.state.speechInhibitsDispatch)
    }

    @Test
    fun connectionLossSchedulesBoundedReconnectAndNeverRestoresCapture() {
        val active = startToActive()
        val lost = SessionReducer.reduce(active, SessionEvent.ConnectionLost("Network lost"))
        assertEquals(SessionPhase.RECONNECTING, lost.state.phase)
        assertFalse(lost.state.capturePermitted)
        assertTrue(lost.effects.contains(SessionEffect.StopCapture))
        assertTrue(lost.effects.contains(SessionEffect.FlushPlayback))
        assertTrue(lost.effects.contains(SessionEffect.InvalidateTaskWork("Connection lost before dispatch.")))
        assertTrue(lost.effects.contains(SessionEffect.ScheduleReconnect(1, 500L)))
        assertEquals(listOf(500L, 1_000L, 2_000L, 4_000L, 8_000L), SessionReducer.retryDelaysMs)
        val second = SessionReducer.reduce(lost.state, SessionEvent.RetryScheduled(2, 1_000L))
        assertTrue(second.effects.contains(SessionEffect.ConnectTransport(SessionId("s1"), 7)))
        val exhausted = SessionReducer.reduce(lost.state, SessionEvent.RetryExhausted)
        assertEquals(SessionPhase.STOPPING, exhausted.state.phase)
        assertFalse(exhausted.state.capturePermitted)
    }

    @Test
    fun temporaryAudioLossSuspendsAndPermanentLossStops() {
        val active = startToActive()
        val suspended = SessionReducer.reduce(active, SessionEvent.TemporaryAudioLoss)
        assertEquals(SessionPhase.SUSPENDED, suspended.state.phase)
        assertFalse(suspended.state.capturePermitted)
        assertTrue(suspended.effects.contains(SessionEffect.StopCapture))
        val resumed = SessionReducer.reduce(suspended.state, SessionEvent.AudioResumed)
        assertEquals(SessionPhase.ACTIVE, resumed.state.phase)
        assertTrue(resumed.state.speechInhibitsDispatch)
        assertTrue(resumed.effects.contains(SessionEffect.StartCapture))
        val permanent = SessionReducer.reduce(active, SessionEvent.PermanentAudioLoss)
        assertEquals(SessionPhase.STOPPING, permanent.state.phase)
        assertTrue(permanent.effects.contains(SessionEffect.CloseTransport(graceful = true)))
        assertTrue(permanent.effects.contains(SessionEffect.ReleaseAudioFocus))
    }

    @Test
    fun bluetoothToSpeakerRouteChangeFlushesPrivatePlayback() {
        val active = startToActive().copy(route = AudioRoute.BLUETOOTH, voice = VoicePhase.SPEAKING)
        val changed = SessionReducer.reduce(active, SessionEvent.AudioRouteChanged(AudioRoute.BUILT_IN_SPEAKER))
        assertEquals(AudioRoute.BUILT_IN_SPEAKER, changed.state.route)
        assertTrue(changed.effects.contains(SessionEffect.FlushPlayback))
        assertTrue(changed.state.speechInhibitsDispatch)
    }

    @Test
    fun resourcesReleasedReturnsToIdleWithStableGeneration() {
        val stopping = SessionStateModel(phase = SessionPhase.STOPPING, generation = 9, route = AudioRoute.BLUETOOTH)
        val released = SessionReducer.reduce(stopping, SessionEvent.ResourcesReleased)
        assertEquals(SessionPhase.IDLE, released.state.phase)
        assertEquals(9L, released.state.generation)
        assertEquals(AudioRoute.BLUETOOTH, released.state.route)
        assertFalse(released.state.capturePermitted)
    }
}

