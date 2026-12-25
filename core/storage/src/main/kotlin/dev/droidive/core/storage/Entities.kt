package dev.droidive.core.storage

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Fts4
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "sessions",
    indices = [Index("startedAtUtc")],
)
data class SessionEntity(
    @PrimaryKey val sessionId: String,
    val startedAtUtc: Long,
    val endedAtUtc: Long?,
    val durationMs: Long,
    val startZoneId: String,
    val status: String,
    val voiceModel: String?,
    val executionModel: String?,
    val transport: String?,
    val costCompleteness: String,
)

@Entity(
    tableName = "connections",
    foreignKeys = [
        ForeignKey(
            entity = SessionEntity::class,
            parentColumns = ["sessionId"],
            childColumns = ["sessionId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("sessionId"), Index("providerSessionId")],
)
data class ConnectionEntity(
    @PrimaryKey val connectionId: String,
    val sessionId: String,
    val providerSessionId: String?,
    val model: String,
    val startedAtUtc: Long,
    val endedAtUtc: Long?,
    val closureStatus: String,
)

@Entity(
    tableName = "transcript_turns",
    foreignKeys = [
        ForeignKey(
            entity = SessionEntity::class,
            parentColumns = ["sessionId"],
            childColumns = ["sessionId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("sessionId", "sequence")],
)
data class TranscriptTurnEntity(
    @PrimaryKey val turnId: String,
    val sessionId: String,
    val speaker: String,
    val text: String,
    val sequence: Int,
    val startElapsedMs: Long,
    val endElapsedMs: Long?,
    val status: String,
    val providerFinalized: Boolean,
    val interruptionMarker: Boolean,
    val createdAtUtc: Long,
)

@Entity(tableName = "transcript_fts")
@Fts4
data class TranscriptFtsEntity(
    @PrimaryKey @ColumnInfo(name = "rowid") val rowId: Int,
    val turnId: String,
    val sessionId: String,
    val text: String,
)

@Entity(
    tableName = "usage_observations",
    indices = [
        Index("sessionId"),
        Index("provider", "providerResponseId"),
        Index("provider", "providerSessionId"),
    ],
)
data class UsageObservationEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val sessionId: String,
    val connectionId: String,
    val provider: String,
    val providerSessionId: String?,
    val providerResponseId: String?,
    val sourceEventId: String,
    val sourceEventType: String,
    val measurementMode: String,
    val category: String,
    val model: String,
    val unit: String,
    val quantity: String,
    val rateClass: String,
    val inputTokens: Long?,
    val cachedTokens: Long?,
    val outputTokens: Long?,
    val pricingVersion: String?,
    val final: Boolean,
    val observedAtUtc: Long,
    val provisional: Boolean,
)

@Entity(
    tableName = "cost_entries",
    indices = [Index("sessionId"), Index("occurredAtUtc")],
)
data class CostEntryEntity(
    @PrimaryKey val idempotencyKey: String,
    val sessionId: String,
    val category: String,
    val amountUsd: String,
    val completeness: String,
    val pricingVersion: String?,
    val occurredAtUtc: Long,
    val description: String,
)

@Entity(
    tableName = "tasks",
    indices = [Index("sessionId"), Index("state")],
)
data class TaskEntity(
    @PrimaryKey val taskId: String,
    val revision: Long,
    val sessionId: String,
    val goalSummary: String,
    val state: String,
    val outcome: String?,
    val createdAtUtc: Long,
    val updatedAtUtc: Long,
)

@Entity(
    tableName = "action_journal",
    indices = [Index("taskId"), Index("state")],
)
data class ActionJournalEntity(
    @PrimaryKey val actionId: String,
    val taskId: String,
    val revision: Long,
    val tool: String,
    val effectFingerprint: String,
    val state: String,
    val beforeSnapshotId: String?,
    val afterSnapshotId: String?,
    val outcomeDetail: String?,
    val createdAtUtc: Long,
    val updatedAtUtc: Long,
)

@Entity(
    tableName = "conversation_summaries",
    indices = [Index("sessionId")],
)
data class ConversationSummaryEntity(
    @PrimaryKey val id: String,
    val sessionId: String,
    val summary: String,
    val extractionVersion: Long,
    val createdAtUtc: Long,
)

@Entity(
    tableName = "memory_facts",
    indices = [Index("factKey"), Index("status")],
)
data class MemoryFactEntity(
    @PrimaryKey val id: String,
    val factKey: String,
    val subject: String,
    val predicate: String,
    val relationship: String?,
    val value: String,
    val sourceType: String,
    val confidence: Double,
    val status: String,
    val firstObservedAtUtc: Long,
    val lastConfirmedAtUtc: Long,
    val supersedesId: String?,
)

@Entity(
    tableName = "memory_evidence",
    indices = [Index("factId"), Index("sessionId", "turnId")],
)
data class MemoryEvidenceEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val factId: String,
    val sessionId: String,
    val turnId: String,
)

@Entity(
    tableName = "suppressions",
    indices = [Index("factKey")],
)
data class SuppressionEntity(
    @PrimaryKey val id: String,
    val factKey: String,
    val sourceSessionIds: String,
    val sourceTurnIds: String,
    val createdAtUtc: Long,
)

@Entity(tableName = "memory_meta")
data class MemoryMetaEntity(
    @PrimaryKey val key: String,
    val value: String,
)
