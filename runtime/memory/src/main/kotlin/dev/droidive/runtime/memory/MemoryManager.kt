package dev.droidive.runtime.memory

import dev.droidive.core.domain.ConversationSummaryRecord
import dev.droidive.core.domain.EligibleTurn
import dev.droidive.core.domain.MemoryFact
import dev.droidive.core.domain.MemoryStore
import dev.droidive.core.domain.MemoryId
import dev.droidive.core.domain.Speaker
import dev.droidive.core.domain.SuppressionBoundary
import dev.droidive.core.domain.TurnId
import dev.droidive.core.domain.TurnStatus
import dev.droidive.core.protocol.MemoryCandidate
import dev.droidive.core.protocol.MemoryEvidenceRef
import dev.droidive.core.protocol.MemoryExtractionParseOutcome
import dev.droidive.core.protocol.MemoryExtractionParser
import java.security.MessageDigest
import java.time.Duration
import java.time.Instant

data class SkippedCandidate(
    val predicate: String,
    val valueLength: Int,
    val reason: String,
)

data class ExtractionApplyReport(
    val accepted: List<MemoryFact>,
    val updated: List<MemoryFact>,
    val skipped: List<SkippedCandidate>,
    val summaryStored: Boolean,
    val parseRejectedReason: String? = null,
    val needsConfirmation: List<MemoryCandidate> = emptyList(),
)

data class FactQuery(
    val goal: String,
    val predicate: String? = null,
    val relationship: String? = null,
    val nowUtc: Instant,
    val maxFacts: Int = 5,
    val maxChars: Int = 600,
)

data class RetrievedFact(
    val fact: MemoryFact,
    val relevance: Double,
    val provenanceLabel: String,
)

