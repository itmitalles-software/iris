package io.wutz.apollo.data.local

import android.content.Context
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.execSQL
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import io.mockk.verify
import io.wutz.apollo.ui.chat.fakes.FakeChatMessageDao
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class HermesDatabaseMigrationsTest {
    @Test
    fun migration10to11AddsNullablePlacementWithoutDeletingLegacyHistory() =
        runBlocking {
            val connection = mockk<SQLiteConnection>(relaxed = true)
            HermesDatabase.MIGRATION_10_11.migrate(connection)
            verify(
                exactly = 1,
            ) { connection.execSQL("ALTER TABLE chat_messages ADD COLUMN local_anchor_order INTEGER") }
            verify(exactly = 1) { connection.execSQL("ALTER TABLE chat_messages ADD COLUMN local_predecessor_id TEXT") }
            verify(exactly = 2) { connection.execSQL(any()) }
        }

    @Before
    fun setUp() {
        mockkStatic("androidx.sqlite.SQLite")
    }

    @After
    fun tearDown() {
        unmockkStatic("androidx.sqlite.SQLite")
    }

    @Test
    fun migration2to3_executesIndexCreationOnSQLiteConnection() =
        runBlocking {
            val connection = mockk<SQLiteConnection>(relaxed = true)
            HermesDatabase.MIGRATION_2_3.migrate(connection)
            verify(exactly = 1) {
                connection.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_chat_messages_session_id_timestamp` " +
                        "ON `chat_messages` (`session_id`, `timestamp`)",
                )
            }
        }

    @Test
    fun migration3to4_executesReasoningColumnAdditionOnSQLiteConnection() =
        runBlocking {
            val connection = mockk<SQLiteConnection>(relaxed = true)
            HermesDatabase.MIGRATION_3_4.migrate(connection)
            verify(exactly = 1) {
                connection.execSQL(
                    "ALTER TABLE `chat_messages` ADD COLUMN `reasoning_text` TEXT NOT NULL DEFAULT ''",
                )
            }
        }

    @Test
    fun migration4to5_executesToolCallIdColumnAdditionOnSQLiteConnection() =
        runBlocking {
            val connection = mockk<SQLiteConnection>(relaxed = true)
            HermesDatabase.MIGRATION_4_5.migrate(connection)
            verify(exactly = 1) {
                connection.execSQL(
                    "ALTER TABLE `chat_messages` ADD COLUMN `tool_call_id` TEXT NOT NULL DEFAULT ''",
                )
            }
        }

    @Test
    fun migration5to6_executesDisplayKindColumnAdditionOnSQLiteConnection() =
        runBlocking {
            val connection = mockk<SQLiteConnection>(relaxed = true)
            HermesDatabase.MIGRATION_5_6.migrate(connection)
            verify(exactly = 1) {
                connection.execSQL(
                    "ALTER TABLE `chat_messages` ADD COLUMN `display_kind` TEXT",
                )
            }
        }

    @Test
    fun migration6to7_executesTokenCountAndTpsColumnAdditionOnSQLiteConnection() =
        runBlocking {
            val connection = mockk<SQLiteConnection>(relaxed = true)
            HermesDatabase.MIGRATION_6_7.migrate(connection)
            verify(exactly = 1) {
                connection.execSQL(
                    "ALTER TABLE `chat_messages` ADD COLUMN `token_count` INTEGER",
                )
                connection.execSQL(
                    "ALTER TABLE `chat_messages` ADD COLUMN `tps` REAL",
                )
            }
        }

    @Test
    fun migration7to8_executesCompletionIdColumnAdditionOnSQLiteConnection() =
        runBlocking {
            val connection = mockk<SQLiteConnection>(relaxed = true)
            HermesDatabase.MIGRATION_7_8.migrate(connection)
            verify(exactly = 1) {
                connection.execSQL(
                    "ALTER TABLE `chat_messages` ADD COLUMN `completion_id` TEXT",
                )
            }
        }

    @Test
    fun migration9to10_addsDurableProvenanceWithoutInventingDeliveryState() =
        runBlocking {
            val connection = mockk<SQLiteConnection>(relaxed = true)
            HermesDatabase.MIGRATION_9_10.migrate(connection)
            verify(exactly = 1) {
                connection.execSQL(
                    "ALTER TABLE chat_messages ADD COLUMN message_provenance TEXT NOT NULL DEFAULT 'UNKNOWN'",
                )
            }
        }

    @Test
    fun migration8to9_addsLocalOrderingColumns() =
        runBlocking {
            val connection = mockk<SQLiteConnection>(relaxed = true)
            HermesDatabase.MIGRATION_8_9.migrate(connection)
            verify(atLeast = 1) { connection.execSQL(any()) }
        }

    @Test
    fun isPlaintextSqliteDatabase_onlyMatchesExactSqliteHeader() {
        val plaintext =
            kotlin.io.path
                .createTempFile("plain", ".db")
                .toFile()
        val encrypted =
            kotlin.io.path
                .createTempFile("cipher", ".db")
                .toFile()
        val shortFile =
            kotlin.io.path
                .createTempFile("short", ".db")
                .toFile()
        val missing = java.io.File(plaintext.parentFile, "does-not-exist-${System.nanoTime()}.db")
        try {
            plaintext.writeBytes("SQLite format 3\u0000extra".toByteArray())
            encrypted.writeBytes(ByteArray(32) { (it + 1).toByte() })
            shortFile.writeBytes("SQLite".toByteArray())

            org.junit.Assert.assertTrue(HermesDatabase.isPlaintextSqliteDatabase(plaintext))
            org.junit.Assert.assertFalse(HermesDatabase.isPlaintextSqliteDatabase(encrypted))
            org.junit.Assert.assertFalse(HermesDatabase.isPlaintextSqliteDatabase(shortFile))
            org.junit.Assert.assertFalse(HermesDatabase.isPlaintextSqliteDatabase(missing))
        } finally {
            plaintext.delete()
            encrypted.delete()
            shortFile.delete()
        }
    }

    @Test
    fun clearAllMessages_deletesEveryCachedMessageOfTheOpenDatabase() =
        runBlocking {
            val dao = FakeChatMessageDao()
            dao.upsertAll(
                listOf(
                    ChatMessageEntity(id = "m1", sessionId = "s1", role = "user", content = "a", timestamp = 1L),
                    ChatMessageEntity(id = "m2", sessionId = "s2", role = "assistant", content = "b", timestamp = 2L),
                ),
            )
            val db = mockk<HermesDatabase>()
            every { db.chatMessageDao() } returns dao
            val context = mockk<Context>(relaxed = true)
            HermesDatabase.setForTest(db)
            try {
                HermesDatabase.clearAllMessages(context)
            } finally {
                HermesDatabase.setForTest(null)
            }

            assertTrue(dao.getMessagesForSession("s1").isEmpty())
            assertTrue(dao.getMessagesForSession("s2").isEmpty())
        }

    @Test
    fun clearAllMessages_withoutDatabaseDoesNotCreateOne() =
        runBlocking {
            val missing = java.io.File(System.getProperty("java.io.tmpdir"), "no-db-${System.nanoTime()}.db")
            val context = mockk<Context>()
            every { context.getDatabasePath(any()) } returns missing
            HermesDatabase.setForTest(null)

            HermesDatabase.clearAllMessages(context)

            org.junit.Assert.assertFalse(missing.exists())
        }
}
