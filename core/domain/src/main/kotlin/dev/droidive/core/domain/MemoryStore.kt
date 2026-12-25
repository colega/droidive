package dev.droidive.core.domain

import java.time.Instant

data class ConversationSummaryRecord(
    val id: String,
    val sessionId: String,
    val summary: String,
    val extractionVersion: Long,
    val createdAtUtc: Instant,
)

data class EligibleTurn(
    val sessionId: String,
    val turnId: TurnId,
    val speaker: Speaker,
    val status: TurnStatus,
    val text: String,
    val finalizedAtUtc: Instant,
)

interface MemoryStore {
    suspend fun activeFacts(): List<MemoryFact>
    suspend fun allFacts(): List<MemoryFact>
    suspend fun findById(id: MemoryId): MemoryFact?
    suspend fun saveFact(fact: MemoryFact)
    suspend fun deleteFact(id: MemoryId)
    suspend fun clearAllFacts()
    suspend fun suppressions(): List<SuppressionBoundary>
    suspend fun addSuppression(boundary: SuppressionBoundary)
    suspend fun summaries(): List<ConversationSummaryRecord>
    suspend fun saveSummary(summary: ConversationSummaryRecord)
    suspend fun deleteSummaries()
    suspend fun deleteSummariesForSession(sessionId: String)
    suspend fun extractionGeneration(): Long
    suspend fun setExtractionGeneration(generation: Long)
    suspend fun clearCutoffUtc(): Instant?
    suspend fun setClearCutoffUtc(cutoff: Instant?)
}
