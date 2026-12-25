package dev.droidive.core.storage

import android.content.Context
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dev.droidive.core.domain.ActionId
import dev.droidive.core.domain.ActionJournalRecord
import dev.droidive.core.domain.ConnectionId
import dev.droidive.core.domain.ConsentRepository
import dev.droidive.core.domain.CostCompleteness
import dev.droidive.core.domain.CostEntry
import dev.droidive.core.domain.CostLedger
import dev.droidive.core.domain.CostSummary
import dev.droidive.core.domain.GenericTool
import dev.droidive.core.domain.HistorySessionSummary
import dev.droidive.core.domain.JournalState
import dev.droidive.core.domain.MeasurementMode
import dev.droidive.core.domain.MemoryFact
import dev.droidive.core.domain.MemoryId
import dev.droidive.core.domain.MemoryStore
import dev.droidive.core.domain.NoticeAcceptance
import dev.droidive.core.domain.RateClass
import dev.droidive.core.domain.SessionId
import dev.droidive.core.domain.SessionRecord
import dev.droidive.core.domain.Speaker
import dev.droidive.core.domain.SuppressionBoundary
import dev.droidive.core.domain.TaskId
import dev.droidive.core.domain.TaskJournal
import dev.droidive.core.domain.TaskRevision
import dev.droidive.core.domain.TokenUsage
import dev.droidive.core.domain.TranscriptTurn
import dev.droidive.core.domain.TurnId
import dev.droidive.core.domain.TurnStatus
import dev.droidive.core.domain.UsageCategory
import dev.droidive.core.domain.UsageObservation
import dev.droidive.core.domain.UsageUnit
import dev.droidive.core.domain.ConversationSummaryRecord
import dev.droidive.core.domain.PricingCatalog
import java.math.BigDecimal
import java.time.Instant
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.droidiveDataStore by preferencesDataStore(name = "droidive_settings")

class DataStoreConsentRepository(private val context: Context) : ConsentRepository {
    private val noticeVersionKey = intPreferencesKey("notice_version")
    private val acceptedVersionKey = intPreferencesKey("accepted_version")
    private val acceptedAtKey = longPreferencesKey("accepted_at_utc_ms")

    override fun observe(): Flow<NoticeAcceptance> = context.droidiveDataStore.data.map { prefs ->
        mapAcceptance(prefs)
    }

    override suspend fun accept(version: Int, atUtc: Instant) {
        context.droidiveDataStore.edit { prefs ->
            prefs[noticeVersionKey] = dev.droidive.core.domain.CURRENT_NOTICE_VERSION
            prefs[acceptedVersionKey] = version
            prefs[acceptedAtKey] = atUtc.toEpochMilli()
        }
    }

    override suspend fun decline() {
        context.droidiveDataStore.edit { prefs ->
            prefs.remove(acceptedVersionKey)
            prefs.remove(acceptedAtKey)
        }
    }

    override suspend fun current(): NoticeAcceptance = observe().first()

    private fun mapAcceptance(prefs: Preferences): NoticeAcceptance {
        val accepted = prefs[acceptedVersionKey]
        val at = prefs[acceptedAtKey]?.let { Instant.ofEpochMilli(it) }
        return NoticeAcceptance(
            noticeVersion = dev.droidive.core.domain.CURRENT_NOTICE_VERSION,
            acceptedVersion = accepted,
            acceptedAtUtc = at,
        )
    }
}

class HistoryRepository(private val db: DroidiveDatabase) {
    suspend fun saveSession(record: SessionRecord) {
        db.sessionDao().upsertSession(
            SessionEntity(
                sessionId = record.sessionId.value,
                startedAtUtc = record.startedAtUtc.toEpochMilli(),
                endedAtUtc = record.endedAtUtc?.toEpochMilli(),
                durationMs = record.durationMs,
                startZoneId = record.startZoneId,
                status = record.status,
                voiceModel = record.voiceModel,
                executionModel = record.executionModel,
                transport = record.transport,
                costCompleteness = record.costCompleteness,
            )
        )
    }

