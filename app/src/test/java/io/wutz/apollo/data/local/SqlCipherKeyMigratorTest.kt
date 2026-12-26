package io.wutz.apollo.data.local

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.util.Base64

class SqlCipherKeyMigratorTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private class MapSecretStore(
        initial: Map<String, String> = emptyMap(),
    ) : SecretStore {
        val values = initial.toMutableMap<String, Any>()

        override fun getString(
            key: String,
            defaultValue: String?,
        ): String? = values[key] as? String ?: defaultValue

        override fun getBoolean(
            key: String,
            defaultValue: Boolean,
        ): Boolean = values[key] as? Boolean ?: defaultValue

        override fun getInt(
            key: String,
            defaultValue: Int,
        ): Int = values[key] as? Int ?: defaultValue

        override fun contains(key: String): Boolean = key in values

        override fun all(): Map<String, Any> = values.toMap()

        override fun edit(): SecretStoreEditor =
            object : SecretStoreEditor {
                private val updates = mutableMapOf<String, Any?>()

                override fun putString(
                    key: String,
                    value: String?,
                ) = apply { updates[key] = value }

                override fun putBoolean(
                    key: String,
                    value: Boolean,
                ) = apply { updates[key] = value }

                override fun putInt(
                    key: String,
                    value: Int,
                ) = apply { updates[key] = value }

                override fun remove(key: String) = apply { updates[key] = null }

                override fun clear() = apply { values.clear() }

                override fun apply() {
                    updates.forEach { (k, v) -> if (v == null) values.remove(k) else values[k] = v }
                }

                override fun commit(): Boolean {
                    apply()
                    return true
                }
            }
    }

    @Test
    fun toRawHexKeyEncodes67AsciiBytesWithLowercaseHex() {
        val raw = ByteArray(32) { it.toByte() }
        val encoded = SqlCipherKeyMigrator.toRawHexKey(raw)
        assertEquals(67, encoded.size)
        val text = encoded.toString(Charsets.US_ASCII)
        assertEquals("x'000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f'", text)
    }

    @Test
    fun freshInstallCommitsRawHexFormatAndReturns67ByteKey() {
        val store = MapSecretStore()
        val dbFile = File(tempFolder.root, "hermes_control.db")

        val key =
            SqlCipherKeyMigrator.resolveDatabaseKey(
                store = store,
                dbFile = dbFile,
                isPlaintextDatabase = { false },
            )

        assertEquals(SqlCipherKeyMigrator.RAW_KEY_ASCII_LENGTH, key.size)
        assertEquals(SqlCipherKeyMigrator.FORMAT_RAW_HEX_V1, store.getString(SqlCipherKeyMigrator.KEY_DB_KEY_FORMAT))
    }

    @Test
    fun existingLegacyDatabaseRekeysVerifiesCommitsMarkerAndDeletesBackup() {
        val keyBytes = ByteArray(32) { (it + 1).toByte() }
        val store =
            MapSecretStore(
                mapOf(SqlCipherKeyMigrator.KEY_DB_PASSWORD to Base64.getEncoder().encodeToString(keyBytes)),
            )
        val dbFile = File(tempFolder.root, "hermes_control.db").apply { writeText("legacy-cipher") }
        val walFile = File(tempFolder.root, "hermes_control.db-wal").apply { writeText("wal") }
        val backupFile = SqlCipherKeyMigrator.backupFileFor(dbFile)
        var rekeySawBackup = false
        val expectedRaw = SqlCipherKeyMigrator.toRawHexKey(keyBytes)

        val result =
            SqlCipherKeyMigrator.resolveDatabaseKey(
                store = store,
                dbFile = dbFile,
                isPlaintextDatabase = { false },
                backend =
                    object : SqlCipherKeyMigrator.SqlCipherRekeyBackend {
                        override fun canOpen(
                            dbFile: File,
                            key: ByteArray,
                        ): Boolean = key.contentEquals(expectedRaw)

                        override fun rekeyToRawHex(
                            dbFile: File,
                            legacyPassphrase: ByteArray,
                            rawKey: ByteArray,
                        ) {
                            rekeySawBackup = backupFile.exists()
                            assertArrayEquals(keyBytes, legacyPassphrase)
                            assertArrayEquals(expectedRaw, rawKey)
                            dbFile.writeText("rekeyed-cipher")
                            walFile.delete()
                        }
                    },
            )

        assertTrue(rekeySawBackup)
        assertArrayEquals(expectedRaw, result)
        assertEquals("rekeyed-cipher", dbFile.readText())
        assertEquals(SqlCipherKeyMigrator.FORMAT_RAW_HEX_V1, store.getString(SqlCipherKeyMigrator.KEY_DB_KEY_FORMAT))
        assertFalse(backupFile.exists())
    }

    @Test
    fun failedRekeyRestoresBackupAndFallsBackToLegacyPassphrase() {
        val keyBytes = ByteArray(32) { (it + 2).toByte() }
        val store =
            MapSecretStore(
                mapOf(SqlCipherKeyMigrator.KEY_DB_PASSWORD to Base64.getEncoder().encodeToString(keyBytes)),
            )
        val dbFile = File(tempFolder.root, "hermes_control.db").apply { writeText("original-legacy") }
        val backupFile = SqlCipherKeyMigrator.backupFileFor(dbFile)

        val result =
            SqlCipherKeyMigrator.resolveDatabaseKey(
                store = store,
                dbFile = dbFile,
                isPlaintextDatabase = { false },
                backend =
                    object : SqlCipherKeyMigrator.SqlCipherRekeyBackend {
                        override fun canOpen(
                            dbFile: File,
                            key: ByteArray,
                        ): Boolean = false

                        override fun rekeyToRawHex(
                            dbFile: File,
                            legacyPassphrase: ByteArray,
                            rawKey: ByteArray,
                        ) {
                            dbFile.writeText("half-written")
                            throw IOException("rekey failed")
                        }
                    },
            )

        assertArrayEquals(keyBytes, result)
        assertEquals("original-legacy", dbFile.readText())
        assertEquals(null, store.getString(SqlCipherKeyMigrator.KEY_DB_KEY_FORMAT))
        assertFalse(backupFile.exists())
    }
}
