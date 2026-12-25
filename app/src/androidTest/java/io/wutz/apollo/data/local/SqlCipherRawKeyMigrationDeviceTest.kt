package io.wutz.apollo.data.local

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import net.zetetic.database.sqlcipher.SQLiteDatabase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.Base64

@RunWith(AndroidJUnit4::class)
class SqlCipherRawKeyMigrationDeviceTest {
    private class MemorySecretStore(
        initial: Map<String, String>,
    ) : SecretStore {
        private val map = initial.toMutableMap<String, Any>()

        override fun getString(
            key: String,
            defaultValue: String?,
        ): String? = map[key] as? String ?: defaultValue

        override fun getBoolean(
            key: String,
            defaultValue: Boolean,
        ): Boolean = map[key] as? Boolean ?: defaultValue

        override fun getInt(
            key: String,
            defaultValue: Int,
        ): Int = map[key] as? Int ?: defaultValue

        override fun contains(key: String): Boolean = key in map

        override fun all(): Map<String, Any> = map.toMap()

        override fun edit(): SecretStoreEditor =
            object : SecretStoreEditor {
                private val ops = mutableMapOf<String, Any?>()

                override fun putString(
                    key: String,
                    value: String?,
                ) = apply { ops[key] = value }

                override fun putBoolean(
                    key: String,
                    value: Boolean,
                ) = apply { ops[key] = value }

                override fun putInt(
                    key: String,
                    value: Int,
                ) = apply { ops[key] = value }

                override fun remove(key: String) = apply { ops[key] = null }

                override fun clear() = apply { map.clear() }

                override fun apply() {
                    ops.forEach { (k, v) -> if (v == null) map.remove(k) else map[k] = v }
                }

                override fun commit(): Boolean {
                    apply()
                    return true
                }
            }
    }

    @Test
    fun migratesLegacyPassphraseDatabaseToRawHexKey() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        System.loadLibrary("sqlcipher")
        val dbFile = File(context.cacheDir, "rekey_migration_test.db")
        if (dbFile.exists()) dbFile.delete()
        val legacyKey = ByteArray(32) { (it + 7).toByte() }
        val store =
            MemorySecretStore(
                mapOf(SqlCipherKeyMigrator.KEY_DB_PASSWORD to Base64.getEncoder().encodeToString(legacyKey)),
            )

        try {
            val legacyDb =
                SQLiteDatabase.openDatabase(
                    dbFile.absolutePath,
                    legacyKey,
                    null,
                    SQLiteDatabase.OPEN_READWRITE or SQLiteDatabase.CREATE_IF_NECESSARY,
                    null,
                    null,
                )
            legacyDb.execSQL("CREATE TABLE items (id INTEGER PRIMARY KEY, value TEXT NOT NULL)")
            legacyDb.execSQL("INSERT INTO items (id, value) VALUES (1, 'preserved')")
            legacyDb.close()

            val activeKey = SqlCipherKeyMigrator.resolveDatabaseKey(store, dbFile)
            assertEquals(SqlCipherKeyMigrator.RAW_KEY_ASCII_LENGTH, activeKey.size)
            assertEquals(
                SqlCipherKeyMigrator.FORMAT_RAW_HEX_V1,
                store.getString(SqlCipherKeyMigrator.KEY_DB_KEY_FORMAT),
            )

            val reopened =
                SQLiteDatabase.openDatabase(
                    dbFile.absolutePath,
                    activeKey,
                    null,
                    SQLiteDatabase.OPEN_READONLY,
                    null,
                    null,
                )
            try {
                reopened.rawQuery("SELECT value FROM items WHERE id = 1", emptyArray<String>()).use { cursor ->
                    assertTrue(cursor.moveToFirst())
                    assertEquals("preserved", cursor.getString(0))
                }
            } finally {
                reopened.close()
            }

            assertFalse(SqlCipherKeyMigrator.AndroidSqlCipherRekeyBackend.canOpen(dbFile, legacyKey))
        } finally {
            dbFile.delete()
            File(dbFile.parentFile, "${dbFile.name}-wal").delete()
            File(dbFile.parentFile, "${dbFile.name}-shm").delete()
            SqlCipherKeyMigrator.backupFileFor(dbFile).delete()
        }
    }
}
