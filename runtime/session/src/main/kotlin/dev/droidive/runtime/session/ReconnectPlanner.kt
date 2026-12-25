package dev.droidive.runtime.session

import dev.droidive.core.domain.Speaker
import dev.droidive.core.domain.TurnStatus
import dev.droidive.core.protocol.VoiceContextUpdate
import kotlin.random.Random

sealed interface ReconnectDecision {
    data class Retry(val attempt: Int, val delayMs: Long) : ReconnectDecision
    data object Exhausted : ReconnectDecision
    data class Fatal(val reason: String) : ReconnectDecision
}

/**
 * Bounded reconnect planner. Authentication and model failures are never retried as connectivity
 * problems, and no automatic audio or speech replay is scheduled.
 */
class ReconnectPlanner(
    private val delaysMs: List<Long> = listOf(500L, 1_000L, 2_000L, 4_000L, 8_000L),
    private val recoveryBudgetMs: Long = 30_000L,
    private val jitter: (Long) -> Long = { 0L },
) {
    private var attempt: Int = 0
    private var windowStartedAtMs: Long? = null

    fun reset() {
        attempt = 0
        windowStartedAtMs = null
    }

    fun onConnectionLost(nowMs: Long): ReconnectDecision {
        if (windowStartedAtMs == null) windowStartedAtMs = nowMs
        if (attempt >= delaysMs.size) return ReconnectDecision.Exhausted
        val baseDelay = delaysMs[attempt]
        val jittered = (baseDelay + jitter(baseDelay)).coerceAtLeast(0L)
        val deadline = windowStartedAtMs!! + recoveryBudgetMs
        if (nowMs + jittered > deadline) return ReconnectDecision.Exhausted
        attempt += 1
        return ReconnectDecision.Retry(attempt, jittered)
    }

    fun classifyFailure(category: String): ReconnectDecision? = when (category.uppercase()) {
        "AUTHENTICATION", "MALFORMED_CREDENTIAL", "PERMISSION", "MODEL_UNAVAILABLE", "PROTOCOL" ->
            ReconnectDecision.Fatal(category)
        else -> null
    }

    fun attemptsUsed(): Int = attempt
}

object ReconnectContextBuilder {
    fun build(
        finalizedTurns: List<dev.droidive.core.domain.TranscriptTurn>,
        pendingTaskSummary: String?,
        verifiedResults: List<String>,
        gapMarker: String = "The connection was interrupted. Some speech may have been missed and will not be replayed.",
        maxTurns: Int = 4,
        maxChars: Int = 2_000,
    ): VoiceContextUpdate {
        val recent = finalizedTurns
            .filter { it.status == TurnStatus.FINALIZED && it.speaker != Speaker.SYSTEM }
            .takeLast(maxTurns)
        val summary = buildString {
            recent.forEach { turn ->
                val label = if (turn.speaker == Speaker.USER) "User" else "Assistant"
                append(label).append(": ").append(turn.text.take(400)).append('\n')
            }
        }.trim().take(maxChars)
        return VoiceContextUpdate(
            summary = summary.ifEmpty { null },
            pendingTaskSummary = pendingTaskSummary?.take(500),
            verifiedResults = verifiedResults.takeLast(5).map { it.take(300) },
            gapMarker = gapMarker,
        )
    }
}
