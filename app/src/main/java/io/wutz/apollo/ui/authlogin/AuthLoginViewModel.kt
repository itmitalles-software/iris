package io.wutz.apollo.ui.authlogin

import android.app.Application
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import io.wutz.apollo.R
import io.wutz.apollo.data.config.CleartextPolicy
import io.wutz.apollo.data.config.ConnectionProfile
import io.wutz.apollo.data.config.ServerEndpoint
import io.wutz.apollo.data.local.AuthManager
import io.wutz.apollo.data.remote.ApiClient
import io.wutz.apollo.data.remote.CallbackPageText
import io.wutz.apollo.data.remote.CertificateOrigin
import io.wutz.apollo.data.remote.ClientCertificates
import io.wutz.apollo.data.remote.CookieManager
import io.wutz.apollo.data.remote.LoginCookieAttempt
import io.wutz.apollo.data.remote.LoopbackCallbackServer
import io.wutz.apollo.data.remote.NativeCallback
import io.wutz.apollo.data.remote.NativePkce
import io.wutz.apollo.data.remote.NativeTokenResult
import io.wutz.apollo.data.remote.OkHttpProvider
import io.wutz.apollo.data.remote.PasswordLoginClient
import io.wutz.apollo.data.remote.WsTicketResult
import io.wutz.apollo.data.remote.await
import io.wutz.apollo.data.remote.isClientCertificateAuthenticationFailure
import io.wutz.apollo.data.remote.nativeAuthorizeUrl
import io.wutz.apollo.data.remote.redeemNativeCode
import io.wutz.apollo.data.remote.requiresLocalNetworkPermission
import io.wutz.apollo.data.remote.safeApiCall
import io.wutz.apollo.data.session.ProfileSwitchCoordinator
import io.wutz.apollo.ui.common.UiText
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException

/**
 * What auth the dashboard requires. Derived authoritatively from
 * `GET /api/status` (`auth_required` + `auth_providers`), not by sniffing
 * redirects — the status JSON is the source of truth.
 */
enum class DashboardAuthMode {
    /** Dashboard has no auth gate (loopback / `--insecure`) — just needs a session token. */
    TOKEN_ONLY,

    /** Dashboard has basic auth (gated `0.0.0.0` bind) — needs username + password. */
    BASIC_AUTH,

    /**
     * No auth gate, but the session token could not be read from the dashboard page: the user enters it.
     * Username + password are only used when no token is entered.
     */
    ALL,

    /**
     * Dashboard signs in through the system browser (OIDC, Nous Portal, ...): the
     * gateway's RFC 8252 native flow (loopback redirect + PKCE, issue #1515).
     */
    BROWSER,
}

data class AuthLoginUiState(
    val baseUrl: String = ServerEndpoint.DEFAULT_BASE_URL,
    val transportWarning: String? = null,
    val token: String = "",
    val username: String = "",
    val password: String = "",
    val isLoading: Boolean = false,
    val probing: Boolean = false,
    val authMode: DashboardAuthMode? = null,
    /** Interactive sign-in options the dashboard advertises; empty until a gated probe succeeds. */
    val providers: List<AuthProviderOption> = emptyList(),
    val selectedProvider: String? = null,
    /** False when the gateway predates the native (browser) login flow. */
    val browserSupported: Boolean = true,
    /** A browser sign-in is in flight and waiting for the redirect back to the app. */
    val browserWaiting: Boolean = false,
    val connectionSuccess: Boolean = false,
    val errorMessage: UiText? = null,
    val loggedInProfiles: List<ConnectionProfile> = emptyList(),
    /** Android 17+: the screen must ask for `ACCESS_LOCAL_NETWORK` before the LAN host can be probed. */
    val lanPermissionNeeded: Boolean = false,
)

