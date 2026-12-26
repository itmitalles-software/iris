package io.wutz.apollo.data.local

import android.util.Log
import net.zetetic.database.sqlcipher.SQLiteDatabase
import java.io.File
import java.io.IOException
import java.security.SecureRandom
import java.util.Base64

/**
 * Manages the SQLCipher database key as a raw 256-bit key (`x'<64 lowercase hex>'`, 67 ASCII bytes)
 * so SQLCipher skips PBKDF2 key derivation on every connection open, and migrates existing
 * passphrase-keyed databases via a crash-safe backup + `PRAGMA rekey` + verification flow.
 */
object SqlCipherKeyMigrator {
    private const val TAG = "SqlCipherKeyMigrator"
    const val KEY_DB_PASSWORD = "db_password"
    const val KEY_DB_KEY_FORMAT = "db_key_format"
    const val FORMAT_RAW_HEX_V1 = "raw_hex_v1"
    const val KEY_BYTES_LENGTH = 32
    const val RAW_KEY_ASCII_LENGTH = 67
    private const val BACKUP_SUFFIX = ".rekey.bak"
    private val HEX_CHARS = "0123456789abcdef".toCharArray()

    interface SqlCipherRekeyBackend {
        fun canOpen(
            dbFile: File,
            key: ByteArray,
        ): Boolean

        fun rekeyToRawHex(
            dbFile: File,
            legacyPassphrase: ByteArray,
            rawKey: ByteArray,
        )
    }

    object AndroidSqlCipherRekeyBackend : SqlCipherRekeyBackend {
        override fun canOpen(
            dbFile: File,
            key: ByteArray,
        ): Boolean {
            System.loadLibrary("sqlcipher")
            var db: SQLiteDatabase? = null
            return try {
                db =
                    SQLiteDatabase.openDatabase(
                        dbFile.absolutePath,
                        key,
                        null,
                        SQLiteDatabase.OPEN_READONLY,
                        null,
                        null,
                    )
                db.rawQuery("SELECT count(*) FROM sqlite_master", emptyArray<String>()).use { cursor ->
                    cursor.moveToFirst()
                }
            } catch (_: Exception) {
                false
            } finally {
                runCatching { db?.close() }
            }
        }

