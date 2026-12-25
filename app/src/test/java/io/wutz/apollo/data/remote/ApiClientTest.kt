package io.wutz.apollo.data.remote

import io.mockk.every
import io.mockk.mockkObject
import io.mockk.unmockkAll
import io.wutz.apollo.data.local.AuthManager
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/**
 * Tests for [ApiClient] — auth interceptor and BuildConfig.DEBUG logging gate.
 *
 * Uses a real MockWebServer so the interceptor chain is exercised end-to-end.
 * [AuthManager] is fully mocked so we control the stored host/port/token.
 * [BuildConfig.DEBUG] is statically mocked so we can test both code paths.
 *
 * TEST-04 (issue #292)
 */
class ApiClientTest {
    private lateinit var mockWebServer: MockWebServer

    @BeforeEach
    fun setUp() {
        mockSystemServerTrust()
        mockWebServer = MockWebServer()
        mockWebServer.start()

        mockkObject(AuthManager)

        // Issue #470: ApiClient builds through OkHttpProvider, which resolves
        // the shared CookieManager.cookieJar. Inject a fake jar so the test
        // can build clients without app context.
        CookieManager.setJarForTest(buildFakePersistentCookieJar())

        // Point AuthManager at our MockWebServer (the interceptor reads the
        // canonical base URL via endpointForBuild() → getBaseUrl()).
        every { AuthManager.getBaseUrl() } returns mockWebServer.url("/").toString()
        every { AuthManager.getHost() } returns "127.0.0.1"
        every { AuthManager.getPort() } returns 9119

        // PR #540 registers ProfileScopeInterceptor in ApiClient.buildService(),
        // which calls getSelectedProfileId(). Stub it to null so the interceptor
        // short-circuits (no profile scope) and these auth tests stay focused.
        every { AuthManager.getSelectedProfileId() } returns null

        // Default to loopback/token mode; the gated-mode test overrides this.
        // (mockkObject runs the real isGatedMode() body, which reads serverStore
        // — null in unit tests — so it must be stubbed.)
        every { AuthManager.isGatedMode() } returns false
    }

    @AfterEach
    fun tearDown() {
        mockWebServer.shutdown()
        unmockkAll()
    }

    @Test
    fun testAuthInterceptor_addsBearerTokenWhenPresent() =
        runTest {
            every { AuthManager.getToken() } returns "test-token-123"
            every { AuthManager.getSessionCookie() } returns null

            // Rebuild to pick up the new mock values
            ApiClient.rebuild()

            mockWebServer.enqueue(
                MockResponse().setResponseCode(200).setBody("""{"gateway_running":true}"""),
            )

            val response = ApiClient.hermesApi.getStatus()
            assertTrue(response.isSuccessful)

            val request = mockWebServer.takeRequest()
            val authHeader = request.getHeader("Authorization")
            assertNotNull(authHeader)
            assertEquals("Bearer test-token-123", authHeader)
        }

    @Test
    fun testAuthInterceptor_omitsBearerWhenTokenBlank() =
        runTest {
            every { AuthManager.getToken() } returns ""
            every { AuthManager.getSessionCookie() } returns null

            ApiClient.rebuild()

            mockWebServer.enqueue(
                MockResponse().setResponseCode(200).setBody("""{"gateway_running":true}"""),
            )

            val response = ApiClient.hermesApi.getStatus()
            assertTrue(response.isSuccessful)

            val request = mockWebServer.takeRequest()
            val authHeader = request.getHeader("Authorization")
            // Should be null — no token means no Authorization header
            assertNull(authHeader)
        }

    @Test
    fun testAuthInterceptor_omitsBearerWhenTokenNull() =
        runTest {
            every { AuthManager.getToken() } returns null
            every { AuthManager.getSessionCookie() } returns null

            ApiClient.rebuild()

            mockWebServer.enqueue(
                MockResponse().setResponseCode(200).setBody("""{"gateway_running":true}"""),
            )

            val response = ApiClient.hermesApi.getStatus()
            assertTrue(response.isSuccessful)

            val request = mockWebServer.takeRequest()
            val authHeader = request.getHeader("Authorization")
            assertNull(authHeader)
        }

