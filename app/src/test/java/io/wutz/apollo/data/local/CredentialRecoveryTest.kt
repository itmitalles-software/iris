package io.wutz.apollo.data.local

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.KeyStoreException
import java.security.ProviderException
import java.security.UnrecoverableKeyException
import javax.crypto.AEADBadTagException
import javax.crypto.BadPaddingException

class CredentialRecoveryTest {
    @Test
    fun `a failed authentication tag is a tag mismatch, also inside the library's wrapper`() {
        assertEquals(CredentialFailureKind.TAG_MISMATCH, AEADBadTagException("bad tag").credentialFailureKind())
        assertEquals(CredentialFailureKind.TAG_MISMATCH, BadPaddingException("padding").credentialFailureKind())
        // EncryptedSharedPreferences.create wraps the Tink error like this.
        val wrapped = GeneralSecurityException("decryption failed", AEADBadTagException("tag mismatch"))
        assertEquals(CredentialFailureKind.TAG_MISMATCH, wrapped.credentialFailureKind())
        assertEquals(CredentialFailureKind.TAG_MISMATCH, RuntimeException(IOException(wrapped)).credentialFailureKind())
    }

    @Test
    fun `other keystore and crypto errors are only a keystore failure`() {
        assertEquals(CredentialFailureKind.KEYSTORE, KeyStoreException("not ready").credentialFailureKind())
        assertEquals(CredentialFailureKind.KEYSTORE, UnrecoverableKeyException("key").credentialFailureKind())
        assertEquals(
            CredentialFailureKind.KEYSTORE,
            ProviderException("Keystore operation failed").credentialFailureKind(),
        )
        assertEquals(
            CredentialFailureKind.KEYSTORE,
            IllegalStateException("start failed", GeneralSecurityException("keystore")).credentialFailureKind(),
        )
    }

    @Test
    fun `errors unrelated to the keystore are not credential failures`() {
        assertEquals(CredentialFailureKind.NONE, IllegalStateException("keystore unavailable").credentialFailureKind())
        assertEquals(CredentialFailureKind.NONE, IOException("disk full").credentialFailureKind())
        assertEquals(CredentialFailureKind.NONE, RuntimeException().credentialFailureKind())
    }

    @Test
    fun `a self-referencing or very deep cause chain ends`() {
        val loop =
            object : Exception("loop") {
                override val cause: Throwable get() = this
            }
        assertEquals(CredentialFailureKind.NONE, loop.credentialFailureKind())

        var deep: Throwable = AEADBadTagException("too deep to see")
        repeat(20) { deep = RuntimeException(deep) }
        assertEquals(CredentialFailureKind.NONE, deep.credentialFailureKind())
    }

    @Test
    fun `a tag mismatch offers the reset at once`() {
        assertTrue(InitializationFailure(CredentialFailureKind.TAG_MISMATCH, attempts = 1).offersReset)
    }

    @Test
    fun `a keystore error offers the reset only after a retry failed too`() {
        assertFalse(InitializationFailure(CredentialFailureKind.KEYSTORE, attempts = 1).offersReset)
        assertTrue(InitializationFailure(CredentialFailureKind.KEYSTORE, attempts = 2).offersReset)
    }

    @Test
    fun `an unrelated failure never offers the reset`() {
        assertFalse(InitializationFailure(CredentialFailureKind.NONE, attempts = 1).offersReset)
        assertFalse(InitializationFailure(CredentialFailureKind.NONE, attempts = 5).offersReset)
    }

    @Test
    fun `a missing keystore key is classified as a tag mismatch`() {
        val error = MissingKeystoreKeyException("key missing")
        assertEquals(CredentialFailureKind.TAG_MISMATCH, error.credentialFailureKind())
        assertEquals(CredentialFailureKind.TAG_MISMATCH, RuntimeException(error).credentialFailureKind())
    }
}
