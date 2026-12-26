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
import io.wutz.apollo.R
import io.wutz.apollo.data.config.ServerEndpoint
import io.wutz.apollo.data.local.AuthManager
import io.wutz.apollo.data.model.SessionListResponse
import io.wutz.apollo.data.remote.ApiClient
import io.wutz.apollo.data.remote.CertificateBindings
import io.wutz.apollo.data.remote.ClientCertificates
import io.wutz.apollo.data.remote.HermesApiService
import io.wutz.apollo.data.remote.OkHttpProvider
import io.wutz.apollo.data.remote.await
import io.wutz.apollo.data.session.ProfileSwitchCoordinator
import io.wutz.apollo.testutil.MainDispatcherRule
import io.wutz.apollo.testutil.drainViewModelScope
import io.wutz.apollo.ui.common.UiText
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.withTimeout
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Response
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class AuthLoginViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule(UnconfinedTestDispatcher())
    private lateinit var viewModel: AuthLoginViewModel
    private val app = mockk<Application>(relaxed = true)
    private val mockProbeClient = mockk<OkHttpClient>(relaxed = true)

    @Before
    fun setup() {
        mockkObject(AuthManager)
        every { AuthManager.getBaseUrl() } returns "https://127.0.0.1:9119/"
        every { AuthManager.getConnectionProfiles() } returns emptyList()
        every { AuthManager.getSelectedProfileId() } returns null

        mockkObject(OkHttpProvider)
        every { OkHttpProvider.probe } returns mockProbeClient
        // A sign-in attempt derives its own client (own cookie jar) from the probe client.
        val attemptBuilder = mockk<OkHttpClient.Builder>()
        every { mockProbeClient.newBuilder() } returns attemptBuilder
        every { attemptBuilder.cookieJar(any()) } returns attemptBuilder
        every { attemptBuilder.build() } returns mockProbeClient

        mockkStatic(Log::class)
        mockkStatic("io.wutz.apollo.data.remote.CallExtKt")
        every { android.util.Log.w(any(), any<String>()) } returns 0
        every { android.util.Log.d(any(), any()) } returns 0

        viewModel = AuthLoginViewModel(app)
    }

    @After
    fun teardown() {
        viewModel.clearConnectionState()
        // The view model runs on the real Dispatchers.IO. Let its in-flight work end before the rule resets Main, or the
        // result resumes on an unset Main and fails an unrelated test later in the same JVM (#60).
        viewModel.drainViewModelScope()
        unmockkAll()
    }

    @Test
    fun `onBaseUrlChange updates baseUrl and clears error and auth mode`() {
        viewModel.onBaseUrlChange(" https://192.168.1.100:9119/ ")

        val state = viewModel.uiState.value
        assertEquals("https://192.168.1.100:9119/", state.baseUrl)
        assertNull(state.errorMessage)
        assertNull(state.authMode)
    }

    @Test
    fun `onBaseUrlChange with http sets transport warning`() {
        viewModel.onBaseUrlChange("http://127.0.0.1:9119/")

        val state = viewModel.uiState.value
        assertEquals("http://127.0.0.1:9119/", state.baseUrl)
        assertEquals(ServerEndpoint.CLEARTEXT_WARNING, state.transportWarning)
        assertNull(state.errorMessage)
        assertNull(state.authMode)
    }

    @Test
    fun `clearConnectionState resets connectionSuccess errorMessage and isLoading`() {
        viewModel.clearConnectionState()

        val state = viewModel.uiState.value
        assertFalse(state.connectionSuccess)
        assertFalse(state.isLoading)
        assertNull(state.errorMessage)
    }

    @Test
    fun `probe when status probe throws IOException updates error state`() {
        val mockCall = mockk<okhttp3.Call>()
        every { mockProbeClient.newCall(any()) } returns mockCall
        coEvery { mockCall.await() } throws IOException("Connection refused")

        viewModel.probe()

        val state = runBlocking { viewModel.uiState.first { !it.probing } }
        assertFalse(state.probing)
        assertNull(state.authMode)
        assertEquals(UiText.res(R.string.auth_login_error_unreachable), state.errorMessage)
    }

    @Test
    fun `probe when status probe returns unsuccessful updates error state`() {
        val mockCall = mockk<okhttp3.Call>()
        val mockResponse = mockk<Response>()
        every { mockProbeClient.newCall(any()) } returns mockCall
        coEvery { mockCall.await() } returns mockResponse
        every { mockResponse.isSuccessful } returns false

        viewModel.probe()

        val state = runBlocking { viewModel.uiState.first { !it.probing } }
        assertFalse(state.probing)
        assertNull(state.authMode)
        assertEquals(UiText.res(R.string.auth_login_error_unreachable), state.errorMessage)
    }

    @Test
    fun `missing or rejected client certificate uses the same prompt and localized error`() =
        runBlocking {
            for (alert in listOf(
                "TLSV1_ALERT_CERTIFICATE_REQUIRED",
                "SSLV3_ALERT_BAD_CERTIFICATE",
                "TLSV1_ALERT_UNKNOWN_CA",
            )) {
                val call = mockk<okhttp3.Call>()
                every { mockProbeClient.newCall(any()) } returns call
                coEvery { call.await() } throws IOException("OkHttp wrapper", javax.net.ssl.SSLProtocolException(alert))
                viewModel.probe()
                val state = viewModel.uiState.first { !it.probing }
                withTimeout(5000) { viewModel.certificatePrompt.state.first { it.origin != null } }
                assertEquals(UiText.res(R.string.mtls_prompt_connection_error), state.errorMessage)
                assertEquals(
                    "https://127.0.0.1:9119/",
                    viewModel.certificatePrompt.state.value.origin
                        .toString(),
                )
                viewModel.clearConnectionState()
                assertNull(viewModel.certificatePrompt.state.value.origin)
            }
        }

    @Test
    fun `dismissal preserves the mTLS error and only a manual probe offers the prompt again`() =
        runBlocking {
            val call = mockk<okhttp3.Call>()
            every { mockProbeClient.newCall(any()) } returns call
            coEvery { call.await() } throws javax.net.ssl.SSLProtocolException("SSLV3_ALERT_BAD_CERTIFICATE")
            viewModel.probe()
            viewModel.uiState.first { !it.probing }
            withTimeout(5000) { viewModel.certificatePrompt.state.first { it.origin != null } }
            viewModel.certificatePrompt.reset()
            assertNull(viewModel.certificatePrompt.state.value.origin)
            assertEquals(UiText.res(R.string.mtls_prompt_connection_error), viewModel.uiState.value.errorMessage)
            verify(exactly = 1) { mockProbeClient.newCall(any()) }
            viewModel.probe()
            viewModel.uiState.first { !it.probing }
            withTimeout(5000) { viewModel.certificatePrompt.state.first { it.origin != null } }
            assertEquals("https://127.0.0.1:9119/".toHttpUrl(), viewModel.certificatePrompt.state.value.origin)
            verify(exactly = 2) { mockProbeClient.newCall(any()) }
        }

    @Test
    fun `ordinary TLS error retains original unreachable path without certificate dialog`() {
        val call = mockk<okhttp3.Call>()
        every { mockProbeClient.newCall(any()) } returns call
        coEvery { call.await() } throws javax.net.ssl.SSLHandshakeException("CERTIFICATE_VERIFY_FAILED")
        viewModel.probe()
        val state = runBlocking { viewModel.uiState.first { !it.probing } }
        assertEquals(UiText.res(R.string.auth_login_error_unreachable), state.errorMessage)
        assertNull(viewModel.certificatePrompt.state.value.origin)
    }

    @Test
    fun `the same alert during later homepage token discovery does not offer the dialog`() {
        val statusCall = mockk<okhttp3.Call>()
        val homepageCall = mockk<okhttp3.Call>()
        every { mockProbeClient.newCall(match { it.url.encodedPath == "/api/status" }) } returns statusCall
        every { mockProbeClient.newCall(match { it.url.encodedPath == "/" }) } returns homepageCall
        val response = mockk<Response>()
        every { response.isSuccessful } returns true
        every { response.body.string() } returns """{"auth_required":false}"""
        coEvery { statusCall.await() } returns response
        coEvery { homepageCall.await() } throws javax.net.ssl.SSLProtocolException("TLSV1_ALERT_CERTIFICATE_REQUIRED")
        viewModel.probe()
        val state = runBlocking { viewModel.uiState.first { !it.probing } }
        assertEquals(DashboardAuthMode.ALL, state.authMode)
        assertNull(viewModel.certificatePrompt.state.value.origin)
    }

    @Test
    fun `address edit and navigation invalidate a pending prompt`() =
        runBlocking {
            for (leave in listOf(false, true)) {
                val started = CompletableDeferred<Unit>()
                val release = CompletableDeferred<Unit>()
                val call = mockk<okhttp3.Call>()
                every { mockProbeClient.newCall(any()) } returns call
                coEvery { call.await() } coAnswers {
                    started.complete(Unit)
                    release.await()
                    throw javax.net.ssl.SSLProtocolException("TLSV1_ALERT_CERTIFICATE_REQUIRED")
                }
                viewModel.probe()
                withTimeout(5000) { started.await() }
                if (leave) viewModel.clearConnectionState() else viewModel.onBaseUrlChange("https://other.test:9443/")
                release.complete(Unit)
                withTimeout(5000) { viewModel.uiState.first { !it.probing } }
                assertNull(viewModel.certificatePrompt.state.value.origin)
            }
        }

    @Test
    fun `successful save replaces only the matching binding clears old error and preserves later failures`() =
        runBlocking {
            val origin = "https://example.test:8443/".toHttpUrl()
            val expected = mapOf(origin.toString() to "old", "https://example.test:9443/" to "other-port")
            val bindings = CertificateBindings(initial = expected, persist = { _, _ -> }, invalidate = {})
            mockkObject(ClientCertificates)
            every { ClientCertificates.state } returns bindings.state
            coEvery { ClientCertificates.verifyCandidate(origin, "candidate") } returns Unit
            every { ClientCertificates.save(origin, origin, "candidate", expected) } answers {
                bindings.save(origin, origin, "candidate", expected)
            }
            val call = mockk<okhttp3.Call>()
            every { mockProbeClient.newCall(any()) } returns call
            coEvery { call.await() } throws javax.net.ssl.SSLProtocolException("TLSV1_ALERT_UNKNOWN_CA")
            viewModel.onBaseUrlChange(origin.toString())
            viewModel.probe()
            viewModel.uiState.first { !it.probing }
            withTimeout(5000) { viewModel.certificatePrompt.state.first { it.origin != null } }
            assertEquals(UiText.res(R.string.mtls_prompt_connection_error), viewModel.uiState.value.errorMessage)
            viewModel.certificatePrompt.selected(
                requireNotNull(viewModel.certificatePrompt.beginSelection()),
                "candidate",
                true,
            )
            viewModel.saveCertificate()
            withTimeout(5000) { viewModel.certificatePrompt.state.first { it.savedOrigin != null } }
            verify(exactly = 1) { ClientCertificates.save(origin, origin, "candidate", expected) }
            assertEquals(expected + (origin.toString() to "candidate"), bindings.state.value)
            assertNull(viewModel.uiState.value.errorMessage)
            verify(exactly = 1) { mockProbeClient.newCall(any()) }

            coEvery { call.await() } throws IOException("Connection refused")
            viewModel.probe()
            viewModel.uiState.first { !it.probing }
            assertEquals(UiText.res(R.string.auth_login_error_unreachable), viewModel.uiState.value.errorMessage)
            assertNull(viewModel.certificatePrompt.state.value.origin)
            verify(exactly = 2) { mockProbeClient.newCall(any()) }
        }

    @Test
    fun `failed replacement keeps the old binding and connection error until a successful save`() =
        runBlocking {
            val origin = "https://127.0.0.1:9119/".toHttpUrl()
            val expected = mapOf(origin.toString() to "old", "https://127.0.0.1:9443/" to "other-port")
            val bindings = CertificateBindings(initial = expected, persist = { _, _ -> }, invalidate = {})
            mockkObject(ClientCertificates)
            every { ClientCertificates.state } returns bindings.state
            val call = mockk<okhttp3.Call>()
            every { mockProbeClient.newCall(any()) } returns call
            coEvery { call.await() } throws javax.net.ssl.SSLProtocolException("SSLV3_ALERT_BAD_CERTIFICATE")
            viewModel.probe()
            viewModel.uiState.first { !it.probing }
            withTimeout(5000) { viewModel.certificatePrompt.state.first { it.origin != null } }
            viewModel.certificatePrompt.selected(
                requireNotNull(viewModel.certificatePrompt.beginSelection()),
                "candidate",
                true,
            )
            coEvery { ClientCertificates.verifyCandidate(origin, "candidate") } throws IOException("TLS rejected")
            viewModel.saveCertificate()
            withTimeout(5000) { viewModel.certificatePrompt.state.first { it.error != null } }
            assertEquals(expected, bindings.state.value)
            assertEquals(origin, viewModel.certificatePrompt.state.value.origin)
            assertEquals(UiText.res(R.string.mtls_prompt_connection_error), viewModel.uiState.value.errorMessage)
            assertNull(viewModel.certificatePrompt.state.value.savedOrigin)
            verify(exactly = 0) { ClientCertificates.save(any(), any(), any(), any()) }

            coEvery { ClientCertificates.verifyCandidate(origin, "candidate") } returns Unit
            every { ClientCertificates.save(origin, origin, "candidate", expected) } throws
                IOException("Storage failed")
            viewModel.saveCertificate()
            withTimeout(5000) {
                viewModel.certificatePrompt.state.first { it.error == R.string.mtls_prompt_verification_details }
            }
            assertEquals(expected, bindings.state.value)
            assertEquals(UiText.res(R.string.mtls_prompt_connection_error), viewModel.uiState.value.errorMessage)
            assertNull(viewModel.certificatePrompt.state.value.savedOrigin)
        }

    // ── deriveAuthMode (authoritative /api/status mapping) ──

    @Test
    fun `deriveAuthMode gate down returns ALL sentinel`() {
        assertEquals(
            DashboardAuthMode.ALL,
            viewModel.deriveAuthMode(authRequired = false, providers = emptyList()),
        )
    }

    private val basic = AuthProviderOption("basic", "Username & Password", supportsPassword = true)
    private val oidc = AuthProviderOption("self-hosted", "Self-Hosted OIDC", supportsPassword = false)
    private val nous = AuthProviderOption("nous", "Nous Research", supportsPassword = false)

    @Test
    fun `deriveAuthMode password provider returns BASIC_AUTH`() {
        assertEquals(
            DashboardAuthMode.BASIC_AUTH,
            viewModel.deriveAuthMode(authRequired = true, providers = listOf(basic)),
        )
    }

    @Test
    fun `deriveAuthMode OIDC-only dashboard never shows the password form`() {
        assertEquals(DashboardAuthMode.BROWSER, viewModel.deriveAuthMode(authRequired = true, providers = listOf(oidc)))
    }

    @Test
    fun `deriveAuthMode nous provider uses the browser`() {
        assertEquals(DashboardAuthMode.BROWSER, viewModel.deriveAuthMode(authRequired = true, providers = listOf(nous)))
    }

    @Test
    fun `deriveAuthMode gate up with no advertised provider keeps the legacy password form`() {
        assertEquals(
            DashboardAuthMode.BASIC_AUTH,
            viewModel.deriveAuthMode(authRequired = true, providers = emptyList()),
        )
    }

    @Test
    fun `modeForProvider follows supports_password`() {
        assertEquals(DashboardAuthMode.BASIC_AUTH, viewModel.modeForProvider(basic))
        assertEquals(DashboardAuthMode.BROWSER, viewModel.modeForProvider(oidc))
    }

    // ── ALL mode: gate down, token not readable from the dashboard page (review U18) ──

    private fun probeIntoAllMode() {
        val statusCall = mockk<okhttp3.Call>()
        val homepageCall = mockk<okhttp3.Call>()
        every { mockProbeClient.newCall(match { it.url.encodedPath == "/api/status" }) } returns statusCall
        every { mockProbeClient.newCall(match { it.url.encodedPath == "/" }) } returns homepageCall
        val response = mockk<Response>()
        every { response.isSuccessful } returns true
        every { response.body.string() } returns """{"auth_required":false}"""
        coEvery { statusCall.await() } returns response
        coEvery { homepageCall.await() } throws IOException("homepage unavailable")
        viewModel.probe()
        val state = runBlocking { viewModel.uiState.first { !it.probing } }
        assertEquals(DashboardAuthMode.ALL, state.authMode)
    }

    private fun stubSuccessfulTokenLogin(token: String): HermesApiService {
        val tempApi = mockk<HermesApiService>()
        coEvery { tempApi.getSessions() } returns retrofit2.Response.success(mockk<SessionListResponse>(relaxed = true))
        mockkObject(ApiClient)
        every { ApiClient.createTempService(any(), token) } returns tempApi
        every { AuthManager.setBaseUrl(any()) } just Runs
        every { AuthManager.setToken(any()) } just Runs
        every { AuthManager.setSessionCookie(any()) } just Runs
        every { AuthManager.setWsAuthParam(any()) } just Runs
        every { AuthManager.getSelectedProfileId() } returns null
        mockkObject(ProfileSwitchCoordinator)
        coEvery { ProfileSwitchCoordinator.switchConnectionProfile(any()) } just Runs
        return tempApi
    }

    @Test
    fun `ALL mode connects with the entered session token`() {
        probeIntoAllMode()
        val tempApi = stubSuccessfulTokenLogin("tok-123")

        viewModel.onTokenChange("tok-123")
        viewModel.connect()
        val state = runBlocking { withTimeout(5_000) { viewModel.uiState.first { it.connectionSuccess } } }

        assertNull(state.errorMessage)
        coVerify(exactly = 1) { tempApi.getSessions() }
        verify { AuthManager.setToken("tok-123") }
        verify { AuthManager.setWsAuthParam("token") }
        verify { AuthManager.setSessionCookie(null) }
        verify(exactly = 0) { mockProbeClient.newCall(match { it.url.encodedPath == "/auth/password-login" }) }
    }

    @Test
    fun `ALL mode without token or username asks for the token`() {
        probeIntoAllMode()

        viewModel.connect()
        val state = runBlocking { withTimeout(5_000) { viewModel.uiState.first { !it.isLoading } } }

        assertEquals(UiText.res(R.string.auth_login_error_token_required), state.errorMessage)
        assertFalse(state.connectionSuccess)
    }

    // ── Password login through the shared PasswordLoginClient ──

    private fun stubCall(
        path: String,
        code: Int,
        body: String = "",
    ) {
        val call = mockk<okhttp3.Call>()
        every { mockProbeClient.newCall(match { it.url.encodedPath == path }) } returns call
        val response = mockk<Response>(relaxed = true)
        every { response.isSuccessful } returns (code in 200..299)
        every { response.code } returns code
        every { response.body.string() } returns body
        coEvery { call.await() } returns response
    }

    @Test
    fun `password login with wrong credentials shows the localized credentials error`() {
        probeIntoAllMode()
        stubCall("/auth/password-login", 401)

        viewModel.onUsernameChange("alice")
        viewModel.onPasswordChange("wrong")
        viewModel.connect()
        val state = runBlocking { withTimeout(5_000) { viewModel.uiState.first { !it.isLoading } } }

        assertEquals(UiText.res(R.string.auth_error_invalid_credentials), state.errorMessage)
        assertFalse(state.connectionSuccess)
        verify(exactly = 0) { mockProbeClient.newCall(match { it.url.encodedPath == "/api/auth/ws-ticket" }) }
    }

    @Test
    fun `password login stores the JSON-decoded ws ticket`() {
        probeIntoAllMode()
        stubSuccessfulTokenLogin("unused")
        stubCall("/auth/password-login", 200)
        stubCall("/api/auth/ws-ticket", 200, """{"ticket":"a\"b","ttl_seconds":30}""")

        viewModel.onUsernameChange("alice")
        viewModel.onPasswordChange("s3cret")
        viewModel.connect()
        val state = runBlocking { withTimeout(5_000) { viewModel.uiState.first { it.connectionSuccess } } }

        assertNull(state.errorMessage)
        verify { AuthManager.setToken("a\"b") }
        verify { AuthManager.setWsAuthParam("ticket") }
    }

    // ── Connection switched while a sign-in is running ──

    @Test
    fun `a token sign-in for the previous connection is discarded`() {
        probeIntoAllMode()
        val tempApi = stubSuccessfulTokenLogin("tok-123")
        every { AuthManager.getSelectedProfileId() } returns "server-a"
        coEvery { tempApi.getSessions() } coAnswers {
            every { AuthManager.getSelectedProfileId() } returns "server-b"
            retrofit2.Response.success(mockk<SessionListResponse>(relaxed = true))
        }

        viewModel.onTokenChange("tok-123")
        viewModel.connect()
        val state = runBlocking { withTimeout(5_000) { viewModel.uiState.first { !it.isLoading } } }

        assertFalse(state.connectionSuccess)
        coVerify(exactly = 1) { tempApi.getSessions() }
        verify(exactly = 0) { AuthManager.setBaseUrl(any()) }
        verify(exactly = 0) { AuthManager.setToken(any()) }
        coVerify(exactly = 0) { ProfileSwitchCoordinator.switchConnectionProfile(any()) }
    }

    // ── Secrets do not outlive the sign-in ──

    @Test
    fun `a successful sign-in clears the secrets and the form starts over`() {
        probeIntoAllMode()
        stubSuccessfulTokenLogin("tok-123")

        viewModel.onPasswordChange("s3cret")
        viewModel.onTokenChange("tok-123")
        viewModel.connect()
        val state = runBlocking { withTimeout(5_000) { viewModel.uiState.first { it.connectionSuccess } } }

        assertEquals("", state.token)
        assertEquals("", state.password)
        viewModel.clearConnectionState()
        assertFalse(viewModel.uiState.value.connectionSuccess)
        assertNull(viewModel.uiState.value.authMode)
        assertEquals("https://127.0.0.1:9119/", viewModel.uiState.value.baseUrl)
    }

    @Test
    fun `a late answer for the previous address does not fill the new form`() {
        val release = CompletableDeferred<Unit>()
        val statusCall = mockk<okhttp3.Call>()
        val homepageCall = mockk<okhttp3.Call>()
        every { mockProbeClient.newCall(match { it.url.encodedPath == "/api/status" }) } returns statusCall
        every { mockProbeClient.newCall(match { it.url.encodedPath == "/" }) } returns homepageCall
        val response = mockk<Response>()
        every { response.isSuccessful } returns true
        every { response.body.string() } returns """{"auth_required":false}"""
        coEvery { statusCall.await() } coAnswers {
            release.await()
            response
        }
        coEvery { homepageCall.await() } throws IOException("homepage unavailable")

        viewModel.probe()
        viewModel.onBaseUrlChange("https://other.test:9443/")
        assertFalse(viewModel.uiState.value.probing)
        release.complete(Unit)
        // Let the first check end; it must not touch the form any more.
        runBlocking {
            withTimeout(5_000) {
                viewModel.viewModelScope.coroutineContext.job.children
                    .toList()
                    .joinAll()
            }
        }

        assertNull(viewModel.uiState.value.authMode)
        assertNull(viewModel.uiState.value.errorMessage)
    }
}
