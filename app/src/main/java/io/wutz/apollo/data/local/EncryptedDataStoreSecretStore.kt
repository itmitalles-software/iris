package io.wutz.apollo.data.local

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.DataStoreFactory
import androidx.datastore.core.Serializer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import java.io.File
import java.io.InputStream
import java.io.OutputStream

/**
 * [SecretStore] backed by Jetpack DataStore and [KeystoreAesGcmCipher] (AES-256-GCM with the store
 * name bound as AAD so ciphertext copied from one store cannot be replayed into another).
 *
 * Crypto errors during initial read propagate untouched so [AuthManager] and [CredentialRecovery]
 * can classify missing keys or authentication-tag mismatches accurately.
 */
class EncryptedDataStoreSecretStore private constructor(
    private val file: File,
    private val serializer: SecretStoreSerializer,
    private val dataStore: DataStore<SecretStorePayload>,
    private val scope: CoroutineScope,
    initialPayload: SecretStorePayload,
) : SecretStore {
    private data class PendingWrite(
        val ops: List<Op>,
        val clear: Boolean,
        val done: CompletableDeferred<Boolean>?,
    )

    private val stateLock = Any()
    private val writeChannel = Channel<PendingWrite>(Channel.UNLIMITED)

    @Volatile
    private var latest: SecretStorePayload = initialPayload

    init {
        scope.launch(Dispatchers.IO) {
            for (write in writeChannel) {
                val ok =
                    try {
                        dataStore.updateData { current ->
                            applyOps(current, write.ops, write.clear)
                        }
                        true
                    } catch (_: Exception) {
                        false
                    }
                write.done?.complete(ok)
            }
        }
    }

    override fun getString(
        key: String,
        defaultValue: String?,
    ): String? = synchronized(stateLock) { latest.strings[key] ?: defaultValue }

    override fun getBoolean(
        key: String,
        defaultValue: Boolean,
    ): Boolean = synchronized(stateLock) { latest.booleans[key] ?: defaultValue }

    override fun getInt(
        key: String,
        defaultValue: Int,
    ): Int = synchronized(stateLock) { latest.ints[key] ?: defaultValue }

    override fun contains(key: String): Boolean =
        synchronized(stateLock) {
            key in latest.strings || key in latest.booleans || key in latest.ints
        }

    override fun all(): Map<String, Any> = synchronized(stateLock) { latest.asMap() }

    override fun edit(): SecretStoreEditor = Editor()

    /**
     * Reads and decrypts the file directly from disk, bypassing DataStore's in-memory cache. Used
     * by [LegacySecretStoreMigration] to prove persisted bytes round-trip before deleting legacy
     * `EncryptedSharedPreferences` files.
     */
    suspend fun readBackFromDisk(): SecretStorePayload =
        kotlinx.coroutines.withContext(Dispatchers.IO) {
            if (!file.exists()) return@withContext SecretStorePayload()
            file.inputStream().use { serializer.readFrom(it) }
        }

    private suspend fun close() {
        scope.coroutineContext[Job]?.cancelAndJoin()
    }

    private fun applyOps(
        base: SecretStorePayload,
        ops: List<Op>,
        clear: Boolean,
    ): SecretStorePayload {
        val strings = if (clear) mutableMapOf() else base.strings.toMutableMap()
        val booleans = if (clear) mutableMapOf() else base.booleans.toMutableMap()
        val ints = if (clear) mutableMapOf() else base.ints.toMutableMap()
        ops.forEach { op ->
            when (op) {
                is Op.PutString -> {
                    booleans.remove(op.key)
                    ints.remove(op.key)
                    if (op.value == null) strings.remove(op.key) else strings[op.key] = op.value
                }

                is Op.PutBoolean -> {
                    strings.remove(op.key)
                    ints.remove(op.key)
                    booleans[op.key] = op.value
                }

                is Op.PutInt -> {
                    strings.remove(op.key)
                    booleans.remove(op.key)
                    ints[op.key] = op.value
                }

                is Op.Remove -> {
                    strings.remove(op.key)
                    booleans.remove(op.key)
                    ints.remove(op.key)
                }
            }
        }
        return SecretStorePayload(strings = strings, booleans = booleans, ints = ints)
    }

    private sealed interface Op {
        data class PutString(
            val key: String,
            val value: String?,
        ) : Op

        data class PutBoolean(
            val key: String,
            val value: Boolean,
        ) : Op

        data class PutInt(
            val key: String,
            val value: Int,
        ) : Op

        data class Remove(
            val key: String,
        ) : Op
    }

    private inner class Editor : SecretStoreEditor {
        private val ops = mutableListOf<Op>()
        private var clear = false

        override fun putString(
            key: String,
            value: String?,
        ): SecretStoreEditor = apply { ops += Op.PutString(key, value) }

        override fun putBoolean(
            key: String,
            value: Boolean,
        ): SecretStoreEditor = apply { ops += Op.PutBoolean(key, value) }

        override fun putInt(
            key: String,
            value: Int,
        ): SecretStoreEditor = apply { ops += Op.PutInt(key, value) }

        override fun remove(key: String): SecretStoreEditor = apply { ops += Op.Remove(key) }

        override fun clear(): SecretStoreEditor =
            apply {
                clear = true
                ops.clear()
            }

        override fun apply() {
            val capturedOps = ops.toList()
            val capturedClear = clear
            synchronized(stateLock) {
                latest = applyOps(latest, capturedOps, capturedClear)
            }
            writeChannel.trySend(PendingWrite(capturedOps, capturedClear, done = null))
        }

        override fun commit(): Boolean {
            val capturedOps = ops.toList()
            val capturedClear = clear
            val done = CompletableDeferred<Boolean>()
            if (writeChannel.trySend(PendingWrite(capturedOps, capturedClear, done = done)).isFailure) {
                return false
            }
            return try {
                val ok = runBlocking { done.await() }
                if (ok) {
                    synchronized(stateLock) {
                        latest = applyOps(latest, capturedOps, capturedClear)
                    }
                }
                ok
            } catch (_: Exception) {
                false
            }
        }
    }

    private class SecretStoreSerializer(
        storeName: String,
        private val cipher: SecretCipher,
    ) : Serializer<SecretStorePayload> {
        private val associatedData = storeName.toByteArray(Charsets.UTF_8)
        private val json =
            Json {
                ignoreUnknownKeys = true
                encodeDefaults = true
            }

        override val defaultValue: SecretStorePayload = SecretStorePayload()

        override suspend fun readFrom(input: InputStream): SecretStorePayload {
            val bytes = input.readBytes()
            if (bytes.isEmpty()) return defaultValue
            // Crypto exceptions propagate intentionally so CredentialRecovery classifies them.
            val plaintext = cipher.decrypt(bytes, associatedData)
            return json.decodeFromString(SecretStorePayload.serializer(), plaintext.decodeToString())
        }

        override suspend fun writeTo(
            t: SecretStorePayload,
            output: OutputStream,
        ) {
            val plaintext = json.encodeToString(SecretStorePayload.serializer(), t).toByteArray(Charsets.UTF_8)
            output.write(cipher.encrypt(plaintext, associatedData))
        }
    }

    companion object {
        const val DIRECTORY_NAME = "secret_stores"

        fun storeFile(
            context: Context,
            storeName: String,
        ): File = File(File(context.applicationContext.filesDir, DIRECTORY_NAME), "$storeName.enc")

        suspend fun open(
            file: File,
            storeName: String,
            cipher: SecretCipher,
            scope: CoroutineScope,
        ): EncryptedDataStoreSecretStore {
            file.parentFile?.mkdirs()
            val childScope = CoroutineScope(SupervisorJob(scope.coroutineContext[Job]) + Dispatchers.IO)
            val serializer = SecretStoreSerializer(storeName, cipher)
            val dataStore =
                DataStoreFactory.create(
                    serializer = serializer,
                    scope = childScope,
                ) { file }
            val initial =
                try {
                    dataStore.data.first()
                } catch (t: Throwable) {
                    withContext(NonCancellable) {
                        childScope.coroutineContext[Job]?.cancelAndJoin()
                    }
                    throw t
                }
            return EncryptedDataStoreSecretStore(
                file = file,
                serializer = serializer,
                dataStore = dataStore,
                scope = childScope,
                initialPayload = initial,
            )
        }

        suspend fun openWithLegacyMigration(
            context: Context,
            storeName: String,
            scope: CoroutineScope,
            cipher: SecretCipher = KeystoreAesGcmCipher(),
            legacySource: LegacySecretSource = AndroidLegacySecretSource(context.applicationContext),
        ): EncryptedDataStoreSecretStore {
            val file = storeFile(context, storeName)
            val store = open(file = file, storeName = storeName, cipher = cipher, scope = scope)
            try {
                LegacySecretStoreMigration.migrateIfNeeded(
                    storeName = storeName,
                    target = store,
                    legacySource = legacySource,
                    readBack = { store.readBackFromDisk().asMap() },
                )
            } catch (t: Throwable) {
                // DataStore allows one instance per file: without this the next open would fail as well.
                withContext(NonCancellable) { store.close() }
                throw t
            }
            return store
        }
    }
}
