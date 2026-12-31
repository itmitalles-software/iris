package io.wutz.apollo.data.local

import android.content.Context
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

class EncryptedDataStoreSecretStoreTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private class InMemoryKeyProvider(
        var key: SecretKey? = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey(),
    ) : KeystoreAesGcmCipher.KeyProvider {
        override fun getExistingKey(): SecretKey? = key

        override fun getOrCreateKey(): SecretKey =
            key ?: KeyGenerator
                .getInstance("AES")
                .apply { init(256) }
                .generateKey()
                .also { key = it }
    }

    @Test
    fun commitPersistsEncryptedBytesThatReopenAndDecrypt() =
        runBlocking {
            val file = File(tempFolder.root, "secret_stores/auth.enc")
            val keyProvider = InMemoryKeyProvider()
            val cipher = KeystoreAesGcmCipher(keyProvider)
            val scope1 = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            try {
                val store = EncryptedDataStoreSecretStore.open(file, "auth", cipher, scope1)
                assertTrue(
                    store
                        .edit()
                        .putString("token_default", "super-secret-value")
                        .putBoolean("flag", true)
                        .putInt("count", 42)
                        .commit(),
                )
                assertTrue(file.exists())
                assertFalse(file.readBytes().decodeToString().contains("super-secret-value"))
                val readBack = store.readBackFromDisk()
                assertEquals("super-secret-value", readBack.strings["token_default"])
                assertEquals(true, readBack.booleans["flag"])
                assertEquals(42, readBack.ints["count"])
            } finally {
                scope1.coroutineContext[Job]?.cancelAndJoin()
            }

            val scope2 = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            try {
                val reopened = EncryptedDataStoreSecretStore.open(file, "auth", cipher, scope2)
                assertEquals("super-secret-value", reopened.getString("token_default"))
                assertTrue(reopened.getBoolean("flag"))
                assertEquals(42, reopened.getInt("count"))
                assertTrue(reopened.edit().remove("token_default").commit())
                assertNull(reopened.getString("token_default"))
            } finally {
                scope2.coroutineContext[Job]?.cancelAndJoin()
            }
        }

    @Test
    fun openingExistingFileWithoutKeyPropagatesMissingKeystoreKeyException() {
        runBlocking {
            val file = File(tempFolder.root, "secret_stores/auth.enc")
            val writerKey = InMemoryKeyProvider()
            val scope1 = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            try {
                val store =
                    EncryptedDataStoreSecretStore.open(file, "auth", KeystoreAesGcmCipher(writerKey), scope1)
                assertTrue(store.edit().putString("token_default", "secret").commit())
            } finally {
                scope1.coroutineContext[Job]?.cancelAndJoin()
            }

            val scope2 = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            try {
                assertThrows(MissingKeystoreKeyException::class.java) {
                    runBlocking {
                        EncryptedDataStoreSecretStore.open(
                            file,
                            "auth",
                            KeystoreAesGcmCipher(InMemoryKeyProvider(key = null)),
                            scope2,
                        )
                    }
                }
            } finally {
                scope2.coroutineContext[Job]?.cancelAndJoin()
            }
        }
    }

    @Test
    fun failedOpenReleasesDataStoreHandleForRetryOnSameScope() =
        runBlocking {
            val file = File(tempFolder.root, "secret_stores/retry.enc")
            val realKey = InMemoryKeyProvider()
            val scope1 = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            try {
                val store = EncryptedDataStoreSecretStore.open(file, "retry", KeystoreAesGcmCipher(realKey), scope1)
                assertTrue(store.edit().putString("token", "kept").commit())
            } finally {
                scope1.coroutineContext[Job]?.cancelAndJoin()
            }

            val sharedScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            try {
                assertThrows(MissingKeystoreKeyException::class.java) {
                    runBlocking {
                        EncryptedDataStoreSecretStore.open(
                            file,
                            "retry",
                            KeystoreAesGcmCipher(InMemoryKeyProvider(key = null)),
                            sharedScope,
                        )
                    }
                }
                val reopened =
                    EncryptedDataStoreSecretStore.open(
                        file,
                        "retry",
                        KeystoreAesGcmCipher(realKey),
                        sharedScope,
                    )
                assertEquals("kept", reopened.getString("token"))
            } finally {
                sharedScope.coroutineContext[Job]?.cancelAndJoin()
            }
        }

    @Test
    fun migrationThatStopsHalfwayReleasesTheFileForTheNextOpen() =
        runBlocking {
            val context = mockk<Context>()
            every { context.applicationContext } returns context
            every { context.filesDir } returns tempFolder.root
            val cipher = KeystoreAesGcmCipher(InMemoryKeyProvider())
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            var failure: Exception? = CancellationException("caller left")
            val legacy =
                object : LegacySecretSource {
                    override fun exists(name: String): Boolean = true

                    override fun readAll(name: String): Map<String, Any?> {
                        failure?.let { throw it }
                        return mapOf("token" to "kept")
                    }

                    override fun delete(name: String): Boolean = true
                }

            suspend fun open() =
                EncryptedDataStoreSecretStore.openWithLegacyMigration(context, "halfway", scope, cipher, legacy)
            try {
                assertThrows(CancellationException::class.java) { runBlocking { open() } }
                failure = IOException("disk")
                assertThrows(IOException::class.java) { runBlocking { open() } }
                failure = null
                assertEquals("kept", open().getString("token"))
            } finally {
                scope.coroutineContext[Job]?.cancelAndJoin()
            }
        }

    @Test
    fun sequentialApplyCallsFollowedByCommitPreserveOrderOnDisk() =
        runBlocking {
            val file = File(tempFolder.root, "secret_stores/ordered.enc")
            val cipher = KeystoreAesGcmCipher(InMemoryKeyProvider())
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            try {
                val store = EncryptedDataStoreSecretStore.open(file, "ordered", cipher, scope)
                store
                    .edit()
                    .putString("k", "first")
                    .putString("a", "1")
                    .apply()
                store
                    .edit()
                    .putString("k", "second")
                    .putString("b", "2")
                    .apply()
                assertTrue(store.edit().putString("k", "third").commit())
                val persisted = store.readBackFromDisk()
                assertEquals("third", persisted.strings["k"])
                assertEquals("1", persisted.strings["a"])
                assertEquals("2", persisted.strings["b"])
                assertEquals("third", store.getString("k"))
            } finally {
                scope.coroutineContext[Job]?.cancelAndJoin()
            }
        }
}
