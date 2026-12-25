package io.wutz.apollo.ui.plugins

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.wutz.apollo.R
import io.wutz.apollo.data.local.DataScope
import io.wutz.apollo.data.model.MemoryProviderConfigResponse
import io.wutz.apollo.data.model.MemoryProviderConfigUpdateRequest
import io.wutz.apollo.data.model.MemoryProviderSetupRequest
import io.wutz.apollo.data.model.MemoryProviderSetupResponse
import io.wutz.apollo.data.model.MemoryProviderStatusRow
import io.wutz.apollo.data.remote.ApiClient
import io.wutz.apollo.data.remote.NetworkResult
import io.wutz.apollo.data.remote.safeApiCall
import io.wutz.apollo.ui.common.ToastHost
import io.wutz.apollo.ui.common.clearToast
import io.wutz.apollo.ui.common.currentDataScopeOrNull
import io.wutz.apollo.ui.common.toUiText
import io.wutz.apollo.util.UiText
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class MemoryProviderDetailUiState(
    val isLoading: Boolean = false,
    val providerName: String = "",
    val config: MemoryProviderConfigResponse? = null,
    val status: MemoryProviderStatusRow? = null,
    val errorMessage: UiText? = null,
    val toastMessage: UiText? = null,
    /** In-progress edits, keyed by field key. Secrets only hold typed text. */
    val edits: Map<String, String> = emptyMap(),
    val saving: Boolean = false,
    val runningSetup: Boolean = false,
    val setupResult: MemoryProviderSetupResponse? = null,
)

/**
 * Per-memory-provider management — issue #783. Contracts verified against
 * hermes-agent web_server.py (`/api/memory/providers/{name}/config` GET/PUT,
 * `POST .../setup`); mirrors the desktop provider-config-panel (schema fields
 * with existing values, secrets write-only, one-shot setup with inline
 * results). Deliberately avoids an explicit IO hop: Retrofit suspend calls
 * already run off the caller thread, keeping tests free of the static
 * Dispatchers mock that bleeds across test classes.
 *
 * NOTE: this ViewModel is shared across all memory-provider detail nav
 * entries — the app's NavDisplay uses the activity-level ViewModelStoreOwner,
 * so class-keyed `viewModel {}` returns the same instance for every entry.
 * The provider name is therefore NOT a constructor arg; the screen drives
 * [setProvider] + [load] per entry instead (same bug/fix as #782's
 * ToolsetDetailViewModel).
 */
