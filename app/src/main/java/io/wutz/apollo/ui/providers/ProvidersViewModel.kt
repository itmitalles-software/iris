package io.wutz.apollo.ui.providers

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.wutz.apollo.R
import io.wutz.apollo.data.local.AuthManager
import io.wutz.apollo.data.local.DataScope
import io.wutz.apollo.data.local.SwrCache
import io.wutz.apollo.data.model.CustomEndpoint
import io.wutz.apollo.data.model.CustomEndpointCurrent
import io.wutz.apollo.data.model.CustomEndpointRequest
import io.wutz.apollo.data.model.CustomEndpointValidation
import io.wutz.apollo.data.model.OAuthPollResponse
import io.wutz.apollo.data.model.OAuthProvider
import io.wutz.apollo.data.model.OAuthProvidersResponse
import io.wutz.apollo.data.model.OAuthStartResponse
import io.wutz.apollo.data.model.OAuthSubmitRequest
import io.wutz.apollo.data.remote.ApiClient
import io.wutz.apollo.data.remote.NetworkError
import io.wutz.apollo.data.remote.NetworkResult
import io.wutz.apollo.data.remote.safeApiCall
import io.wutz.apollo.ui.common.ToastHost
import io.wutz.apollo.ui.common.clearToast
import io.wutz.apollo.ui.common.safeLaunchLoad
import io.wutz.apollo.ui.common.safeLaunchSwrLoad
import io.wutz.apollo.ui.common.toUiText
import io.wutz.apollo.util.UiText
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Re-auth flow phase shown in the OAuth dialog. */
enum class OAuthFlowPhase {
    IDLE,
    STARTING,

    /** pkce: browser opened, waiting for the user to paste the callback code. */
    WAITING_CODE,

    /** device_code: user_code + verification_url shown, background poll running. */
    POLLING,

    /** terminal: success — dialog shows a confirmation + Done button. */
    DONE,

    /** terminal: error — dialog stays mounted so the user can read flowErrorMessage + Close. */
    ERROR,

    /** external provider: show the CLI setup command (no network call). */
    SHOW_CLI,
}

data class ProvidersUiState(
    val isLoading: Boolean = false,
    val providers: List<OAuthProvider> = emptyList(),
    val errorMessage: UiText? = null,
    val toastMessage: UiText? = null,
    val actingId: String? = null,
    // ── Re-auth flow ──
    val flowPhase: OAuthFlowPhase = OAuthFlowPhase.IDLE,
    val flowProvider: OAuthProvider? = null,
    val flowStart: OAuthStartResponse? = null,
    val flowSessionId: String = "",
    val flowProviderId: String = "",
    val flowCodeInput: String = "",
    val flowStatus: String = "pending",
    val flowErrorMessage: UiText? = null,
    val flowExpiresIn: UiText? = null,
    // ── Custom OpenAI-compatible endpoints (issue #38) ──
    val custom: CustomEndpointsUiState = CustomEndpointsUiState(),
)

/** Whether the connected Hermes server has the custom-endpoints routes (older ones answer 404/405). */
enum class CustomEndpointsSupport {
    UNKNOWN,
    SUPPORTED,
    UNSUPPORTED,
}

/** Result of the probe that the add dialog requires before it can save. */
sealed interface EndpointValidationState {
    data object Idle : EndpointValidationState

    data object Running : EndpointValidationState

    /** The server answered; [result] may still be a warning or a failure (`ok == false`). */
    data class Done(
        val result: CustomEndpointValidation,
        /** The trimmed base URL that was probed; saving is only allowed for this exact URL. */
        val probedBaseUrl: String,
    ) : EndpointValidationState

    /** The probe request itself failed (network, auth, server error). */
    data class Failed(
        val message: UiText,
    ) : EndpointValidationState
}

/** A destructive or default-changing action that waits for the user's confirmation. */
sealed interface CustomEndpointConfirm {
    val endpoint: CustomEndpoint

    data class Activate(
        override val endpoint: CustomEndpoint,
    ) : CustomEndpointConfirm

    data class Delete(
        override val endpoint: CustomEndpoint,
    ) : CustomEndpointConfirm
}

/**
 * State of the custom-endpoints section. It never holds an API key: the key lives in the add dialog's
 * (non-saveable) composable state and is only handed to [ProvidersViewModel.validateCustomEndpoint] and
 * [ProvidersViewModel.saveCustomEndpoint] for the duration of one request.
 */
