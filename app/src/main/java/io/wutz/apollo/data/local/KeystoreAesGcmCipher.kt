package io.wutz.apollo.data.local

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * AES-256-GCM cipher backed by an Android Keystore key (with an injectable [KeyProvider] for JVM
 * unit tests).
 *
 * Wire format: `[VERSION (0x01)] || [12-byte GCM IV] || [ciphertext + 16-byte GCM tag]`.
 *
 * [decrypt] never creates a new key when the alias is absent; it throws
 * [MissingKeystoreKeyException] so [CredentialRecovery] can detect restored data whose key never
 * left the old device.
 */
class KeystoreAesGcmCipher(
    private val keyProvider: KeyProvider = AndroidKeystoreKeyProvider(DEFAULT_KEY_ALIAS),
) : SecretCipher {
    interface KeyProvider {
        fun getExistingKey(): SecretKey?

        fun getOrCreateKey(): SecretKey
    }

    override fun encrypt(
        plaintext: ByteArray,
        associatedData: ByteArray,
    ): ByteArray {
        val key = keyProvider.getOrCreateKey()
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key)
        if (associatedData.isNotEmpty()) {
            cipher.updateAAD(associatedData)
        }
        val iv = cipher.iv
        require(iv.size == IV_SIZE_BYTES) { "Unexpected GCM IV length: ${iv.size}" }
        val sealed = cipher.doFinal(plaintext)
        return ByteArray(1 + IV_SIZE_BYTES + sealed.size).apply {
            this[0] = FORMAT_VERSION
            iv.copyInto(this, destinationOffset = 1)
            sealed.copyInto(this, destinationOffset = 1 + IV_SIZE_BYTES)
        }
    }

    override fun decrypt(
        ciphertext: ByteArray,
        associatedData: ByteArray,
    ): ByteArray {
        if (ciphertext.size < MIN_CIPHERTEXT_BYTES) {
            throw AEADBadTagException("Secret store payload is truncated")
        }
        if (ciphertext[0] != FORMAT_VERSION) {
            throw AEADBadTagException("Unsupported secret store format version")
        }
        val key =
            keyProvider.getExistingKey()
                ?: throw MissingKeystoreKeyException("Keystore key missing for encrypted secret store")
        val iv = ciphertext.copyOfRange(1, 1 + IV_SIZE_BYTES)
        val body = ciphertext.copyOfRange(1 + IV_SIZE_BYTES, ciphertext.size)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, iv))
        if (associatedData.isNotEmpty()) {
            cipher.updateAAD(associatedData)
        }
        return cipher.doFinal(body)
    }

    class AndroidKeystoreKeyProvider(
        private val alias: String,
    ) : KeyProvider {
        override fun getExistingKey(): SecretKey? {
            val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            return keyStore.getKey(alias, null) as? SecretKey
        }

        override fun getOrCreateKey(): SecretKey {
            getExistingKey()?.let { return it }
            synchronized(AndroidKeystoreKeyProvider::class.java) {
                getExistingKey()?.let { return it }
                val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
                val spec =
                    KeyGenParameterSpec
                        .Builder(
                            alias,
                            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
                        ).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                        .setKeySize(KEY_SIZE_BITS)
                        .build()
                generator.init(spec)
                return generator.generateKey()
            }
        }
    }

    companion object {
        const val DEFAULT_KEY_ALIAS = "io.wutz.apollo.secret_store.v1"
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val KEY_SIZE_BITS = 256
        private const val TAG_BITS = 128
        private const val TAG_BYTES = TAG_BITS / 8
        private const val IV_SIZE_BYTES = 12
        private const val FORMAT_VERSION: Byte = 0x01
        private const val MIN_CIPHERTEXT_BYTES = 1 + IV_SIZE_BYTES + TAG_BYTES
    }
}
