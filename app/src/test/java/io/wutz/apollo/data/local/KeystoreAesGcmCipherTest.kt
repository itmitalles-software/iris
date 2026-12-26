package io.wutz.apollo.data.local

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Test
import javax.crypto.AEADBadTagException
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

class KeystoreAesGcmCipherTest {
    private class FakeKeyProvider(
        var key: SecretKey? = null,
    ) : KeystoreAesGcmCipher.KeyProvider {
        var createCalls = 0

        override fun getExistingKey(): SecretKey? = key

        override fun getOrCreateKey(): SecretKey =
            key ?: run {
                createCalls++
                val gen = KeyGenerator.getInstance("AES").apply { init(256) }
                gen.generateKey().also { key = it }
            }
    }

    @Test
    fun roundTripUsesFreshIvPerEncryptionAndBindsAad() {
        val provider = FakeKeyProvider()
        val cipher = KeystoreAesGcmCipher(provider)
        val aad = "hermes_secure_prefs".toByteArray(Charsets.UTF_8)
        val plaintext = """{"strings":{"token_default":"secret"}}""".toByteArray(Charsets.UTF_8)

        val first = cipher.encrypt(plaintext, aad)
        val second = cipher.encrypt(plaintext, aad)

        assertFalse(first.contentEquals(second))
        assertArrayEquals(plaintext, cipher.decrypt(first, aad))
        assertArrayEquals(plaintext, cipher.decrypt(second, aad))
        assertThrows(AEADBadTagException::class.java) {
            cipher.decrypt(first, "hermes_secure_cookies".toByteArray(Charsets.UTF_8))
        }
    }

    @Test
    fun decryptWithoutExistingKeyThrowsMissingKeystoreKeyExceptionWithoutCreatingOne() {
        val writerProvider = FakeKeyProvider()
        val ciphertext =
            KeystoreAesGcmCipher(writerProvider).encrypt(
                "secret".toByteArray(Charsets.UTF_8),
                "store".toByteArray(Charsets.UTF_8),
            )
        val missingProvider = FakeKeyProvider(key = null)
        val reader = KeystoreAesGcmCipher(missingProvider)

        assertThrows(MissingKeystoreKeyException::class.java) {
            reader.decrypt(ciphertext, "store".toByteArray(Charsets.UTF_8))
        }
        assertFalse(missingProvider.createCalls > 0)
    }

    @Test
    fun truncatedOrWrongVersionPayloadThrowsAeadBadTagException() {
        val cipher = KeystoreAesGcmCipher(FakeKeyProvider())
        val aad = "store".toByteArray(Charsets.UTF_8)
        assertThrows(AEADBadTagException::class.java) { cipher.decrypt(byteArrayOf(0x01, 0x02), aad) }
        val wrongVersion = ByteArray(40) { 0x02 }
        assertThrows(AEADBadTagException::class.java) { cipher.decrypt(wrongVersion, aad) }
    }
}
