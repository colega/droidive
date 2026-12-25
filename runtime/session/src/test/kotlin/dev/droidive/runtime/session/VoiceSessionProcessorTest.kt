package dev.droidive.runtime.session

import dev.droidive.core.domain.ConnectionId
import dev.droidive.core.domain.CostLedger
import dev.droidive.core.domain.DelegationId
import dev.droidive.core.domain.PricingCatalogs
import dev.droidive.core.domain.SessionId
import dev.droidive.core.domain.Speaker
import dev.droidive.core.domain.TaskRevision
import dev.droidive.core.domain.TurnId
import dev.droidive.core.domain.TurnStatus
import dev.droidive.core.protocol.VoiceEvent
import dev.droidive.core.protocol.VoiceSessionConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceSessionProcessorTest {
    private val sessionId = SessionId("session-01")
    private val connection = ConnectionId("c1")

    private fun processor(capability: DelegationCapability = DelegationCapability.EXECUTION) = VoiceSessionProcessor(
        sessionId = sessionId,
        initialConnectionId = connection,
        generation = 1,
        config = VoiceSessionConfig(),
        capability = capability,
    )

    @Test
    fun bargeInInterruptsPlaybackAndDropsObsoleteAudio() {
        val p = processor()
        p.onVoiceEvent(VoiceEvent.SessionReady("c1", 0))
        p.onVoiceEvent(VoiceEvent.UserSpeechStarted("c1", 100, TurnId("u1")))
        p.onVoiceEvent(VoiceEvent.UserTextDelta("c1", 150, TurnId("u1"), "Prepare a message."))
        val turnComplete = p.onVoiceEvent(VoiceEvent.UserTurnComplete("c1", 200, TurnId("u1"), finalized = true))
        assertTrue(turnComplete.any { it is SessionCommand.UserTurnFinalized })
        assertTrue(turnComplete.any { it == SessionCommand.ClearDispatchInhibition })

        p.onVoiceEvent(VoiceEvent.AssistantOutputStarted("c1", 300, TurnId("a1")))
        val audio = p.onVoiceEvent(VoiceEvent.AssistantAudioDelta("c1", 350, TurnId("a1"), byteArrayOf(1, 2, 3)))
        assertEquals(1, audio.filterIsInstance<SessionCommand.PlayAudio>().size)

        val interrupted = p.onVoiceEvent(VoiceEvent.UserSpeechStarted("c1", 400, TurnId("u2")))
        assertTrue(interrupted.contains(SessionCommand.FlushPlayback))
        assertTrue(interrupted.contains(SessionCommand.InterruptProviderOutput))
        assertTrue(interrupted.contains(SessionCommand.InhibitDispatch))
        assertTrue(interrupted.contains(SessionCommand.InvalidateApprovals))
        assertTrue(p.isAssistantTurnInterrupted(TurnId("a1")))
        assertTrue(p.dispatchInhibited)

        // Late audio from the interrupted turn is never played and never resumes.
        val lateAudio = p.onVoiceEvent(VoiceEvent.AssistantAudioDelta("c1", 450, TurnId("a1"), byteArrayOf(4, 5, 6)))
        assertTrue(lateAudio.none { it is SessionCommand.PlayAudio })
    }

    @Test
    fun stopCommandCancelsTaskAndDiscardsLateResultWhileRetainingUsage() {
        val p = processor()
        p.onVoiceEvent(VoiceEvent.SessionReady("c1", 0))
        p.onVoiceEvent(VoiceEvent.UserSpeechStarted("c1", 100, TurnId("u1")))
        p.onVoiceEvent(VoiceEvent.UserTextDelta("c1", 120, TurnId("u1"), "Write a message to Morgan Example saying hello."))
        p.onVoiceEvent(VoiceEvent.UserTurnComplete("c1", 150, TurnId("u1"), true))
        val delegationCommands = p.onVoiceEvent(VoiceEvent.DelegationRequested("c1", 200, "d1"))
        val start = delegationCommands.filterIsInstance<SessionCommand.StartTask>().single()
        assertEquals("d1", start.delegationId.value)
        assertEquals(TaskRevision(0), start.revision)
        assertEquals("Write a message to Morgan Example saying hello.", start.goal)

        p.onVoiceEvent(VoiceEvent.UserSpeechStarted("c1", 300, TurnId("u2")))
        p.onVoiceEvent(VoiceEvent.UserTextDelta("c1", 320, TurnId("u2"), "Stop."))
        val stopped = p.onVoiceEvent(VoiceEvent.UserTurnComplete("c1", 350, TurnId("u2"), true))
        assertTrue(stopped.contains(SessionCommand.CancelTask))
        assertTrue(stopped.contains(SessionCommand.InvalidateApprovals))
        assertTrue(stopped.any { it is SessionCommand.ReplyToUser && it.text.contains("Stopped") })
        assertEquals(TaskRevision(1), p.taskRevision)
        assertTrue(p.delegationState(DelegationId("d1"))!!.cancelled)

        val usage = dev.droidive.core.domain.UsageObservation(
            sessionId = sessionId,
            connectionId = connection,
            provider = "openai",
            providerSessionId = "ps-late",
            providerResponseId = "resp-late",
            sourceEventId = "exec-late",
            sourceEventType = "response.completed",
            measurementMode = dev.droidive.core.domain.MeasurementMode.PER_OPERATION,
            category = dev.droidive.core.domain.UsageCategory.EXECUTION_REASONING,
            model = "gpt-5.4-mini",
            unit = dev.droidive.core.domain.UsageUnit.TOKEN,
            tokenUsage = dev.droidive.core.domain.TokenUsage(1000, 0, 100),
            pricingVersion = PricingCatalogs.PUBLISHED_VERSION,
            final = true,
            observedAtUtc = java.time.Instant.parse("2026-12-25T10:00:00Z"),
        )
        val late = p.onExecutionResult(
            ExecutionResultDelivery(
                delegationId = DelegationId("d1"),
                revision = TaskRevision(0),
                spokenSummary = "The draft is ready.",
                verified = true,
                usage = listOf(usage),
            )
        )
        assertTrue("Late obsolete result must not reach the user", late.none { it is SessionCommand.ReplyToUser })
        assertTrue("Billable usage must still be retained", late.any { it is SessionCommand.RecordUsage })
        val ledger = CostLedger(PricingCatalogs.published())
        late.filterIsInstance<SessionCommand.RecordUsage>().forEach { ledger.reconcile(it.observation) }
        assertTrue(ledger.total().totalUsd > java.math.BigDecimal.ZERO)
    }

    @Test
    fun stopListeningEndsSessionAndPhaseOneDeniesExternalControl() {
        val p = processor(DelegationCapability.NONE)
        p.onVoiceEvent(VoiceEvent.SessionReady("c1", 0))
        p.onVoiceEvent(VoiceEvent.UserSpeechStarted("c1", 100, TurnId("u1")))
        p.onVoiceEvent(VoiceEvent.UserTextDelta("c1", 120, TurnId("u1"), "Open Telegram"))
        p.onVoiceEvent(VoiceEvent.UserTurnComplete("c1", 150, TurnId("u1"), true))
        val denied = p.onVoiceEvent(VoiceEvent.DelegationRequested("c1", 200, "d1"))
        assertTrue(denied.none { it is SessionCommand.StartTask })
        assertTrue(denied.any { it is SessionCommand.ReplyToUser && it.kind == "capability_denied" })
        assertTrue(denied.any { it is SessionCommand.ReplyToUser && it.text.contains("can't control other applications") })

        p.onVoiceEvent(VoiceEvent.UserSpeechStarted("c1", 300, TurnId("u2")))
        p.onVoiceEvent(VoiceEvent.UserTextDelta("c1", 320, TurnId("u2"), "Stop listening."))
        val commands = p.onVoiceEvent(VoiceEvent.UserTurnComplete("c1", 350, TurnId("u2"), true))
        assertTrue(commands.contains(SessionCommand.StopSession))
    }

    @Test
    fun readOnlyCapabilityInspectsScreenWithoutStartingAnExecutionTask() {
        val p = processor(DelegationCapability.READ_ONLY)
        p.onVoiceEvent(VoiceEvent.SessionReady("c1", 0))
        p.onVoiceEvent(VoiceEvent.UserSpeechStarted("c1", 100, TurnId("u1")))
        p.onVoiceEvent(VoiceEvent.UserTextDelta("c1", 120, TurnId("u1"), "What is on the screen?"))
        p.onVoiceEvent(VoiceEvent.UserTurnComplete("c1", 150, TurnId("u1"), true))
        val commands = p.onVoiceEvent(VoiceEvent.DelegationRequested("c1", 200, "d1"))
        assertTrue(commands.none { it is SessionCommand.StartTask })
        assertTrue(commands.any { it is SessionCommand.InspectScreen && it.delegationId.value == "d1" })
    }

    @Test
    fun usageObservationCarriesConfiguredProviderVoiceModelAndPricingVersion() {
        val p = VoiceSessionProcessor(
            sessionId = sessionId,
            initialConnectionId = connection,
            generation = 1,
            config = VoiceSessionConfig(),
            capability = DelegationCapability.EXECUTION,
            provider = "openrouter",
            usageModel = "openai/gpt-live-1.2",
            pricingVersion = PricingCatalogs.OPENROUTER_PUBLISHED_VERSION,
        )
        p.onVoiceEvent(VoiceEvent.SessionReady("c1", 0))
        val usage = p.onVoiceEvent(
            VoiceEvent.UsageUpdated(
                "c1",
                1_000,
                "ps-1",
                activeSeconds = 30,
                sourceEventId = "u1",
                sourceEventType = "session.usage.updated",
            )
        ).filterIsInstance<SessionCommand.RecordUsage>().single().observation
        assertEquals("openrouter", usage.provider)
        assertEquals("openai/gpt-live-1.2", usage.model)
        assertEquals(PricingCatalogs.OPENROUTER_PUBLISHED_VERSION, usage.pricingVersion)
        val ledger = CostLedger(PricingCatalogs.published())
        ledger.reconcile(usage)
        assertEquals(0, ledger.total().totalUsd.compareTo(java.math.BigDecimal("0.025")))
    }

    @Test
    fun usageEventsBecomeCumulativeReconciledCostAndReconnectDiscardsOldConnectionEvents() {
        val p = processor()
        p.onVoiceEvent(VoiceEvent.SessionReady("c1", 0))
        val ledger = CostLedger(PricingCatalogs.published())
        val usage1 = p.onVoiceEvent(VoiceEvent.UsageUpdated("c1", 1000, "ps-1", activeSeconds = 10, sourceEventId = "u1", sourceEventType = "session.usage.updated"))
        val usage2 = p.onVoiceEvent(VoiceEvent.UsageUpdated("c1", 2000, "ps-1", activeSeconds = 30, sourceEventId = "u2", sourceEventType = "session.usage.updated"))
        val usage3 = p.onVoiceEvent(VoiceEvent.UsageUpdated("c1", 3000, "ps-1", activeSeconds = 60, sourceEventId = "u3", sourceEventType = "session.usage.updated", final = true))
        (usage1 + usage2 + usage3).filterIsInstance<SessionCommand.RecordUsage>().forEach { ledger.reconcile(it.observation) }
        // 60 seconds at $0.05/min = $0.05.
        assertEquals(0, ledger.total().totalUsd.compareTo(java.math.BigDecimal("0.05")))

        p.onReconnected(ConnectionId("c2"))
        val stale = p.onVoiceEvent(VoiceEvent.AssistantAudioDelta("c1", 4000, TurnId("a1"), byteArrayOf(9, 9)))
        assertTrue(stale.isEmpty())
        assertFalse(p.dispatchInhibited)
        val fresh = p.onVoiceEvent(VoiceEvent.AssistantAudioDelta("c2", 4100, TurnId("a2"), byteArrayOf(7, 8)))
        assertEquals(1, fresh.filterIsInstance<SessionCommand.PlayAudio>().size)
    }

    @Test
    fun providerFatalErrorClosesSessionWhileRecoverableErrorFlushesPlayback() {
        val p = processor()
        p.onVoiceEvent(VoiceEvent.SessionReady("c1", 0))
        val auth = p.onVoiceEvent(VoiceEvent.ProviderError("c1", 100, "AUTHENTICATION", "The voice provider rejected the personal credential.", recoverable = false))
        assertTrue(auth.any { it is SessionCommand.CloseSession })
        val recoverable = p.onVoiceEvent(VoiceEvent.ProviderError("c1", 200, "CONNECTIVITY", "Interrupted", recoverable = true))
        assertTrue(recoverable.contains(SessionCommand.FlushPlayback))
        assertTrue(recoverable.contains(SessionCommand.InhibitDispatch))
    }

    @Test
    fun finalUserTurnCommandCorrelatesDelegationWithOrderedUserTurn() {
        val p = processor()
        p.onVoiceEvent(VoiceEvent.SessionReady("c1", 0))
        p.onVoiceEvent(VoiceEvent.UserSpeechStarted("c1", 100, TurnId("u1")))
        p.onVoiceEvent(VoiceEvent.UserTextDelta("c1", 110, TurnId("u1"), "Write a message"))
        val finalCommands = p.onVoiceEvent(VoiceEvent.UserTurnComplete("c1", 120, TurnId("u1"), true))
        val finalized = finalCommands.filterIsInstance<SessionCommand.UserTurnFinalized>().single()
        assertEquals(TurnId("u1"), finalized.turnId)
        assertEquals("Write a message", finalized.text)
        val delegation = p.onVoiceEvent(VoiceEvent.DelegationRequested("c1", 130, "d1"))
        assertNotNull(delegation.filterIsInstance<SessionCommand.StartTask>().singleOrNull())
    }

    @Test
    fun delegationWithNoFinalizedUserTurnProducesBlankGoalForCallerClarification() {
        val p = processor()
        p.onVoiceEvent(VoiceEvent.SessionReady("c1", 0))
        val commands = p.onVoiceEvent(VoiceEvent.DelegationRequested("c1", 200, "d1"))
        val start = commands.filterIsInstance<SessionCommand.StartTask>().single()
        assertEquals("", start.goal)
    }
}
