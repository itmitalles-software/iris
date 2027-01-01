package io.wutz.apollo.ui.cron

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.wutz.apollo.R
import io.wutz.apollo.data.local.DataScope
import io.wutz.apollo.data.local.SwrCache
import io.wutz.apollo.data.model.CronJob
import io.wutz.apollo.data.model.InstantiateBlueprintRequest
import io.wutz.apollo.data.remote.ApiClient
import io.wutz.apollo.data.remote.NetworkResult
import io.wutz.apollo.data.remote.safeApiCall
import io.wutz.apollo.data.ws.ChangeEvents
import io.wutz.apollo.ui.common.ToastHost
import io.wutz.apollo.ui.common.clearToast
import io.wutz.apollo.ui.common.currentDataScopeOrNull
import io.wutz.apollo.ui.common.refreshOnChange
import io.wutz.apollo.ui.common.safeLaunchLoad
import io.wutz.apollo.ui.common.safeLaunchSwrLoad
import io.wutz.apollo.ui.common.toUiText
import io.wutz.apollo.util.UiText
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class CronJobsUiState(
    val isLoading: Boolean = false,
    val jobs: List<CronJob> = emptyList(),
    val errorMessage: UiText? = null,
    val toastMessage: UiText? = null,
    // Delete-confirm state (non-null while the confirm dialog is up)
    val deleteTarget: CronJob? = null,
    // Editor state
    val editorState: CronJobEditorState = CronJobEditorState(),
    /** Form values the editor started with: blank for a new job, else the loaded job. */
    val editorInitial: CronJobEditorState = CronJobEditorState(),
) {
    /** Closing the editor would lose input. */
    val editorHasChanges: Boolean
        get() = editorState.hasChangesFrom(editorInitial)
}