    suspend fun appendTurn(turn: TranscriptTurn) {
        db.transcriptDao().replaceTurn(
            TranscriptTurnEntity(
                turnId = turn.turnId.value,
                sessionId = turn.sessionId.value,
                speaker = turn.speaker.name,
                text = turn.text,
                sequence = turn.sequence,
                startElapsedMs = turn.startElapsedMs,
                endElapsedMs = turn.endElapsedMs,
                status = turn.status.name,
                providerFinalized = turn.providerFinalized,
                interruptionMarker = turn.interruptionMarker,
                createdAtUtc = System.currentTimeMillis(),
            )
        )
    }

    suspend fun turnsForSession(sessionId: SessionId): List<TranscriptTurn> =
        db.transcriptDao().turnsForSession(sessionId.value).map { entity ->
            TranscriptTurn(
                turnId = TurnId(entity.turnId),
                sessionId = SessionId(entity.sessionId),
                speaker = runCatching { Speaker.valueOf(entity.speaker) }.getOrDefault(Speaker.SYSTEM),
                text = entity.text,
                sequence = entity.sequence,
                startElapsedMs = entity.startElapsedMs,
                endElapsedMs = entity.endElapsedMs,
                status = runCatching { TurnStatus.valueOf(entity.status) }.getOrDefault(TurnStatus.FINALIZED),
                providerFinalized = entity.providerFinalized,
                interruptionMarker = entity.interruptionMarker,
            )
        }

    fun observeSessions(): Flow<List<SessionEntity>> = db.sessionDao().observeSessions()

    suspend fun searchSessions(query: String): List<HistorySessionSummary> {
        val sessions = if (query.isBlank()) {
            db.sessionDao().allSessions()
        } else {
            val sanitized = sanitizeFtsQuery(query)
            if (sanitized.isBlank()) emptyList()
            else {
                val ids = db.transcriptDao().searchSessionIds(sanitized)
                ids.mapNotNull { db.sessionDao().getSession(it) }.sortedByDescending { it.startedAtUtc }
            }
        }
        return sessions.map { toSummary(it) }
    }

    suspend fun allSessions(): List<HistorySessionSummary> =
        db.sessionDao().allSessions().map { toSummary(it) }

    suspend fun deleteSession(sessionId: SessionId, removeCostRecords: Boolean = false): DeleteResult {
        val turnIds = db.transcriptDao().turnIdsForSession(sessionId.value)
        db.transcriptDao().deleteFtsForSession(sessionId.value)
        db.sessionDao().deleteSession(sessionId.value)
        if (removeCostRecords) db.usageDao().deleteCostEntriesForSession(sessionId.value)
        return DeleteResult(turnIds = turnIds, costRecordsRemoved = removeCostRecords)
    }

    private suspend fun toSummary(entity: SessionEntity): HistorySessionSummary {
        val costEntries = db.usageDao().costEntriesForSession(entity.sessionId)
        val total = costEntries.fold(BigDecimal.ZERO) { acc, entry -> acc.add(BigDecimal(entry.amountUsd)) }
        val completeness = when {
            costEntries.isEmpty() -> CostCompleteness.PROVISIONAL
            costEntries.any { it.completeness == "UNKNOWN_RATE" || it.completeness == "PARTIAL" } -> CostCompleteness.PARTIAL
            costEntries.any { it.completeness == "PROVISIONAL" } -> CostCompleteness.PROVISIONAL
            else -> CostCompleteness.REPORTED
        }
        val preview = db.transcriptDao().firstTurnText(entity.sessionId).orEmpty().take(120)
        return HistorySessionSummary(
            sessionId = SessionId(entity.sessionId),
            startedAtUtc = Instant.ofEpochMilli(entity.startedAtUtc),
            durationMs = entity.durationMs,
            voiceModel = entity.voiceModel,
            executionModel = entity.executionModel,
            estimatedCostUsd = CostSummary(total, completeness, costEntries.size, 0).formatUsd(),
            costCompleteness = completeness,
            status = entity.status,
            preview = preview,
        )
    }

