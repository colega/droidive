package dev.droidive.core.domain

import java.time.Instant

data class TranscriptFragment(
    val eventId: String,
    val turnId: TurnId,
    val sessionId: SessionId,
    val speaker: Speaker,
    val text: String,
    val elapsedMs: Long,
    val final: Boolean = false,
    val providerFinalized: Boolean = false,
) {
    init {
        require(eventId.isNotBlank()) { "Transcript fragment identity is required." }
    }
}

/**
 * Assembles ordered provider transcript fragments without retaining audio. Duplicate delivery is
 * rejected by event identity, never by comparing text, so repeated spoken words are preserved.
 */
class TranscriptAssembler(private val sessionId: SessionId) {
    private data class TurnBuilder(
        val turnId: TurnId,
        val speaker: Speaker,
        val fragments: MutableList<TranscriptFragment> = mutableListOf(),
        var interrupted: Boolean = false,
        var gapAfter: Boolean = false,
    )

    private val seenEventIds = mutableSetOf<String>()
    private val turns = mutableListOf<TurnBuilder>()

    fun append(fragment: TranscriptFragment): Boolean {
        if (fragment.sessionId != sessionId) return false
        if (!seenEventIds.add(fragment.eventId)) return false
        val builder = turns.firstOrNull { it.turnId == fragment.turnId }
            ?: TurnBuilder(fragment.turnId, fragment.speaker).also { turns.add(it) }
        builder.fragments.add(fragment)
        return true
    }

    fun markInterrupted(turnId: TurnId) {
        turns.firstOrNull { it.turnId == turnId }?.interrupted = true
    }

    fun markGap() {
        val last = turns.lastOrNull() ?: return
        last.gapAfter = true
    }

    fun snapshot(): List<TranscriptTurn> {
        var sequence = 0
        val output = mutableListOf<TranscriptTurn>()
        turns.forEach { turn ->
            sequence += 1
            val ordered = turn.fragments.sortedBy { it.elapsedMs }
            val text = ordered.joinToString("") { it.text }
            val finalized = ordered.any { it.final }
            val status = when {
                turn.interrupted -> TurnStatus.INTERRUPTED
                finalized && ordered.last().providerFinalized -> TurnStatus.FINALIZED
                finalized -> TurnStatus.FINALIZED
                else -> TurnStatus.PARTIAL
            }
            output.add(
                TranscriptTurn(
                    turnId = turn.turnId,
                    sessionId = sessionId,
                    speaker = turn.speaker,
                    text = text,
                    sequence = sequence,
                    startElapsedMs = ordered.firstOrNull()?.elapsedMs ?: 0,
                    endElapsedMs = ordered.lastOrNull()?.elapsedMs,
                    status = status,
                    providerFinalized = ordered.lastOrNull()?.providerFinalized ?: false,
                    interruptionMarker = turn.interrupted,
                )
            )
            if (turn.gapAfter) {
                sequence += 1
                output.add(
                    TranscriptTurn(
                        turnId = TurnId("gap-$sequence"),
                        sessionId = sessionId,
                        speaker = Speaker.SYSTEM,
                        text = "[Transcript gap: audio was unavailable]",
                        sequence = sequence,
                        startElapsedMs = ordered.lastOrNull()?.elapsedMs ?: 0,
                        status = TurnStatus.GAP,
                        interruptionMarker = false,
                    )
                )
            }
        }
        return output
    }
}

data class HistorySessionSummary(
    val sessionId: SessionId,
    val startedAtUtc: Instant,
    val durationMs: Long,
    val voiceModel: String?,
    val executionModel: String?,
    val estimatedCostUsd: String,
    val costCompleteness: CostCompleteness,
    val status: String,
    val preview: String,
    val matchedTurnCount: Int = 0,
)