class MemoryManager(
    private val store: MemoryStore,
    private val idGenerator: (String) -> String,
) {
    suspend fun currentGeneration(): Long = store.extractionGeneration()

    suspend fun processExtraction(
        rawResponse: String,
        eligibleTurns: List<EligibleTurn>,
        workedGeneration: Long? = null,
        nowUtc: Instant,
    ): ExtractionApplyReport {
        val generation = store.extractionGeneration()
        if (workedGeneration != null && workedGeneration != generation) {
            return ExtractionApplyReport(emptyList(), emptyList(), emptyList(), false, "Extraction job was superseded by a deletion or correction.")
        }
        val parsed = when (val outcome = MemoryExtractionParser.parse(rawResponse)) {
            is MemoryExtractionParseOutcome.Rejected -> return ExtractionApplyReport(emptyList(), emptyList(), emptyList(), false, outcome.reason)
            is MemoryExtractionParseOutcome.Valid -> outcome.result
        }
        val turnIndex = eligibleTurns.associateBy { it.sessionId to it.turnId.value }
        val cutoff = store.clearCutoffUtc()
        val suppressions = store.suppressions()
        val accepted = mutableListOf<MemoryFact>()
        val updated = mutableListOf<MemoryFact>()
        val skipped = mutableListOf<SkippedCandidate>()
        val needsConfirmation = mutableListOf<MemoryCandidate>()

        for (candidate in parsed.candidates) {
            val factKey = logicalFactKey(candidate.subject, candidate.predicate, candidate.relationship)
            val resolvedTurns = candidate.evidence.mapNotNull { ref ->
                turnIndex[ref.sessionId to ref.turnId.value]
            }
            if (resolvedTurns.size != candidate.evidence.size) {
                skipped.add(SkippedCandidate(candidate.predicate, candidate.value.length, "Evidence does not match an eligible finalized user turn."))
                continue
            }
            if (resolvedTurns.any { turn -> turn.speaker != Speaker.USER || turn.status != TurnStatus.FINALIZED }) {
                skipped.add(SkippedCandidate(candidate.predicate, candidate.value.length, "Evidence must be a finalized user turn."))
                continue
            }
            if (cutoff != null && resolvedTurns.any { it.finalizedAtUtc < cutoff }) {
                skipped.add(SkippedCandidate(candidate.predicate, candidate.value.length, "Evidence predates the clear-memory cutoff."))
                continue
            }
            val evidenceSessions = resolvedTurns.map { it.sessionId }.toSet()
            val evidenceTurns = resolvedTurns.map { it.turnId.value }.toSet()
            val matchingSuppression = suppressions.firstOrNull { boundary ->
                boundary.factKey == factKey &&
                    (boundary.sourceSessionIds.any { it in evidenceSessions } || boundary.sourceTurnIds.any { it in evidenceTurns })
            }
            if (matchingSuppression != null) {
                skipped.add(SkippedCandidate(candidate.predicate, candidate.value.length, "Suppressed by a prior deletion."))
                continue
            }
            val sameScopeSuppression = suppressions.any { it.factKey == factKey }
            if (sameScopeSuppression && candidate.sourceType == "explicit_statement") {
                // A new explicit statement can establish new information after deletion, but it must
                // not be silently re-learned from historical sources.
                needsConfirmation.add(candidate)
                continue
            }
            when (candidate.sourceType) {
                "observation" -> {
                    skipped.add(SkippedCandidate(candidate.predicate, candidate.value.length, "Observations are not durable facts."))
                    continue
                }
                "inferred_habit" -> {
                    if (evidenceSessions.size < 2 || resolvedTurns.size < 3) {
                        skipped.add(SkippedCandidate(candidate.predicate, candidate.value.length, "Inferred habit lacks evidence from at least two sessions and three observations."))
                        continue
                    }
                }
                "explicit_statement" -> Unit
                else -> {
                    skipped.add(SkippedCandidate(candidate.predicate, candidate.value.length, "Unsupported fact source."))
                    continue
                }
            }

            val existingActive = store.activeFacts().filter { it.factKey == factKey }
            val explicitConflict = existingActive.firstOrNull {
                it.sourceType == "explicit_statement" && it.value != candidate.value
            }
            if (candidate.sourceType == "inferred_habit") {
                val blockingExplicit = existingActive.firstOrNull { it.sourceType == "explicit_statement" }
                if (blockingExplicit != null) {
                    if (blockingExplicit.value != candidate.value) {
                        skipped.add(SkippedCandidate(candidate.predicate, candidate.value.length, "Inference conflicts with a confirmed explicit statement."))
                    } else {
                        skipped.add(SkippedCandidate(candidate.predicate, candidate.value.length, "Explicit statement already covers this fact."))
                    }
                    continue
                }
            }
            val sameValueExisting = existingActive.firstOrNull { it.value == candidate.value }
            if (sameValueExisting != null) {
                val merged = sameValueExisting.copy(
                    lastConfirmedAtUtc = nowUtc,
                    confidence = maxOf(sameValueExisting.confidence, candidate.confidence),
                    sourceType = if (sameValueExisting.sourceType == "explicit_statement") sameValueExisting.sourceType else candidate.sourceType,
                    evidenceTurnIds = (sameValueExisting.evidenceTurnIds + evidenceTurns).distinct(),
                    evidenceSessionIds = (sameValueExisting.evidenceSessionIds + evidenceSessions).distinct(),
                )
                store.saveFact(merged)
                updated.add(merged)
                continue
            }

            val superseded = if (candidate.sourceType == "explicit_statement") {
                existingActive.firstOrNull { it.value != candidate.value }
            } else null
            if (superseded != null) {
                store.saveFact(superseded.copy(status = "superseded"))
            }
            val fact = MemoryFact(
                id = MemoryId(idGenerator("memory")),
                factKey = factKey,
                subject = candidate.subject,
                predicate = candidate.predicate,
                relationship = candidate.relationship,
                value = candidate.value,
                sourceType = candidate.sourceType,
                confidence = candidate.confidence,
                status = "active",
                firstObservedAtUtc = nowUtc,
                lastConfirmedAtUtc = nowUtc,
                evidenceTurnIds = evidenceTurns.toList(),
                evidenceSessionIds = evidenceSessions.toList(),
                supersedesId = superseded?.id,
            )
            store.saveFact(fact)
            accepted.add(fact)
        }

        var summaryStored = false
        val extractedSummary = parsed.summary
        if (extractedSummary != null && eligibleTurns.any { it.status == TurnStatus.FINALIZED && (cutoff == null || it.finalizedAtUtc >= cutoff) }) {
            val sessionId = eligibleTurns.map { it.sessionId }.distinct().singleOrNull() ?: "multiple"
            store.saveSummary(
                ConversationSummaryRecord(
                    id = idGenerator("summary"),
                    sessionId = sessionId,
                    summary = extractedSummary,
                    extractionVersion = generation,
                    createdAtUtc = nowUtc,
                )
            )
            summaryStored = true
        }
        return ExtractionApplyReport(accepted, updated, skipped, summaryStored, needsConfirmation = needsConfirmation)
    }

    suspend fun retrieve(query: FactQuery): List<RetrievedFact> {
        val goalLower = query.goal.lowercase()
        val goalTokens = tokenize(query.goal)
        val facts = store.activeFacts().filter { it.status == "active" }
        val scored = facts.mapNotNull { fact ->
            val factKey = logicalFactKey(fact.subject, fact.predicate, fact.relationship)
            val suppressed = store.suppressions().any { boundary ->
                boundary.factKey == factKey &&
                    (boundary.sourceSessionIds.any { it in fact.evidenceSessionIds } ||
                        boundary.sourceTurnIds.any { it in fact.evidenceTurnIds })
            }
            if (suppressed) return@mapNotNull null
            if (query.predicate != null && fact.predicate != query.predicate) return@mapNotNull null
            if (query.relationship != null && fact.relationship != query.relationship) return@mapNotNull null
            val predicateTokens = tokenize(fact.predicate.replace('_', ' '))
            val valueTokens = tokenize(fact.value)
            val relationshipTokens = tokenize(fact.relationship.orEmpty())
            var score = 0.0
            val relationshipValue = fact.relationship
            if (!relationshipValue.isNullOrBlank() && goalLower.contains(relationshipValue.lowercase())) score += 3.0
            score += 2.0 * goalTokens.count { it in predicateTokens }
            score += 1.0 * goalTokens.count { it in valueTokens }
            score += 3.0 * goalTokens.count { it in relationshipTokens }
            if (query.predicate != null && fact.predicate == query.predicate) score += 2.0
            if (score <= 0.0) return@mapNotNull null
            score += if (fact.sourceType == "explicit_statement") 2.0 else 0.5
            score += fact.confidence
            val ageDays = Duration.between(fact.lastConfirmedAtUtc, query.nowUtc).toDays().coerceAtLeast(0)
            if (ageDays <= 30) score += 1.0
            val label = if (fact.sourceType == "explicit_statement") {
                "explicit statement, ${fact.lastConfirmedAtUtc}"
            } else {
                "inferred habit, confidence ${fact.confidence}"
            }
            RetrievedFact(fact, score, label)
        }.sortedWith(
            compareByDescending<RetrievedFact> { it.fact.sourceType == "explicit_statement" }
                .thenByDescending { it.relevance }
                .thenByDescending { it.fact.lastConfirmedAtUtc }
        )

        val selected = mutableListOf<RetrievedFact>()
        var chars = 0
        for (item in scored) {
            if (selected.size >= query.maxFacts) break
            val cost = item.fact.predicate.length + item.fact.value.length + (item.fact.relationship?.length ?: 0) + 16
            if (chars + cost > query.maxChars) continue
            selected.add(item)
            chars += cost
        }
        return selected
    }

    suspend fun correctFact(
        factId: MemoryId,
        newValue: String,
        correctionTurnId: TurnId?,
        correctionSessionId: String?,
        nowUtc: Instant,
    ): MemoryFact? {
        val value = newValue.trim()
        if (value.isEmpty() || value.length > 500) return null
        val old = store.findById(factId) ?: return null
        if (old.status == "deleted") return null
        store.saveFact(old.copy(status = "superseded"))
        val corrected = old.copy(
            id = MemoryId(idGenerator("memory")),
            value = value,
            sourceType = "explicit_statement",
            confidence = 1.0,
            status = "active",
            firstObservedAtUtc = nowUtc,
            lastConfirmedAtUtc = nowUtc,
            evidenceTurnIds = correctionTurnId?.let { listOf(it.value) } ?: old.evidenceTurnIds,
            evidenceSessionIds = correctionSessionId?.let { listOf(it) } ?: old.evidenceSessionIds,
            supersedesId = old.id,
        )
        store.saveFact(corrected)
        store.setExtractionGeneration(store.extractionGeneration() + 1)
        return corrected
    }

    suspend fun deleteFact(factId: MemoryId, nowUtc: Instant): Boolean {
        val fact = store.findById(factId) ?: return false
        val boundary = SuppressionBoundary(
            id = idGenerator("suppression"),
            factKey = fact.factKey,
            sourceSessionIds = fact.evidenceSessionIds.toSet(),
            sourceTurnIds = fact.evidenceTurnIds.toSet(),
            createdAtUtc = nowUtc,
        )
        store.addSuppression(boundary)
        store.deleteFact(factId)
        store.setExtractionGeneration(store.extractionGeneration() + 1)
        return true
    }

    suspend fun onTranscriptDeleted(sessionId: String, turnIds: Set<String>, nowUtc: Instant): Int {
        var affected = 0
        for (fact in store.allFacts()) {
            if (fact.status == "deleted") continue
            val remainingSessions = fact.evidenceSessionIds.filter { it != sessionId }
            val remainingTurns = fact.evidenceTurnIds.filter { it !in turnIds }
            if (fact.evidenceSessionIds.contains(sessionId) || fact.evidenceTurnIds.any { it in turnIds }) {
                affected += 1
                store.addSuppression(
                    SuppressionBoundary(
                        id = idGenerator("suppression"),
                        factKey = fact.factKey,
                        sourceSessionIds = setOf(sessionId),
                        sourceTurnIds = fact.evidenceTurnIds.toSet(),
                        createdAtUtc = nowUtc,
                    )
                )
                if (remainingSessions.isEmpty()) {
                    store.deleteFact(fact.id)
                } else {
                    store.saveFact(
                        fact.copy(
                            evidenceSessionIds = remainingSessions,
                            evidenceTurnIds = remainingTurns,
                        )
                    )
                }
            }
        }
        store.deleteSummariesForSession(sessionId)
        store.setExtractionGeneration(store.extractionGeneration() + 1)
        return affected
    }

    suspend fun clearAll(nowUtc: Instant): Int {
        val facts = store.allFacts()
        for (fact in facts) {
            store.addSuppression(
                SuppressionBoundary(
                    id = idGenerator("suppression"),
                    factKey = fact.factKey,
                    sourceSessionIds = fact.evidenceSessionIds.toSet(),
                    sourceTurnIds = fact.evidenceTurnIds.toSet(),
                    createdAtUtc = nowUtc,
                )
            )
        }
        store.clearAllFacts()
        store.deleteSummaries()
        store.setClearCutoffUtc(nowUtc)
        store.setExtractionGeneration(store.extractionGeneration() + 1)
        return facts.size
    }

    private fun tokenize(text: String): Set<String> =
        text.lowercase().split(Regex("[^a-z0-9]+")).filter { it.length >= 3 && it !in stopWords }.toSet()

    companion object {
        private val stopWords = setOf(
            "the", "and", "for", "that", "this", "with", "you", "your", "can", "could", "would",
            "please", "message", "send", "tell", "write", "draft", "about", "from", "have", "what",
        )

        /**
         * Opaque logical scope key. It never contains the fact value, so a suppression marker does
         * not retain deleted plaintext.
         */
        fun logicalFactKey(subject: String, predicate: String, relationship: String?): String {
            val raw = "${subject.lowercase()}|${predicate.lowercase()}|${relationship?.lowercase() ?: "-"}"
            val digest = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8))
            return "fk-" + digest.take(12).joinToString("") { "%02x".format(it) }
        }
    }
}

