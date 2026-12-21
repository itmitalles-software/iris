package io.wutz.apollo.data.remote

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * OkHttp [CookieJar] backed by an in-memory [ConcurrentHashMap] cache plus
 * encrypted [CookieStore] persistence.
 *
 * Design notes (issue #470):
 * - **Memory cache** keyed by host for O(1) reads on every request.
 * - **Async persistence** — writes are dispatched to [storeScope] and never
 *   block the calling OkHttp thread.
 * - **Atomic server scoping** via [useStore] — callers (login, profile switch)
 *   flip the active server id; subsequent load/save target that scope. Guarded
 *   by [scopeMutex] so a swap can't race a mid-flight load.
 * - **Lazy load** — the first request for a server scope triggers a one-shot
 *   [CookieStore.load] (double-checked through [loadedScopes]).
 * - **Pruning** — [pruneServerCache] evicts expired cookies to bound growth.
 *
 * The session cookie (`hermes_session_at`) is explicitly retained across
 * pruning because its lifetime is owned server-side, not by client expiry.
 *
 * [isServerUrl] says whether a URL belongs to the active server. Only such URLs
 * may receive or set the host-agnostic session cookies: every client shares this
 * jar, including image loads of third-party URLs from tool output, so a
 * host-agnostic cookie must never leave the server or be planted by another host.
 */
class PersistentCookieJar(
    private val store: CookieStore,
    private val storeScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    initialServerId: String = DEFAULT_SERVER_ID,
    private val isServerUrl: (HttpUrl) -> Boolean = { false },
    private val activeServerOnly: Boolean = false,
    private val activeServerHost: (() -> String?)? = null,
) : CookieJar {
    // serverId -> (host -> cookies)
    private val cache = ConcurrentHashMap<String, MutableMap<String, MutableList<Cookie>>>()
    private val loadedScopes = ConcurrentHashMap.newKeySet<String>()
    private val loadLatches = ConcurrentHashMap<String, CountDownLatch>()

    @Volatile private var currentServerId = AtomicReference(initialServerId)

    private val scopeMutex = Mutex()

    /** Serializes store writes; see [persist]. */
    private val writeMutex = Mutex()

    private val scopeGenerations = ConcurrentHashMap<String, AtomicLong>()
    private val globalGeneration = AtomicLong(0L)

    private fun scopeGeneration(serverId: String): AtomicLong =
        scopeGenerations.computeIfAbsent(serverId) { AtomicLong(0L) }

    /** Pre-registers the initial load latch before background [useStore] launches on cold start. */
    internal fun markLoading(serverId: String) {
        if (!loadedScopes.contains(serverId)) {
            loadLatches.computeIfAbsent(serverId) { CountDownLatch(1) }
        }
    }

    /** Atomically switch the active server scope and ensure its cookies are loaded. */
    suspend fun useStore(serverId: String) {
        scopeMutex.withLock {
            currentServerId.set(serverId)
            ensureLoaded(serverId)
        }
    }

    /** Current active server scope id. */
    fun currentServer(): String = currentServerId.get()

    /**
     * Return the live [Cookie] with [name] from the active server scope, or
     * null if absent. Scans every host bucket; the session cookie is typically
     * host-scoped to the dashboard host.
     */
    fun getCookie(name: String): Cookie? {
        val serverId = currentServerId.get()
        if (!loadedScopes.contains(serverId)) {
            loadLatches[serverId]?.await(5, TimeUnit.SECONDS)
        }
        val hosts = cache[serverId] ?: return null
        val bucketsToScan =
            if (activeServerHost != null) {
                val host = activeServerHost.invoke()
                listOfNotNull(host?.let(hosts::get), hosts[WILDCARD_HOST])
            } else {
                hosts.values
            }
        for (bucket in bucketsToScan) {
            synchronized(bucket) {
                val match = bucket.firstOrNull { it.name == name }
                if (match != null) return match
            }
        }
        return null
    }

    /**
     * Convenience: value of the dashboard session cookie.
     *
     * Iterates [SESSION_COOKIE_NAMES] (strictest `__Host-` / `__Secure-`
     * prefix first) and returns the first match. Over HTTPS the server may
     * store the cookie under a prefixed name the bare-name lookup would miss.
     */
    fun getSessionCookieValue(): String? = SESSION_COOKIE_NAMES.firstNotNullOfOrNull { name -> getCookie(name)?.value }

    /** True when cookies set by [url] would be stored (always, unless [activeServerOnly] limits it). */
    fun acceptsCookiesFrom(url: HttpUrl): Boolean = !activeServerOnly || isServerUrl(url)

    override fun saveFromResponse(
        url: HttpUrl,
        cookies: List<Cookie>,
    ) {
        if (cookies.isEmpty()) return
        if (!acceptsCookiesFrom(url)) return
        val serverId = currentServerId.get()
        val hostKey = url.host
        val bucket =
            cache
                .getOrPut(serverId) { ConcurrentHashMap() }
                .getOrPut(hostKey) { mutableListOf() }
        synchronized(bucket) {
            for (cookie in cookies) {
                val idx = bucket.indexOfFirst { it.name == cookie.name && it.path == cookie.path }
                if (idx >= 0) bucket[idx] = cookie else bucket.add(cookie)
            }
        }
        // Session cookies are host-agnostic: mirror every dashboard session
        // cookie into the WILDCARD_HOST bucket (the same place the legacy
        // migration buckets blank-domain cookies) so the authenticated
        // session survives a host switch. Without this, logging in over one
        // reachable address (e.g. Tailscale 100.x) and later talking to the
        // same dashboard over another (e.g. LAN 192.168.x) loses the cookie
        // entirely — every authenticated download / API call then 401s even
        // though the WebSocket (dialed on the current host) keeps working.
        val sessionCookies = cookies.filter { isSessionCookie(it) }
        if (sessionCookies.isNotEmpty() && isServerUrl(url)) {
            val wildcard =
                cache
                    .getOrPut(serverId) { ConcurrentHashMap() }
                    .getOrPut(WILDCARD_HOST) { mutableListOf() }
            synchronized(wildcard) {
                for (cookie in sessionCookies) {
                    val idx = wildcard.indexOfFirst { it.name == cookie.name && it.path == cookie.path }
                    if (idx >= 0) wildcard[idx] = cookie else wildcard.add(cookie)
                }
            }
        }
        // Persist the whole server scope asynchronously.
        scopeGeneration(serverId).incrementAndGet()
        persist(serverId)
    }

    /**
     * Drop every cookie named in [removeNames] from the active scope, then save [cookies]; persisted
     * once. A stale `__Host-` variant from an earlier login would otherwise shadow the new cookies,
     * because the dashboard reads the strictest variant first.
     */
    fun replaceCookies(
        url: HttpUrl,
        cookies: List<Cookie>,
        removeNames: Set<String>,
    ) {
        cache[currentServerId.get()]?.values?.forEach { bucket ->
            synchronized(bucket) { bucket.removeAll { it.name in removeNames } }
        }
        saveFromResponse(url, cookies)
    }

    override fun loadForRequest(url: HttpUrl): List<Cookie> {
        if (activeServerOnly && !isServerUrl(url)) return emptyList()
        val serverId = currentServerId.get()
        if (!loadedScopes.contains(serverId)) {
            loadLatches[serverId]?.await(5, TimeUnit.SECONDS)
        }
        val hostKey = url.host
        val hosts = cache[serverId] ?: return emptyList()
        val now = System.currentTimeMillis()
        // The WILDCARD bucket holds session cookies that must be usable on
        // every address of this server (the dashboard is reachable over
        // several IPs). They are exempted from the host-only domain match —
        // OkHttp would reject them for a different host — so they are only
        // sent to the active server's URL, never to any other host.
        val wildcard = if (isServerUrl(url)) hosts[WILDCARD_HOST] else null
        val buckets = listOfNotNull(hosts[hostKey], wildcard)
        val seen = mutableSetOf<Pair<String, String>>()
        synchronized(buckets) {
            return buckets.flatMap { bucket ->
                synchronized(bucket) {
                    bucket.filter { cookie ->
                        val alive = cookie.expiresAt > now || isSessionCookie(cookie)
                        val secureOk = !cookie.secure || url.isHttps
                        val usable = secureOk && (isSessionCookie(cookie) || cookie.matches(url))
                        val key = cookie.name to cookie.path
                        alive && usable && seen.add(key)
                    }
                }
            }
        }
    }

    private suspend fun ensureLoaded(serverId: String) {
        if (loadedScopes.contains(serverId)) return
        val latch = loadLatches.computeIfAbsent(serverId) { CountDownLatch(1) }
        try {
            val persisted = store.load(serverId)
            // Merge into any existing in-memory cache so cookies saved before
            // cold-start loading finished are never overwritten.
            val target = cache.computeIfAbsent(serverId) { ConcurrentHashMap() }
            for (cookie in persisted) {
                // Blank domain => host-only (e.g. legacy migrated session cookie).
                // Bucket it under a wildcard "*" so it is returned for every host.
                val host = cookie.domain.removePrefix(".").ifBlank { WILDCARD_HOST }
                val bucket = target.getOrPut(host) { mutableListOf() }
                synchronized(bucket) {
                    if (bucket.none { it.name == cookie.name && it.path == cookie.path }) {
                        bucket.add(cookie)
                    }
                }
            }
            loadedScopes.add(serverId)
        } finally {
            latch.countDown()
        }
    }

    /**
     * Persist [serverId]'s cookies asynchronously. Writes run one at a time and each
     * takes its snapshot when it runs, so the last write always holds the latest
     * state; a slow older write can no longer land after a newer one. Buckets are
     * copied under their own locks, as every writer mutates them under that lock.
     */
    private fun persist(serverId: String) {
        if (!cache.containsKey(serverId)) return
        storeScope.launch {
            writeMutex.withLock {
                // Cleared since it was scheduled: clearActive/clearAll own the store now.
                val hosts = cache[serverId] ?: return@withLock
                val snapshot = hosts.values.flatMap { bucket -> synchronized(bucket) { bucket.toList() } }
                store.save(serverId, snapshot)
            }
        }
    }

    /**
     * Evict expired cookies for the active (or all) server scopes to prevent
     * unbounded growth. Session cookies are preserved.
     */
    fun pruneServerCache(allScopes: Boolean = false) {
        val now = System.currentTimeMillis()
        val scopeKeys =
            if (allScopes) cache.keys.toList() else listOf(currentServerId.get())
        for (scope in scopeKeys) {
            val hosts = cache[scope] ?: continue
            for (host in hosts.keys.toList()) {
                hosts.compute(host) { _, bucket ->
                    if (bucket == null) {
                        null
                    } else {
                        synchronized(bucket) {
                            bucket.removeAll { it.expiresAt <= now && !isSessionCookie(it) }
                            if (bucket.isEmpty()) null else bucket
                        }
                    }
                }
            }
            persist(scope)
        }
    }

    /** Clear the active server scope's in-memory + persisted cookies. */
    fun clearActive() {
        val scope = currentServerId.get()
        val gen = scopeGeneration(scope).incrementAndGet()
        cache.remove(scope)
        loadedScopes.remove(scope)
        loadLatches.remove(scope)
        storeScope.launch {
            writeMutex.withLock {
                if (scopeGeneration(scope).get() == gen) {
                    store.clear(scope)
                }
            }
        }
    }

    /** Clear every server scope (logout / full reset). */
    fun clearAll() {
        val globalGen = globalGeneration.incrementAndGet()
        cache.keys.forEach { scopeGeneration(it).incrementAndGet() }
        cache.clear()
        loadedScopes.clear()
        loadLatches.clear()
        storeScope.launch {
            writeMutex.withLock {
                if (globalGeneration.get() == globalGen) {
                    store.clearAll()
                }
            }
        }
    }

    companion object {
        const val DEFAULT_SERVER_ID = "default"

        /** Bucket key for host-only (blank-domain) cookies, returned for any host. */
        const val WILDCARD_HOST = "*"
    }
}
