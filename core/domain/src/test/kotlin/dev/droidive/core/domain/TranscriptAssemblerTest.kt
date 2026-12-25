package dev.droidive.core.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TranscriptAssemblerTest {
    private val session = SessionId("session-1")

    private fun fragment(
        eventId: String,
        turnId: String,
        speaker: Speaker,
        text: String,
        elapsed: Long,
        final: Boolean = false,
    ) = TranscriptFragment(
        eventId = eventId,
        turnId = TurnId(turnId),
        sessionId = session,
        speaker = speaker,
        text = text,
        elapsedMs = elapsed,
        final = final,
        providerFinalized = final,
    )

    @Test
    fun repeatedWordsArePreservedAndOnlyDuplicateEventIdentityIsRejected() {
        val assembler = TranscriptAssembler(session)
        assertTrue(assembler.append(fragment("e1", "u1", Speaker.USER, "very ", 0)))
        assertTrue(assembler.append(fragment("e2", "u1", Speaker.USER, "very ", 100)))
        assertTrue(assembler.append(fragment("e3", "u1", Speaker.USER, "good", 200, final = true)))
        assertFalse(assembler.append(fragment("e3", "u1", Speaker.USER, "good", 200, final = true)))
        val turns = assembler.snapshot()
        assertEquals(1, turns.size)
        assertEquals("very very good", turns.single().text)
        assertEquals(TurnStatus.FINALIZED, turns.single().status)
        assertEquals(200L, turns.single().endElapsedMs)
    }

    @Test
    fun interruptedOutputAndMissingFinalEventAreDistinguishedWithoutFabrication() {
        val assembler = TranscriptAssembler(session)
        assembler.append(fragment("e1", "a1", Speaker.ASSISTANT, "Working on ", 0))
        assembler.markInterrupted(TurnId("a1"))
        assembler.append(fragment("e2", "u2", Speaker.USER, "Stop.", 500))
        assembler.markGap()
        val turns = assembler.snapshot()
        assertEquals(TurnStatus.INTERRUPTED, turns[0].status)
        assertTrue(turns[0].interruptionMarker)
        assertEquals(TurnStatus.PARTIAL, turns[1].status)
        assertEquals(3, turns.size)
        assertEquals(TurnStatus.GAP, turns[2].status)
        assertTrue(turns[2].text.contains("gap", ignoreCase = true))
    }

    @Test
    fun fragmentsFromAnotherSessionAreIgnored() {
        val assembler = TranscriptAssembler(session)
        val foreign = fragment("e1", "u1", Speaker.USER, "hello", 0).copy(sessionId = SessionId("other"))
        assertFalse(assembler.append(foreign))
        assertTrue(assembler.snapshot().isEmpty())
    }
}
