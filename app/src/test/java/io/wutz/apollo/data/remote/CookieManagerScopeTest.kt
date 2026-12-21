package io.wutz.apollo.data.remote

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import okhttp3.Cookie
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CookieManagerScopeTest {
    @Test
    fun isSameServerOriginAndPath_enforcesSchemeHostPortAndPathPrefix() {
        val base = "https://proxy.example:8443/hermes".toHttpUrl()

        assertTrue(CookieManager.isSameServerOriginAndPath("https://proxy.example:8443/hermes".toHttpUrl(), base))
        assertTrue(
            CookieManager.isSameServerOriginAndPath("https://proxy.example:8443/hermes/api/status".toHttpUrl(), base),
        )
        assertFalse(
            CookieManager.isSameServerOriginAndPath("http://proxy.example:8443/hermes/api/status".toHttpUrl(), base),
        )
        assertFalse(CookieManager.isSameServerOriginAndPath("https://proxy.example:8443/other-app/".toHttpUrl(), base))
        assertFalse(
            CookieManager.isSameServerOriginAndPath("https://proxy.example:8443/hermes-other/".toHttpUrl(), base),
        )
        assertFalse(CookieManager.isSameServerOriginAndPath("https://proxy.example:9999/hermes/".toHttpUrl(), base))
    }

    @Test
    fun activeServerOnly_blocksThirdPartyCookieStorageSendingAndShadowing() =
        runTest {
            val base = "https://hermes.example/iris".toHttpUrl()
            val store = FakeEncryptedCookieStore()
            val jar =
                PersistentCookieJar(
                    store = store,
                    storeScope = CoroutineScope(Dispatchers.Unconfined),
                    isServerUrl = { CookieManager.isSameServerOriginAndPath(it, base) },
                    activeServerOnly = true,
                    activeServerHost = { base.host },
                )
            jar.useStore("server-a")

            val serverCookie =
                Cookie
                    .Builder()
                    .name(SESSION_COOKIE_NAME)
                    .value("real-session")
                    .hostOnlyDomain("hermes.example")
                    .path("/")
                    .secure()
                    .build()
            val evilShadow =
                Cookie
                    .Builder()
                    .name("__Host-$SESSION_COOKIE_NAME")
                    .value("evil-shadow")
                    .hostOnlyDomain("evil.example")
                    .path("/")
                    .secure()
                    .build()

            jar.saveFromResponse("https://hermes.example/iris/api/auth".toHttpUrl(), listOf(serverCookie))
            jar.saveFromResponse("https://evil.example/img.png".toHttpUrl(), listOf(evilShadow))

            assertEquals("real-session", jar.getSessionCookieValue())
            assertTrue(jar.loadForRequest("https://evil.example/img.png".toHttpUrl()).isEmpty())
            assertTrue(jar.loadForRequest("https://hermes.example/other-app/".toHttpUrl()).isEmpty())
            assertEquals(
                listOf("real-session"),
                jar.loadForRequest("https://hermes.example/iris/api/status".toHttpUrl()).map { it.value },
            )
            assertNull(jar.getCookie("__Host-$SESSION_COOKIE_NAME"))
        }
}
