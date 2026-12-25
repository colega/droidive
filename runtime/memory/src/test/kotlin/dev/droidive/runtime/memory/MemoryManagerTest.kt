package dev.droidive.runtime.memory

import dev.droidive.core.domain.EligibleTurn
import dev.droidive.core.domain.MemoryFact
import dev.droidive.core.domain.MemoryId
import dev.droidive.core.domain.Speaker
import dev.droidive.core.domain.TurnId
import dev.droidive.core.domain.TurnStatus
import java.time.Instant
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MemoryManagerTest {
    private val store = InMemoryMemoryStore()
    private val ids = SequentialIds()
    private val manager = MemoryManager(store) { prefix -> ids.next(prefix) }
    private val t0: Instant = Instant.parse("2026-12-25T10:00:00Z")

    private fun turn(
        session: String,
        turn: String,
        text: String = "synthetic turn",
        at: Instant = t0,
        speaker: Speaker = Speaker.USER,
        status: TurnStatus = TurnStatus.FINALIZED,
    ) = EligibleTurn(session, TurnId(turn), speaker, status, text, at)

    private fun extraction(
        summary: String? = null,
        candidates: List<String>,
    ): String {
        val summaryPart = summary?.let { ", \"summary\": \"$it\"" } ?: ""
        return """{"schemaVersion":1$summaryPart,"candidates":[${candidates.joinToString(",")}]}"""
    }

    private fun candidateJson(
        predicate: String = "preferred_messaging_channel",
        relationship: String? = "mother",
        value: String = "Telegram",
        sourceType: String = "explicit_statement",
        confidence: Double = 1.0,
        evidence: List<Pair<String, String>> = listOf("session-01" to "turn-08"),
    ): String {
        val scope = relationship?.let { ", \"scope\": {\"relationship\": \"$it\"}" } ?: ""
        val evidenceJson = evidence.joinToString(",") { (session, turn) -> """{"sessionId":"$session","turnId":"$turn"}""" }
        return """{"subject":"user","predicate":"$predicate"$scope,"value":"$value","sourceType":"$sourceType","confidence":$confidence,"evidence":[$evidenceJson]}"""
    }

    @Test
    fun explicitFactAndSummaryPersistWithProvenanceAndSelectiveRetrieval() = runBlocking {
        val turns = listOf(turn("session-01", "turn-08", "I usually message my mother on Telegram."))
        val report = manager.processExtraction(
            extraction("User prefers Telegram for their mother.", listOf(candidateJson())),
            turns,
            nowUtc = t0,
        )
        assertNull(report.parseRejectedReason)
        assertEquals(1, report.accepted.size)
        val fact = report.accepted.single()
        assertEquals("explicit_statement", fact.sourceType)
        assertEquals(1.0, fact.confidence, 0.0)
        assertEquals("mother", fact.relationship)
        assertTrue(fact.factKey.startsWith("fk-"))
        assertFalse(fact.factKey.contains("Telegram"))
        assertEquals(listOf("turn-08"), fact.evidenceTurnIds)
        assertEquals(listOf("session-01"), fact.evidenceSessionIds)
        assertEquals(t0, fact.firstObservedAtUtc)
        assertTrue(report.summaryStored)
        assertEquals(1, store.summaries().size)
        assertEquals(1, store.activeFacts().size)

        val relevant = manager.retrieve(FactQuery(goal = "Let my mother know", nowUtc = t0.plusSeconds(60)))
        assertEquals(1, relevant.size)
        assertEquals("Telegram", relevant.single().fact.value)
        assertTrue(relevant.single().provenanceLabel.contains("explicit statement"))
        val unrelated = manager.retrieve(FactQuery(goal = "What is on the screen", nowUtc = t0))
        assertTrue(unrelated.isEmpty())

        // Bounded retrieval: at most five facts and a bounded context budget.
        repeat(8) { index ->
            store.saveFact(
                MemoryFact(
                    id = MemoryId("bulk-$index"),
                    factKey = MemoryManager.logicalFactKey("user", "preferred_app_$index", "mother"),
                    subject = "user",
                    predicate = "preferred_app_$index",
                    relationship = "mother",
                    value = "FixtureApp$index",
                    sourceType = "explicit_statement",
                    confidence = 0.9,
                    firstObservedAtUtc = t0,
                    lastConfirmedAtUtc = t0,
                    evidenceTurnIds = listOf("turn-bulk-$index"),
                    evidenceSessionIds = listOf("session-bulk"),
                )
            )
        }
        val bounded = manager.retrieve(FactQuery(goal = "tell my mother", nowUtc = t0, maxFacts = 5, maxChars = 120))
        assertTrue(bounded.size <= 5)
        val chars = bounded.sumOf { it.fact.predicate.length + it.fact.value.length + (it.fact.relationship?.length ?: 0) + 16 }
        assertTrue(chars <= 120)
    }

    @Test
    fun inferredHabitRequiresRepeatedEvidenceAcrossSessionsAndCannotOverrideExplicit() = runBlocking {
        val insufficientTurns = listOf(
            turn("session-01", "turn-01", "Telegram again", t0),
            turn("session-01", "turn-02", "Telegram again", t0.plusSeconds(10)),
        )
        val insufficient = manager.processExtraction(
            extraction(candidates = listOf(candidateJson(sourceType = "inferred_habit", confidence = 0.7, evidence = listOf("session-01" to "turn-01", "session-01" to "turn-02")))),
            insufficientTurns,
            nowUtc = t0,
        )
        assertTrue(insufficient.accepted.isEmpty())
        assertTrue(insufficient.skipped.single().reason.contains("two sessions"))

        val sufficientTurns = listOf(
            turn("session-01", "turn-01", "Telegram", t0),
            turn("session-01", "turn-02", "Telegram", t0.plusSeconds(10)),
            turn("session-02", "turn-01", "Telegram", t0.plusSeconds(20)),
        )
        val accepted = manager.processExtraction(
            extraction(candidates = listOf(candidateJson(sourceType = "inferred_habit", confidence = 0.75, evidence = listOf("session-01" to "turn-01", "session-01" to "turn-02", "session-02" to "turn-01")))),
            sufficientTurns,
            nowUtc = t0,
        )
        assertEquals(1, accepted.accepted.size)
        assertEquals("inferred_habit", accepted.accepted.single().sourceType)
        assertTrue(accepted.skipped.isEmpty())

        // Observation alone never becomes a durable relationship fact.
        val observation = manager.processExtraction(
            extraction(candidates = listOf(candidateJson(predicate = "contact_seen", sourceType = "observation", confidence = 1.0))),
            listOf(turn("session-01", "turn-08")),
            nowUtc = t0,
        )
        assertTrue(observation.accepted.isEmpty())
        assertTrue(observation.skipped.single().reason.contains("Observations"))

        // An explicit statement supersedes the inference; the old value is no longer active.
        val explicit = manager.processExtraction(
            extraction(candidates = listOf(candidateJson(value = "Signal"))),
            listOf(turn("session-01", "turn-08")),
            nowUtc = t0.plusSeconds(30),
        )
        assertEquals("Signal", explicit.accepted.single().value)
        val active = store.activeFacts()
        assertEquals(1, active.size)
        assertEquals("Signal", active.single().value)
        val retrieved = manager.retrieve(FactQuery(goal = "message my mother", nowUtc = t0.plusSeconds(31)))
        assertEquals("Signal", retrieved.single().fact.value)

        // A conflicting inference is ignored once an explicit statement exists.
        val conflict = manager.processExtraction(
            extraction(candidates = listOf(candidateJson(value = "Telegram", sourceType = "inferred_habit", confidence = 0.9, evidence = listOf("session-01" to "turn-01", "session-01" to "turn-02", "session-02" to "turn-01")))),
            sufficientTurns,
            nowUtc = t0.plusSeconds(40),
        )
        assertTrue(conflict.accepted.isEmpty())
        assertTrue(conflict.skipped.single().reason.contains("conflicts"))
    }

    @Test
    fun conflictingExplicitStatementsAndCorrectionsSupersedeOlderValues() = runBlocking {
        val turns = listOf(turn("session-01", "turn-08"))
        val first = manager.processExtraction(extraction(candidates = listOf(candidateJson(value = "Telegram"))), turns, nowUtc = t0)
        val second = manager.processExtraction(extraction(candidates = listOf(candidateJson(value = "Signal"))), turns, nowUtc = t0.plusSeconds(10))
        val newFact = second.accepted.single()
        assertEquals(first.accepted.single().id, newFact.supersedesId)
        val all = store.allFacts()
        assertEquals("superseded", all.first { it.id == first.accepted.single().id }.status)
        assertEquals("active", all.first { it.id == newFact.id }.status)
        assertEquals("Signal", manager.retrieve(FactQuery(goal = "my mother", nowUtc = t0.plusSeconds(20))).single().fact.value)

        assertEquals(1, manager.currentGeneration().coerceAtLeast(1))
        val corrected = manager.correctFact(newFact.id, "Telegram", TurnId("turn-correct"), "session-02", t0.plusSeconds(30))
        assertNotNull(corrected)
        assertEquals("Telegram", corrected!!.value)
        assertEquals(newFact.id, corrected.supersedesId)
        assertEquals("explicit_statement", corrected.sourceType)
        val active = store.activeFacts()
        assertEquals(1, active.size)
        assertEquals("Telegram", active.single().value)
    }

    @Test
    fun deletedFactIsSuppressedAgainstParaphrasedReextractionLateJobsAndRestart() = runBlocking {
        val turns = listOf(turn("session-01", "turn-08"))
        val initial = manager.processExtraction(extraction(candidates = listOf(candidateJson())), turns, nowUtc = t0)
        val fact = initial.accepted.single()
        val workedGeneration = manager.currentGeneration()
        assertTrue(manager.deleteFact(fact.id, t0.plusSeconds(10)))
        assertTrue(store.activeFacts().isEmpty())
        assertTrue(store.allFacts().isEmpty())
        assertTrue(manager.currentGeneration() > workedGeneration)
        assertEquals(1, store.suppressions().size)
        // Suppression marker never retains the deleted value.
        assertFalse(store.suppressions().single().factKey.contains("Telegram"))

        val lateJob = manager.processExtraction(
            extraction(candidates = listOf(candidateJson(value = "Telegram"))),
            turns,
            workedGeneration = workedGeneration,
            nowUtc = t0.plusSeconds(20),
        )
        assertTrue(lateJob.accepted.isEmpty())
        assertNotNull(lateJob.parseRejectedReason)

        // Paraphrased value from the same historical source is still suppressed by logical scope.
        val paraphrased = manager.processExtraction(
            extraction(candidates = listOf(candidateJson(value = "Telegram messenger app"))),
            turns,
            nowUtc = t0.plusSeconds(21),
        )
        assertTrue(paraphrased.accepted.isEmpty())
        assertTrue(paraphrased.skipped.single().reason.contains("Suppressed"))
        assertTrue(store.activeFacts().isEmpty())

        // A new explicit statement from a fresh source is not persisted silently after a delete.
        val fresh = manager.processExtraction(
            extraction(candidates = listOf(candidateJson(value = "Signal", evidence = listOf("session-02" to "turn-09")))),
            listOf(turn("session-02", "turn-09", at = t0.plusSeconds(30))),
            nowUtc = t0.plusSeconds(31),
        )
        assertTrue(fresh.accepted.isEmpty())
        assertEquals(1, fresh.needsConfirmation.size)
        assertTrue(store.activeFacts().isEmpty())
    }

    @Test
    fun transcriptDeletionRemovesDerivedContentAndKeepsIndependentlySupportedFacts() = runBlocking {
        // Summary for session-01.
        manager.processExtraction(
            extraction(summary = "Summary of session one.", candidates = emptyList()),
            listOf(turn("session-01", "turn-01")),
            nowUtc = t0,
        )
        // Fact supported only by session-01.
        val onlySessionOne = manager.processExtraction(
            extraction(candidates = listOf(candidateJson(predicate = "preferred_language", value = "English", evidence = listOf("session-01" to "turn-02")))),
            listOf(turn("session-01", "turn-02")),
            nowUtc = t0,
        ).accepted.single()
        // Fact independently supported by session-01 and session-02.
        val bothSessions = manager.processExtraction(
            extraction(candidates = listOf(candidateJson(predicate = "preferred_messaging_channel", value = "Telegram", evidence = listOf("session-01" to "turn-03", "session-02" to "turn-04")))),
            listOf(turn("session-01", "turn-03"), turn("session-02", "turn-04")),
            nowUtc = t0,
        ).accepted.single()

        assertEquals(2, store.activeFacts().size)
        val affected = manager.onTranscriptDeleted("session-01", setOf("turn-01", "turn-02", "turn-03"), t0.plusSeconds(10))
        assertEquals(2, affected)
        assertTrue(store.summaries().none { it.sessionId == "session-01" })
        val remaining = store.activeFacts()
        assertEquals(1, remaining.size)
        assertEquals(bothSessions.id, remaining.single().id)
        assertEquals(listOf("session-02"), remaining.single().evidenceSessionIds)
        assertFalse(store.allFacts().any { it.id == onlySessionOne.id })
        // Re-extraction from the deleted session cannot recreate the removed preference.
        val replay = manager.processExtraction(
            extraction(candidates = listOf(candidateJson(predicate = "preferred_language", value = "English", evidence = listOf("session-01" to "turn-02")))),
            listOf(turn("session-01", "turn-02")),
            nowUtc = t0.plusSeconds(20),
        )
        assertTrue(replay.accepted.isEmpty())
    }

    @Test
    fun clearAllSetsCutoffInvalidatesOldEvidenceAndLateJobs() = runBlocking {
        val turns = listOf(turn("session-01", "turn-08"))
        val worked = manager.currentGeneration()
        manager.processExtraction(extraction("Summary", listOf(candidateJson())), turns, nowUtc = t0)
        assertEquals(1, store.activeFacts().size)
        assertEquals(1, store.summaries().size)

        val clearedAt = t0.plusSeconds(100)
        assertEquals(1, manager.clearAll(clearedAt))
        assertTrue(store.activeFacts().isEmpty())
        assertTrue(store.summaries().isEmpty())
        assertEquals(clearedAt, store.clearCutoffUtc())

        val oldEvidence = manager.processExtraction(
            extraction(candidates = listOf(candidateJson(predicate = "other_predicate", value = "Value", evidence = listOf("session-01" to "turn-08")))),
            turns,
            nowUtc = clearedAt.plusSeconds(10),
        )
        assertTrue(oldEvidence.accepted.isEmpty())
        assertTrue(oldEvidence.skipped.single().reason.contains("cutoff"))

        val lateJob = manager.processExtraction(
            extraction(candidates = listOf(candidateJson())),
            listOf(turn("session-02", "turn-01", at = clearedAt.plusSeconds(20))),
            workedGeneration = worked,
            nowUtc = clearedAt.plusSeconds(20),
        )
        assertTrue(lateJob.accepted.isEmpty())
        assertNotNull(lateJob.parseRejectedReason)
    }

    @Test
    fun evidenceMustBeFinalizedUserTurnsAndMissingEvidenceIsRejected() = runBlocking {
        val assistantTurn = turn("session-01", "turn-08", speaker = Speaker.ASSISTANT)
        val partialTurn = turn("session-01", "turn-09", status = TurnStatus.PARTIAL)
        val nonUser = manager.processExtraction(
            extraction(candidates = listOf(candidateJson(evidence = listOf("session-01" to "turn-08")), candidateJson(value = "Signal"))),
            listOf(assistantTurn, turn("session-01", "turn-09"), partialTurn),
            nowUtc = t0,
        )
        assertTrue(nonUser.accepted.isEmpty())
        assertEquals(2, nonUser.skipped.size)
        assertTrue(nonUser.skipped.any { it.reason.contains("finalized user turn") })
        assertFalse(nonUser.summaryStored)

        val missing = manager.processExtraction(
            extraction(candidates = listOf(candidateJson(evidence = listOf("session-99" to "turn-99")))),
            listOf(turn("session-01", "turn-08")),
            nowUtc = t0,
        )
        assertTrue(missing.accepted.isEmpty())
        assertTrue(missing.skipped.single().reason.contains("eligible"))
    }

    private class SequentialIds {
        private var counter = 0
        fun next(prefix: String): String {
            counter += 1
            return "$prefix-$counter"
        }
    }
}
