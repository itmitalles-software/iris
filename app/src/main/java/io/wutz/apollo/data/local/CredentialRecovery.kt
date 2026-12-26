package io.wutz.apollo.data.local

import android.app.ActivityManager
import android.content.Context
import java.security.GeneralSecurityException
import java.security.ProviderException
import javax.crypto.BadPaddingException

/** What a failed start of [AuthManager] says about the stored credentials. */
enum class CredentialFailureKind {
    /** Not a Keystore or decryption problem (for example a full disk). */
    NONE,

    /** A Keystore or crypto error that can be transient, for example a Keystore that is not ready yet. */
    KEYSTORE,

    /** The stored data fails its authentication check: it was sealed with a key this install does not have. */
    TAG_MISMATCH,
}

/**
 * Why [AuthManager] could not load the stored credentials, and whether the error screen may offer the
 * user a reset.
 *
 * A device transfer or restore can bring the encrypted preferences, cookies and database without the
 * Android Keystore key that sealed them. Opening them then fails on every start, and Retry cannot
 * help. Wiping automatically would also destroy data after a transient Keystore error, so the reset is
 * only ever **offered**, and the user confirms it on the error screen.
 *
 * @property kind what the error says about the stored credentials.
 * @property attempts how many initializations in a row failed in this process.
 */
data class InitializationFailure(
    val kind: CredentialFailureKind,
    val attempts: Int,
) {
    /**
     * A failed authentication check is definitive. Any other Keystore error must have survived a
     * Retry first, so a transient one never leads to an offer.
     */
    val offersReset: Boolean
        get() =
            kind == CredentialFailureKind.TAG_MISMATCH ||
                (kind == CredentialFailureKind.KEYSTORE && attempts >= ATTEMPTS_BEFORE_KEYSTORE_RESET_IS_OFFERED)

    companion object {
        const val ATTEMPTS_BEFORE_KEYSTORE_RESET_IS_OFFERED = 2
    }
}

/** Classifies this error and its causes; see [CredentialFailureKind]. */
fun Throwable.credentialFailureKind(): CredentialFailureKind {
    var kind = CredentialFailureKind.NONE
    var current: Throwable? = this
    var depth = 0
    while (current != null && depth < MAX_CAUSE_DEPTH) {
        val error: Throwable = current
        // AEADBadTagException, the failed GCM authentication of Tink and Keystore, is a BadPaddingException.
        // MissingKeystoreKeyException subclasses BadPaddingException; KeyPermanentlyInvalidatedException means
        // the Keystore key can never decrypt the sealed store again.
        if (error is BadPaddingException ||
            error.javaClass.name == "android.security.keystore.KeyPermanentlyInvalidatedException"
        ) {
            return CredentialFailureKind.TAG_MISMATCH
        }
        if (error is GeneralSecurityException ||
            error is ProviderException ||
            error.javaClass.name == "android.security.KeyStoreException"
        ) {
            kind = CredentialFailureKind.KEYSTORE
        }
        current = error.cause?.takeIf { it !== error }
        depth++
    }
    return kind
}

private const val MAX_CAUSE_DEPTH = 8

/** Erases everything Iris stored on this device. Behind an interface so tests need no device. */
fun interface DataEraser {
    /** Returns false when the system refused; the process is killed when it accepts. */
    fun eraseAll(): Boolean
}

/**
 * Erases the app data like "Clear storage" in the system settings: private files, preferences, the
 * database, cookies and the app's Keystore keys. Android closes the app afterwards and it starts fresh
 * at the next launch. The runtime permissions are reset as well.
 */
class AndroidDataEraser(
    private val context: Context,
) : DataEraser {
    override fun eraseAll(): Boolean =
        runCatching {
            context.getSystemService(ActivityManager::class.java)?.clearApplicationUserData() == true
        }.getOrDefault(false)
}
