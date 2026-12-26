package io.wutz.apollo.data.local

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class LegacySecretStoreMigrationTest {
    private class FakeSecretStore : SecretStore {
        val data = linkedMapOf<String, Any>()
        var failCommit = false

        override fun getString(
            key: String,
            defaultValue: String?,
        ): String? = data[key] as? String ?: defaultValue

        override fun getBoolean(
            key: String,
            defaultValue: Boolean,
        ): Boolean = data[key] as? Boolean ?: defaultValue

        override fun getInt(
            key: String,
            defaultValue: Int,
        ): Int = data[key] as? Int ?: defaultValue

        override fun contains(key: String): Boolean = key in data

        override fun all(): Map<String, Any> = data.toMap()

        override fun edit(): SecretStoreEditor =
            object : SecretStoreEditor {
                private val pending = linkedMapOf<String, Any?>()
                private val removed = mutableSetOf<String>()
                private var clear = false

                override fun putString(
                    key: String,
                    value: String?,
                ) = apply { pending[key] = value }

                override fun putBoolean(
                    key: String,
                    value: Boolean,
                ) = apply { pending[key] = value }

                override fun putInt(
                    key: String,
                    value: Int,
                ) = apply { pending[key] = value }

                override fun remove(key: String) = apply { removed += key }

                override fun clear() = apply { clear = true }

                override fun apply() {
                    if (clear) data.clear()
                    removed.forEach(data::remove)
                    pending.forEach { (k, v) -> if (v == null) data.remove(k) else data[k] = v }
                }

                override fun commit(): Boolean {
                    if (failCommit) return false
                    apply()
                    return true
                }
            }
    }

    private class FakeLegacySource(
        var present: Boolean,
        val entries: Map<String, Any?> = emptyMap(),
    ) : LegacySecretSource {
        var deleted = false

        override fun exists(name: String): Boolean = present

        override fun readAll(name: String): Map<String, Any?> = entries

        override fun delete(name: String): Boolean {
            deleted = true
            present = false
            return true
        }
    }

    @Test
    fun migratesSupportedEntriesVerifiesReadBackAndDeletesLegacyFile() =
        runBlocking {
            val target = FakeSecretStore()
            val legacy =
                FakeLegacySource(
                    present = true,
                    entries =
                        mapOf(
                            "token_default" to "abc",
                            "migrated_to_datastore" to true,
                            "retry_count" to 3,
                            "ignored_long" to 99L,
                        ),
                )

            val result =
                LegacySecretStoreMigration.migrateIfNeeded(
                    storeName = "hermes_secure_prefs",
                    target = target,
                    legacySource = legacy,
                    readBack = { target.all() },
                )

            assertEquals(LegacySecretStoreMigration.Result.MIGRATED, result)
            assertEquals("abc", target.getString("token_default"))
            assertTrue(target.getBoolean("migrated_to_datastore"))
            assertEquals(3, target.getInt("retry_count"))
            assertTrue(target.getBoolean(LegacySecretStoreMigration.MARKER_KEY))
            assertTrue(legacy.deleted)
        }

    @Test
    fun mismatchOnReadBackKeepsLegacyFileIntact() {
        val target = FakeSecretStore()
        val legacy = FakeLegacySource(present = true, entries = mapOf("token_default" to "abc"))

        assertThrows(IOException::class.java) {
            runBlocking {
                LegacySecretStoreMigration.migrateIfNeeded(
                    storeName = "hermes_secure_prefs",
                    target = target,
                    legacySource = legacy,
                    readBack = { mapOf(LegacySecretStoreMigration.MARKER_KEY to true, "token_default" to "corrupted") },
                )
            }
        }
        assertFalse(legacy.deleted)
        assertTrue(legacy.present)
    }

    @Test
    fun alreadyMigratedSkipsRewriteAndCleansStaleLegacyFile() =
        runBlocking {
            val target = FakeSecretStore()
            target.data[LegacySecretStoreMigration.MARKER_KEY] = true
            target.data["token_default"] = "kept"
            val legacy = FakeLegacySource(present = true, entries = mapOf("token_default" to "old"))

            val result =
                LegacySecretStoreMigration.migrateIfNeeded(
                    storeName = "hermes_secure_prefs",
                    target = target,
                    legacySource = legacy,
                    readBack = { target.all() },
                )

            assertEquals(LegacySecretStoreMigration.Result.ALREADY_MIGRATED, result)
            assertEquals("kept", target.getString("token_default"))
            assertTrue(legacy.deleted)
        }

    @Test
    fun noLegacyFileIsNoOp() =
        runBlocking {
            val target = FakeSecretStore()
            val legacy = FakeLegacySource(present = false)

            val result =
                LegacySecretStoreMigration.migrateIfNeeded(
                    storeName = "hermes_secure_prefs",
                    target = target,
                    legacySource = legacy,
                    readBack = { target.all() },
                )

            assertEquals(LegacySecretStoreMigration.Result.NO_LEGACY_FILE, result)
            assertFalse(legacy.deleted)
        }
}