/**
 * In-memory store used only by deterministic JVM verification. Production persistence uses Room.
 */
class InMemoryMemoryStore : MemoryStore {
    private val facts = LinkedHashMap<MemoryId, MemoryFact>()
    private val boundaries = mutableListOf<SuppressionBoundary>()
    private val summaryRecords = mutableListOf<ConversationSummaryRecord>()
    private var generation: Long = 0
    private var cutoff: Instant? = null

    override suspend fun activeFacts(): List<MemoryFact> = facts.values.filter { it.status == "active" }

    override suspend fun allFacts(): List<MemoryFact> = facts.values.toList()

    override suspend fun findById(id: MemoryId): MemoryFact? = facts[id]

    override suspend fun saveFact(fact: MemoryFact) {
        facts[fact.id] = fact
    }

    override suspend fun deleteFact(id: MemoryId) {
        facts.remove(id)
    }

    override suspend fun suppressions(): List<SuppressionBoundary> = boundaries.toList()

    override suspend fun addSuppression(boundary: SuppressionBoundary) {
        boundaries.add(boundary)
    }

    override suspend fun summaries(): List<ConversationSummaryRecord> = summaryRecords.toList()

    override suspend fun saveSummary(summary: ConversationSummaryRecord) {
        summaryRecords.add(summary)
    }

    override suspend fun deleteSummaries() {
        summaryRecords.clear()
    }

    override suspend fun deleteSummariesForSession(sessionId: String) {
        summaryRecords.removeAll { it.sessionId == sessionId }
    }

    override suspend fun extractionGeneration(): Long = generation

    override suspend fun setExtractionGeneration(generation: Long) {
        this.generation = generation
    }

    override suspend fun clearCutoffUtc(): Instant? = cutoff

    override suspend fun setClearCutoffUtc(cutoff: Instant?) {
        this.cutoff = cutoff
    }

    override suspend fun clearAllFacts() {
        facts.clear()
    }
}