class AuthLoginViewModel(
    private val app: Application,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : ViewModel() {
    private val _uiState =
        MutableStateFlow(
            AuthLoginUiState(
                baseUrl = AuthManager.getBaseUrl(),
            ),
        )
    val uiState: StateFlow<AuthLoginUiState> = _uiState.asStateFlow()

    /** Device API level; a field so tests can set it ([Build.VERSION.SDK_INT] cannot be mocked on the JVM). */
    internal var sdkVersion: Int = Build.VERSION.SDK_INT

    private var connectJob: Job? = null
    private var browserJob: Job? = null
    private var refreshedConnectionId: String? = null
    private var refreshedBaseUrl: String? = null
    private var refreshedAuthGeneration: Long? = null

    init {
        loadLoggedInProfiles()
    }

    /** Refresh cached login state when the selected local connection changes or was logged out. */
    fun refreshForSelectedConnection() {
        val selectedConnectionId = AuthManager.getSelectedProfileId()
        val currentBaseUrl = AuthManager.getBaseUrl()
        // Changes with every logout: the form must not offer the credentials typed before it.
        val authGeneration = AuthManager.authGenerationFlow.value
        if (selectedConnectionId == refreshedConnectionId &&
            currentBaseUrl == refreshedBaseUrl &&
            authGeneration == refreshedAuthGeneration
        ) {
            loadLoggedInProfiles()
            return
        }

        refreshedConnectionId = selectedConnectionId
        refreshedBaseUrl = currentBaseUrl
        refreshedAuthGeneration = authGeneration
        cancelPendingSignIn()
        certificatePrompt.reset()
        _uiState.value = AuthLoginUiState(baseUrl = currentBaseUrl)
        loadLoggedInProfiles()
    }

    fun loadLoggedInProfiles() {
        val allProfiles = AuthManager.getConnectionProfiles()
        val loggedIn =
            allProfiles.filter { profile ->
                val token = AuthManager.getProfileToken(profile.id)
                !token.isNullOrBlank()
            }
        _uiState.update { it.copy(loggedInProfiles = loggedIn) }
    }

    /** A sign-in still running belongs to the previous connection or address and must not finish any more. */
    private fun cancelPendingSignIn() {
        connectJob?.cancel()
        browserJob?.cancel()
    }

    fun useExistingProfile(profileId: String) {
        cancelPendingSignIn()
        _uiState.update { it.copy(isLoading = false, browserWaiting = false, token = "", password = "") }
        viewModelScope.launch {
            ProfileSwitchCoordinator.switchConnectionProfile(profileId)
            _uiState.update { it.copy(connectionSuccess = true) }
        }
    }

    companion object {
        private const val TAG = "AuthLoginVM"

        /** The gateway keeps a pending native login for 10 minutes. */
        private const val BROWSER_LOGIN_TIMEOUT_MS = 10 * 60 * 1000L
    }

    private val probeClient: OkHttpClient =
        io.wutz.apollo.data.remote.OkHttpProvider.probe

    /**
     * Password login and ticket mint for one sign-in [attempt]: its own client and cookie jar, so the
     * cookies of the attempted address stay out of the shared jar until the attempt succeeded.
     */
    private fun loginClient(attempt: LoginCookieAttempt): PasswordLoginClient =
        PasswordLoginClient(clientProvider = { attempt.client(probeClient) }, ioDispatcher = ioDispatcher)

    internal val certificatePrompt = CertificatePromptController()

    internal fun saveCertificate() {
        val expected = ClientCertificates.state.value
        certificatePrompt.save(viewModelScope, ClientCertificates::verifyCandidate) { url, alias ->
            val previous = url.takeIf { CertificateOrigin.from(it)!!.storageKey in expected }
            ClientCertificates.save(previous, url, alias, expected)
            _uiState.update { it.copy(errorMessage = null) }
        }
    }

    fun onBaseUrlChange(value: String) {
        certificatePrompt.reset()
        cancelPendingSignIn()
        val trimmed = value.trim()
        val warning =
            runCatching {
                ServerEndpoint.parse(trimmed, CleartextPolicy.ALLOW_WITH_WARNING).securityWarning
            }.getOrNull()
        _uiState.update {
            it.copy(
                baseUrl = trimmed,
                transportWarning = warning,
                errorMessage = null,
                // The answer to a check still running for the previous address is dropped (see probe).
                probing = false,
                authMode = null,
                providers = emptyList(),
                selectedProvider = null,
                browserWaiting = false,
                isLoading = false,
            )
        }
    }

    /** Reset ephemeral connection state (called when screen leaves composition). */
    fun clearConnectionState() {
        certificatePrompt.reset()
        // A browser sign-in keeps running (and keeps its spinner) while the user is away in the browser.
        _uiState.update {
            // After a sign-in the form starts over: its credentials are gone (see commitSignIn), so the
            // address has to be checked again before the next one.
            if (it.connectionSuccess) return@update AuthLoginUiState(it.baseUrl, loggedInProfiles = it.loggedInProfiles)
            it.copy(
                connectionSuccess = false,
                errorMessage = null,
                isLoading = it.browserWaiting,
                lanPermissionNeeded = false,
            )
        }
    }

    fun onProviderSelected(name: String) {
        val state = _uiState.value
        val provider = state.providers.firstOrNull { it.name == name } ?: return
        if (state.browserWaiting) return
        _uiState.update {
            it.copy(selectedProvider = provider.name, authMode = modeForProvider(provider), errorMessage = null)
        }
    }

    fun onTokenChange(value: String) {
        _uiState.update { it.copy(token = value.trim(), errorMessage = null) }
    }

    fun onUsernameChange(value: String) {
        _uiState.update { it.copy(username = value.trim(), errorMessage = null) }
    }

    fun onPasswordChange(value: String) {
        _uiState.update { it.copy(password = value, errorMessage = null) }
    }

    /**
     * Entry point for the probe button, the first request to the entered host. On Android 17 (API 37)
     * a LAN gateway host (private, link-local or CGNAT address, which includes Tailscale) requires the
     * `ACCESS_LOCAL_NETWORK` runtime permission. When it is needed and not granted yet,
     * [AuthLoginUiState.lanPermissionNeeded] asks the screen to show the system prompt instead of
     * dialing out. Loopback and public hosts skip the gate.
     */
    fun requestProbe(context: Context) {
        val baseUrl = _uiState.value.baseUrl
        // The gate resolves the host name (nas.local, MagicDNS), so it must not run on the main thread.
        viewModelScope.launch {
            val needsPermission =
                requiresLocalNetworkPermission(sdkVersion, baseUrl, ioDispatcher) &&
                    ContextCompat.checkSelfPermission(
                        context,
                        android.Manifest.permission.ACCESS_LOCAL_NETWORK,
                    ) != PackageManager.PERMISSION_GRANTED
            if (needsPermission) {
                _uiState.update { it.copy(lanPermissionNeeded = true, errorMessage = null) }
                return@launch
            }
            probe()
        }
    }

    /** Called by the screen after the user answered the local-network prompt. */
    fun onLanPermissionResult(granted: Boolean) {
        if (granted) {
            _uiState.update { it.copy(lanPermissionNeeded = false) }
            probe()
        } else {
            _uiState.update {
                it.copy(
                    lanPermissionNeeded = false,
                    errorMessage = UiText.res(R.string.connect_error_lan_permission_denied),
                )
            }
        }
    }

    /**
     * Step 1: Probe the dashboard to detect what auth it needs.
     *
     * Uses the public `GET /api/status` endpoint as the authoritative source:
     * it reports `auth_required` (gate engaged on non-loopback binds), the
     * provider names and the advertised `auth_flows`. For a gated dashboard the
     * sign-in options come from `GET /api/auth/providers`; each one maps to a
     * [DashboardAuthMode] (password form or system-browser sign-in).
     */
    fun probe() {
        val certificateAttempt = certificatePrompt.reset()
        val state = _uiState.value
        val endpoint =
            runCatching { ServerEndpoint.parseForBuild(state.baseUrl) }.getOrNull()
        if (endpoint == null) {
            _uiState.update { it.copy(errorMessage = UiText.res(R.string.connect_error_url_invalid)) }
            return
        }

        _uiState.update { it.copy(probing = true, errorMessage = null, authMode = null) }

        viewModelScope.launch {
            var certificateFailure = false
            val result =
                withContext(ioDispatcher) {
                    probeDashboardInternal(endpoint) { certificateFailure = true }
                }
            _uiState.update {
                // The form is for another server by now: this answer (and its token) must not end up there.
                if (it.baseUrl != state.baseUrl) return@update it
                it.copy(
                    probing = false,
                    authMode = result?.authMode,
                    providers = result?.providers.orEmpty(),
                    selectedProvider = result?.selectedProvider,
                    browserSupported = result?.browserSupported ?: true,
                    token = result?.extractedToken ?: it.token,
                    errorMessage =
                        if (result == null) {
                            UiText.res(
                                if (certificateFailure) {
                                    R.string.mtls_prompt_connection_error
                                } else {
                                    R.string.auth_login_error_unreachable
                                },
                            )
                        } else {
                            null
                        },
                )
            }
            // Publish the failed probe state before offering the dialog so a fast save cannot be overwritten by it.
            if (certificateFailure) certificatePrompt.offer(certificateAttempt, endpoint.baseUrl)
        }
    }

    /**
     * Result of probing the dashboard.
     */
    private data class ProbeResult(
        val authMode: DashboardAuthMode,
        val extractedToken: String? = null,
        val providers: List<AuthProviderOption> = emptyList(),
        val selectedProvider: String? = null,
        val browserSupported: Boolean = true,
    )

    /**
     * Derives the initial [DashboardAuthMode] from the authoritative `/api/status` gate flag and the
     * advertised sign-in options.
     *
     * - Gate down (loopback / `--insecure`): caller decides TOKEN_ONLY vs ALL
     *   based on whether the SPA embedded a token, so this returns a sentinel
     *   [DashboardAuthMode.ALL] placeholder that [probeDashboardInternal] refines.
     * - Gate up: the first advertised provider decides (password form vs system browser); the user
     *   can switch when several are offered. No providers at all keeps the legacy password form.
     *
     * Internal + pure so it is unit-testable without a live server.
     */
    internal fun deriveAuthMode(
        authRequired: Boolean,
        providers: List<AuthProviderOption>,
    ): DashboardAuthMode =
        if (!authRequired) {
            // Refined by the caller once it knows whether the SPA embedded a token.
            DashboardAuthMode.ALL
        } else {
            providers.firstOrNull()?.let(::modeForProvider) ?: DashboardAuthMode.BASIC_AUTH
        }

    /** A provider that takes a password gets the form; every other provider signs in via the browser. */
    internal fun modeForProvider(provider: AuthProviderOption): DashboardAuthMode =
        if (provider.supportsPassword) DashboardAuthMode.BASIC_AUTH else DashboardAuthMode.BROWSER

    /**
     * Probes `GET /api/status` and derives the [DashboardAuthMode] from the
     * authoritative `auth_required` + `auth_providers` fields.
     *
     * Returns null if the dashboard is unreachable. When [ProbeResult.extractedToken]
     * is non-null, the session token was found embedded in the dashboard SPA HTML
     * (loopback mode only) and can be auto-populated.
     */
    private suspend fun probeDashboardInternal(
        endpoint: ServerEndpoint,
        onCertificateFailure: () -> Unit,
    ): ProbeResult? {
        // Step 1: reachability + auth mode from the public status endpoint.
        val statusJson =
            try {
                val req =
                    Request
                        .Builder()
                        .url(endpoint.resolve("api/status").toString())
                        .get()
                        .build()
                val resp = probeClient.newCall(req).await()
                if (!resp.isSuccessful) return null
                resp.body.string()
            } catch (e: Exception) {
                if (isClientCertificateAuthenticationFailure(endpoint.baseUrl, e)) {
                    onCertificateFailure()
                }
                Log.w(TAG, "Status probe failed: ${e.message}")
                return null // Dashboard unreachable
            }

        val authRequired: Boolean
        val providerNames: List<String>
        val authFlows: Set<String>
        try {
            val node = OkHttpProvider.json.parseToJsonElement(statusJson).jsonObject
            authRequired = node["auth_required"]?.jsonPrimitive?.content?.toBooleanStrictOrNull() ?: false
            providerNames =
                node["auth_providers"]
                    ?.jsonArray
                    ?.mapNotNull { it.jsonPrimitive.content }
                    .orEmpty()
            authFlows = parseAuthFlows(node["auth_flows"]?.jsonArray)
        } catch (e: Exception) {
            Log.w(TAG, "Status parse failed: ${e.message}")
            return null
        }

        // No gate (loopback / --insecure): token mode. Try to grab the embedded token.
        if (!authRequired) {
            var extractedToken: String? = null
            try {
                val spaReq =
                    Request
                        .Builder()
                        .url(endpoint.resolve("").toString())
                        .get()
                        .build()
                val spaResp = probeClient.newCall(spaReq).await()
                val body = spaResp.body.string()
                val tokenMatch = Regex("""__HERMES_SESSION_TOKEN__\s*=\s*"([^"]+)"""").find(body)
                extractedToken = tokenMatch?.groupValues?.getOrNull(1)
            } catch (e: Exception) {
                Log.w(TAG, "SPA token extraction failed: ${e.message}")
            }
            val mode =
                if (extractedToken != null) {
                    DashboardAuthMode.TOKEN_ONLY
                } else {
                    DashboardAuthMode.ALL
                }
            return ProbeResult(authMode = mode, extractedToken = extractedToken)
        }

        // Gate engaged (non-loopback bind). The dedicated endpoint says which providers take a
        // password; the bare status names are only a fallback for gateways that lack it.
        val providers = fetchAuthProviders(endpoint) ?: providersFromStatusNames(providerNames)
        val selected = providers.firstOrNull()
        return ProbeResult(
            authMode = deriveAuthMode(authRequired, providers),
            providers = providers,
            selectedProvider = selected?.name,
            browserSupported = "native_pkce" in authFlows,
        )
    }

    private suspend fun fetchAuthProviders(endpoint: ServerEndpoint): List<AuthProviderOption>? =
        try {
            val req =
                Request
                    .Builder()
                    .url(endpoint.resolve("api/auth/providers").toString())
                    .get()
                    .build()
            probeClient.newCall(req).await().use { resp ->
                if (resp.isSuccessful) parseAuthProviders(resp.body.string()) else null
            }
        } catch (e: IOException) {
            Log.w(TAG, "Provider list fetch failed: ${e.message}")
            null
        }

    /**
     * Result of a successful connect attempt.
     */
    private data class ConnectResult(
        /** WS credential: session token (loopback) or WS ticket (gated). */
        val wsCredential: String,
        /** Cookies of a password login, committed once the endpoint is the saved base URL. */
        val loginCookies: LoginCookieAttempt? = null,
    )

    /**
     * The connection a sign-in is started for: its id (none selected means the default one, which the
     * first sign-in creates) and its saved address.
     */
    private data class SignInTarget(
        val connectionId: String,
        val savedBaseUrl: String,
    )

    private fun currentSignInTarget(): SignInTarget =
        SignInTarget(
            connectionId = AuthManager.getSelectedProfileId() ?: AuthManager.DEFAULT_PROFILE_ID,
            savedBaseUrl = AuthManager.getBaseUrl(),
        )

    /**
     * Saves a successful sign-in to the selected connection and connects. When that is no longer the
     * [target] the sign-in was started for, the result is dropped: it would overwrite the address and
     * login of another connection. Once started the commit runs to its end, so a cancelled job cannot
     * leave a connection with a new address and an old login.
     */
    private suspend fun commitSignIn(
        target: SignInTarget,
        baseUrl: String,
        credential: String,
        loginCookies: LoginCookieAttempt?,
        tokenMode: Boolean,
    ) = withContext(NonCancellable) {
        if (currentSignInTarget() != target) {
            _uiState.update { it.copy(isLoading = false, browserWaiting = false) }
            return@withContext
        }
        AuthManager.setBaseUrl(baseUrl)
        loginCookies?.let(CookieManager::commitLoginAttempt)
        AuthManager.setToken(credential)
        if (tokenMode) {
            // Loopback mode — no session cookie; ensure any stale one
            // is cleared so the jar only sends the Bearer token.
            AuthManager.setSessionCookie(null)
            AuthManager.setWsAuthParam("token")
        } else {
            // Gated: the session cookie of the login attempt was committed to
            // the shared CookieJar above (issue #470), so switch the WS auth
            // param to the ticket minted with it.
            AuthManager.setWsAuthParam("ticket")
        }
        ProfileSwitchCoordinator.switchConnectionProfile(AuthManager.getSelectedProfileId())
        _uiState.update {
            it.copy(
                isLoading = false,
                browserWaiting = false,
                connectionSuccess = true,
                // Saved now; the view model outlives the screen and must not keep them.
                token = "",
                password = "",
            )
        }
    }

    /**
     * Step 2: Connect using the detected auth mode.
     */
    fun connect() {
        val state = _uiState.value
        val endpoint =
            runCatching { ServerEndpoint.parseForBuild(state.baseUrl) }.getOrNull()
                ?: return

        // ALL = no auth gate, but the session token could not be read from the dashboard page: the token the
        // user entered is what the dashboard needs. Credentials are only tried when no token was entered.
        val useToken =
            state.authMode == DashboardAuthMode.TOKEN_ONLY ||
                (state.authMode == DashboardAuthMode.ALL && (state.token.isNotBlank() || state.username.isBlank()))

        val target = currentSignInTarget()
        connectJob?.cancel()
        _uiState.update { it.copy(isLoading = true, errorMessage = null) }

        connectJob =
            viewModelScope.launch {
                val result =
                    withContext(ioDispatcher) {
                        when (state.authMode) {
                            DashboardAuthMode.TOKEN_ONLY, DashboardAuthMode.ALL, DashboardAuthMode.BASIC_AUTH -> {
                                if (useToken) {
                                    val token = connectTokenOnly(endpoint, state.token)
                                    if (token != null) ConnectResult(wsCredential = token) else null
                                } else {
                                    connectBasicAuth(endpoint, state.username, state.password, state.selectedProvider)
                                }
                            }

                            DashboardAuthMode.BROWSER -> {
                                // Started through startBrowserLogin(), which needs an Activity to open the browser.
                                _uiState.update { it.copy(isLoading = false) }
                                null
                            }

                            null -> {
                                null
                            }
                        }
                    }

                if (result != null) {
                    commitSignIn(target, state.baseUrl, result.wsCredential, result.loginCookies, tokenMode = useToken)
                }
            }
    }

    /**
     * Validate the token by calling /api/status with it.
     */
    private suspend fun connectTokenOnly(
        endpoint: ServerEndpoint,
        token: String,
    ): String? {
        if (token.isBlank()) {
            _uiState.update {
                it.copy(isLoading = false, errorMessage = UiText.res(R.string.auth_login_error_token_required))
            }
            return null
        }

        val tempApi = ApiClient.createTempService(endpoint.baseUrl.toString(), token)
        val result = safeApiCall { tempApi.getSessions() }

        return when (result) {
            is io.wutz.apollo.data.remote.NetworkResult.Success -> {
                token
            }

            is io.wutz.apollo.data.remote.NetworkResult.Failure -> {
                val msg =
                    when (val err = result.error) {
                        is io.wutz.apollo.data.remote.NetworkError.Http -> {
                            when (err.code) {
                                401 -> UiText.res(R.string.connect_error_401)
                                403 -> UiText.res(R.string.connect_error_403)
                                else -> UiText.res(R.string.connect_error_http_code, err.code)
                            }
                        }

                        is io.wutz.apollo.data.remote.NetworkError.AuthExpired -> {
                            UiText.res(R.string.connect_error_401)
                        }

                        is io.wutz.apollo.data.remote.NetworkError.Connection -> {
                            UiText.res(R.string.connect_error_connection_failed, err.cause.message ?: "")
                        }

                        is io.wutz.apollo.data.remote.NetworkError.Unknown -> {
                            UiText.res(R.string.connect_error_connection_failed, err.cause.message ?: "")
                        }
                    }
                _uiState.update { it.copy(isLoading = false, errorMessage = msg) }
                null
            }
        }
    }

    /**
     * Authenticate with basic auth, then mint a WS ticket.
     * Returns the WS ticket and the session cookie for REST auth.
     */
    private suspend fun connectBasicAuth(
        endpoint: ServerEndpoint,
        username: String,
        password: String,
        provider: String?,
    ): ConnectResult? {
        if (username.isBlank()) {
            _uiState.update {
                it.copy(isLoading = false, errorMessage = UiText.res(R.string.auth_login_error_username_required))
            }
            return null
        }
        if (password.isBlank()) {
            _uiState.update {
                it.copy(isLoading = false, errorMessage = UiText.res(R.string.auth_login_error_password_required))
            }
            return null
        }

        // The session cookie lands in the attempt's own jar, which the ticket request uses too.
        val attempt = CookieManager.beginLoginAttempt(endpoint)
        val client = loginClient(attempt)
        val loginFailure = client.login(endpoint, username, password, provider ?: "basic").failureText()
        if (loginFailure != null) {
            _uiState.update { it.copy(isLoading = false, errorMessage = loginFailure) }
            return null
        }
        return mintTicket(endpoint, client)?.copy(loginCookies = attempt)
    }

    /** Mint a WebSocket ticket from the session cookie already in [client]'s attempt jar. */
    private suspend fun mintTicket(
        endpoint: ServerEndpoint,
        client: PasswordLoginClient,
    ): ConnectResult? {
        val result = client.mintTicket(endpoint)
        if (result is WsTicketResult.Success) return ConnectResult(wsCredential = result.ticket)
        _uiState.update { it.copy(isLoading = false, errorMessage = result.failureText()) }
        return null
    }

    /**
     * Sign in through the system browser (RFC 8252: loopback redirect + PKCE) against the selected
     * provider. [openBrowser] receives the authorize URL and must show it in a browser; it may throw
     * if none is available. The flow keeps running while the app is in the background and finishes
     * by installing the same session cookies and WebSocket ticket the password login produces.
     */
    fun startBrowserLogin(openBrowser: (String) -> Unit) {
        val state = _uiState.value
        val provider = state.selectedProvider ?: return
        if (state.authMode != DashboardAuthMode.BROWSER || state.browserWaiting) return
        if (!state.browserSupported) {
            _uiState.update { it.copy(errorMessage = UiText.res(R.string.auth_login_error_browser_unsupported)) }
            return
        }
        val endpoint =
            runCatching { ServerEndpoint.parseForBuild(state.baseUrl) }.getOrNull() ?: return

        val target = currentSignInTarget()
        _uiState.update { it.copy(isLoading = true, browserWaiting = true, errorMessage = null) }
        browserJob =
            viewModelScope.launch {
                val outcome =
                    withContext(ioDispatcher) { runBrowserLogin(endpoint, provider, openBrowser) }
                if (outcome.wsTicket != null) {
                    commitSignIn(target, state.baseUrl, outcome.wsTicket, outcome.loginCookies, tokenMode = false)
                } else {
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            browserWaiting = false,
                            errorMessage = outcome.error ?: it.errorMessage,
                        )
                    }
                }
            }
    }

    /** Abort a browser sign-in that is waiting for the redirect. */
    fun cancelBrowserLogin() {
        browserJob?.cancel()
        browserJob = null
        _uiState.update { it.copy(isLoading = false, browserWaiting = false, errorMessage = null) }
    }

    private class BrowserOutcome(
        val wsTicket: String? = null,
        val error: UiText? = null,
        val loginCookies: LoginCookieAttempt? = null,
    )

    private suspend fun runBrowserLogin(
        endpoint: ServerEndpoint,
        provider: String,
        openBrowser: (String) -> Unit,
    ): BrowserOutcome {
        val verifier = NativePkce.randomUrlSafe()
        val clientState = NativePkce.randomUrlSafe()
        val server =
            try {
                LoopbackCallbackServer.open(
                    CallbackPageText(
                        title = app.getString(R.string.app_name),
                        signedIn = app.getString(R.string.native_login_page_signed_in),
                        failed = app.getString(R.string.native_login_page_failed),
                    ),
                )
            } catch (e: IOException) {
                return BrowserOutcome(error = UiText.res(R.string.connect_error_connection_failed, e.message ?: ""))
            }
        return server.use {
            val authorizeUrl =
                nativeAuthorizeUrl(
                    endpoint = endpoint,
                    provider = provider,
                    codeChallenge = NativePkce.challengeFor(verifier),
                    redirectUri = server.redirectUri,
                    state = clientState,
                )
            try {
                openBrowser(authorizeUrl.toString())
            } catch (e: Exception) {
                Log.w(TAG, "Could not open browser: ${e.javaClass.simpleName}")
                return@use BrowserOutcome(error = UiText.res(R.string.auth_login_error_browser_no_browser))
            }
            when (val callback = server.awaitCallback(clientState, BROWSER_LOGIN_TIMEOUT_MS)) {
                is NativeCallback.Code -> {
                    redeemBrowserCode(endpoint, callback.code, verifier)
                }

                is NativeCallback.Denied -> {
                    BrowserOutcome(error = UiText.res(R.string.auth_login_error_browser_denied, callback.error))
                }

                NativeCallback.TimedOut -> {
                    BrowserOutcome(error = UiText.res(R.string.auth_login_error_browser_timeout))
                }

                NativeCallback.Closed -> {
                    BrowserOutcome()
                }
            }
        }
    }

    private suspend fun redeemBrowserCode(
        endpoint: ServerEndpoint,
        code: String,
        verifier: String,
    ): BrowserOutcome {
        // Isolated attempt: the active scope keeps its session cookies until the new ones work.
        val attempt = CookieManager.beginLoginAttempt(endpoint)
        val result =
            try {
                redeemNativeCode(attempt.client(probeClient), endpoint, code, verifier)
            } catch (e: IOException) {
                return BrowserOutcome(
                    error = UiText.res(R.string.connect_error_connection_failed, e.message ?: ""),
                )
            }
        return when (result) {
            is NativeTokenResult.Success -> {
                CookieManager.installNativeSession(result.tokens, endpoint, attempt)
                // A failed mint drops the attempt; the previously active server's cookies stay.
                val ticket = mintTicket(endpoint, loginClient(attempt))
                if (ticket == null) {
                    BrowserOutcome()
                } else {
                    BrowserOutcome(wsTicket = ticket.wsCredential, loginCookies = attempt)
                }
            }

            is NativeTokenResult.HttpError -> {
                BrowserOutcome(error = UiText.res(R.string.connect_error_http_code, result.code))
            }

            NativeTokenResult.Malformed -> {
                BrowserOutcome(error = UiText.res(R.string.auth_login_error_browser_bad_response))
            }
        }
    }
}

class AuthLoginViewModelFactory(
    private val app: Application,
) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T = AuthLoginViewModel(app) as T
}