class CronJobsViewModel :
    ViewModel(),
    ToastHost {
    private val _uiState = MutableStateFlow(CronJobsUiState())
    val uiState: StateFlow<CronJobsUiState> = _uiState.asStateFlow()

    private var loadJob: Job? = null
    private var editJobLoad: Job? = null
    internal var ioDispatcher: CoroutineDispatcher = Dispatchers.IO
    private val jobsCache = SwrCache<String, List<CronJob>>()

    fun clearScopeOwnedState() {
        editJobLoad?.cancel()
        editJobLoad = null
        _uiState.update {
            it.copy(
                isLoading = false,
                jobs = emptyList(),
                errorMessage = null,
                deleteTarget = null,
                editorState = CronJobEditorState(),
                editorInitial = CronJobEditorState(),
            )
        }
    }

    init {
        // Issue #784: gateway broadcasts cron.changed — refresh the list
        // silently on change instead of waiting for a manual pull.
        refreshOnChange(
            eventType = ChangeEvents.CRON,
            apiCall = { safeApiCall { ApiClient.hermesApi.getCronJobs() } },
            onSuccess = { data ->
                val jobs = data.orEmpty()
                val requestScope = currentDataScopeOrNull()
                if (requestScope != null) jobsCache.put(requestScope.inMemoryKey("default"), jobs)
                _uiState.update { it.copy(jobs = jobs) }
            },
        )
    }

    fun loadCronJobs(forceRefresh: Boolean = false) {
        loadJob =
            safeLaunchSwrLoad(
                cache = jobsCache,
                forceRefresh = forceRefresh,
                currentJob = loadJob,
                onCacheHit = { cached ->
                    _uiState.update { it.copy(isLoading = false, jobs = cached, errorMessage = null) }
                },
                apiCall = { safeApiCall { ApiClient.hermesApi.getCronJobs() } },
                onStart = { _uiState.update { it.copy(isLoading = true, errorMessage = null) } },
                onSuccess = { data ->
                    _uiState.update { it.copy(isLoading = false, jobs = data.orEmpty()) }
                },
                onError = { errorMsg ->
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            errorMessage = UiText.res(R.string.cron_msg_load_failed, errorMsg.toUiText()),
                        )
                    }
                },
            )
    }

    fun pauseCronJob(id: String) {
        val originalJobs = _uiState.value.jobs
        val requestScope = currentDataScopeOrNull()
        _uiState.update { state ->
            state.copy(
                jobs =
                    state.jobs.map {
                        if (it.id == id) it.copy(state = "paused") else it
                    },
            )
        }
        viewModelScope.launch {
            val result =
                withContext(ioDispatcher) {
                    safeApiCall { ApiClient.hermesApi.pauseCronJob(id) }
                }
            val currentScope = currentDataScopeOrNull()
            if (requestScope != null && currentScope != requestScope) return@launch
            if (result is NetworkResult.Success) {
                if (requestScope != null) {
                    jobsCache.put(requestScope.scopedKey("default"), _uiState.value.jobs)
                }
            } else if (result is NetworkResult.Failure) {
                revertJobs(originalJobs, UiText.failure(R.string.cron_msg_pause_failed, result.error.toUiText()))
                if (requestScope != null) {
                    jobsCache.put(requestScope.scopedKey("default"), _uiState.value.jobs)
                }
            }
        }
    }

    fun resumeCronJob(id: String) {
        val originalJobs = _uiState.value.jobs
        val requestScope = currentDataScopeOrNull()
        _uiState.update { state ->
            state.copy(
                jobs =
                    state.jobs.map {
                        if (it.id == id) it.copy(state = "scheduled") else it
                    },
            )
        }
        viewModelScope.launch {
            val result =
                withContext(ioDispatcher) {
                    safeApiCall { ApiClient.hermesApi.resumeCronJob(id) }
                }
            val currentScope = currentDataScopeOrNull()
            if (requestScope != null && currentScope != requestScope) return@launch
            if (result is NetworkResult.Success) {
                if (requestScope != null) {
                    jobsCache.put(requestScope.scopedKey("default"), _uiState.value.jobs)
                }
            } else if (result is NetworkResult.Failure) {
                revertJobs(originalJobs, UiText.failure(R.string.cron_msg_resume_failed, result.error.toUiText()))
                if (requestScope != null) {
                    jobsCache.put(requestScope.scopedKey("default"), _uiState.value.jobs)
                }
            }
        }
    }

    fun triggerCronJob(id: String) {
        viewModelScope.launch {
            val result =
                withContext(ioDispatcher) {
                    safeApiCall { ApiClient.hermesApi.triggerCronJob(id) }
                }
            when (result) {
                is NetworkResult.Success -> {
                    _uiState.update { it.copy(toastMessage = UiText.res(R.string.cron_msg_triggered)) }
                }

                is NetworkResult.Failure -> {
                    _uiState.update {
                        it.copy(
                            toastMessage = UiText.failure(R.string.cron_msg_trigger_failed, result.error.toUiText()),
                        )
                    }
                }
            }
        }
    }

    fun deleteCronJob(id: String) {
        val originalJobs = _uiState.value.jobs
        val requestScope = currentDataScopeOrNull()
        _uiState.update { state ->
            state.copy(jobs = state.jobs.filter { it.id != id })
        }
        viewModelScope.launch {
            val result =
                withContext(ioDispatcher) {
                    safeApiCall { ApiClient.hermesApi.deleteCronJob(id) }
                }
            val currentScope = currentDataScopeOrNull()
            if (requestScope != null && currentScope != requestScope) return@launch
            if (result is NetworkResult.Success) {
                if (requestScope != null) {
                    jobsCache.put(requestScope.scopedKey("default"), _uiState.value.jobs)
                }
            } else if (result is NetworkResult.Failure) {
                revertJobs(originalJobs, UiText.failure(R.string.cron_msg_delete_failed, result.error.toUiText()))
                if (requestScope != null) {
                    jobsCache.put(requestScope.scopedKey("default"), _uiState.value.jobs)
                }
            }
        }
    }

    fun requestDeleteJob(job: CronJob) {
        _uiState.update { it.copy(deleteTarget = job) }
    }

    fun dismissDeleteDialog() {
        _uiState.update { it.copy(deleteTarget = null) }
    }

    fun confirmDeleteJob() {
        val target = _uiState.value.deleteTarget ?: return
        _uiState.update { it.copy(deleteTarget = null) }
        deleteCronJob(target.id)
    }

    // ── Editor ──

    fun openNewJobDialog() {
        editJobLoad?.cancel()
        editJobLoad = null
        _uiState.update {
            it.copy(
                editorState =
                    CronJobEditorState(
                        isOpen = true,
                        isNew = true,
                    ),
                editorInitial = CronJobEditorState(),
            )
        }
        loadEditorBlueprints()
        loadDeliveryTargets()
    }

    fun loadEditorBlueprints() {
        viewModelScope.launch {
            val result =
                withContext(ioDispatcher) {
                    safeApiCall { ApiClient.hermesApi.getCronBlueprints() }
                }
            when (result) {
                is NetworkResult.Success -> {
                    _uiState.update {
                        it.copy(editorState = it.editorState.copy(blueprints = result.data.blueprints))
                    }
                }

                is NetworkResult.Failure -> {
                    _uiState.update {
                        it.copy(
                            editorState =
                                it.editorState.copy(
                                    toastMessage =
                                        UiText.failure(
                                            R.string.cron_msg_load_blueprints_failed,
                                            result.error.toUiText(),
                                        ),
                                ),
                        )
                    }
                }
            }
        }
    }

    fun loadDeliveryTargets() {
        viewModelScope.launch {
            val result =
                withContext(ioDispatcher) {
                    safeApiCall { ApiClient.hermesApi.getCronDeliveryTargets() }
                }
            if (result is NetworkResult.Success) {
                _uiState.update {
                    it.copy(editorState = it.editorState.copy(deliveryTargets = result.data.targets))
                }
            }
            // Failure: editor keeps working; the deliver picker falls back to origin/local.
        }
    }

    /**
     * Opens the editor for job [id] and loads it. The response is only applied while the editor is still
     * loading that same job; a failed load closes the editor instead of leaving blank fields that Save would
     * write over the real job.
     */
    fun openEditJobDialog(id: String) {
        editJobLoad?.cancel()
        _uiState.update {
            it.copy(
                editorState =
                    CronJobEditorState(
                        isOpen = true,
                        isNew = false,
                        jobId = id,
                        isLoading = true,
                    ),
                editorInitial = CronJobEditorState(),
            )
        }
        editJobLoad =
            viewModelScope.launch {
                val result =
                    withContext(ioDispatcher) {
                        safeApiCall { ApiClient.hermesApi.getCronJob(id) }
                    }
                _uiState.update {
                    val editor = it.editorState
                    if (!editor.isOpen || editor.isNew || editor.jobId != id || !editor.isLoading) return@update it
                    when (result) {
                        is NetworkResult.Success -> {
                            val loaded =
                                CronJobEditorState.fromJob(
                                    job = result.data,
                                    requestedJobId = id,
                                    deliveryTargets = editor.deliveryTargets,
                                )
                            it.copy(editorState = loaded, editorInitial = loaded)
                        }

                        is NetworkResult.Failure -> {
                            it.copy(
                                editorState = CronJobEditorState(),
                                toastMessage =
                                    UiText.failure(
                                        R.string.cron_msg_load_job_failed,
                                        result.error.toUiText(),
                                    ),
                            )
                        }
                    }
                }
            }
        loadDeliveryTargets()
    }

    fun closeEditor() {
        editJobLoad?.cancel()
        editJobLoad = null
        _uiState.update { it.copy(editorState = CronJobEditorState(), editorInitial = CronJobEditorState()) }
    }

    /** Pick a start-from blueprint (null = blank job); seeds its slot defaults. */
    fun selectBlueprint(key: String?) {
        _uiState.update { it.copy(editorState = it.editorState.selectBlueprint(key)) }
    }

    fun updateBlueprintValue(
        name: String,
        value: String,
    ) {
        _uiState.update { state ->
            state.copy(
                editorState =
                    state.editorState.copy(
                        blueprintValues = state.editorState.blueprintValues + (name to value),
                        toastMessage = null,
                    ),
            )
        }
    }

    fun updateEditorField(
        name: String,
        value: String,
    ) {
        _uiState.update { state ->
            state.copy(
                editorState =
                    state.editorState.applyFieldChange(name, value).copy(
                        toastMessage = null,
                    ),
            )
        }
    }

    fun saveEditor() {
        val editor = _uiState.value.editorState
        // Never save an editor whose job has not been loaded yet: its blank fields would clear the job.
        if (editor.isLoading) return
        if (editor.selectedBlueprintKey == null && editor.schedule.isBlank()) {
            _uiState.update {
                it.copy(
                    editorState = editor.copy(toastMessage = UiText.res(R.string.cron_msg_schedule_required)),
                )
            }
            return
        }
        _uiState.update { it.copy(editorState = editor.copy(isSaving = true)) }

        viewModelScope.launch {
            val result =
                withContext(ioDispatcher) {
                    if (editor.isNew && editor.selectedBlueprintKey != null) {
                        safeApiCall {
                            ApiClient.hermesApi.instantiateBlueprint(
                                InstantiateBlueprintRequest(
                                    blueprint = editor.selectedBlueprintKey,
                                    values = editor.blueprintValues,
                                ),
                            )
                        }
                    } else if (editor.isNew) {
                        createNewJobWithMonitor(editor)
                    } else {
                        val request = editor.toUpdateRequest()
                        safeApiCall {
                            ApiClient.hermesApi.updateCronJob(
                                editor.jobId ?: "",
                                request,
                            )
                        }
                    }
                }
            when (result) {
                is NetworkResult.Success -> {
                    closeEditor()
                    loadCronJobs(forceRefresh = true)
                }

                is NetworkResult.Failure -> {
                    _uiState.update {
                        it.copy(
                            editorState =
                                it.editorState.copy(
                                    isSaving = false,
                                    toastMessage =
                                        UiText.failure(
                                            R.string.cron_msg_save_failed,
                                            result.error.toUiText(),
                                        ),
                                ),
                        )
                    }
                }
            }
        }
    }

    fun clearEditorToast() {
        _uiState.update { it.copy(editorState = it.editorState.copy(toastMessage = null)) }
    }

    /**
     * Create a blank job, then apply monitor mode via a follow-up PUT.
     *
     * The backend REST create model (CronJobCreate) does not carry
     * monitor_script/monitor_url yet — a POST alone would silently drop them.
     * The PUT updates path accepts them (verified against web_server.py
     * _update_cron_job_sync / cron.jobs.update_job), so create first, then
     * apply. If the monitor update fails, the just-created job is rolled back
     * (deleted) — a half-configured job is worse than no job.
     */
    private suspend fun createNewJobWithMonitor(editor: CronJobEditorState): NetworkResult<CronJob> {
        val createdResult =
            safeApiCall {
                ApiClient.hermesApi.createCronJob(editor.toCreateRequest())
            }
        val monitorUpdates = editor.toMonitorUpdateRequest()
        if (createdResult !is NetworkResult.Success || monitorUpdates.updates.isEmpty()) {
            return createdResult
        }
        val applyResult =
            safeApiCall {
                ApiClient.hermesApi.updateCronJob(
                    createdResult.data.id,
                    monitorUpdates,
                )
            }
        if (applyResult is NetworkResult.Success) {
            return createdResult
        }
        // Roll back: the job exists but is missing its monitor source.
        safeApiCall { ApiClient.hermesApi.deleteCronJob(createdResult.data.id) }
        return applyResult
    }

    override fun clearToast() {
        _uiState.clearToast { copy(toastMessage = it) }
    }

    private fun revertJobs(
        originalJobs: List<CronJob>,
        errorMsg: UiText,
    ) {
        _uiState.update { it.copy(jobs = originalJobs, toastMessage = errorMsg) }
    }

    fun toggleRunContinuity() {
        _uiState.update {
            it.copy(
                editorState =
                    it.editorState.copy(
                        runContinuity = !it.editorState.runContinuity,
                        toastMessage = null,
                    ),
            )
        }
    }

    fun toggleNoAgent() {
        _uiState.update { it.copy(editorState = it.editorState.toggleNoAgent()) }
    }

    /**
     * Switch the editor's monitor mode. Selecting a different source clears
     * the other one (backend invariant: monitor_script XOR monitor_url);
     * selecting "off" clears both.
     */
    fun setMonitorMode(mode: String) {
        _uiState.update { it.copy(editorState = it.editorState.setMonitorMode(mode)) }
    }
}
