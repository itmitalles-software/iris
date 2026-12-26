package io.wutz.apollo.data.local

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKeys
import java.io.File

/**
 * Read-only migration source abstraction for legacy `EncryptedSharedPreferences` XML files.
 */
interface LegacySecretSource {
    fun exists(name: String): Boolean

    fun readAll(name: String): Map<String, Any?>

    fun delete(name: String): Boolean
}

/**
 * Isolated legacy `security-crypto` reader.
 *
 * This is intentionally the ONLY production file importing [EncryptedSharedPreferences] and
 * [MasterKeys]. It checks whether `shared_prefs/<name>.xml` exists before touching the deprecated
 * library, so fresh installs and already-migrated devices never invoke `security-crypto` or create
 * its master key.
 */
object LegacyEncryptedPrefsReader {
    fun prefsFile(
        context: Context,
        name: String,
    ): File {
        val dataDir =
            runCatching { context.applicationContext.applicationInfo?.dataDir }.getOrNull()
                ?: context.applicationContext.filesDir.parentFile
                    ?.absolutePath
                ?: context.applicationContext.filesDir.absolutePath
        return File(File(dataDir, "shared_prefs"), "$name.xml")
    }

    fun exists(
        context: Context,
        name: String,
    ): Boolean = prefsFile(context, name).exists()

    @Suppress("DEPRECATION")
    fun openIfExists(
        context: Context,
        name: String,
    ): SharedPreferences? {
        if (!exists(context, name)) return null
        val masterKey = MasterKeys.getOrCreate(MasterKeys.AES256_GCM_SPEC)
        return EncryptedSharedPreferences.create(
            name,
            masterKey,
            context.applicationContext,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
        )
    }

    fun delete(
        context: Context,
        name: String,
    ): Boolean {
        val deletedByFramework =
            runCatching {
                context.applicationContext.deleteSharedPreferences(
                    name,
                )
            }.getOrDefault(false)
        val file = prefsFile(context, name)
        val backupFile = File(file.parentFile, "${file.name}.bak")
        val fileGone = !file.exists() || file.delete()
        val backupGone = !backupFile.exists() || backupFile.delete()
        return (deletedByFramework || fileGone) && backupGone
    }
}

class AndroidLegacySecretSource(
    private val context: Context,
) : LegacySecretSource {
    override fun exists(name: String): Boolean = LegacyEncryptedPrefsReader.exists(context, name)

    override fun readAll(name: String): Map<String, Any?> {
        val prefs = LegacyEncryptedPrefsReader.openIfExists(context, name) ?: return emptyMap()
        return prefs.all.toMap()
    }

    override fun delete(name: String): Boolean = LegacyEncryptedPrefsReader.delete(context, name)
}