    private fun sanitizeFtsQuery(query: String): String {
        val tokens = query.lowercase().split(Regex("[^a-z0-9]+")).filter { it.isNotBlank() }
        if (tokens.isEmpty()) return ""
        return tokens.joinToString(" AND ") { token -> "\"${token.replace("\"", "")}\"*" }
    }
}

data class DeleteResult(val turnIds: List<String>, val costRecordsRemoved: Boolean)

class RoomUsageRepository(private val db: DroidiveDatabase) {
    suspend fun saveObservation(observation: UsageObservation) {
        db.usageDao().insertObservation(observation.toEntity())
    }

    suspend fun saveCostEntry(entry: CostEntry) {
        db.usageDao().insertCostEntry(entry.toEntity())
    }

    suspend fun allObservations(): List<UsageObservation> = db.usageDao().allObservations().map { it.toDomain() }

    suspend fun allCostEntries(): List<CostEntry> = db.usageDao().allCostEntries().map { it.toDomain() }

    suspend fun costSummary(catalog: PricingCatalog): CostSummary {
        val ledger = CostLedger(catalog)
        allObservations().forEach { ledger.reconcile(it) }
        return ledger.total()
    }
}

class RoomTaskJournal(private val db: DroidiveDatabase) : TaskJournal {
    override suspend fun record(record: ActionJournalRecord) {
        db.taskDao().upsertJournal(record.toEntity())
    }

    override suspend fun update(
        actionId: ActionId,
        state: JournalState,
        afterSnapshotId: String?,
        detail: String?,
        atUtc: Instant,
    ) {
        val existing = db.taskDao().getJournal(actionId.value) ?: return
        db.taskDao().upsertJournal(
            existing.copy(
                state = state.name,
                afterSnapshotId = afterSnapshotId ?: existing.afterSnapshotId,
                outcomeDetail = detail ?: existing.outcomeDetail,
                updatedAtUtc = atUtc.toEpochMilli(),
            )
        )
    }

    override suspend fun find(actionId: ActionId): ActionJournalRecord? =
        db.taskDao().getJournal(actionId.value)?.toDomain()

    override suspend fun incomplete(): List<ActionJournalRecord> =
        db.taskDao().incompleteJournal().map { it.toDomain() }

    override suspend fun all(): List<ActionJournalRecord> =
        db.taskDao().allJournal().map { it.toDomain() }
}

class RoomMemoryStore(private val db: DroidiveDatabase) : MemoryStore {
    private val dao get() = db.memoryDao()

    override suspend fun activeFacts(): List<MemoryFact> = dao.activeFacts().map { it.toDomain() }

    override suspend fun allFacts(): List<MemoryFact> = dao.allFacts().map { it.toDomain() }

    override suspend fun findById(id: MemoryId): MemoryFact? = dao.findFact(id.value)?.toDomain()

    override suspend fun saveFact(fact: MemoryFact) {
        dao.upsertFact(fact.toEntity())
        dao.deleteEvidenceForFact(fact.id.value)
        val evidence = fact.evidenceTurnIds.mapIndexed { index, turnId ->
            MemoryEvidenceEntity(
                factId = fact.id.value,
                sessionId = fact.evidenceSessionIds.getOrElse(index) { fact.evidenceSessionIds.firstOrNull() ?: "" },
                turnId = turnId,
            )
        }
        if (evidence.isNotEmpty()) dao.insertEvidence(evidence)
    }

    override suspend fun deleteFact(id: MemoryId) {
        dao.deleteEvidenceForFact(id.value)
        dao.deleteFact(id.value)
    }

    override suspend fun clearAllFacts() {
        dao.clearAllFacts()
    }

    override suspend fun suppressions(): List<SuppressionBoundary> = dao.suppressions().map { entity ->
        SuppressionBoundary(
            id = entity.id,
            factKey = entity.factKey,
            sourceSessionIds = entity.sourceSessionIds.split(',').filter { it.isNotBlank() }.toSet(),
            sourceTurnIds = entity.sourceTurnIds.split(',').filter { it.isNotBlank() }.toSet(),
            createdAtUtc = Instant.ofEpochMilli(entity.createdAtUtc),
        )
    }

