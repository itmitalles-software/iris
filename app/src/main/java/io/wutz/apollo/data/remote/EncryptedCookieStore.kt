package io.wutz.apollo.data.remote

import android.content.Context
import io.wutz.apollo.data.local.EncryptedDataStoreSecretStore
import io.wutz.apollo.data.local.SecretStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.Cookie
import okhttp3.HttpUrl

/**
 * Persistence contract for server-scoped cookies.
 *
 * Implementations store cookies per logical server id (not the raw host) so
 * that switching [PersistentCookieJar] scopes never lets cookies from one
 * gateway leak into another (issue #470 — multi-server isolation).
 *
 * Splitting this into an interface lets unit tests inject an in-memory fake
 * ([io.wutz.apollo.data.remote.FakeEncryptedCookieStore]) instead of
 * spinning up Android Keystore.
 */
interface CookieStore {
    /** Persist [cookies] for [serverId]. Replaces the previous set atomically. */
    suspend fun save(
        serverId: String,
        cookies: List<Cookie>,
    )

    /** Load the persisted cookie set for [serverId] (may be empty). */
    suspend fun load(serverId: String): List<Cookie>

    /** Drop all persisted cookies for [serverId] (e.g. on logout). */
    suspend fun clear(serverId: String)

    /** Drop everything across all servers. */
    suspend fun clearAll()
}

/**
 * Encrypted, per-server cookie persistence backed by [EncryptedDataStoreSecretStore]
 * (Keystore AES-256-GCM + DataStore) with verified one-time migration from the legacy
 * `hermes_secure_cookies` `EncryptedSharedPreferences` file.
 *
 * Legacy migration: the pre-#470 code stored a single raw
 * `hermes_session_at` value in `AuthManager`'s store under
 * [LEGACY_SESSION_COOKIE_KEY]. [load] transparently folds any such legacy
 * value into the requested [serverId] scope on first read so existing gated
 * sessions keep working without a re-login.
 */
class EncryptedCookieStore(
    private val context: Context,
    private val legacyStoreDeferred: Deferred<SecretStore>? = null,
    private val storeProvider: (suspend () -> SecretStore)? = null,
    /** The server the legacy cookie belongs to (the active one when the scope first loads). */
    private val legacySessionUrl: () -> HttpUrl? = { null },
) : CookieStore {
    private val json =
        Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }

    private val storeMutex = Mutex()
    private val storeScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var cachedStore: SecretStore? = null

    private suspend fun store(): SecretStore {
        cachedStore?.let { return it }
        return storeMutex.withLock {
            cachedStore?.let { return@withLock it }
            val opened =
                storeProvider?.invoke()
                    ?: EncryptedDataStoreSecretStore.openWithLegacyMigration(
                        context = context.applicationContext,
                        storeName = PREFS_FILE,
                        scope = storeScope,
                    )
            opened.also { cachedStore = it }
        }
    }

    override suspend fun save(
        serverId: String,
        cookies: List<Cookie>,
    ) = withContext(Dispatchers.IO) {
        val serialized = cookies.map { it.serialize() }
        store().edit().putString(keyFor(serverId), json.encodeToString(serialized)).apply()
    }

    override suspend fun load(serverId: String): List<Cookie> =
        withContext(Dispatchers.IO) {
            val activeStore = store()
            // Fold in legacy single-cookie storage once per server scope.
            // This awaits the deferred store on the IO dispatcher — never
            // blocks the caller (e.g. main thread) during app startup.
            val migrated = legacySessionCookie()
            val raw = activeStore.getString(keyFor(serverId), null)
            val stored =
                raw?.let {
                    runCatching { json.decodeFromString<List<CookieHolder>>(it).mapNotNull { h -> h.toCookie() } }
                        .getOrDefault(emptyList())
                } ?: emptyList()
            if (migrated == null) return@withContext stored
            val merged = (stored + migrated).distinctBy { Triple(it.name, it.domain, it.path) }
            // Persist the migrated cookie into this scope first, and drop the legacy
            // value only then, so a crash in between cannot lose the session.
            val written =
                activeStore
                    .edit()
                    .putString(
                        keyFor(serverId),
                        json.encodeToString(merged.map { it.serialize() }),
                    ).commit()
            if (written) {
                legacyStoreDeferred
                    ?.await()
                    ?.edit()
                    ?.remove(LEGACY_SESSION_COOKIE_KEY)
                    ?.apply()
            }
            merged
        }

    override suspend fun clear(serverId: String) =
        withContext(Dispatchers.IO) {
            store().edit().remove(keyFor(serverId)).apply()
        }

    override suspend fun clearAll() =
        withContext(Dispatchers.IO) {
            store().edit().clear().apply()
        }

    /**
     * The legacy `hermes_session_at` value wrapped as a host-only cookie for the
     * server it belongs to, or null when there is none or that server is not yet
     * known (the legacy value is then kept for a later load). Awaits the deferred
     * legacy store on the IO dispatcher so [load] never blocks the caller thread.
     */
    private suspend fun legacySessionCookie(): Cookie? {
        val legacyStore = legacyStoreDeferred?.await() ?: return null
        val legacy = legacyStore.getString(LEGACY_SESSION_COOKIE_KEY, null)
        if (legacy.isNullOrBlank()) return null
        val url = runCatching { legacySessionUrl() }.getOrNull() ?: return null
        return wrapSessionCookie(legacy, url)
    }

    private fun keyFor(serverId: String) = "cookies::$serverId"

    companion object {
        const val PREFS_FILE = "hermes_secure_cookies"
        const val LEGACY_SESSION_COOKIE_KEY = "session_cookie"
    }
}
