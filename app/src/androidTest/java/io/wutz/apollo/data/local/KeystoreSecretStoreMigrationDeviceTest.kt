package io.wutz.apollo.data.local

import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKeys
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.KeyStore
import java.util.UUID
import javax.crypto.AEADBadTagException

@RunWith(AndroidJUnit4::class)
class KeystoreSecretStoreMigrationDeviceTest {
    private fun androidKeyStore(): KeyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }

    private fun deleteAliasQuietly(alias: String) {
        runCatching {
            val ks = androidKeyStore()
            if (ks.containsAlias(alias)) ks.deleteEntry(alias)
        }
    }

    private suspend fun closeScope(scope: CoroutineScope) {
        scope.coroutineContext[Job]?.cancelAndJoin()
    }

    private fun newScope(): CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private inline fun <reified T : Throwable> findInCauseChain(error: Throwable): T? {
        var current: Throwable? = error
        var depth = 0
        while (current != null && depth < 8) {
            if (current is T) return current
            current = current.cause?.takeIf { it !== current }
            depth++
        }
        return null
    }

    @Test
    fun encryptsAndRoundTripsWithRealAndroidKeystore() {
        runBlocking {
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val alias = "io.wutz.apollo.secret_store.device_test.${UUID.randomUUID()}"
            val storeName = "device_roundtrip_${UUID.randomUUID()}"
            val file = File(context.cacheDir, "$storeName.enc")
            val cipher = KeystoreAesGcmCipher(KeystoreAesGcmCipher.AndroidKeystoreKeyProvider(alias))
            val secretToken = "sk-device-secret-${UUID.randomUUID()}"
            val scope1 = newScope()
            var scope2: CoroutineScope? = null
            var scope3: CoroutineScope? = null

            try {
                val store1 =
                    EncryptedDataStoreSecretStore.open(
                        file = file,
                        storeName = storeName,
                        cipher = cipher,
                        scope = scope1,
                    )
                assertTrue(
                    store1
                        .edit()
                        .putString("token", secretToken)
                        .putBoolean("enabled", true)
                        .putInt("retries", 7)
                        .commit(),
                )
                assertTrue(file.exists())
                val rawText = file.readBytes().toString(Charsets.ISO_8859_1)
                assertFalse("Ciphertext must not contain plaintext secret", rawText.contains(secretToken))
                closeScope(scope1)

                val reopenedScope = newScope().also { scope2 = it }
                val store2 =
                    EncryptedDataStoreSecretStore.open(
                        file = file,
                        storeName = storeName,
                        cipher = cipher,
                        scope = reopenedScope,
                    )
                assertEquals(secretToken, store2.getString("token"))
                assertTrue(store2.getBoolean("enabled", false))
                assertEquals(7, store2.getInt("retries", -1))
                closeScope(reopenedScope)

                val wrongAadScope = newScope().also { scope3 = it }
                try {
                    EncryptedDataStoreSecretStore.open(
                        file = file,
                        storeName = "${storeName}_wrong_aad",
                        cipher = cipher,
                        scope = wrongAadScope,
                    )
                    fail("Expected AEADBadTagException when opening encrypted store with mismatched AAD")
                } catch (e: Throwable) {
                    assertNotNull(
                        "Expected AEADBadTagException in cause chain, got $e",
                        findInCauseChain<AEADBadTagException>(e),
                    )
                    assertEquals(CredentialFailureKind.TAG_MISMATCH, e.credentialFailureKind())
                }
            } finally {
                closeScope(scope1)
                scope2?.let { closeScope(it) }
                scope3?.let { closeScope(it) }
                file.delete()
                deleteAliasQuietly(alias)
            }
        }
    }

    @Suppress("DEPRECATION")
    @Test
    fun migratesRealLegacyEncryptedSharedPreferencesAndDeletesLegacyFile() {
        runBlocking {
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val alias = "io.wutz.apollo.secret_store.device_test.${UUID.randomUUID()}"
            val storeName = "device_migration_test_${UUID.randomUUID().toString().replace("-", "")}"
            val cipher = KeystoreAesGcmCipher(KeystoreAesGcmCipher.AndroidKeystoreKeyProvider(alias))
            val token = "legacy-token-${UUID.randomUUID()}"
            val encFile = EncryptedDataStoreSecretStore.storeFile(context, storeName)
            val scope1 = newScope()
            var scope2: CoroutineScope? = null

            try {
                val masterKey = MasterKeys.getOrCreate(MasterKeys.AES256_GCM_SPEC)
                val legacyPrefs =
                    EncryptedSharedPreferences.create(
                        storeName,
                        masterKey,
                        context.applicationContext,
                        EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                        EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
                    )
                assertTrue(
                    legacyPrefs
                        .edit()
                        .putString("api_key", token)
                        .putBoolean("remember", true)
                        .putInt("port", 8443)
                        .commit(),
                )
                assertTrue(LegacyEncryptedPrefsReader.exists(context, storeName))

                val migrated =
                    EncryptedDataStoreSecretStore.openWithLegacyMigration(
                        context = context,
                        storeName = storeName,
                        scope = scope1,
                        cipher = cipher,
                    )
                assertEquals(token, migrated.getString("api_key"))
                assertTrue(migrated.getBoolean("remember", false))
                assertEquals(8443, migrated.getInt("port", -1))
                assertTrue(migrated.getBoolean(LegacySecretStoreMigration.MARKER_KEY, false))

                val readBack = migrated.readBackFromDisk().asMap()
                assertEquals(token, readBack["api_key"])
                assertEquals(true, readBack["remember"])
                assertEquals(8443, readBack["port"])
                assertEquals(true, readBack[LegacySecretStoreMigration.MARKER_KEY])
                assertFalse(
                    "Legacy XML file should be removed after verified migration",
                    LegacyEncryptedPrefsReader.exists(context, storeName),
                )
                closeScope(scope1)

                val reopenedScope = newScope().also { scope2 = it }
                val reopened =
                    EncryptedDataStoreSecretStore.openWithLegacyMigration(
                        context = context,
                        storeName = storeName,
                        scope = reopenedScope,
                        cipher = cipher,
                    )
                assertEquals(token, reopened.getString("api_key"))
                assertTrue(reopened.getBoolean("remember", false))
                assertEquals(8443, reopened.getInt("port", -1))
                assertTrue(reopened.getBoolean(LegacySecretStoreMigration.MARKER_KEY, false))
            } finally {
                closeScope(scope1)
                scope2?.let { closeScope(it) }
                LegacyEncryptedPrefsReader.delete(context, storeName)
                encFile.delete()
                deleteAliasQuietly(alias)
            }
        }
    }

    @Test
    fun missingKeystoreAliasThrowsMissingKeystoreKeyExceptionWithoutRecreatingKey() {
        runBlocking {
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val alias = "io.wutz.apollo.secret_store.device_test.${UUID.randomUUID()}"
            val storeName = "device_missing_key_${UUID.randomUUID()}"
            val file = File(context.cacheDir, "$storeName.enc")
            val cipher = KeystoreAesGcmCipher(KeystoreAesGcmCipher.AndroidKeystoreKeyProvider(alias))
            val scope1 = newScope()
            var scope2: CoroutineScope? = null

            try {
                val store1 =
                    EncryptedDataStoreSecretStore.open(
                        file = file,
                        storeName = storeName,
                        cipher = cipher,
                        scope = scope1,
                    )
                assertTrue(store1.edit().putString("token", "persisted-value").commit())
                closeScope(scope1)

                val ks = androidKeyStore()
                assertTrue(ks.containsAlias(alias))
                ks.deleteEntry(alias)
                assertFalse(ks.containsAlias(alias))

                val reopenScope = newScope().also { scope2 = it }
                try {
                    EncryptedDataStoreSecretStore.open(
                        file = file,
                        storeName = storeName,
                        cipher = cipher,
                        scope = reopenScope,
                    )
                    fail("Expected MissingKeystoreKeyException when Keystore alias is absent")
                } catch (e: Throwable) {
                    assertNotNull(
                        "Expected MissingKeystoreKeyException in cause chain, got $e",
                        findInCauseChain<MissingKeystoreKeyException>(e),
                    )
                    assertEquals(CredentialFailureKind.TAG_MISMATCH, e.credentialFailureKind())
                    assertFalse(
                        "Decrypt must never recreate a missing Android Keystore alias",
                        androidKeyStore().containsAlias(alias),
                    )
                }
            } finally {
                closeScope(scope1)
                scope2?.let { closeScope(it) }
                file.delete()
                deleteAliasQuietly(alias)
            }
        }
    }

    companion object {
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
    }
}