class MemoryProviderDetailViewModel :
    ViewModel(),
    ToastHost {
    private val _uiState = MutableStateFlow(MemoryProviderDetailUiState())
    val uiState: StateFlow<MemoryProviderDetailUiState> = _uiState.asStateFlow()

    private var providerName: String = ""
    private var providerScope: DataScope? = null

    /** Bumped by [setProvider]; a response for an earlier provider or server must not touch the current one's state. */
    private var providerGeneration = 0

    /** Applies [transform] only while the provider of [generation] is still the one shown. */
    private fun updateIfCurrent(
        generation: Int,
        transform: (MemoryProviderDetailUiState) -> MemoryProviderDetailUiState,
    ) {
        if (generation == providerGeneration) _uiState.update(transform)
    }

    /**
     * Point the shared instance at [name] on the current server and profile
     * and drop all state from the previously viewed provider (config, edits,
     * setup result) so one provider's data never bleeds into another, nor
     * into the same provider of another server.
     */
    fun setProvider(name: String) {
        val scope = currentDataScopeOrNull()
        if (name == providerName && scope == providerScope) return
        providerName = name
        providerScope = scope
        providerGeneration++
        _uiState.value = MemoryProviderDetailUiState(providerName = name)
    }

    fun load() {
        val name = providerName
        if (name.isEmpty()) return
        if (_uiState.value.isLoading) return
        val generation = providerGeneration
        _uiState.update { it.copy(isLoading = true, errorMessage = null) }
        viewModelScope.launch {
            // GET /api/memory for the provider's live status row.
            val statusResult = safeApiCall { ApiClient.hermesApi.getMemory() }
            val status =
                when (statusResult) {
                    is NetworkResult.Success -> {
                        statusResult.data.providers.firstOrNull { it.name == name }
                    }

                    else -> {
                        null
                    }
                }
            val configResult = safeApiCall { ApiClient.hermesApi.getMemoryProviderConfig(name) }
            when (configResult) {
                is NetworkResult.Success -> {
                    updateIfCurrent(generation) {
                        it.copy(
                            isLoading = false,
                            providerName = name,
                            config = configResult.data,
                            status = status ?: it.status,
                            edits = seedEdits(configResult.data),
                        )
                    }
                }

                is NetworkResult.Failure -> {
                    updateIfCurrent(generation) {
                        it.copy(
                            isLoading = false,
                            providerName = name,
                            status = status ?: it.status,
                            errorMessage = configResult.error.toUiText(),
                        )
                    }
                }
            }
        }
    }

    /** Field text values; secrets start blank (write-only, never echoed). */
    private fun seedEdits(config: MemoryProviderConfigResponse): Map<String, String> =
        config.fields
            .filter { it.kind != "secret" }
            .associate { it.key to it.value }

    fun setFieldValue(
        key: String,
        value: String,
    ) {
        _uiState.update { it.copy(edits = it.edits + (key to value)) }
    }

    /**
     * Save the edited fields via PUT config. A blank secret means "leave the
     * stored value untouched"; the backend also activates the provider when
     * the write succeeds, so the status row is refreshed afterwards.
     */
    fun saveConfig() {
        val name = providerName
        if (name.isEmpty() || _uiState.value.saving) return
        val state = _uiState.value
        val config = state.config ?: return
        val generation = providerGeneration
        _uiState.update { it.copy(saving = true, errorMessage = null) }
        viewModelScope.launch {
            val values =
                config.fields.associate { field ->
                    when {
                        field.kind == "secret" -> field.key to (state.edits[field.key] ?: "")
                        else -> field.key to (state.edits[field.key] ?: field.value)
                    }
                }
            val result =
                safeApiCall {
                    ApiClient.hermesApi.updateMemoryProviderConfig(
                        name,
                        MemoryProviderConfigUpdateRequest(values),
                    )
                }
            when (result) {
                is NetworkResult.Success -> {
                    updateIfCurrent(generation) {
                        it.copy(
                            saving = false,
                            edits =
                                it.edits.filterKeys { key ->
                                    config.fields.none { f -> f.key == key && f.kind == "secret" }
                                },
                            toastMessage = UiText.res(R.string.plugins_msg_memory_provider_saved),
                        )
                    }
                }

                is NetworkResult.Failure -> {
                    updateIfCurrent(generation) {
                        it.copy(
                            saving = false,
                            toastMessage =
                                UiText.failure(
                                    R.string.plugins_msg_settings_save_failed,
                                    result.error.toUiText(),
                                ),
                        )
                    }
                }
            }
            refreshStatus(name, generation)
        }
    }

    /**
     * Run the provider's setup (installs pip/external dependencies). The
     * backend executes it synchronously and returns per-step results inline.
     */
    fun runSetup() {
        val name = providerName
        if (name.isEmpty() || _uiState.value.runningSetup) return
        val generation = providerGeneration
        _uiState.update { it.copy(runningSetup = true, errorMessage = null) }
        viewModelScope.launch {
            val result =
                safeApiCall {
                    ApiClient.hermesApi.setupMemoryProvider(name, MemoryProviderSetupRequest())
                }
            when (result) {
                is NetworkResult.Success -> {
                    updateIfCurrent(generation) {
                        it.copy(
                            runningSetup = false,
                            setupResult = result.data,
                            toastMessage =
                                if (result.data.ok) {
                                    UiText.res(R.string.plugins_msg_setup_completed)
                                } else {
                                    UiText.res(R.string.plugins_msg_setup_finished_with_failures)
                                },
                        )
                    }
                }

                is NetworkResult.Failure -> {
                    updateIfCurrent(generation) {
                        it.copy(
                            runningSetup = false,
                            toastMessage = UiText.failure(R.string.plugins_msg_setup_failed, result.error.toUiText()),
                        )
                    }
                }
            }
            refreshStatus(name, generation)
        }
    }

    override fun clearToast() {
        _uiState.clearToast { copy(toastMessage = it) }
    }

    private fun refreshStatus(
        name: String,
        generation: Int,
    ) {
        viewModelScope.launch {
            val result = safeApiCall { ApiClient.hermesApi.getMemory() }
            if (result is NetworkResult.Success) {
                val row = result.data.providers.firstOrNull { it.name == name }
                if (row != null) {
                    updateIfCurrent(generation) { it.copy(status = row) }
                }
            }
        }
    }
}

/** Status pill text for a backend provider status; unknown values are shown as sent, with spaces for underscores. */
fun memoryProviderStatusText(status: String): UiText =
    when (status) {
        "ready" -> UiText.res(R.string.plugins_memory_status_ready)
        "needs_config" -> UiText.res(R.string.plugins_memory_status_needs_config)
        "unavailable" -> UiText.res(R.string.plugins_memory_status_unavailable)
        "missing" -> UiText.res(R.string.plugins_memory_status_missing)
        else -> UiText.raw(status.replace('_', ' '))
    }
