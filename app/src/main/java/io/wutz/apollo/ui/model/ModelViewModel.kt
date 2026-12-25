package io.wutz.apollo.ui.model

import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.wutz.apollo.R
import io.wutz.apollo.data.local.AuthManager
import io.wutz.apollo.data.local.DataScope
import io.wutz.apollo.data.model.AuxiliaryTaskAssignment
import io.wutz.apollo.data.model.MoaConfigResponse
import io.wutz.apollo.data.model.ModelAssignmentRequest
import io.wutz.apollo.data.model.ModelInfoResponse
import io.wutz.apollo.data.model.ModelProvider
import io.wutz.apollo.data.model.PinnedModel
import io.wutz.apollo.data.model.ProfileInfo
import io.wutz.apollo.data.model.UpdateProfileModelRequest
import io.wutz.apollo.data.model.withModelInfoCapabilities
import io.wutz.apollo.data.remote.ApiClient
import io.wutz.apollo.data.remote.NetworkResult
import io.wutz.apollo.data.remote.safeApiCall
import io.wutz.apollo.data.ws.ModelCatalogStore
import io.wutz.apollo.data.ws.ModelOptionsRepository
import io.wutz.apollo.ui.common.ToastHost
import io.wutz.apollo.ui.common.clearToast
import io.wutz.apollo.ui.common.toUiText
import io.wutz.apollo.util.UiText
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class AuxTaskInfo(
    val key: String,
    @param:StringRes val labelRes: Int,
    @param:StringRes val hintRes: Int,
)

/**
 * Names for the auxiliary tasks Hermes ships (`_AUX_TASK_SLOTS` in hermes_cli/web_server_config.py; `session_search`
 * exists on older servers only). Which tasks exist is up to the server, so this must not be used as the task list.
 */
private val AUX_TASK_INFOS =
    listOf(
        AuxTaskInfo("vision", R.string.model_aux_vision, R.string.model_aux_vision_hint),
        AuxTaskInfo("compression", R.string.model_aux_compression, R.string.model_aux_compression_hint),
        AuxTaskInfo("skills_hub", R.string.model_aux_skills_hub, R.string.model_aux_skills_hub_hint),
        AuxTaskInfo("approval", R.string.model_aux_approval, R.string.model_aux_approval_hint),
        AuxTaskInfo("mcp", R.string.model_aux_mcp, R.string.model_aux_mcp_hint),
        AuxTaskInfo("title_generation", R.string.model_aux_title_generation, R.string.model_aux_title_generation_hint),
        AuxTaskInfo("review", R.string.model_aux_review, R.string.model_aux_review_hint),
        AuxTaskInfo("voice_chat", R.string.model_aux_voice_chat, R.string.model_aux_voice_chat_hint),
        AuxTaskInfo("triage_specifier", R.string.model_aux_triage_specifier, R.string.model_aux_triage_specifier_hint),
        AuxTaskInfo(
            "kanban_decomposer",
            R.string.model_aux_kanban_decomposer,
            R.string.model_aux_kanban_decomposer_hint,
        ),
        AuxTaskInfo(
            "profile_describer",
            R.string.model_aux_profile_describer,
            R.string.model_aux_profile_describer_hint,
        ),
        AuxTaskInfo("curator", R.string.model_aux_curator, R.string.model_aux_curator_hint),
        AuxTaskInfo("session_search", R.string.model_aux_session_search, R.string.model_aux_session_search_hint),
    ).associateBy { it.key }

/** Name and hint of a known auxiliary task, or null for a task only the server (a plugin) knows. */
internal fun auxTaskInfo(task: String): AuxTaskInfo? = AUX_TASK_INFOS[task]

data class ModelUiState(
    val isLoading: Boolean = false,
    val catalogLoading: Boolean = false,
    val providers: List<ModelProvider> = emptyList(),
    val modelInfo: ModelInfoResponse? = null,
    val activeProfile: ProfileInfo? = null,
    val errorMessage: UiText? = null,
    val toastMessage: UiText? = null,
    val pinnedModels: List<PinnedModel> = emptyList(),
    // Main model
    val mainModelProvider: String = "",
    val mainModelModel: String = "",
    // Auxiliary tasks
    val auxTasks: List<AuxiliaryTaskAssignment> = emptyList(),
    // MOA config
    val moaConfig: MoaConfigResponse? = null,
    // Dialog state
    val showAuxDialog: Boolean = false,
    val showMoaDialog: Boolean = false,
    val showMainModelPicker: Boolean = false,
    val showAuxModelPicker: Boolean = false,
    val auxPickerTask: String = "",
    // Model picker busy (for expensive model confirmation)
    val modelPickerBusy: Boolean = false,
    val modelPickerConfirmMessage: UiText? = null,
    // Pending resolve
    val pendingModelPickerResolve: ((Boolean) -> Unit)? = null,
)