data class CustomEndpointsUiState(
    val support: CustomEndpointsSupport = CustomEndpointsSupport.UNKNOWN,
    val isLoading: Boolean = false,
    val endpoints: List<CustomEndpoint> = emptyList(),
    val current: CustomEndpointCurrent = CustomEndpointCurrent(),
    val errorMessage: UiText? = null,
    /** Endpoint id of the activate/delete request in flight. */
    val actingId: String? = null,
    val addOpen: Boolean = false,
    val validation: EndpointValidationState = EndpointValidationState.Idle,
    val saving: Boolean = false,
    val saveError: UiText? = null,
    val confirm: CustomEndpointConfirm? = null,
) {
    /**
     * The section shows once the server proved to have the routes, or when loading failed for another reason
     * (so the user can retry); it stays hidden while that is still unknown and on servers without the routes.
     */
    val visible: Boolean
        get() =
            support == CustomEndpointsSupport.SUPPORTED ||
                (support == CustomEndpointsSupport.UNKNOWN && errorMessage != null)
}

class ProvidersViewModel :
    ViewModel(),
    ToastHost {
    private val _uiState = MutableStateFlow(ProvidersUiState())
    val uiState: StateFlow<ProvidersUiState> = _uiState.asStateFlow()

    private var pollJob: Job? = null

    private var customLoadJob: Job? = null
    private var validateJob: Job? = null

    /** Bumped on a scope switch, so a late custom-endpoint response of the old scope is dropped. */
    private var customGeneration = 0

    /** The in-flight `/oauth/{provider}/start` request; cancelled with the flow it belongs to. */
    private var startJob: Job? = null

    /** Bumped whenever a flow starts or ends, so a late start response of an older flow is ignored. */
    private var flowGeneration = 0

    /** Stops the start request and polling of the current flow. */
    private fun stopFlowJobs() {
        flowGeneration++
        startJob?.cancel()
        startJob = null
        pollJob?.cancel()
    }

    private val providersCache = SwrCache<String, OAuthProvidersResponse>()

    fun clearScopeOwnedState() {
        stopFlowJobs()
        customGeneration++
        customLoadJob?.cancel()
        customLoadJob = null
        validateJob?.cancel()
        validateJob = null
        _uiState.update {
            it.copy(
                isLoading = false,
                providers = emptyList(),
                errorMessage = null,
                flowPhase = OAuthFlowPhase.IDLE,
                flowProvider = null,
                flowErrorMessage = null,
                custom = CustomEndpointsUiState(),
            )
        }
    }

    fun load(forceRefresh: Boolean = false) {
        loadCustomEndpoints()
        safeLaunchSwrLoad(
            cache = providersCache,
            forceRefresh = forceRefresh,
            onCacheHit = { data ->
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        providers = data.providers.orEmpty(),
                        errorMessage = null,
                    )
                }
            },
            apiCall = { safeApiCall { ApiClient.hermesApi.getOAuthProviders() } },
            onStart = {
                _uiState.update { it.copy(isLoading = true, errorMessage = null) }
            },
            onSuccess = { data ->
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        providers = data.providers.orEmpty(),
                    )
                }
            },
            onError = { errorMsg ->
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        errorMessage = UiText.res(R.string.providers_msg_load_failed, errorMsg.toUiText()),
                    )
                }
            },
        )
    }

    /** Disconnect a provider whose credentials are app-managed. */
    fun disconnectProvider(providerId: String) {
        _uiState.update { it.copy(actingId = providerId) }
        safeLaunchLoad(
            apiCall = { safeApiCall { ApiClient.hermesApi.disconnectOAuthProvider(providerId) } },
            onStart = {},
            onSuccess = {
                _uiState.update {
                    it.copy(
                        actingId = null,
                        toastMessage = UiText.res(R.string.providers_msg_disconnected),
                    )
                }
                load(forceRefresh = true)
            },
            onError = { error ->
                _uiState.update {
                    it.copy(
                        actingId = null,
                        toastMessage = UiText.failure(R.string.providers_msg_disconnect_failed, error.toUiText()),
                    )
                }
            },
        )
    }

    // ── Re-auth flow ────────────────────────────────────────────────────

    fun startOAuthFlow(provider: OAuthProvider) {
        // External providers can't be started from the app (backend returns 400 from
        // /start — they must be configured via CLI). Show the CLI command directly instead
        // of firing a request that will just 400 and snap the dialog shut.
        if (provider.flow == "external") {
            _uiState.update {
                it.copy(
                    flowPhase = OAuthFlowPhase.SHOW_CLI,
                    flowProvider = provider,
                    flowProviderId = provider.id,
                    flowStart = null,
                    flowSessionId = "",
                    flowCodeInput = "",
                    flowStatus = "pending",
                    flowErrorMessage = null,
                )
            }
            return
        }
        val phase = _uiState.value.flowPhase
        if (phase == OAuthFlowPhase.STARTING || phase == OAuthFlowPhase.WAITING_CODE ||
            phase == OAuthFlowPhase.POLLING
        ) {
            return
        }
        stopFlowJobs()
        val generation = flowGeneration
        _uiState.update {
            it.copy(
                flowPhase = OAuthFlowPhase.STARTING,
                flowProvider = provider,
                flowProviderId = provider.id,
                flowStart = null,
                flowSessionId = "",
                flowCodeInput = "",
                flowStatus = "pending",
                flowErrorMessage = null,
            )
        }
        startJob =
            viewModelScope.launch {
                val result = safeApiCall { ApiClient.hermesApi.startOAuthLogin(provider.id) }
                // The flow was cancelled, dismissed or replaced meanwhile: its result must not revive it.
                if (generation != flowGeneration || _uiState.value.flowPhase != OAuthFlowPhase.STARTING) {
                    return@launch
                }
                when (result) {
                    is NetworkResult.Success -> {
                        val start = result.data
                        _uiState.update {
                            it.copy(
                                flowPhase =
                                    when (start.flow) {
                                        "pkce" -> OAuthFlowPhase.WAITING_CODE
                                        "device_code" -> OAuthFlowPhase.POLLING
                                        else -> OAuthFlowPhase.IDLE
                                    },
                                flowStart = start,
                                flowSessionId = start.sessionId,
                                flowExpiresIn = formatExpiry(start.expiresIn),
                            )
                        }
                        if (start.flow == "device_code") {
                            pollSession(provider.id, start.sessionId)
                        }
                    }

                    is NetworkResult.Failure -> {
                        _uiState.update {
                            it.copy(
                                flowPhase = OAuthFlowPhase.IDLE,
                                flowErrorMessage = result.error.toUiText(),
                            )
                        }
                    }
                }
            }
    }

    fun onCodeInputChange(code: String) {
        _uiState.update { it.copy(flowCodeInput = code) }
    }

    fun submitOAuthCode() {
        val state = _uiState.value
        val code = state.flowCodeInput.trim()
        if (code.isEmpty()) {
            _uiState.update { it.copy(flowErrorMessage = UiText.res(R.string.providers_msg_paste_code_first)) }
            return
        }
        _uiState.update { it.copy(flowStatus = "pending", flowErrorMessage = null) }
        viewModelScope.launch {
            val result =
                safeApiCall {
                    ApiClient.hermesApi.submitOAuthCode(
                        state.flowProviderId,
                        OAuthSubmitRequest(sessionId = state.flowSessionId, code = code),
                    )
                }
            when (result) {
                is NetworkResult.Success -> {
                    val submit = result.data
                    if (submit.ok) {
                        finishFlow("approved")
                    } else {
                        _uiState.update {
                            it.copy(
                                flowStatus = submit.status ?: "error",
                                flowErrorMessage =
                                    submit.message?.let(UiText::raw)
                                        ?: UiText.res(R.string.providers_msg_submission_rejected),
                            )
                        }
                    }
                }

                is NetworkResult.Failure -> {
                    _uiState.update {
                        it.copy(
                            flowStatus = "error",
                            flowErrorMessage = result.error.toUiText(),
                        )
                    }
                }
            }
        }
    }

    private fun pollSession(
        providerId: String,
        sessionId: String,
    ) {
        pollJob?.cancel()
        pollJob =
            viewModelScope.launch {
                while (_uiState.value.flowPhase == OAuthFlowPhase.POLLING) {
                    delay((_uiState.value.flowStart?.pollInterval ?: 5).toLong() * 1000)
                    val result =
                        safeApiCall {
                            ApiClient.hermesApi.pollOAuthSession(providerId, sessionId)
                        }
                    when (result) {
                        is NetworkResult.Success -> {
                            val poll: OAuthPollResponse? = result.data
                            val status = poll?.status ?: "pending"
                            _uiState.update { it.copy(flowStatus = status) }
                            when (status) {
                                "approved" -> {
                                    finishFlow("approved")
                                    return@launch
                                }

                                "denied", "expired", "error" -> {
                                    _uiState.update {
                                        it.copy(
                                            flowPhase = OAuthFlowPhase.ERROR,
                                            flowStatus = status,
                                            flowErrorMessage =
                                                poll?.errorMessage?.let(UiText::raw)
                                                    ?: UiText.res(R.string.providers_msg_flow_ended, status),
                                        )
                                    }
                                    return@launch
                                }

                                else -> { /* still pending — keep polling */ }
                            }
                        }

                        is NetworkResult.Failure -> {
                            // Tokenless endpoint; a transient failure shouldn't kill the flow.
                            // Continue polling unless it's a hard 4xx.
                            val code = (result.error as? NetworkError.Http)?.code ?: -1
                            if (code in 400..499) {
                                _uiState.update {
                                    it.copy(
                                        flowPhase = OAuthFlowPhase.ERROR,
                                        flowErrorMessage = result.error.toUiText(),
                                    )
                                }
                                return@launch
                            }
                        }
                    }
                }
            }
    }

    private fun finishFlow(status: String) {
        pollJob?.cancel()
        load(forceRefresh = true)
        // Stay on DONE so the dialog can show a success confirmation; the Screen's
        // Done button calls dismissFlow() to reset to IDLE. (Setting IDLE here would
        // conflate with DONE via StateFlow and unmount the dialog before the user sees it.)
        _uiState.update {
            it.copy(
                flowPhase = OAuthFlowPhase.DONE,
                flowStatus = status,
                flowErrorMessage = null,
                toastMessage = UiText.res(R.string.providers_msg_oauth_connected),
            )
        }
    }

    /** Reset the re-auth flow to IDLE, clearing all flow-specific state. */
    fun dismissFlow() {
        stopFlowJobs()
        _uiState.update {
            it.copy(
                flowPhase = OAuthFlowPhase.IDLE,
                flowProvider = null,
                flowStart = null,
                flowSessionId = "",
                flowCodeInput = "",
                flowStatus = "pending",
                flowErrorMessage = null,
            )
        }
    }

    fun cancelOAuthFlow() {
        val sessionId = _uiState.value.flowSessionId
        stopFlowJobs()
        _uiState.update {
            it.copy(
                flowPhase = OAuthFlowPhase.IDLE,
                flowStart = null,
                flowSessionId = "",
                flowCodeInput = "",
                flowStatus = "pending",
                flowErrorMessage = null,
            )
        }
        if (sessionId.isNotEmpty()) {
            viewModelScope.launch {
                safeApiCall { ApiClient.hermesApi.cancelOAuthSession(sessionId) }
            }
        }
    }

    // ── Custom OpenAI-compatible endpoints (issue #38) ──────────────────

    private fun updateCustom(transform: (CustomEndpointsUiState) -> CustomEndpointsUiState) {
        _uiState.update { it.copy(custom = transform(it.custom)) }
    }

    private fun currentScopeOrNull(): DataScope? = runCatching { AuthManager.currentDataScope() }.getOrNull()

    /** True while a response that was requested for [generation] and [scope] still belongs to the screen. */
    private fun isCurrent(
        generation: Int,
        scope: DataScope?,
    ): Boolean = generation == customGeneration && (scope == null || currentScopeOrNull() == scope)

    /** An older server has no such route: 404 (unknown path) or 405. */
    private fun NetworkError.isMissingRoute(): Boolean = this is NetworkError.Http && (code == 404 || code == 405)

    fun loadCustomEndpoints() {
        customLoadJob?.cancel()
        val generation = customGeneration
        val scope = currentScopeOrNull()
        updateCustom { it.copy(isLoading = true, errorMessage = null) }
        customLoadJob =
            viewModelScope.launch {
                val result = safeApiCall { ApiClient.hermesApi.getCustomEndpoints() }
                if (!isCurrent(generation, scope)) return@launch
                when (result) {
                    is NetworkResult.Success -> {
                        updateCustom {
                            it.copy(
                                support = CustomEndpointsSupport.SUPPORTED,
                                isLoading = false,
                                endpoints = result.data.endpoints,
                                current = result.data.current,
                                errorMessage = null,
                            )
                        }
                    }

                    is NetworkResult.Failure -> {
                        if (result.error.isMissingRoute()) {
                            updateCustom {
                                it.copy(
                                    support = CustomEndpointsSupport.UNSUPPORTED,
                                    isLoading = false,
                                    endpoints = emptyList(),
                                    errorMessage = null,
                                )
                            }
                        } else {
                            updateCustom {
                                it.copy(
                                    isLoading = false,
                                    errorMessage =
                                        UiText.res(R.string.providers_custom_load_failed, result.error.toUiText()),
                                )
                            }
                        }
                    }
                }
            }
    }

    fun openAddEndpoint() {
        validateJob?.cancel()
        updateCustom {
            it.copy(
                addOpen = true,
                validation = EndpointValidationState.Idle,
                saving = false,
                saveError = null,
            )
        }
    }

    fun dismissAddEndpoint() {
        if (_uiState.value.custom.saving) return
        validateJob?.cancel()
        updateCustom {
            it.copy(addOpen = false, validation = EndpointValidationState.Idle, saveError = null)
        }
    }

    /** The dialog calls this when the URL or the key changes: an earlier probe says nothing about the new input. */
    fun resetEndpointValidation() {
        validateJob?.cancel()
        updateCustom {
            if (it.validation == EndpointValidationState.Idle && it.saveError == null) {
                it
            } else {
                it.copy(validation = EndpointValidationState.Idle, saveError = null)
            }
        }
    }

    /**
     * Probes the endpoint's `/models` route on the server. [apiKey] is used for this one request only and
     * is not kept anywhere in the state.
     */
    fun validateCustomEndpoint(
        name: String,
        baseUrl: String,
        apiKey: String,
        model: String,
    ) {
        val url = baseUrl.trim()
        if (url.isEmpty() || _uiState.value.custom.saving) return
        validateJob?.cancel()
        val generation = customGeneration
        val scope = currentScopeOrNull()
        updateCustom { it.copy(validation = EndpointValidationState.Running, saveError = null) }
        validateJob =
            viewModelScope.launch {
                val request =
                    CustomEndpointRequest(
                        name = name.trim().ifEmpty { url },
                        baseUrl = url,
                        model = model.trim(),
                        apiKey = apiKey.trim().ifEmpty { null },
                    )
                val result = safeApiCall { ApiClient.hermesApi.validateCustomEndpoint(request) }
                if (!isCurrent(generation, scope)) return@launch
                updateCustom {
                    it.copy(
                        validation =
                            when (result) {
                                is NetworkResult.Success -> {
                                    EndpointValidationState.Done(result.data, probedBaseUrl = url)
                                }

                                is NetworkResult.Failure -> {
                                    EndpointValidationState.Failed(result.error.toUiText())
                                }
                            },
                    )
                }
            }
    }

    /**
     * Saves the endpoint. Only allowed after a probe of exactly this URL; the URL the server resolved
     * during the probe is stored, because the runtime appends its routes to the saved URL verbatim.
     */
    fun saveCustomEndpoint(
        name: String,
        baseUrl: String,
        apiKey: String,
        model: String,
    ) {
        val state = _uiState.value.custom
        val validation = state.validation as? EndpointValidationState.Done ?: return
        val url = baseUrl.trim()
        val chosenModel = model.trim()
        if (state.saving || name.isBlank() || chosenModel.isEmpty() || url != validation.probedBaseUrl) return
        // The server upserts by the slug of the name, so a name that is taken would silently overwrite that endpoint.
        val taken = state.endpoints.firstOrNull { it.hasSameNameAs(name) }
        if (taken != null) {
            updateCustom { it.copy(saveError = UiText.res(R.string.providers_custom_name_taken, taken.displayName)) }
            return
        }
        val generation = customGeneration
        val scope = currentScopeOrNull()
        updateCustom { it.copy(saving = true, saveError = null) }
        viewModelScope.launch {
            val probe = validation.result
            val request =
                CustomEndpointRequest(
                    name = name.trim(),
                    baseUrl = probe.resolvedBaseUrl?.takeIf { it.isNotBlank() } ?: url,
                    model = chosenModel,
                    apiKey = apiKey.trim().ifEmpty { null },
                    models = probe.models.takeIf { it.isNotEmpty() },
                    modelDetails = probe.modelDetails.takeIf { it.isNotEmpty() },
                )
            val result = safeApiCall { ApiClient.hermesApi.saveCustomEndpoint(request) }
            if (!isCurrent(generation, scope)) return@launch
            when (result) {
                is NetworkResult.Success -> {
                    updateCustom {
                        it.copy(
                            support = CustomEndpointsSupport.SUPPORTED,
                            endpoints = result.data.endpoints,
                            current = result.data.current,
                            addOpen = false,
                            saving = false,
                            validation = EndpointValidationState.Idle,
                            saveError = null,
                        )
                    }
                    _uiState.update { it.copy(toastMessage = UiText.res(R.string.providers_custom_msg_saved)) }
                }

                is NetworkResult.Failure -> {
                    updateCustom {
                        it.copy(
                            saving = false,
                            saveError = UiText.res(R.string.providers_custom_msg_save_failed, result.error.toUiText()),
                        )
                    }
                }
            }
        }
    }

    fun requestActivateEndpoint(endpoint: CustomEndpoint) {
        if (_uiState.value.custom.actingId != null) return
        updateCustom { it.copy(confirm = CustomEndpointConfirm.Activate(endpoint)) }
    }

    fun requestDeleteEndpoint(endpoint: CustomEndpoint) {
        if (_uiState.value.custom.actingId != null) return
        updateCustom { it.copy(confirm = CustomEndpointConfirm.Delete(endpoint)) }
    }

    fun dismissEndpointConfirm() {
        updateCustom { it.copy(confirm = null) }
    }

    /** Runs the action the user confirmed in the dialog. */
    fun confirmEndpointAction() {
        val confirm = _uiState.value.custom.confirm ?: return
        if (_uiState.value.custom.actingId != null) return
        val endpoint = confirm.endpoint
        val generation = customGeneration
        val scope = currentScopeOrNull()
        updateCustom { it.copy(confirm = null, actingId = endpoint.id) }
        viewModelScope.launch {
            when (confirm) {
                is CustomEndpointConfirm.Activate -> {
                    val result = safeApiCall { ApiClient.hermesApi.activateCustomEndpoint(endpoint.id) }
                    if (!isCurrent(generation, scope)) return@launch
                    when (result) {
                        is NetworkResult.Success -> {
                            updateCustom { it.copy(actingId = null) }
                            _uiState.update {
                                it.copy(
                                    toastMessage =
                                        UiText.res(R.string.providers_custom_msg_activated, endpoint.displayName),
                                )
                            }
                            loadCustomEndpoints()
                        }

                        is NetworkResult.Failure -> {
                            updateCustom { it.copy(actingId = null) }
                            _uiState.update {
                                it.copy(
                                    toastMessage =
                                        UiText.failure(
                                            R.string.providers_custom_msg_activate_failed,
                                            result.error.toUiText(),
                                        ),
                                )
                            }
                        }
                    }
                }

                is CustomEndpointConfirm.Delete -> {
                    val result = safeApiCall { ApiClient.hermesApi.deleteCustomEndpoint(endpoint.id) }
                    if (!isCurrent(generation, scope)) return@launch
                    when (result) {
                        is NetworkResult.Success -> {
                            updateCustom {
                                it.copy(
                                    actingId = null,
                                    endpoints = result.data.endpoints,
                                    current = result.data.current,
                                )
                            }
                            _uiState.update {
                                it.copy(
                                    toastMessage =
                                        UiText.res(R.string.providers_custom_msg_deleted, endpoint.displayName),
                                )
                            }
                        }

                        is NetworkResult.Failure -> {
                            updateCustom { it.copy(actingId = null) }
                            _uiState.update {
                                it.copy(
                                    toastMessage =
                                        UiText.failure(
                                            R.string.providers_custom_msg_delete_failed,
                                            result.error.toUiText(),
                                        ),
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    override fun clearToast() {
        _uiState.clearToast { copy(toastMessage = it) }
    }

    private fun formatExpiry(seconds: Int?): UiText? {
        if (seconds == null) return null
        val m = seconds / 60
        val s = seconds % 60
        return if (m > 0) {
            UiText.res(R.string.providers_msg_expiry_min_sec, m, s)
        } else {
            UiText.res(R.string.providers_msg_expiry_sec, s)
        }
    }
}
