package dev.droidive.core.storage

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface SessionDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertSession(session: SessionEntity)

    @Query("SELECT * FROM sessions WHERE sessionId = :sessionId")
    suspend fun getSession(sessionId: String): SessionEntity?

    @Query("SELECT * FROM sessions ORDER BY startedAtUtc DESC")
    suspend fun allSessions(): List<SessionEntity>

    @Query("SELECT * FROM sessions ORDER BY startedAtUtc DESC")
    fun observeSessions(): Flow<List<SessionEntity>>

    @Query("DELETE FROM sessions WHERE sessionId = :sessionId")
    suspend fun deleteSession(sessionId: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertConnection(connection: ConnectionEntity)
}

@Dao
interface TranscriptDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertTurn(turn: TranscriptTurnEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertFts(entry: TranscriptFtsEntity)

    @Query("DELETE FROM transcript_fts WHERE turnId = :turnId")
    suspend fun deleteFtsForTurn(turnId: String)

    @Query("DELETE FROM transcript_fts WHERE sessionId = :sessionId")
    suspend fun deleteFtsForSession(sessionId: String)

    @Query("SELECT * FROM transcript_turns WHERE sessionId = :sessionId ORDER BY sequence ASC")
    suspend fun turnsForSession(sessionId: String): List<TranscriptTurnEntity>

    @Query("SELECT DISTINCT sessionId FROM transcript_fts WHERE transcript_fts MATCH :query")
    suspend fun searchSessionIds(query: String): List<String>

    @Query("SELECT text FROM transcript_turns WHERE sessionId = :sessionId AND speaker != 'SYSTEM' ORDER BY sequence ASC LIMIT 1")
    suspend fun firstTurnText(sessionId: String): String?

    @Query("SELECT turnId FROM transcript_turns WHERE sessionId = :sessionId")
    suspend fun turnIdsForSession(sessionId: String): List<String>

    @Transaction
    suspend fun replaceTurn(turn: TranscriptTurnEntity) {
        upsertTurn(turn)
        deleteFtsForTurn(turn.turnId)
        upsertFts(
            TranscriptFtsEntity(
                rowId = turn.turnId.hashCode(),
                turnId = turn.turnId,
                sessionId = turn.sessionId,
                text = turn.text,
            )
        )
    }
}

@Dao
interface UsageDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertObservation(observation: UsageObservationEntity): Long

    @Query("SELECT * FROM usage_observations ORDER BY observedAtUtc ASC, id ASC")
    suspend fun allObservations(): List<UsageObservationEntity>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertCostEntry(entry: CostEntryEntity): Long

    @Query("SELECT * FROM cost_entries ORDER BY occurredAtUtc ASC")
    suspend fun allCostEntries(): List<CostEntryEntity>

    @Query("SELECT * FROM cost_entries WHERE sessionId = :sessionId ORDER BY occurredAtUtc ASC")
    suspend fun costEntriesForSession(sessionId: String): List<CostEntryEntity>

    @Query("DELETE FROM cost_entries WHERE sessionId = :sessionId")
    suspend fun deleteCostEntriesForSession(sessionId: String)
}

@Dao
interface TaskDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertTask(task: TaskEntity)

    @Query("SELECT * FROM tasks WHERE taskId = :taskId")
    suspend fun getTask(taskId: String): TaskEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertJournal(record: ActionJournalEntity)

    @Query("SELECT * FROM action_journal WHERE actionId = :actionId")
    suspend fun getJournal(actionId: String): ActionJournalEntity?

    @Query("SELECT * FROM action_journal WHERE state IN ('DISPATCHING', 'VERIFYING', 'OUTCOME_UNCERTAIN') ORDER BY updatedAtUtc ASC")
    suspend fun incompleteJournal(): List<ActionJournalEntity>

    @Query("SELECT * FROM action_journal ORDER BY createdAtUtc ASC")
    suspend fun allJournal(): List<ActionJournalEntity>
}

@Dao
interface MemoryDao {
    @Query("SELECT * FROM memory_facts WHERE status = 'active'")
    suspend fun activeFacts(): List<MemoryFactEntity>

    @Query("SELECT * FROM memory_facts")
    suspend fun allFacts(): List<MemoryFactEntity>

    @Query("SELECT * FROM memory_facts WHERE id = :id")
    suspend fun findFact(id: String): MemoryFactEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertFact(fact: MemoryFactEntity)

    @Query("SELECT * FROM memory_evidence WHERE factId = :factId")
    suspend fun evidenceForFact(factId: String): List<MemoryEvidenceEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertEvidence(evidence: List<MemoryEvidenceEntity>)

    @Query("DELETE FROM memory_evidence WHERE factId = :factId")
    suspend fun deleteEvidenceForFact(factId: String)

    @Query("DELETE FROM memory_facts WHERE id = :id")
    suspend fun deleteFact(id: String)

    @Query("DELETE FROM memory_facts")
    suspend fun clearAllFacts()

    @Query("SELECT * FROM suppressions")
    suspend fun suppressions(): List<SuppressionEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertSuppression(suppression: SuppressionEntity)

    @Query("SELECT * FROM conversation_summaries ORDER BY createdAtUtc ASC")
    suspend fun summaries(): List<ConversationSummaryEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertSummary(summary: ConversationSummaryEntity)

    @Query("DELETE FROM conversation_summaries")
    suspend fun deleteAllSummaries()

    @Query("DELETE FROM conversation_summaries WHERE sessionId = :sessionId")
    suspend fun deleteSummariesForSession(sessionId: String)

    @Query("SELECT * FROM memory_meta WHERE `key` = :key")
    suspend fun getMeta(key: String): MemoryMetaEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertMeta(meta: MemoryMetaEntity)
}