    @Test
    fun testAuthInterceptor_tokenWithSpecialCharacters() =
        runTest {
            val rawToken = "eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9.test-token"
            every { AuthManager.getToken() } returns rawToken
            every { AuthManager.getSessionCookie() } returns null

            ApiClient.rebuild()

            mockWebServer.enqueue(
                MockResponse().setResponseCode(200).setBody("""{"gateway_running":true}"""),
            )

            val response = ApiClient.hermesApi.getStatus()
            assertTrue(response.isSuccessful)

            val request = mockWebServer.takeRequest()
            assertEquals("Bearer $rawToken", request.getHeader("Authorization"))
        }

    @Test
    fun testAuthInterceptor_omitsBearerInGatedModeEvenWithToken() =
        runTest {
            // Gated (basic-auth cookie) mode: wsAuthParam == "ticket". The mobile
            // still stores the WS ticket as the token, but stamping it as a Bearer
            // header 401s on the live dashboard (verified 2026-07-23) — the session
            // cookie in the shared jar is the only valid REST credential.
            every { AuthManager.getToken() } returns "ws-ticket-abc123"
            every { AuthManager.isGatedMode() } returns true

            ApiClient.rebuild()

            mockWebServer.enqueue(
                MockResponse().setResponseCode(200).setBody("""{"gateway_running":true}"""),
            )

            val response = ApiClient.hermesApi.getStatus()
            assertTrue(response.isSuccessful)

            val request = mockWebServer.takeRequest()
            // No Bearer header must be sent in gated mode.
            assertNull(request.getHeader("Authorization"))
        }

    @Test
    fun testAuthInterceptor_stampsBearerInLoopbackMode() =
        runTest {
            // Loopback token mode: wsAuthParam != "ticket" → Bearer header required.
            every { AuthManager.getToken() } returns "loopback-token-xyz"
            every { AuthManager.isGatedMode() } returns false

            ApiClient.rebuild()

            mockWebServer.enqueue(
                MockResponse().setResponseCode(200).setBody("""{"gateway_running":true}"""),
            )

            val response = ApiClient.hermesApi.getStatus()
            assertTrue(response.isSuccessful)

            val request = mockWebServer.takeRequest()
            assertEquals("Bearer loopback-token-xyz", request.getHeader("Authorization"))
        }

    @Test
    fun testAuthInterceptor_refreshesExpiredDashboardTokenAndRetries() =
        runTest {
            var savedToken = "expired-token"
            every { AuthManager.getToken() } answers { savedToken }
            every { AuthManager.setToken(any()) } answers { savedToken = firstArg() }
            every { AuthManager.getSessionCookie() } returns null

            ApiClient.rebuild()

            mockWebServer.enqueue(MockResponse().setResponseCode(401))
            mockWebServer.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setBody("""<script>window.__HERMES_SESSION_TOKEN__ = "fresh-token";</script>"""),
            )
            mockWebServer.enqueue(
                MockResponse().setResponseCode(200).setBody("""{"sessions":[],"total":0}"""),
            )

            val response = ApiClient.hermesApi.getSessions()

