package io.wutz.apollo.data.local

import android.content.SharedPreferences
import kotlinx.serialization.Serializable
import javax.crypto.BadPaddingException

/**
 * Storage contract for small encrypted key-value stores (credentials, custom headers, cookies,
 * composer drafts). Replaces direct [SharedPreferences] / `EncryptedSharedPreferences` usage so
 * callers stay decoupled from the backing cipher and file format.
 */
interface SecretStore {
    fun getString(
        key: String,
        defaultValue: String? = null,
    ): String?

    fun getBoolean(
        key: String,
        defaultValue: Boolean = false,
    ): Boolean

    fun getInt(
        key: String,
        defaultValue: Int = 0,
    ): Int

    fun contains(key: String): Boolean

    fun all(): Map<String, Any>

    fun edit(): SecretStoreEditor
}

interface SecretStoreEditor {
    fun putString(
        key: String,
        value: String?,
    ): SecretStoreEditor

    fun putBoolean(
        key: String,
        value: Boolean,
    ): SecretStoreEditor

    fun putInt(
        key: String,
        value: Int,
    ): SecretStoreEditor

    fun remove(key: String): SecretStoreEditor

    fun clear(): SecretStoreEditor

    /** Updates memory immediately and persists asynchronously in order. */
    fun apply()

    /** Persists durably before returning; returns false if the write failed. */
    fun commit(): Boolean
}

/** AEAD encryption seam used by [EncryptedDataStoreSecretStore]. */
interface SecretCipher {
    fun encrypt(
        plaintext: ByteArray,
        associatedData: ByteArray,
    ): ByteArray

    fun decrypt(
        ciphertext: ByteArray,
        associatedData: ByteArray,
    ): ByteArray
}

/**
 * Thrown when decrypting an existing ciphertext whose Android Keystore key is absent (for example
 * after a device transfer or restore). Subclassing [BadPaddingException] lets [CredentialRecovery]
 * classify it definitively as [CredentialFailureKind.TAG_MISMATCH].
 */
class MissingKeystoreKeyException(
    message: String,
) : BadPaddingException(message)

/** Serializable payload persisted inside each encrypted DataStore secret file. */
@Serializable
data class SecretStorePayload(
    val strings: Map<String, String> = emptyMap(),
    val booleans: Map<String, Boolean> = emptyMap(),
    val ints: Map<String, Int> = emptyMap(),
) {
    fun asMap(): Map<String, Any> =
        buildMap {
            putAll(strings)
            putAll(booleans)
            putAll(ints)
        }
}

/** Read/write adapter so legacy [SharedPreferences] callers and unit tests share [SecretStore]. */
class SharedPreferencesSecretStore(
    private val prefs: SharedPreferences,
) : SecretStore {
    override fun getString(
        key: String,
        defaultValue: String?,
    ): String? = prefs.getString(key, defaultValue)

    override fun getBoolean(
        key: String,
        defaultValue: Boolean,
    ): Boolean = prefs.getBoolean(key, defaultValue)

    override fun getInt(
        key: String,
        defaultValue: Int,
    ): Int = prefs.getInt(key, defaultValue)

    override fun contains(key: String): Boolean = prefs.contains(key)

    override fun all(): Map<String, Any> =
        buildMap {
            prefs.all.forEach { (key, value) ->
                if (value is String || value is Boolean || value is Int) {
                    put(key, value)
                }
            }
        }

    override fun edit(): SecretStoreEditor = Editor(prefs.edit())

    private class Editor(
        private val delegate: SharedPreferences.Editor,
    ) : SecretStoreEditor {
        override fun putString(
            key: String,
            value: String?,
        ): SecretStoreEditor = apply { delegate.putString(key, value) }

        override fun putBoolean(
            key: String,
            value: Boolean,
        ): SecretStoreEditor = apply { delegate.putBoolean(key, value) }

        override fun putInt(
            key: String,
            value: Int,
        ): SecretStoreEditor = apply { delegate.putInt(key, value) }

        override fun remove(key: String): SecretStoreEditor = apply { delegate.remove(key) }

        override fun clear(): SecretStoreEditor = apply { delegate.clear() }

        override fun apply() = delegate.apply()

        override fun commit(): Boolean = delegate.commit()
    }
}
