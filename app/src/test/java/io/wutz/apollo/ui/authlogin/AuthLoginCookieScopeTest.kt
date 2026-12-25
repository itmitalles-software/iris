package io.wutz.apollo.ui.authlogin

import android.app.Application
import android.util.Log
import androidx.lifecycle.viewModelScope
import io.mockk.Runs
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import io.mockk.verify
import io.wutz.apollo.data.config.CleartextPolicy
import io.wutz.apollo.data.config.ServerEndpoint
import io.wutz.apollo.data.local.AuthManager
import io.wutz.apollo.data.remote.CookieManager
import io.wutz.apollo.data.remote.FakeEncryptedCookieStore
import io.wutz.apollo.data.remote.OkHttpProvider
import io.wutz.apollo.data.remote.PersistentCookieJar
import io.wutz.apollo.data.remote.SESSION_COOKIE_NAME
import io.wutz.apollo.data.session.ProfileSwitchCoordinator
import io.wutz.apollo.testutil.drainViewModelScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import okhttp3.Cookie
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import kotlin.concurrent.thread

/**
 * Password login against an address that is not yet the saved base URL (first install, changed
 * server address, http <-> https). The shared cookie jar only serves the active server, so the
 * login must keep its session cookie for the ticket request and commit it only after success.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AuthLoginCookieScopeTest {
    private val oldServer = "https://old.example:9119/"
    private var activeBase = oldServer
    private var ticketAccepted = true
    private var selectedConnection: String? = null

    /** Runs on the server while the ticket, the last request of a sign-in, is being minted. */
    private var onTicketRequest: () -> Unit = {}
    private var status = """{"auth_required":false}"""
    private val store = FakeEncryptedCookieStore()
    private lateinit var jar: PersistentCookieJar
    private lateinit var server: MockWebServer
    private lateinit var viewModel: AuthLoginViewModel

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        server = MockWebServer()
        server.dispatcher =
            object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse =
                    when (request.requestUrl?.encodedPath) {
                        "/api/status" -> {
                            MockResponse().setBody(status)
                        }

                        "/" -> {
                            MockResponse().setBody("<html></html>")
                        }

                        "/api/auth/providers" -> {
                            MockResponse().setBody(
                                """{"providers":[{"name":"nous","display_name":"Nous","supports_password":false}]}""",
                            )
                        }

                        "/auth/native/token" -> {
                            MockResponse().setBody(
                                """{"access_token":"new-session","refresh_token":"r","provider":"nous"}""",
                            )
                        }

                        "/auth/password-login" -> {
                            MockResponse()
                                .setHeader("Set-Cookie", "$SESSION_COOKIE_NAME=new-session; Path=/; HttpOnly")
                                .setBody("""{"ok":true}""")
                        }

                        "/api/auth/ws-ticket" -> {
                            onTicketRequest()
                            val hasSession =
                                request.getHeader("Cookie").orEmpty().contains("$SESSION_COOKIE_NAME=new-session")
                            if (ticketAccepted && hasSession) {
                                MockResponse().setBody("""{"ticket":"ticket-1","ttl_seconds":30}""")
                            } else {
                                MockResponse().setResponseCode(401)
                            }
                        }

                        else -> {
                            MockResponse().setResponseCode(404)
                        }
                    }
            }
        server.start()

        jar =
            PersistentCookieJar(
                store = store,
                storeScope = CoroutineScope(Dispatchers.Unconfined),
                isServerUrl = { CookieManager.isSameServerOriginAndPath(it, activeBase.toHttpUrl()) },
                activeServerOnly = true,
            )
        runBlocking { jar.useStore("server-a") }
        jar.saveFromResponse(
            oldServer.toHttpUrl(),
            listOf(
                Cookie
                    .Builder()
                    .name(SESSION_COOKIE_NAME)
                    .value("old-session")
                    .hostOnlyDomain("old.example")
                    .path("/")
                    .secure()
                    .build(),
            ),
        )
        CookieManager.setJarForTest(jar)

        mockkObject(AuthManager)
        every { AuthManager.getBaseUrl() } answers { activeBase }
        every { AuthManager.getConnectionProfiles() } returns emptyList()
        every { AuthManager.setBaseUrl(any()) } answers {
            activeBase = ServerEndpoint.parse(firstArg(), CleartextPolicy.ALLOW_WITH_WARNING).baseUrl.toString()
        }
        every { AuthManager.setToken(any()) } just Runs
        every { AuthManager.setSessionCookie(any()) } just Runs
        every { AuthManager.setWsAuthParam(any()) } just Runs
        every { AuthManager.getSelectedProfileId() } answers { selectedConnection }
        mockkObject(ProfileSwitchCoordinator)
        coEvery { ProfileSwitchCoordinator.switchConnectionProfile(any()) } just Runs

        mockkObject(OkHttpProvider)
        every { OkHttpProvider.probe } returns OkHttpClient.Builder().cookieJar(jar).build()

        mockkStatic(Log::class)
        every { Log.w(any(), any<String>()) } returns 0
        every { Log.w(any(), any<String>(), any()) } returns 0
        every { Log.d(any(), any()) } returns 0
        every { Log.i(any(), any()) } returns 0
        every { Log.e(any(), any()) } returns 0
        every { Log.e(any(), any(), any()) } returns 0

        viewModel = AuthLoginViewModel(mockk<Application>(relaxed = true))
    }

    @After
    fun tearDown() {
        // Finish the login work still in flight before Main goes away (see drainViewModelScope, #60).
        viewModel.drainViewModelScope()
        server.shutdown()
        CookieManager.resetForTest()
        Dispatchers.resetMain()
        unmockkAll()
    }

    private fun probeAs(expected: DashboardAuthMode) {
        viewModel.onBaseUrlChange(server.url("/").toString())
        viewModel.probe()
        val probed = runBlocking { withTimeout(5_000) { viewModel.uiState.first { !it.probing } } }
        assertEquals(expected, probed.authMode)
    }

    private fun loginWithPassword(): AuthLoginUiState {
        probeAs(DashboardAuthMode.ALL)
        viewModel.onUsernameChange("alice")
        viewModel.onPasswordChange("s3cret")
        viewModel.connect()
        return runBlocking {
            withTimeout(5_000) {
                viewModel.uiState.first { !it.isLoading }
            }
        }
    }

    private fun awaitStoredSession(value: String) {
        runBlocking {
            withTimeout(5_000) {
                while (store.storedHolders("server-a").none { it.value == value }) delay(10)
            }
        }
    }

    @Test
    fun `password login to a not yet saved address mints the ticket and commits the session cookie`() {
        val state = loginWithPassword()

        assertTrue("login must succeed: ${state.errorMessage}", state.connectionSuccess)
        verify { AuthManager.setToken("ticket-1") }
        assertEquals(server.url("/").toString(), activeBase)
        // Committed into the active scope; the previous server's session was replaced.
        assertEquals("new-session", jar.getSessionCookieValue())
        val sent = jar.loadForRequest(server.url("/api/status")).map { it.value }
        assertEquals(listOf("new-session"), sent)
        // The jar persists after the commit returned (on its own scope), so the write can land after the
        // UI state flipped: wait for it instead of racing it (this failed intermittently on CI).
        awaitStoredSession("new-session")
        assertFalse(store.storedHolders("server-a").any { it.value == "old-session" })
    }

    @Test
    fun `failed login keeps the active server's cookies and stores nothing from the attempted address`() {
        ticketAccepted = false
        val before = store.storedHolders("server-a").map { it.name to it.value }

        val state = loginWithPassword()

        assertFalse(state.connectionSuccess)
        verify(exactly = 0) { AuthManager.setBaseUrl(any()) }
        assertEquals(oldServer, activeBase)
        assertEquals("old-session", jar.getSessionCookieValue())
        assertEquals(before, store.storedHolders("server-a").map { it.name to it.value })
        assertTrue(jar.loadForRequest(server.url("/api/status")).isEmpty())
    }

    /** Opens the authorize page like a browser: calls the app's loopback address back with a code. */
    private fun loginWithBrowser(): AuthLoginUiState {
        status = """{"auth_required":true,"auth_providers":["nous"],"auth_flows":["native_pkce"]}"""
        probeAs(DashboardAuthMode.BROWSER)
        viewModel.startBrowserLogin { page ->
            val authorize = page.toHttpUrl()
            val callback =
                authorize
                    .queryParameter("redirect_uri")!!
                    .toHttpUrl()
                    .newBuilder()
                    .addQueryParameter("state", authorize.queryParameter("state"))
                    .addQueryParameter("code", "code-1")
                    .build()
            thread(isDaemon = true) { callback.toUrl().readText() }
        }
        return runBlocking { withTimeout(5_000) { viewModel.uiState.first { !it.isLoading } } }
    }

    private fun assertNothingCommitted(state: AuthLoginUiState) {
        assertFalse(state.connectionSuccess)
        assertFalse(state.browserWaiting)
        verify(exactly = 0) { AuthManager.setBaseUrl(any()) }
        verify(exactly = 0) { AuthManager.setToken(any()) }
        coVerify(exactly = 0) { ProfileSwitchCoordinator.switchConnectionProfile(any()) }
        assertEquals("old-session", jar.getSessionCookieValue())
    }

    @Test
    fun `password login for the previous connection is discarded`() {
        selectedConnection = "server-a"
        onTicketRequest = { selectedConnection = "server-b" }

        assertNothingCommitted(loginWithPassword())
    }

    @Test
    fun `browser login for the previous connection is discarded`() {
        selectedConnection = "server-a"
        onTicketRequest = { selectedConnection = "server-b" }

        assertNothingCommitted(loginWithBrowser())
    }

    @Test
    fun `browser login without any selected connection still signs in`() {
        // The default connection is created and selected while the first sign-in runs.
        onTicketRequest = { selectedConnection = AuthManager.DEFAULT_PROFILE_ID }

        val state = loginWithBrowser()

        assertTrue("login must succeed: ${state.errorMessage}", state.connectionSuccess)
        verify { AuthManager.setToken("ticket-1") }
        assertEquals("new-session", jar.getSessionCookieValue())
    }

    @Test
    fun `choosing a saved connection stops the running sign-in`() {
        onTicketRequest = { viewModel.useExistingProfile("server-b") }

        loginWithPassword()
        // Wait for the sign-in to end by itself instead of cancelling it here.
        runBlocking {
            withTimeout(5_000) {
                viewModel.viewModelScope.coroutineContext.job.children
                    .toList()
                    .joinAll()
            }
        }

        verify(exactly = 0) { AuthManager.setToken(any()) }
        verify(exactly = 0) { AuthManager.setBaseUrl(any()) }
        assertEquals("old-session", jar.getSessionCookieValue())
    }
}
