package io.wutz.apollo.data.remote

import android.content.Context
import io.wutz.apollo.data.config.ServerEndpoint
import io.wutz.apollo.data.local.AuthManager
import io.wutz.apollo.data.local.SecretStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import okhttp3.Cookie
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * Coordinator for the issue #470 cookie stack.
 *
 * Owns the single [PersistentCookieJar] instance and exposes:
 * - [cookieJar] — inject into every OkHttp client (REST + WS + probe).
 * - [initialize] — build the encrypted store + jar (idempotent).
 * - [useStore] — atomically switch the active server scope.
 * - [pruneServerCache] / [clearAll] — lifecycle/maintenance.
 * - [getSessionCookie] / [setSessionCookie] — backward-compatible accessors
 *   used by [io.wutz.apollo.data.local.AuthManager] and the login flow.
 *
 * A single-value accessor remains for compatibility with migrated sessions;
 * internally it resolves the dashboard access cookie from the active scope,
 * including HTTPS prefix variants.
 */
object CookieManager {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile private var jar: PersistentCookieJar? = null

    val cookieJar: PersistentCookieJar
        get() = jar ?: error("CookieManager.initialize(context) must be called before use")

    fun isInitialized(): Boolean = jar != null

    fun initialize(
        context: Context,
        legacyStoreDeferred: Deferred<SecretStore>? = null,
        initialServerId: String = PersistentCookieJar.DEFAULT_SERVER_ID,
    ) {
        if (jar != null) return
        synchronized(this) {
            if (jar != null) return
            val store =
                EncryptedCookieStore(
                    context = context.applicationContext,
                    legacyStoreDeferred = legacyStoreDeferred,
                    legacySessionUrl = {
                        runCatching { AuthManager.getBaseUrl() }.getOrNull()?.toHttpUrlOrNull()
                    },
                )
            jar =
                PersistentCookieJar(
                    store = store,
                    storeScope = scope,
                    initialServerId = initialServerId,
                    isServerUrl = ::isActiveServerUrl,
                    activeServerOnly = true,
                    activeServerHost = {
                        runCatching { AuthManager.getBaseUrl() }.getOrNull()?.toHttpUrlOrNull()?.host
                    },
                )
            jar!!.markLoading(initialServerId)
            // Eagerly load the initial scope off the caller thread so the
            // first REST call is instant without blocking app startup.
            scope.launch { jar!!.useStore(initialServerId) }
        }
    }

    /**
     * True when [url] points at the active server (same scheme, host, port and
     * base path prefix as the configured base URL). Host-agnostic session
     * cookies are only sent to and accepted from such URLs.
     */
    internal fun isActiveServerUrl(url: HttpUrl): Boolean {
        val base = runCatching { AuthManager.getBaseUrl() }.getOrNull()?.toHttpUrlOrNull() ?: return false
        return isSameServerOriginAndPath(url, base)
    }

    internal fun isSameServerOriginAndPath(
        url: HttpUrl,
        base: HttpUrl,
    ): Boolean {
        if (url.scheme != base.scheme) return false
        if (!url.host.equals(base.host, ignoreCase = true)) return false
        if (url.port != base.port) return false
        val basePath = base.encodedPath.trimEnd('/')
        if (basePath.isEmpty()) return true
        val urlPath = url.encodedPath
        return urlPath == basePath || urlPath.startsWith("$basePath/")
    }

    /** Switch the active server scope and load its persisted cookies. */
    suspend fun useStore(serverId: String) {
        val j = jar ?: return
        j.useStore(serverId)
    }

    /** Read the current dashboard access-cookie value (or null). */
    fun getSessionCookie(): String? = jar?.getSessionCookieValue()

    /**
     * Set the session cookie for the active scope and canonical endpoint.
     * HTTPS endpoints produce Secure cookies that cannot be sent over HTTP.
     */
    fun setSessionCookie(
        rawValue: String?,
        endpoint: ServerEndpoint,
    ) {
        val j = jar ?: return
        if (rawValue.isNullOrBlank()) {
            j.clearActive()
            return
        }
        val builder =
            Cookie
                .Builder()
                .name(SESSION_COOKIE_NAME)
                .value(rawValue)
                .expiresAt(
                    System.currentTimeMillis() +
                        10L * 365 * 24 * 60 * 60 * 1000,
                ).hostOnlyDomain(endpoint.baseUrl.host)
                .path(endpoint.baseUrl.encodedPath)
                .httpOnly()
        if (endpoint.baseUrl.isHttps) builder.secure()
        j.saveFromResponse(endpoint.baseUrl, listOf(builder.build()))
    }

