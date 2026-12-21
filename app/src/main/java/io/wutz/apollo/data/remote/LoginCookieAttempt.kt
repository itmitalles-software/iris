package io.wutz.apollo.data.remote

import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.OkHttpClient

/**
 * Cookie jar for one sign-in attempt (password login + ticket mint, or the browser/native login)
 * against [origin].
 *
 * The shared [PersistentCookieJar] only accepts and sends cookies for the saved base URL, but the
 * login screen talks to the address the user typed, and that address is saved only after the
 * sign-in succeeded (first install, changed server address, http <-> https). The attempt therefore
 * runs on its own client ([client]) whose jar keeps the cookies of exactly this origin (scheme,
 * host, port and base path) in memory and sends them only back to it:
 *
 * - Nothing reaches the shared jar while the attempt runs, so no cookie of the attempted URL leaks
 *   into the active server's scope and the active server's cookies are never touched.
 * - On success the caller saves the new base URL and then calls [CookieManager.commitLoginAttempt],
 *   which moves the cookies into the active scope and replaces the old session cookies in one step.
 * - A failed or cancelled attempt is simply dropped; its cookies are never persisted.
 */
class LoginCookieAttempt(
    val origin: HttpUrl,
) : CookieJar {
    private val cookies = mutableListOf<Cookie>()

    /** [base] with this attempt as its cookie jar; TLS, client certificates and interceptors stay. */
    fun client(base: OkHttpClient): OkHttpClient = base.newBuilder().cookieJar(this).build()

    @Synchronized
    override fun saveFromResponse(
        url: HttpUrl,
        cookies: List<Cookie>,
    ) {
        if (!CookieManager.isSameServerOriginAndPath(url, origin)) return
        cookies.forEach(::put)
    }

    @Synchronized
    override fun loadForRequest(url: HttpUrl): List<Cookie> {
        if (!CookieManager.isSameServerOriginAndPath(url, origin)) return emptyList()
        val now = System.currentTimeMillis()
        return cookies.filter { it.expiresAt > now && it.matches(url) }
    }

    /** Drop every cookie named in [removeNames], then store [newCookies] (used by the native login). */
    @Synchronized
    fun replace(
        newCookies: List<Cookie>,
        removeNames: Set<String>,
    ) {
        cookies.removeAll { it.name in removeNames }
        newCookies.forEach(::put)
    }

    /** The live cookies collected so far, for [CookieManager.commitLoginAttempt]. */
    @Synchronized
    fun snapshot(): List<Cookie> {
        val now = System.currentTimeMillis()
        return cookies.filter { it.expiresAt > now }
    }

    private fun put(cookie: Cookie) {
        val idx =
            cookies.indexOfFirst {
                it.name == cookie.name && it.path == cookie.path && it.domain == cookie.domain
            }
        if (idx >= 0) cookies[idx] = cookie else cookies.add(cookie)
    }
}