    override suspend fun addSuppression(boundary: SuppressionBoundary) {
        dao.upsertSuppression(
            SuppressionEntity(
                id = boundary.id,
                factKey = boundary.factKey,
                sourceSessionIds = boundary.sourceSessionIds.joinToString(","),
                sourceTurnIds = boundary.sourceTurnIds.joinToString(","),
                createdAtUtc = boundary.createdAtUtc.toEpochMilli(),
            )
        )
    }

    override suspend fun summaries(): List<ConversationSummaryRecord> = dao.summaries().map {
        ConversationSummaryRecord(
            id = it.id,
            sessionId = it.sessionId,
            summary = it.summary,
            extractionVersion = it.extractionVersion,
            createdAtUtc = Instant.ofEpochMilli(it.createdAtUtc),
        )
    }

    override suspend fun saveSummary(summary: ConversationSummaryRecord) {
        dao.upsertSummary(
            ConversationSummaryEntity(
                id = summary.id,
                sessionId = summary.sessionId,
                summary = summary.summary,
                extractionVersion = summary.extractionVersion,
                createdAtUtc = summary.createdAtUtc.toEpochMilli(),
            )
        )
    }

    override suspend fun deleteSummaries() {
        dao.deleteAllSummaries()
    }

    override suspend fun deleteSummariesForSession(sessionId: String) {
        dao.deleteSummariesForSession(sessionId)
    }

    override suspend fun extractionGeneration(): Long =
        dao.getMeta("extraction_generation")?.value?.toLongOrNull() ?: 0L

    override suspend fun setExtractionGeneration(generation: Long) {
        dao.upsertMeta(MemoryMetaEntity("extraction_generation", generation.toString()))
    }

    override suspend fun clearCutoffUtc(): Instant? =
        dao.getMeta("clear_cutoff_utc")?.value?.toLongOrNull()?.let { Instant.ofEpochMilli(it) }

    override suspend fun setClearCutoffUtc(cutoff: Instant?) {
        if (cutoff == null) {
            dao.upsertMeta(MemoryMetaEntity("clear_cutoff_utc", ""))
        } else {
            dao.upsertMeta(MemoryMetaEntity("clear_cutoff_utc", cutoff.toEpochMilli().toString()))
        }
    }

    private suspend fun MemoryFactEntity.toDomain(): MemoryFact {
        val evidence = dao.evidenceForFact(id)
        return MemoryFact(
            id = MemoryId(id),
            factKey = factKey,
            subject = subject,
            predicate = predicate,
            relationship = relationship,
            value = value,
            sourceType = sourceType,
            confidence = confidence,
            status = status,
            firstObservedAtUtc = Instant.ofEpochMilli(firstObservedAtUtc),
            lastConfirmedAtUtc = Instant.ofEpochMilli(lastConfirmedAtUtc),
            evidenceTurnIds = evidence.map { it.turnId },
            evidenceSessionIds = evidence.map { it.sessionId }.distinct(),
            supersedesId = supersedesId?.let { MemoryId(it) },
        )
    }

    private fun MemoryFact.toEntity(): MemoryFactEntity = MemoryFactEntity(
        id = id.value,
        factKey = factKey,
        subject = subject,
        predicate = predicate,
        relationship = relationship,
        value = value,
        sourceType = sourceType,
        confidence = confidence,
        status = status,
        firstObservedAtUtc = firstObservedAtUtc.toEpochMilli(),
        lastConfirmedAtUtc = lastConfirmedAtUtc.toEpochMilli(),
        supersedesId = supersedesId?.value,
    )
}

private fun UsageObservation.toEntity(): UsageObservationEntity = UsageObservationEntity(
    sessionId = sessionId.value,
    connectionId = connectionId.value,
    provider = provider,
    providerSessionId = providerSessionId,
    providerResponseId = providerResponseId,
    sourceEventId = sourceEventId,
    sourceEventType = sourceEventType,
    measurementMode = measurementMode.name,
    category = category.name,
    model = model,
    unit = unit.name,
    quantity = quantity.toPlainString(),
    rateClass = rateClass.name,
    inputTokens = tokenUsage?.inputTokens,
    cachedTokens = tokenUsage?.cachedInputTokens,
    outputTokens = tokenUsage?.outputTokens,
    pricingVersion = pricingVersion,
    final = final,
    observedAtUtc = observedAtUtc.toEpochMilli(),
    provisional = provisional,
)