class ModelViewModel(
    private val catalogStore: ModelCatalogStore = ModelCatalogStore.shared,
    private val getCurrentScope: () -> DataScope? = { AuthManager.currentDataScope() },
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val getModelInfoCall: suspend (String?) -> NetworkResult<ModelInfoResponse> = { profile ->
        safeApiCall { ApiClient.hermesApi.getModelInfo(profile) }
    },
) : ViewModel(),
    ToastHost {
    constructor(repository: ModelOptionsRepository) : this(ModelCatalogStore(repository = repository))

    private val _uiState = MutableStateFlow(ModelUiState())
    val uiState: StateFlow<ModelUiState> = _uiState.asStateFlow()
    private var modelInfoJob: Job? = null
    private var modelInfoScope: DataScope? = null

    init {
        _uiState.update { it.copy(pinnedModels = AuthManager.getPinnedModels()) }
        viewModelScope.launch {
            catalogStore.state.collect { catalogState ->
                // Empty state is meaningful: it is how ModelCatalogStore
                // invalidates the previous DataScope. Never ignore it.
                val observedScope = catalogState.scope ?: getCurrentScope()
                val scopeChanged = modelInfoScope != observedScope
                if (scopeChanged) {
                    modelInfoJob?.cancel()
                    modelInfoJob = null
                    modelInfoScope = observedScope
                }
                _uiState.update {
                    val modelInfo = if (scopeChanged) null else it.modelInfo
                    it.copy(
                        providers = catalogState.providers.withModelInfoCapabilities(modelInfo),
                        modelInfo = modelInfo,
                        catalogLoading = catalogState.isRefreshing,
                    )
                }
            }
        }
    }

    fun loadAll(refresh: Boolean = false) {
        _uiState.update { it.copy(isLoading = true, catalogLoading = true, errorMessage = null) }
        loadModelCapabilities()
        viewModelScope.launch {
            // Phase 1: Launch fast lightweight calls first (profiles, aux, moa)
            val activeProfileDeferred =
                async(ioDispatcher) {
                    safeApiCall { ApiClient.hermesApi.getActiveProfile() }
                }
            val profilesDeferred =
                async(ioDispatcher) {
                    safeApiCall { ApiClient.hermesApi.getProfiles() }
                }
            val auxDeferred =
                async(ioDispatcher) {
                    safeApiCall { ApiClient.hermesApi.getAuxiliaryModels() }
                }
            val moaDeferred =
                async(ioDispatcher) {
                    safeApiCall { ApiClient.hermesApi.getMoaModels() }
                }

            // Phase 2: Launch model options concurrently via shared catalog store
            val optionsDeferred =
                async {
                    catalogStore.ensureLoaded(forceRefresh = refresh)
                }

            // Await Phase 1 calls (~40-190ms total) and update UI immediately with available state
            val activeProfileResult = activeProfileDeferred.await()
            val profilesResult = profilesDeferred.await()
            val auxResult = auxDeferred.await()
            val moaResult = moaDeferred.await()

            val activeName =
                if (activeProfileResult is NetworkResult.Success) {
                    activeProfileResult.data.active
                } else {
                    null
                }
            val activeProfile =
                if (profilesResult is NetworkResult.Success && activeName != null) {
                    profilesResult.data.profiles.find { it.name == activeName }
                } else {
                    null
                }
            val mainModel =
                if (auxResult is NetworkResult.Success) {
                    Pair(auxResult.data.main.provider, auxResult.data.main.model)
                } else {
                    Pair("", "")
                }
            val auxTasks =
                if (auxResult is NetworkResult.Success) {
                    auxResult.data.tasks
                } else {
                    emptyList()
                }
            val moaConfig =
                if (moaResult is NetworkResult.Success) {
                    moaResult.data
                } else {
                    null
                }

            // Render Phase 1 results right away so UI controls update without waiting for model options
            _uiState.update {
                it.copy(
                    isLoading = false,
                    activeProfile = activeProfile ?: it.activeProfile,
                    pinnedModels = AuthManager.getPinnedModels(),
                    mainModelProvider = mainModel.first,
                    mainModelModel = mainModel.second,
                    auxTasks = auxTasks,
                    moaConfig = moaConfig ?: it.moaConfig,
                )
            }

            // Await Phase 2 (model catalog option provider tree)
            val optionsResult = optionsDeferred.await()
            when (optionsResult) {
                is NetworkResult.Success -> {
                    // ModelCatalogStore.state is the single source of truth.
                    // Do not independently republish a result here because a
                    // DataScope switch may have invalidated it meanwhile.
                }

                is NetworkResult.Failure -> {
                    _uiState.update {
                        it.copy(
                            catalogLoading = false,
                            errorMessage =
                                if (it.providers.isEmpty() && it.mainModelProvider.isEmpty()) {
                                    UiText.res(R.string.model_msg_load_options_failed, optionsResult.error.toUiText())
                                } else {
                                    null
                                },
                        )
                    }
                }
            }
        }
    }

    /** Fast refresh after model assignments/updates without re-fetching full provider catalog. */
    fun loadQuick() {
        loadModelCapabilities(clearExisting = true)
        viewModelScope.launch {
            val activeProfileDeferred =
                async(ioDispatcher) {
                    safeApiCall { ApiClient.hermesApi.getActiveProfile() }
                }
            val profilesDeferred =
                async(ioDispatcher) {
                    safeApiCall { ApiClient.hermesApi.getProfiles() }
                }
            val auxDeferred =
                async(ioDispatcher) {
                    safeApiCall { ApiClient.hermesApi.getAuxiliaryModels() }
                }

            val activeProfileResult = activeProfileDeferred.await()
            val profilesResult = profilesDeferred.await()
            val auxResult = auxDeferred.await()

            val activeName =
                if (activeProfileResult is NetworkResult.Success) {
                    activeProfileResult.data.active
                } else {
                    null
                }
            val activeProfile =
                if (profilesResult is NetworkResult.Success && activeName != null) {
                    profilesResult.data.profiles.find { it.name == activeName }
                } else {
                    null
                }
            val mainModel =
                if (auxResult is NetworkResult.Success) {
                    Pair(auxResult.data.main.provider, auxResult.data.main.model)
                } else {
                    Pair("", "")
                }
            val auxTasks =
                if (auxResult is NetworkResult.Success) {
                    auxResult.data.tasks
                } else {
                    emptyList()
                }

            _uiState.update {
                it.copy(
                    activeProfile = activeProfile ?: it.activeProfile,
                    mainModelProvider = mainModel.first,
                    mainModelModel = mainModel.second,
                    auxTasks = auxTasks,
                    modelPickerBusy = false,
                )
            }
        }
    }

    fun loadModelCapabilities(clearExisting: Boolean = false) {
        val requestScope = getCurrentScope()
        if (modelInfoScope != requestScope) {
            modelInfoJob?.cancel()
            modelInfoScope = requestScope
            _uiState.update {
                it.copy(
                    providers = catalogStore.state.value.providers,
                    modelInfo = null,
                )
            }
        } else if (clearExisting) {
            _uiState.update {
                it.copy(
                    providers = catalogStore.state.value.providers,
                    modelInfo = null,
                )
            }
        }

        modelInfoJob?.cancel()
        if (requestScope == null) return
        modelInfoJob =
            viewModelScope.launch(ioDispatcher) {
                val result = getModelInfoCall(requestScope.activeProfileId)
                if (getCurrentScope() != requestScope) return@launch
                if (result is NetworkResult.Success) {
                    _uiState.update {
                        it.copy(
                            providers =
                                catalogStore.state.value.providers
                                    .withModelInfoCapabilities(result.data),
                            modelInfo = result.data,
                        )
                    }
                }
            }
    }

    /** Open the main model picker dialog. */
    fun openMainModelPicker() {
        _uiState.update { it.copy(showMainModelPicker = true) }
    }

    fun closeMainModelPicker() {
        _uiState.update { it.copy(showMainModelPicker = false) }
    }

    /** Set the main model via /api/model/set. */
    fun setMainModel(
        provider: String,
        model: String,
    ) {
        _uiState.update { it.copy(modelPickerBusy = true) }
        viewModelScope.launch {
            val result =
                withContext(ioDispatcher) {
                    safeApiCall {
                        ApiClient.hermesApi.setModelAssignment(
                            ModelAssignmentRequest(
                                scope = "main",
                                provider = provider,
                                model = model,
                            ),
                        )
                    }
                }
            when (result) {
                is NetworkResult.Success -> {
                    val data = result.data
                    if (data.confirm_required == true) {
                        _uiState.update {
                            it.copy(
                                modelPickerConfirmMessage =
                                    data.confirm_message?.let(UiText::raw)
                                        ?: UiText.res(R.string.model_msg_expensive_confirm),
                                pendingModelPickerResolve = { confirmed ->
                                    if (confirmed) {
                                        setMainModelWithConfirm(provider, model)
                                    }
                                    _uiState.update {
                                        it.copy(
                                            modelPickerConfirmMessage = null,
                                            pendingModelPickerResolve = null,
                                        )
                                    }
                                },
                            )
                        }
                    } else {
                        _uiState.update {
                            it.copy(
                                toastMessage = UiText.res(R.string.model_msg_main_set, provider, model),
                                showMainModelPicker = false,
                                modelPickerBusy = false,
                            )
                        }
                        loadQuick()
                    }
                }

                is NetworkResult.Failure -> {
                    _uiState.update {
                        it.copy(
                            toastMessage = UiText.failure(R.string.model_msg_main_set_failed, result.error.toUiText()),
                            modelPickerBusy = false,
                        )
                    }
                }
            }
        }
    }

    private fun setMainModelWithConfirm(
        provider: String,
        model: String,
    ) {
        viewModelScope.launch {
            val result =
                withContext(ioDispatcher) {
                    safeApiCall {
                        ApiClient.hermesApi.setModelAssignment(
                            ModelAssignmentRequest(
                                confirm_expensive_model = true,
                                scope = "main",
                                provider = provider,
                                model = model,
                            ),
                        )
                    }
                }
            when (result) {
                is NetworkResult.Success -> {
                    _uiState.update {
                        it.copy(
                            toastMessage = UiText.res(R.string.model_msg_main_set, provider, model),
                            showMainModelPicker = false,
                            modelPickerBusy = false,
                        )
                    }
                    loadQuick()
                }

                is NetworkResult.Failure -> {
                    _uiState.update {
                        it.copy(
                            toastMessage = UiText.failure(R.string.model_msg_main_set_failed, result.error.toUiText()),
                            modelPickerBusy = false,
                        )
                    }
                }
            }
        }
    }

    fun dismissModelPickerConfirm() {
        _uiState.update {
            it.copy(
                modelPickerConfirmMessage = null,
                pendingModelPickerResolve = null,
                modelPickerBusy = false,
            )
        }
    }

    fun confirmModelPickerExpensive() {
        _uiState.value.pendingModelPickerResolve?.invoke(true)
    }

    // -------------------- Auxiliary tasks --------------------

    fun openAuxDialog() {
        _uiState.update { it.copy(showAuxDialog = true) }
    }

    fun closeAuxDialog() {
        _uiState.update { it.copy(showAuxDialog = false) }
    }

    fun openAuxModelPicker(task: String) {
        _uiState.update { it.copy(showAuxModelPicker = true, auxPickerTask = task) }
    }

    fun closeAuxModelPicker() {
        _uiState.update { it.copy(showAuxModelPicker = false, auxPickerTask = "") }
    }

    /** Set an auxiliary task model override. */
    fun setAuxTask(
        task: String,
        provider: String,
        model: String,
    ) {
        viewModelScope.launch {
            val result =
                withContext(ioDispatcher) {
                    safeApiCall {
                        ApiClient.hermesApi.setModelAssignment(
                            ModelAssignmentRequest(
                                scope = "auxiliary",
                                task = task,
                                provider = provider,
                                model = model,
                            ),
                        )
                    }
                }
            when (result) {
                is NetworkResult.Success -> {
                    _uiState.update {
                        it.copy(
                            toastMessage = UiText.res(R.string.model_msg_aux_set, task, provider, model),
                            showAuxModelPicker = false,
                            auxPickerTask = "",
                        )
                    }
                    loadQuick()
                }

                is NetworkResult.Failure -> {
                    _uiState.update {
                        it.copy(
                            toastMessage = UiText.failure(R.string.model_msg_aux_set_failed, result.error.toUiText()),
                        )
                    }
                }
            }
        }
    }

    /** Reset all auxiliary tasks to auto. */
    fun resetAllAuxTasks() {
        viewModelScope.launch {
            _uiState.update { it.copy(modelPickerBusy = true) }
            val result =
                withContext(ioDispatcher) {
                    safeApiCall {
                        ApiClient.hermesApi.setModelAssignment(
                            ModelAssignmentRequest(
                                scope = "auxiliary",
                                task = "__reset__",
                                provider = "",
                                model = "",
                            ),
                        )
                    }
                }
            when (result) {
                is NetworkResult.Success -> {
                    _uiState.update {
                        it.copy(toastMessage = UiText.res(R.string.model_msg_aux_reset), modelPickerBusy = false)
                    }
                    loadQuick()
                }

                is NetworkResult.Failure -> {
                    _uiState.update {
                        it.copy(
                            toastMessage = UiText.failure(R.string.model_msg_aux_reset_failed, result.error.toUiText()),
                            modelPickerBusy = false,
                        )
                    }
                }
            }
        }
    }

    // -------------------- MOA config --------------------

    fun openMoaDialog() {
        _uiState.update { it.copy(showMoaDialog = true) }
    }

    fun closeMoaDialog() {
        _uiState.update { it.copy(showMoaDialog = false) }
    }

    fun saveMoaConfig(config: MoaConfigResponse) {
        viewModelScope.launch {
            _uiState.update { it.copy(modelPickerBusy = true) }
            val result =
                withContext(ioDispatcher) {
                    safeApiCall {
                        ApiClient.hermesApi.saveMoaModels(config)
                    }
                }
            when (result) {
                is NetworkResult.Success -> {
                    _uiState.update {
                        it.copy(
                            moaConfig = result.data,
                            toastMessage = UiText.res(R.string.model_msg_moa_saved),
                            showMoaDialog = false,
                            modelPickerBusy = false,
                        )
                    }
                }

                is NetworkResult.Failure -> {
                    _uiState.update {
                        it.copy(
                            toastMessage = UiText.failure(R.string.model_msg_moa_save_failed, result.error.toUiText()),
                            modelPickerBusy = false,
                        )
                    }
                }
            }
        }
    }

    // -------------------- Profile model selection (existing) --------------------

    fun selectModel(
        providerSlug: String,
        modelName: String,
    ) {
        viewModelScope.launch {
            val cachedActiveProfileName = _uiState.value.activeProfile?.name
            val activeProfileName =
                if (!cachedActiveProfileName.isNullOrBlank()) {
                    cachedActiveProfileName
                } else {
                    val activeProfileNameResResult =
                        withContext(ioDispatcher) {
                            safeApiCall { ApiClient.hermesApi.getActiveProfile() }
                        }
                    when (activeProfileNameResResult) {
                        is NetworkResult.Failure -> {
                            _uiState.update {
                                it.copy(
                                    toastMessage =
                                        UiText.failure(
                                            R.string.model_msg_active_profile_failed,
                                            activeProfileNameResResult.error.toUiText(),
                                        ),
                                )
                            }
                            return@launch
                        }

                        is NetworkResult.Success -> {
                            activeProfileNameResResult.data.active
                        }
                    }
                }

            val updateResResult =
                withContext(ioDispatcher) {
                    safeApiCall {
                        ApiClient.hermesApi.updateProfileModel(
                            activeProfileName,
                            UpdateProfileModelRequest(providerSlug, modelName),
                        )
                    }
                }
            when (updateResResult) {
                is NetworkResult.Success -> {
                    _uiState.update {
                        it.copy(
                            toastMessage = UiText.res(R.string.model_msg_profile_model_set, modelName),
                        )
                    }
                    loadQuick()
                }

                is NetworkResult.Failure -> {
                    _uiState.update {
                        it.copy(
                            toastMessage =
                                UiText.failure(
                                    R.string.model_msg_profile_model_set_failed,
                                    updateResResult.error.toUiText(),
                                ),
                        )
                    }
                }
            }
        }
    }

    override fun clearToast() {
        _uiState.clearToast { copy(toastMessage = it) }
    }

    companion object {
        private const val MAX_PINNED_MODELS = 15
    }

    fun pinModel(
        providerSlug: String,
        modelName: String,
    ) {
        val currentPinned = _uiState.value.pinnedModels.toMutableList()
        val newPin = PinnedModel(providerSlug, modelName)
        if (currentPinned.contains(newPin)) return
        if (currentPinned.size >= MAX_PINNED_MODELS) {
            _uiState.update {
                it.copy(toastMessage = UiText.plural(R.plurals.model_msg_pin_limit, MAX_PINNED_MODELS))
            }
            return
        }
        currentPinned.add(newPin)
        AuthManager.savePinnedModels(currentPinned)
        _uiState.update { it.copy(pinnedModels = currentPinned) }
    }

    fun unpinModel(
        providerSlug: String,
        modelName: String,
    ) {
        val currentPinned = _uiState.value.pinnedModels.toMutableList()
        val pinToRemove = PinnedModel(providerSlug, modelName)
        if (currentPinned.remove(pinToRemove)) {
            AuthManager.savePinnedModels(currentPinned)
            _uiState.update { it.copy(pinnedModels = currentPinned) }
        }
    }

    fun togglePinModel(
        providerSlug: String,
        modelName: String,
    ) {
        val target = PinnedModel(providerSlug, modelName)
        if (_uiState.value.pinnedModels.contains(target)) {
            unpinModel(providerSlug, modelName)
        } else {
            pinModel(providerSlug, modelName)
        }
    }
}
