package io.wutz.apollo.data.remote

import io.wutz.apollo.data.config.ServerEndpoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import okhttp3.Cookie
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A sign-in against an address that is not yet the saved base URL keeps its cookies in its own
 * [LoginCookieAttempt]; the shared jar (active server only) sees them only after the commit.
 */
class LoginCookieAttemptTest {
    private val oldServer = "https://old.example:9119/".toHttpUrl()
    private val newEndpoint = ServerEndpoint.parse("https://new.example:9119/")
    private var activeBase: HttpUrl = oldServer
    private val store = FakeEncryptedCookieStore()

    private fun sharedJar(): PersistentCookieJar =
        PersistentCookieJar(
            store = store,
            storeScope = CoroutineScope(Dispatchers.Unconfined),
            isServerUrl = { CookieManager.isSameServerOriginAndPath(it, activeBase) },
            activeServerOnly = true,
        )

    private fun cookie(
        name: String,
        value: String,
        host: String,
    ): Cookie =
        Cookie
            .Builder()
            .name(name)
            .value(value)
            .hostOnlyDomain(host)
            .path("/")
            .secure()
            .build()

    @After
    fun tearDown() {
        CookieManager.resetForTest()
    }

    @Test
    fun attemptOnlyAcceptsAndSendsCookiesOfItsOwnOrigin() {
        val attempt = LoginCookieAttempt(newEndpoint.baseUrl)

        attempt.saveFromResponse(
            "https://new.example:9119/auth/password-login".toHttpUrl(),
            listOf(cookie(SESSION_COOKIE_NAME, "new-session", "new.example")),
        )
        attempt.saveFromResponse(
            "https://evil.example/img.png".toHttpUrl(),
            listOf(cookie("tracker", "x", "evil.example")),
        )

        assertEquals(
            listOf("new-session"),
            attempt.loadForRequest("https://new.example:9119/api/auth/ws-ticket".toHttpUrl()).map { it.value },
        )
        // Same host over plain http, another port or another host never receives the session.
        assertTrue(attempt.loadForRequest("http://new.example:9119/api/auth/ws-ticket".toHttpUrl()).isEmpty())
        assertTrue(attempt.loadForRequest("https://new.example:9999/".toHttpUrl()).isEmpty())
        assertTrue(attempt.loadForRequest("https://evil.example/img.png".toHttpUrl()).isEmpty())
        assertEquals(listOf(SESSION_COOKIE_NAME), attempt.snapshot().map { it.name })
    }

    @Test
    fun nativeLoginAttemptKeepsTheActiveSessionUntilCommitAndThenReplacesIt() =
        runTest {
            val jar = sharedJar()
            jar.useStore("server-a")
            CookieManager.setJarForTest(jar)
            jar.saveFromResponse(oldServer, listOf(cookie(SESSION_COOKIE_NAME, "old-session", "old.example")))

            val attempt = CookieManager.beginLoginAttempt(newEndpoint)
            CookieManager.installNativeSession(NativeTokens("new-access", "new-refresh", "nous"), newEndpoint, attempt)

            // Not committed yet: the active server's session is untouched, nothing of the attempt leaked.
            assertEquals("old-session", jar.getSessionCookieValue())
            assertFalse(store.storedHolders("server-a").any { it.value == "new-access" })
            // Committing before the new address is saved changes nothing.
            assertFalse(CookieManager.commitLoginAttempt(attempt))
            assertEquals("old-session", jar.getSessionCookieValue())

            activeBase = newEndpoint.baseUrl
            assertTrue(CookieManager.commitLoginAttempt(attempt))

            assertEquals("new-access", jar.getSessionCookieValue())
            val sent = jar.loadForRequest("https://new.example:9119/api/status".toHttpUrl()).map { it.value }
            assertTrue("new-access" in sent && "new-refresh" in sent)
            assertFalse("old-session" in sent)
            assertTrue(store.storedHolders("server-a").any { it.value == "new-access" })
            assertFalse(store.storedHolders("server-a").any { it.value == "old-session" })
        }

    @Test
    fun droppedAttemptLeavesTheSharedJarUnchanged() =
        runTest {
            val jar = sharedJar()
            jar.useStore("server-a")
            CookieManager.setJarForTest(jar)
            jar.saveFromResponse(oldServer, listOf(cookie(SESSION_COOKIE_NAME, "old-session", "old.example")))
            val before = store.storedHolders("server-a").map { it.name to it.value }

            val attempt = CookieManager.beginLoginAttempt(newEndpoint)
            attempt.saveFromResponse(
                "https://new.example:9119/auth/password-login".toHttpUrl(),
                listOf(cookie(SESSION_COOKIE_NAME, "new-session", "new.example")),
            )
            // The login failed: the caller never commits and simply drops the attempt.

            assertEquals("old-session", jar.getSessionCookieValue())
            assertEquals(before, store.storedHolders("server-a").map { it.name to it.value })
        }
}
