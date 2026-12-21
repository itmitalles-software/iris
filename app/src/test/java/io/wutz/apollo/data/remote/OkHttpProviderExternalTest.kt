package io.wutz.apollo.data.remote

import okhttp3.CookieJar
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OkHttpProviderExternalTest {
    @Test
    fun externalClient_isIsolatedFromCookiesSslDowngradesAndServerHeaders() {
        val client = OkHttpProvider.external
        assertEquals(CookieJar.NO_COOKIES, client.cookieJar)
        assertFalse(client.followSslRedirects)
        assertTrue(client.networkInterceptors.none { it is ServerHeadersInterceptor })
        assertTrue(client.interceptors.none { it === NonReplayableFailureInterceptor })
    }
}