        override fun rekeyToRawHex(
            dbFile: File,
            legacyPassphrase: ByteArray,
            rawKey: ByteArray,
        ) {
            System.loadLibrary("sqlcipher")
            val rawLiteral = rawKey.toString(Charsets.US_ASCII)
            require(rawKey.size == RAW_KEY_ASCII_LENGTH && rawLiteral.startsWith("x'") && rawLiteral.endsWith("'")) {
                "Invalid raw SQLCipher key format"
            }
            var db: SQLiteDatabase? = null
            try {
                db =
                    SQLiteDatabase.openDatabase(
                        dbFile.absolutePath,
                        legacyPassphrase,
                        null,
                        SQLiteDatabase.OPEN_READWRITE,
                        null,
                        null,
                    )
                db.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", emptyArray<String>()).use { cursor ->
                    cursor.moveToFirst()
                }
                db.rawExecSQL("PRAGMA rekey = \"$rawLiteral\";")
            } finally {
                runCatching { db?.close() }
            }
            if (!canOpen(dbFile, rawKey)) {
                throw IOException("SQLCipher raw-key verification failed after PRAGMA rekey")
            }
        }
    }

    /** Encodes a 32-byte key as the 67-byte ASCII raw SQLCipher key literal `x'<64 hex>'`. */
    fun toRawHexKey(keyBytes: ByteArray): ByteArray {
        require(keyBytes.size == KEY_BYTES_LENGTH) { "Expected $KEY_BYTES_LENGTH-byte SQLCipher key" }
        val out = ByteArray(RAW_KEY_ASCII_LENGTH)
        out[0] = 'x'.code.toByte()
        out[1] = '\''.code.toByte()
        var idx = 2
        for (b in keyBytes) {
            val v = b.toInt() and 0xFF
            out[idx++] = HEX_CHARS[v ushr 4].code.toByte()
            out[idx++] = HEX_CHARS[v and 0x0F].code.toByte()
        }
        out[idx] = '\''.code.toByte()
        return out
    }

    /**
     * Loads or creates the persisted 32-byte secret key material. Never caches an uncommitted key.
     */
    fun getOrCreateKeyMaterial(
        store: SecretStore,
        random: SecureRandom = SecureRandom(),
    ): ByteArray {
        val stored = store.getString(KEY_DB_PASSWORD, null)
        if (stored != null) {
            return Base64.getDecoder().decode(stored)
        }
        val bytes = ByteArray(KEY_BYTES_LENGTH)
        random.nextBytes(bytes)
        val encoded = Base64.getEncoder().encodeToString(bytes)
        val committed =
            store
                .edit()
                .putString(KEY_DB_PASSWORD, encoded)
                .putString(KEY_DB_KEY_FORMAT, FORMAT_RAW_HEX_V1)
                .commit()
        if (!committed) {
            bytes.fill(0)
            error("Unable to persist database key")
        }
        return bytes
    }

    /**
     * Returns the SQLCipher key bytes to open [dbFile]:
     * - 67-byte ASCII raw key for fresh installs and already-migrated databases.
     * - Legacy 32-byte passphrase bytes only as a safe fallback if `PRAGMA rekey` failed and the
     *   backup was restored intact.
     */
    fun resolveDatabaseKey(
        store: SecretStore,
        dbFile: File,
        isPlaintextDatabase: (File) -> Boolean = HermesDatabase::isPlaintextSqliteDatabase,
        backend: SqlCipherRekeyBackend = AndroidSqlCipherRekeyBackend,
        random: SecureRandom = SecureRandom(),
    ): ByteArray {
        val keyMaterial = getOrCreateKeyMaterial(store, random)
        val rawKey = toRawHexKey(keyMaterial)
        val format = store.getString(KEY_DB_KEY_FORMAT, null)
        val backupFile = backupFileFor(dbFile)

        if (format == FORMAT_RAW_HEX_V1) {
            if (backupFile.exists()) deleteWithSidecars(backupFile)
            keyMaterial.fill(0)
            return rawKey
        }

        // Fresh install or plaintext v1 DB about to be deleted by HermesDatabase.
        if (!dbFile.exists() || isPlaintextDatabase(dbFile)) {
            check(store.edit().putString(KEY_DB_KEY_FORMAT, FORMAT_RAW_HEX_V1).commit()) {
                "Unable to persist database key format"
            }
            if (backupFile.exists()) deleteWithSidecars(backupFile)
            keyMaterial.fill(0)
            return rawKey
        }

        // Recover any backup left behind by a crash during a previous migration.
        if (backupFile.exists()) {
            if (backend.canOpen(dbFile, rawKey)) {
                check(store.edit().putString(KEY_DB_KEY_FORMAT, FORMAT_RAW_HEX_V1).commit()) {
                    "Unable to persist database key format after crash recovery"
                }
                deleteWithSidecars(backupFile)
                keyMaterial.fill(0)
                return rawKey
            }
            if (!backend.canOpen(dbFile, keyMaterial)) {
                restoreWithSidecars(backupFile, dbFile)
            }
            deleteWithSidecars(backupFile)
        }

        var backupCreated = false
        return try {
            copyWithSidecars(dbFile, backupFile)
            backupCreated = true
            backend.rekeyToRawHex(dbFile, keyMaterial, rawKey)
            check(store.edit().putString(KEY_DB_KEY_FORMAT, FORMAT_RAW_HEX_V1).commit()) {
                "Unable to commit raw SQLCipher key format marker"
            }
            deleteWithSidecars(backupFile)
            keyMaterial.fill(0)
            rawKey
        } catch (e: Exception) {
            if (backupCreated) {
                val restored =
                    runCatching { restoreWithSidecars(backupFile, dbFile) }
                        .onFailure { restoreErr ->
                            rawKey.fill(0)
                            keyMaterial.fill(0)
                            throw IOException("Failed to restore SQLCipher backup after rekey error", restoreErr)
                        }.isSuccess
                if (restored) deleteWithSidecars(backupFile)
            }
            runCatching {
                Log.w(TAG, "SQLCipher raw-key migration deferred (${e.javaClass.simpleName}); using legacy passphrase")
            }
            rawKey.fill(0)
            keyMaterial
        }
    }

    internal fun backupFileFor(dbFile: File): File = File(dbFile.parentFile, "${dbFile.name}$BACKUP_SUFFIX")

    private fun sidecars(file: File): List<File> =
        listOf(
            File(file.parentFile, "${file.name}-wal"),
            File(file.parentFile, "${file.name}-shm"),
        )

    private fun copyWithSidecars(
        src: File,
        dst: File,
    ) {
        deleteWithSidecars(dst)
        src.copyTo(dst, overwrite = true)
        val srcSidecars = sidecars(src)
        val dstSidecars = sidecars(dst)
        srcSidecars.indices.forEach { i ->
            if (srcSidecars[i].exists()) {
                srcSidecars[i].copyTo(dstSidecars[i], overwrite = true)
            }
        }
    }

    private fun restoreWithSidecars(
        backup: File,
        target: File,
    ) {
        if (!backup.exists()) return
        deleteWithSidecars(target)
        backup.copyTo(target, overwrite = true)
        val backupSidecars = sidecars(backup)
        val targetSidecars = sidecars(target)
        backupSidecars.indices.forEach { i ->
            if (backupSidecars[i].exists()) {
                backupSidecars[i].copyTo(targetSidecars[i], overwrite = true)
            }
        }
    }

    private fun deleteWithSidecars(file: File) {
        if (file.exists()) file.delete()
        sidecars(file).forEach { if (it.exists()) it.delete() }
    }
}
