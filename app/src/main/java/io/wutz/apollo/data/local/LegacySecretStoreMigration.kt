package io.wutz.apollo.data.local

import java.io.IOException

/**
 * One-time, read-back-verified migration from a legacy `EncryptedSharedPreferences` file into a
 * [SecretStore].
 *
 * The legacy file is deleted ONLY after the migrated entries and completion marker are read back
 * directly from disk and match every supported value exactly.
 */
object LegacySecretStoreMigration {
    const val MARKER_KEY = "__secret_store_migrated_v1"

    enum class Result {
        ALREADY_MIGRATED,
        NO_LEGACY_FILE,
        MIGRATED,
    }

    suspend fun migrateIfNeeded(
        storeName: String,
        target: SecretStore,
        legacySource: LegacySecretSource,
        readBack: suspend () -> Map<String, Any>,
    ): Result {
        if (target.getBoolean(MARKER_KEY, false)) {
            if (legacySource.exists(storeName)) {
                legacySource.delete(storeName)
            }
            return Result.ALREADY_MIGRATED
        }
        if (!legacySource.exists(storeName)) {
            return Result.NO_LEGACY_FILE
        }

        val entries = legacySource.readAll(storeName)
        val expected = mutableMapOf<String, Any>(MARKER_KEY to true)
        val editor = target.edit()
        entries.forEach { (key, value) ->
            if (key == MARKER_KEY || value == null) return@forEach
            when (value) {
                is String -> {
                    editor.putString(key, value)
                    expected[key] = value
                }

                is Boolean -> {
                    editor.putBoolean(key, value)
                    expected[key] = value
                }

                is Int -> {
                    editor.putInt(key, value)
                    expected[key] = value
                }
            }
        }
        editor.putBoolean(MARKER_KEY, true)
        if (!editor.commit()) {
            throw IOException("Could not commit migrated secret store: $storeName")
        }

        val persisted = readBack()
        expected.forEach { (key, expectedValue) ->
            if (persisted[key] != expectedValue) {
                throw IOException("Secret store migration verification failed for $storeName (key mismatch)")
            }
        }

        legacySource.delete(storeName)
        return Result.MIGRATED
    }
}