private fun UsageObservationEntity.toDomain(): UsageObservation = UsageObservation(
    schemaVersion = 1,
    sessionId = SessionId(sessionId),
    connectionId = ConnectionId(connectionId),
    provider = provider,
    providerSessionId = providerSessionId,
    providerResponseId = providerResponseId,
    sourceEventId = sourceEventId,
    sourceEventType = sourceEventType,
    measurementMode = runCatching { MeasurementMode.valueOf(measurementMode) }.getOrDefault(MeasurementMode.PER_OPERATION),
    category = runCatching { UsageCategory.valueOf(category) }.getOrDefault(UsageCategory.OTHER_BILLABLE_USAGE),
    model = model,
    unit = runCatching { UsageUnit.valueOf(unit) }.getOrDefault(UsageUnit.REQUEST),
    quantity = quantity.toBigDecimalOrNull() ?: BigDecimal.ZERO,
    rateClass = runCatching { RateClass.valueOf(rateClass) }.getOrDefault(RateClass.OTHER),
    tokenUsage = if (inputTokens != null) TokenUsage(inputTokens, cachedTokens ?: 0, outputTokens ?: 0) else null,
    pricingVersion = pricingVersion,
    final = final,
    observedAtUtc = Instant.ofEpochMilli(observedAtUtc),
    provisional = provisional,
)

private fun CostEntry.toEntity(): CostEntryEntity = CostEntryEntity(
    idempotencyKey = idempotencyKey,
    sessionId = sessionId.value,
    category = category.name,
    amountUsd = amountUsd.toPlainString(),
    completeness = completeness.name,
    pricingVersion = pricingVersion,
    occurredAtUtc = occurredAtUtc.toEpochMilli(),
    description = description,
)

private fun CostEntryEntity.toDomain(): CostEntry = CostEntry(
    idempotencyKey = idempotencyKey,
    sessionId = SessionId(sessionId),
    category = runCatching { UsageCategory.valueOf(category) }.getOrDefault(UsageCategory.OTHER_BILLABLE_USAGE),
    amountUsd = amountUsd.toBigDecimalOrNull() ?: BigDecimal.ZERO,
    completeness = runCatching { CostCompleteness.valueOf(completeness) }.getOrDefault(CostCompleteness.PARTIAL),
    pricingVersion = pricingVersion,
    occurredAtUtc = Instant.ofEpochMilli(occurredAtUtc),
    description = description,
)

private fun ActionJournalRecord.toEntity(): ActionJournalEntity = ActionJournalEntity(
    actionId = actionId.value,
    taskId = taskId.value,
    revision = revision.value,
    tool = tool.wire,
    effectFingerprint = effectFingerprint,
    state = state.name,
    beforeSnapshotId = beforeSnapshotId,
    afterSnapshotId = afterSnapshotId,
    outcomeDetail = outcomeDetail,
    createdAtUtc = createdAtUtc.toEpochMilli(),
    updatedAtUtc = updatedAtUtc.toEpochMilli(),
)

private fun ActionJournalEntity.toDomain(): ActionJournalRecord = ActionJournalRecord(
    actionId = ActionId(actionId),
    taskId = TaskId(taskId),
    revision = TaskRevision(revision),
    tool = GenericTool.entries.firstOrNull { it.wire == tool } ?: GenericTool.DEFER,
    effectFingerprint = effectFingerprint,
    state = runCatching { JournalState.valueOf(state) }.getOrDefault(JournalState.OUTCOME_UNCERTAIN),
    beforeSnapshotId = beforeSnapshotId,
    afterSnapshotId = afterSnapshotId,
    outcomeDetail = outcomeDetail,
    createdAtUtc = Instant.ofEpochMilli(createdAtUtc),
    updatedAtUtc = Instant.ofEpochMilli(updatedAtUtc),
)
