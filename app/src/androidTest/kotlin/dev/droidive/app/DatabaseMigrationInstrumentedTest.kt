package dev.droidive.app

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.droidive.core.storage.ActionJournalEntity
import dev.droidive.core.storage.DroidiveDatabase
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DatabaseMigrationInstrumentedTest {
    private lateinit var context: Context
    private lateinit var dbName: String

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        dbName = "migration-${UUID.randomUUID()}.db"
    }

    @After
    fun tearDown() {
        context.deleteDatabase(dbName)
    }

    @Test
    fun migrationFromV1ToV4PreservesTranscriptsAndCreatesNewTables() = runBlocking {
        createRawDatabase(version = 1) { db ->
            db.execSQL("INSERT INTO sessions (sessionId, startedAtUtc, endedAtUtc, durationMs, startZoneId, status, voiceModel, executionModel, transport, costCompleteness) VALUES ('session-legacy', 1000, NULL, 0, 'UTC', 'INCOMPLETE', 'gpt-live-1.2', NULL, 'simulated', 'PROVISIONAL')")
            db.execSQL("INSERT INTO connections (connectionId, sessionId, providerSessionId, model, startedAtUtc, endedAtUtc, closureStatus) VALUES ('conn-legacy', 'session-legacy', 'provider-legacy', 'gpt-live-1.2', 1000, NULL, 'OPEN')")
            db.execSQL("INSERT INTO transcript_turns (turnId, sessionId, speaker, text, sequence, startElapsedMs, endElapsedMs, status, providerFinalized, interruptionMarker, createdAtUtc) VALUES ('turn-legacy', 'session-legacy', 'USER', 'synthetic preserved transcript text', 1, 0, 500, 'FINALIZED', 1, 0, 1000)")
            db.execSQL("INSERT INTO transcript_fts (rowid, turnId, sessionId, text) VALUES (1, 'turn-legacy', 'session-legacy', 'synthetic preserved transcript text')")
        }

        val room = openDatabase()
        val session = room.sessionDao().getSession("session-legacy")
        assertNotNull(session)
        assertEquals("INCOMPLETE", session!!.status)
        val turns = room.transcriptDao().turnsForSession("session-legacy")
        assertEquals(1, turns.size)
        assertEquals("synthetic preserved transcript text", turns.single().text)
        val search = room.transcriptDao().searchSessionIds("\"synthetic\"")
        assertEquals(listOf("session-legacy"), search)

        // New v2/v3/v4 tables accept writes after migration.
        room.taskDao().upsertJournal(
            ActionJournalEntity(
                actionId = "action-new",
                taskId = "task-new",
                revision = 1,
                tool = "tap",
                effectFingerprint = "fp",
                state = "OUTDATED",
                beforeSnapshotId = "snapshot-1",
                afterSnapshotId = null,
                outcomeDetail = null,
                createdAtUtc = 2000,
                updatedAtUtc = 2000,
            )
        )
        assertEquals("action-new", room.taskDao().getJournal("action-new")?.actionId)
        room.close()
    }

    @Test
    fun migrationFromV3ToV4PreservesUnresolvedSensitiveActionRecords() = runBlocking {
        createRawDatabase(version = 3) { db ->
            db.execSQL("INSERT INTO sessions (sessionId, startedAtUtc, endedAtUtc, durationMs, startZoneId, status, voiceModel, executionModel, transport, costCompleteness) VALUES ('session-legacy', 1000, NULL, 0, 'UTC', 'INCOMPLETE', 'gpt-live-1.2', NULL, 'simulated', 'PROVISIONAL')")
            db.execSQL("INSERT INTO action_journal (actionId, taskId, revision, tool, effectFingerprint, state, beforeSnapshotId, afterSnapshotId, outcomeDetail, createdAtUtc, updatedAtUtc) VALUES ('action-unresolved', 'task-1', 2, 'tap', 'tap|n3|Send||', 'DISPATCHING', 'snapshot-1', NULL, NULL, 1000, 1000)")
        }
        val room = openDatabase()
        val incomplete = room.taskDao().incompleteJournal()
        assertEquals(1, incomplete.size)
        assertEquals("action-unresolved", incomplete.single().actionId)
        assertEquals("DISPATCHING", incomplete.single().state)
        room.close()
    }

    private fun openDatabase(): DroidiveDatabase =
        Room.databaseBuilder(context, DroidiveDatabase::class.java, dbName)
            .addMigrations(*DroidiveDatabase.ALL_MIGRATIONS)
            .allowMainThreadQueries()
            .build()

    private fun createRawDatabase(version: Int, seed: (SQLiteDatabase) -> Unit) {
        val file = context.getDatabasePath(dbName)
        file.parentFile?.mkdirs()
        val db = SQLiteDatabase.openOrCreateDatabase(file, null)
        db.execSQL(SESSIONS)
        db.execSQL(SESSIONS_INDEX)
        db.execSQL(CONNECTIONS)
        db.execSQL(CONNECTIONS_SESSION_INDEX)
        db.execSQL(CONNECTIONS_PROVIDER_INDEX)
        db.execSQL(TRANSCRIPT_TURNS)
        db.execSQL(TRANSCRIPT_TURNS_INDEX)
        db.execSQL(TRANSCRIPT_FTS)
        if (version >= 2) {
            db.execSQL(USAGE_OBSERVATIONS)
            db.execSQL(USAGE_SESSION_INDEX)
            db.execSQL(USAGE_RESPONSE_INDEX)
            db.execSQL(USAGE_PROVIDER_SESSION_INDEX)
            db.execSQL(COST_ENTRIES)
            db.execSQL(COST_SESSION_INDEX)
            db.execSQL(COST_OCCURRED_INDEX)
        }
        if (version >= 3) {
            db.execSQL(TASKS)
            db.execSQL(TASKS_SESSION_INDEX)
            db.execSQL(TASKS_STATE_INDEX)
            db.execSQL(ACTION_JOURNAL)
            db.execSQL(JOURNAL_TASK_INDEX)
            db.execSQL(JOURNAL_STATE_INDEX)
        }
        db.version = version
        seed(db)
        db.close()
    }

    companion object {
        private const val SESSIONS = "CREATE TABLE IF NOT EXISTS `sessions` (`sessionId` TEXT NOT NULL, `startedAtUtc` INTEGER NOT NULL, `endedAtUtc` INTEGER, `durationMs` INTEGER NOT NULL, `startZoneId` TEXT NOT NULL, `status` TEXT NOT NULL, `voiceModel` TEXT, `executionModel` TEXT, `transport` TEXT, `costCompleteness` TEXT NOT NULL, PRIMARY KEY(`sessionId`))"
        private const val SESSIONS_INDEX = "CREATE INDEX IF NOT EXISTS `index_sessions_startedAtUtc` ON `sessions` (`startedAtUtc`)"
        private const val CONNECTIONS = "CREATE TABLE IF NOT EXISTS `connections` (`connectionId` TEXT NOT NULL, `sessionId` TEXT NOT NULL, `providerSessionId` TEXT, `model` TEXT NOT NULL, `startedAtUtc` INTEGER NOT NULL, `endedAtUtc` INTEGER, `closureStatus` TEXT NOT NULL, PRIMARY KEY(`connectionId`), FOREIGN KEY(`sessionId`) REFERENCES `sessions`(`sessionId`) ON UPDATE NO ACTION ON DELETE CASCADE )"
        private const val CONNECTIONS_SESSION_INDEX = "CREATE INDEX IF NOT EXISTS `index_connections_sessionId` ON `connections` (`sessionId`)"
        private const val CONNECTIONS_PROVIDER_INDEX = "CREATE INDEX IF NOT EXISTS `index_connections_providerSessionId` ON `connections` (`providerSessionId`)"
        private const val TRANSCRIPT_TURNS = "CREATE TABLE IF NOT EXISTS `transcript_turns` (`turnId` TEXT NOT NULL, `sessionId` TEXT NOT NULL, `speaker` TEXT NOT NULL, `text` TEXT NOT NULL, `sequence` INTEGER NOT NULL, `startElapsedMs` INTEGER NOT NULL, `endElapsedMs` INTEGER, `status` TEXT NOT NULL, `providerFinalized` INTEGER NOT NULL, `interruptionMarker` INTEGER NOT NULL, `createdAtUtc` INTEGER NOT NULL, PRIMARY KEY(`turnId`), FOREIGN KEY(`sessionId`) REFERENCES `sessions`(`sessionId`) ON UPDATE NO ACTION ON DELETE CASCADE )"
        private const val TRANSCRIPT_TURNS_INDEX = "CREATE INDEX IF NOT EXISTS `index_transcript_turns_sessionId_sequence` ON `transcript_turns` (`sessionId`, `sequence`)"
        private const val TRANSCRIPT_FTS = "CREATE VIRTUAL TABLE IF NOT EXISTS `transcript_fts` USING FTS4(`turnId` TEXT NOT NULL, `sessionId` TEXT NOT NULL, `text` TEXT NOT NULL)"
        private const val USAGE_OBSERVATIONS = "CREATE TABLE IF NOT EXISTS `usage_observations` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `sessionId` TEXT NOT NULL, `connectionId` TEXT NOT NULL, `provider` TEXT NOT NULL, `providerSessionId` TEXT, `providerResponseId` TEXT, `sourceEventId` TEXT NOT NULL, `sourceEventType` TEXT NOT NULL, `measurementMode` TEXT NOT NULL, `category` TEXT NOT NULL, `model` TEXT NOT NULL, `unit` TEXT NOT NULL, `quantity` TEXT NOT NULL, `rateClass` TEXT NOT NULL, `inputTokens` INTEGER, `cachedTokens` INTEGER, `outputTokens` INTEGER, `pricingVersion` TEXT, `final` INTEGER NOT NULL, `observedAtUtc` INTEGER NOT NULL, `provisional` INTEGER NOT NULL)"
        private const val USAGE_SESSION_INDEX = "CREATE INDEX IF NOT EXISTS `index_usage_observations_sessionId` ON `usage_observations` (`sessionId`)"
        private const val USAGE_RESPONSE_INDEX = "CREATE INDEX IF NOT EXISTS `index_usage_observations_provider_providerResponseId` ON `usage_observations` (`provider`, `providerResponseId`)"
        private const val USAGE_PROVIDER_SESSION_INDEX = "CREATE INDEX IF NOT EXISTS `index_usage_observations_provider_providerSessionId` ON `usage_observations` (`provider`, `providerSessionId`)"
        private const val COST_ENTRIES = "CREATE TABLE IF NOT EXISTS `cost_entries` (`idempotencyKey` TEXT NOT NULL, `sessionId` TEXT NOT NULL, `category` TEXT NOT NULL, `amountUsd` TEXT NOT NULL, `completeness` TEXT NOT NULL, `pricingVersion` TEXT, `occurredAtUtc` INTEGER NOT NULL, `description` TEXT NOT NULL, PRIMARY KEY(`idempotencyKey`))"
        private const val COST_SESSION_INDEX = "CREATE INDEX IF NOT EXISTS `index_cost_entries_sessionId` ON `cost_entries` (`sessionId`)"
        private const val COST_OCCURRED_INDEX = "CREATE INDEX IF NOT EXISTS `index_cost_entries_occurredAtUtc` ON `cost_entries` (`occurredAtUtc`)"
        private const val TASKS = "CREATE TABLE IF NOT EXISTS `tasks` (`taskId` TEXT NOT NULL, `revision` INTEGER NOT NULL, `sessionId` TEXT NOT NULL, `goalSummary` TEXT NOT NULL, `state` TEXT NOT NULL, `outcome` TEXT, `createdAtUtc` INTEGER NOT NULL, `updatedAtUtc` INTEGER NOT NULL, PRIMARY KEY(`taskId`))"
        private const val TASKS_SESSION_INDEX = "CREATE INDEX IF NOT EXISTS `index_tasks_sessionId` ON `tasks` (`sessionId`)"
        private const val TASKS_STATE_INDEX = "CREATE INDEX IF NOT EXISTS `index_tasks_state` ON `tasks` (`state`)"
        private const val ACTION_JOURNAL = "CREATE TABLE IF NOT EXISTS `action_journal` (`actionId` TEXT NOT NULL, `taskId` TEXT NOT NULL, `revision` INTEGER NOT NULL, `tool` TEXT NOT NULL, `effectFingerprint` TEXT NOT NULL, `state` TEXT NOT NULL, `beforeSnapshotId` TEXT, `afterSnapshotId` TEXT, `outcomeDetail` TEXT, `createdAtUtc` INTEGER NOT NULL, `updatedAtUtc` INTEGER NOT NULL, PRIMARY KEY(`actionId`))"
        private const val JOURNAL_TASK_INDEX = "CREATE INDEX IF NOT EXISTS `index_action_journal_taskId` ON `action_journal` (`taskId`)"
        private const val JOURNAL_STATE_INDEX = "CREATE INDEX IF NOT EXISTS `index_action_journal_state` ON `action_journal` (`state`)"
    }
}
