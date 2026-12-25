package dev.droidive.runtime.session

import dev.droidive.core.domain.SessionId
import dev.droidive.core.domain.Speaker
import dev.droidive.core.domain.TurnId
import dev.droidive.core.domain.TurnStatus
import dev.droidive.core.domain.TranscriptTurn
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReconnectPlannerTest {
    @Test
    fun retriesFollowBoundedScheduleAndExhaust() {
        val planner = ReconnectPlanner()
        val t0 = 1_000L
        assertEquals(ReconnectDecision.Retry(1, 500), planner.onConnectionLost(t0))
        assertEquals(ReconnectDecision.Retry(2, 1_000), planner.onConnectionLost(t0 + 500))
        assertEquals(ReconnectDecision.Retry(3, 2_000), planner.onConnectionLost(t0 + 1_500))
        assertEquals(ReconnectDecision.Retry(4, 4_000), planner.onConnectionLost(t0 + 3_500))
        assertEquals(ReconnectDecision.Retry(5, 8_000), planner.onConnectionLost(t0 + 7_500))
        assertEquals(ReconnectDecision.Exhausted, planner.onConnectionLost(t0 + 15_500))
        planner.reset()
        assertEquals(ReconnectDecision.Retry(1, 500), planner.onConnectionLost(0))
    }

    @Test
    fun recoveryBudgetAndJitterAreBounded() {
        val planner = ReconnectPlanner(jitter = { 100L })
        assertEquals(ReconnectDecision.Retry(1, 600), planner.onConnectionLost(0))
        val exhausted = ReconnectPlanner(recoveryBudgetMs = 600)
        assertEquals(ReconnectDecision.Retry(1, 500), exhausted.onConnectionLost(0))
        assertEquals(ReconnectDecision.Exhausted, exhausted.onConnectionLost(200))
    }

    @Test
    fun authenticationAndModelFailuresAreNeverRetriedAsConnectivity() {
        val planner = ReconnectPlanner()
        assertTrue(planner.classifyFailure("AUTHENTICATION") is ReconnectDecision.Fatal)
        assertTrue(planner.classifyFailure("MALFORMED_CREDENTIAL") is ReconnectDecision.Fatal)
        assertTrue(planner.classifyFailure("MODEL_UNAVAILABLE") is ReconnectDecision.Fatal)
        assertNull(planner.classifyFailure("CONNECTIVITY"))
        assertNull(planner.classifyFailure("RATE_LIMITED"))
    }

    @Test
    fun reconnectContextContainsBoundedFinalizedContextAndGapMarkerWithoutApprovalTokens() {
        val session = SessionId("session-1")
        val turns = (1..6).map { index ->
            TranscriptTurn(
                turnId = TurnId("t$index"),
                sessionId = session,
                speaker = if (index % 2 == 0) Speaker.ASSISTANT else Speaker.USER,
                text = "turn $index",
                sequence = index,
                startElapsedMs = index * 100L,
                endElapsedMs = index * 100L + 50,
                status = if (index == 5) TurnStatus.PARTIAL else TurnStatus.FINALIZED,
            )
        }
        val update = ReconnectContextBuilder.build(
            finalizedTurns = turns,
            pendingTaskSummary = "Draft a message",
            verifiedResults = listOf("The draft is ready."),
        )
        assertNotNull(update.gapMarker)
        assertTrue(update.gapMarker!!.contains("interrupted", ignoreCase = true))
        assertTrue(update.summary!!.contains("turn 3"))
        assertTrue(update.summary!!.contains("turn 6"))
        assertFalse(update.summary!!.contains("turn 1"))
        assertFalse(update.summary!!.contains("turn 5"))
        assertEquals("Draft a message", update.pendingTaskSummary)
        assertEquals(listOf("The draft is ready."), update.verifiedResults)
        val serialized = listOfNotNull(update.summary, update.pendingTaskSummary, update.gapMarker).joinToString(" ") + update.verifiedResults.joinToString(" ")
        assertFalse(serialized.contains("approval", ignoreCase = true))
    }
}

private fun assertNotNull(value: Any?) {
    assertTrue("Expected a non-null value", value != null)
}