    /**
     * Install the bearer tokens from the dashboard's native (browser) login as the same session
     * cookies a password login would have set. The dashboard accepts them under their bare names on
     * any scheme and rotates them itself through `Set-Cookie` when the access token expires.
     */
    fun installNativeSession(
        tokens: NativeTokens,
        endpoint: ServerEndpoint,
    ) {
        val j = jar ?: return
        j.replaceCookies(endpoint.baseUrl, nativeSessionCookies(tokens, endpoint), SESSION_FAMILY_COOKIE_NAMES)
    }

    /**
     * Like [installNativeSession], but into a not yet committed [attempt]: the active scope (and its
     * existing session cookies) stays untouched until [commitLoginAttempt].
     */
    fun installNativeSession(
        tokens: NativeTokens,
        endpoint: ServerEndpoint,
        attempt: LoginCookieAttempt,
    ) {
        attempt.replace(nativeSessionCookies(tokens, endpoint), SESSION_FAMILY_COOKIE_NAMES)
    }

    /** Start an isolated sign-in attempt against [endpoint]; see [LoginCookieAttempt]. */
    fun beginLoginAttempt(endpoint: ServerEndpoint): LoginCookieAttempt = LoginCookieAttempt(endpoint.baseUrl)

    /**
     * Move the cookies of a successful [attempt] into the active server scope, replacing every old
     * session-family cookie so a stale `__Host-` variant cannot shadow the new session.
     *
     * Call this after the attempt's endpoint was saved as the base URL: the shared jar only accepts
     * cookies for the active server. Returns false (and changes nothing) when the attempt is empty or
     * its origin is not the active server.
     */
    fun commitLoginAttempt(attempt: LoginCookieAttempt): Boolean {
        val j = jar ?: return false
        val cookies = attempt.snapshot()
        if (cookies.isEmpty()) return false
        if (!j.acceptsCookiesFrom(attempt.origin)) return false
        j.replaceCookies(attempt.origin, cookies, SESSION_FAMILY_COOKIE_NAMES)
        return true
    }

    private fun nativeSessionCookies(
        tokens: NativeTokens,
        endpoint: ServerEndpoint,
    ): List<Cookie> {
        val url = endpoint.baseUrl
        val now = System.currentTimeMillis()

        fun cookie(
            name: String,
            value: String,
            lifetimeMs: Long,
        ): Cookie =
            Cookie
                .Builder()
                .name(name)
                .value(value)
                .expiresAt(now + lifetimeMs)
                .hostOnlyDomain(url.host)
                .path(url.encodedPath)
                .httpOnly()
                .apply { if (url.isHttps) secure() }
                .build()

        return buildList {
            // Lifetime of the access token is owned server-side, as for password login.
            add(cookie(SESSION_COOKIE_NAME, tokens.accessToken, SESSION_COOKIE_LIFETIME_MS))
            if (tokens.refreshToken.isNotBlank()) {
                add(cookie(SESSION_RT_COOKIE_NAME, tokens.refreshToken, REFRESH_COOKIE_LIFETIME_MS))
            }
            if (tokens.provider.isNotBlank()) {
                add(cookie(SESSION_PROVIDER_COOKIE_NAME, tokens.provider, REFRESH_COOKIE_LIFETIME_MS))
            }
        }
    }

    private const val SESSION_COOKIE_LIFETIME_MS = 10L * 365 * 24 * 60 * 60 * 1000
    private const val REFRESH_COOKIE_LIFETIME_MS = 30L * 24 * 60 * 60 * 1000

    /** Evict expired (non-session) cookies for the active scope. */
    fun pruneServerCache() {
        jar?.pruneServerCache(allScopes = false)
    }

    /** Wipe all cookies across all server scopes (logout / full reset). */
    fun clearAll() {
        jar?.clearAll()
    }

    // ── Test seam ────────────────────────────────────────────────────────

    /**
     * Replace the backing jar with [jar] (used by unit tests to inject a
     * [FakePersistentCookieJar]). Not for production use.
     */
    internal fun setJarForTest(jar: PersistentCookieJar?) {
        this.jar = jar
    }

    /** Reset to uninitialized state (tests only). */
    internal fun resetForTest() {
        jar = null
    }
}