            assertTrue(response.isSuccessful)
            assertEquals("fresh-token", savedToken)
            assertEquals("Bearer expired-token", mockWebServer.takeRequest().getHeader("Authorization"))
            assertEquals("/", mockWebServer.takeRequest().path)
            assertEquals("Bearer fresh-token", mockWebServer.takeRequest().getHeader("Authorization"))
        }

    @Test
    fun testAuthInterceptor_keepsTokenFromAnotherServerAfterASwitch() =
        runTest {
            every { AuthManager.getToken() } returns "token-of-the-new-server"
            every { AuthManager.getSessionCookie() } returns null
            ApiClient.rebuild()
            val oldService = ApiClient.hermesApi

            // The connection was switched; a call prepared on the old service still goes to the old server.
            every { AuthManager.getBaseUrl() } returns "https://other.example/"
            mockWebServer.enqueue(MockResponse().setResponseCode(200).setBody("""{"gateway_running":true}"""))
            oldService.getStatus()

            assertNull(mockWebServer.takeRequest().getHeader("Authorization"))
        }

    @Test
    fun createTempService_sendsBearerWithoutTouchingGlobalInstanceOrCookies() =
        runTest {
            every { AuthManager.getToken() } returns "global-token"
            every { AuthManager.getSessionCookie() } returns null
            ApiClient.rebuild()
            val temp = ApiClient.createTempService(mockWebServer.url("/").toString(), "temp-token")

            mockWebServer.enqueue(MockResponse().setResponseCode(200).setBody("""{"gateway_running":true}"""))
            val tempResponse = temp.getStatus()
            assertTrue(tempResponse.isSuccessful)
            val tempRequest = mockWebServer.takeRequest()
            assertEquals("Bearer temp-token", tempRequest.getHeader("Authorization"))
            assertNull(tempRequest.getHeader("Cookie"))

            val blankTemp = ApiClient.createTempService(mockWebServer.url("/").toString(), "")
            mockWebServer.enqueue(MockResponse().setResponseCode(200).setBody("""{"gateway_running":true}"""))
            assertTrue(blankTemp.getStatus().isSuccessful)
            assertNull(mockWebServer.takeRequest().getHeader("Authorization"))

            mockWebServer.enqueue(MockResponse().setResponseCode(200).setBody("""{"gateway_running":true}"""))
            assertTrue(ApiClient.hermesApi.getStatus().isSuccessful)
            assertEquals("Bearer global-token", mockWebServer.takeRequest().getHeader("Authorization"))
        }

    @Test
    fun longRunningAndKanbanClients_respectAuthModeAndTimeout() =
        runTest {
            every { AuthManager.getToken() } returns "loopback-token"
            every { AuthManager.isGatedMode() } returns false
            ApiClient.rebuild()

            assertSame(ApiClient.hermesApi, ApiClient.kanbanApi)

            val transcription = ApiClient.transcriptionService(12_345L)
            mockWebServer.enqueue(MockResponse().setResponseCode(200).setBody("""{"gateway_running":true}"""))
            assertTrue(transcription.getStatus().isSuccessful)
            assertEquals("Bearer loopback-token", mockWebServer.takeRequest().getHeader("Authorization"))

            val longRetrofit = ApiClient.longRunningRetrofit(12_345L)
            assertEquals(mockWebServer.url("/"), longRetrofit.baseUrl())

            every { AuthManager.isGatedMode() } returns true
            val longKanban = ApiClient.longRunningKanbanService(12_345L)
            mockWebServer.enqueue(MockResponse().setResponseCode(200).setBody("""{"boards":[]}"""))
            assertTrue(longKanban.getBoards().isSuccessful)
            assertNull(mockWebServer.takeRequest().getHeader("Authorization"))
        }

    @Test
    fun rebuild_switchesEndpointCleanly() =
        runTest {
            val secondServer = MockWebServer()
            secondServer.start()
            try {
                every { AuthManager.getToken() } returns "tok-1"
                every { AuthManager.getSessionCookie() } returns null
                ApiClient.rebuild()
                mockWebServer.enqueue(MockResponse().setResponseCode(200).setBody("""{"gateway_running":true}"""))
                assertTrue(ApiClient.hermesApi.getStatus().isSuccessful)
                assertEquals("Bearer tok-1", mockWebServer.takeRequest().getHeader("Authorization"))

                every { AuthManager.getBaseUrl() } returns secondServer.url("/").toString()
                every { AuthManager.getToken() } returns "tok-2"
                ApiClient.rebuild()
                secondServer.enqueue(MockResponse().setResponseCode(200).setBody("""{"gateway_running":true}"""))
                assertTrue(ApiClient.hermesApi.getStatus().isSuccessful)
                assertEquals("Bearer tok-2", secondServer.takeRequest().getHeader("Authorization"))
            } finally {
                secondServer.shutdown()
            }
        }
}
