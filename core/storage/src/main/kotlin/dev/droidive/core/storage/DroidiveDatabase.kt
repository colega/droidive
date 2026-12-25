package dev.droidive.core.storage

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        SessionEntity::class,
        ConnectionEntity::class,
        TranscriptTurnEntity::class,
        TranscriptFtsEntity::class,
        UsageObservationEntity::class,
        CostEntryEntity::class,
        TaskEntity::class,
        ActionJournalEntity::class,
        ConversationSummaryEntity::class,
        MemoryFactEntity::class,
        MemoryEvidenceEntity::class,
        SuppressionEntity::class,
        MemoryMetaEntity::class,
    ],
    version = 4,
    exportSchema = true,
)
abstract class DroidiveDatabase : RoomDatabase() {
    abstract fun sessionDao(): SessionDao
    abstract fun transcriptDao(): TranscriptDao
    abstract fun usageDao(): UsageDao
    abstract fun taskDao(): TaskDao
    abstract fun memoryDao(): MemoryDao

    companion object {
        const val DATABASE_NAME = "droidive.db"

        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `usage_observations` (" +
                        "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "`sessionId` TEXT NOT NULL, `connectionId` TEXT NOT NULL, `provider` TEXT NOT NULL, " +
                        "`providerSessionId` TEXT, `providerResponseId` TEXT, `sourceEventId` TEXT NOT NULL, " +
                        "`sourceEventType` TEXT NOT NULL, `measurementMode` TEXT NOT NULL, `category` TEXT NOT NULL, " +
                        "`model` TEXT NOT NULL, `unit` TEXT NOT NULL, `quantity` TEXT NOT NULL, `rateClass` TEXT NOT NULL, " +
                        "`inputTokens` INTEGER, `cachedTokens` INTEGER, `outputTokens` INTEGER, `pricingVersion` TEXT, " +
                        "`final` INTEGER NOT NULL, `observedAtUtc` INTEGER NOT NULL, `provisional` INTEGER NOT NULL)"
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_usage_observations_sessionId` ON `usage_observations` (`sessionId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_usage_observations_provider_providerResponseId` ON `usage_observations` (`provider`, `providerResponseId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_usage_observations_provider_providerSessionId` ON `usage_observations` (`provider`, `providerSessionId`)")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `cost_entries` (" +
                        "`idempotencyKey` TEXT NOT NULL, `sessionId` TEXT NOT NULL, `category` TEXT NOT NULL, " +
                        "`amountUsd` TEXT NOT NULL, `completeness` TEXT NOT NULL, `pricingVersion` TEXT, " +
                        "`occurredAtUtc` INTEGER NOT NULL, `description` TEXT NOT NULL, PRIMARY KEY(`idempotencyKey`))"
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_cost_entries_sessionId` ON `cost_entries` (`sessionId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_cost_entries_occurredAtUtc` ON `cost_entries` (`occurredAtUtc`)")
            }
        }

        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `tasks` (" +
                        "`taskId` TEXT NOT NULL, `revision` INTEGER NOT NULL, `sessionId` TEXT NOT NULL, " +
                        "`goalSummary` TEXT NOT NULL, `state` TEXT NOT NULL, `outcome` TEXT, " +
                        "`createdAtUtc` INTEGER NOT NULL, `updatedAtUtc` INTEGER NOT NULL, PRIMARY KEY(`taskId`))"
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_tasks_sessionId` ON `tasks` (`sessionId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_tasks_state` ON `tasks` (`state`)")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `action_journal` (" +
                        "`actionId` TEXT NOT NULL, `taskId` TEXT NOT NULL, `revision` INTEGER NOT NULL, " +
                        "`tool` TEXT NOT NULL, `effectFingerprint` TEXT NOT NULL, `state` TEXT NOT NULL, " +
                        "`beforeSnapshotId` TEXT, `afterSnapshotId` TEXT, `outcomeDetail` TEXT, " +
                        "`createdAtUtc` INTEGER NOT NULL, `updatedAtUtc` INTEGER NOT NULL, PRIMARY KEY(`actionId`))"
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_action_journal_taskId` ON `action_journal` (`taskId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_action_journal_state` ON `action_journal` (`state`)")
            }
        }

        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `conversation_summaries` (" +
                        "`id` TEXT NOT NULL, `sessionId` TEXT NOT NULL, `summary` TEXT NOT NULL, " +
                        "`extractionVersion` INTEGER NOT NULL, `createdAtUtc` INTEGER NOT NULL, PRIMARY KEY(`id`))"
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_conversation_summaries_sessionId` ON `conversation_summaries` (`sessionId`)")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `memory_facts` (" +
                        "`id` TEXT NOT NULL, `factKey` TEXT NOT NULL, `subject` TEXT NOT NULL, `predicate` TEXT NOT NULL, " +
                        "`relationship` TEXT, `value` TEXT NOT NULL, `sourceType` TEXT NOT NULL, `confidence` REAL NOT NULL, " +
                        "`status` TEXT NOT NULL, `firstObservedAtUtc` INTEGER NOT NULL, `lastConfirmedAtUtc` INTEGER NOT NULL, " +
                        "`supersedesId` TEXT, PRIMARY KEY(`id`))"
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_memory_facts_factKey` ON `memory_facts` (`factKey`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_memory_facts_status` ON `memory_facts` (`status`)")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `memory_evidence` (" +
                        "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `factId` TEXT NOT NULL, " +
                        "`sessionId` TEXT NOT NULL, `turnId` TEXT NOT NULL)"
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_memory_evidence_factId` ON `memory_evidence` (`factId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_memory_evidence_sessionId_turnId` ON `memory_evidence` (`sessionId`, `turnId`)")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `suppressions` (" +
                        "`id` TEXT NOT NULL, `factKey` TEXT NOT NULL, `sourceSessionIds` TEXT NOT NULL, " +
                        "`sourceTurnIds` TEXT NOT NULL, `createdAtUtc` INTEGER NOT NULL, PRIMARY KEY(`id`))"
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_suppressions_factKey` ON `suppressions` (`factKey`)")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `memory_meta` (`key` TEXT NOT NULL, `value` TEXT NOT NULL, PRIMARY KEY(`key`))"
                )
            }
        }

        val ALL_MIGRATIONS = arrayOf(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4)

        fun create(context: Context, name: String = DATABASE_NAME): DroidiveDatabase =
            Room.databaseBuilder(context.applicationContext, DroidiveDatabase::class.java, name)
                .addMigrations(*ALL_MIGRATIONS)
                .build()
    }
}
