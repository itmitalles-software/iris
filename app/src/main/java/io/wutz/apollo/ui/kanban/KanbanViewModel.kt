package io.wutz.apollo.ui.kanban

import android.content.ContentResolver
import android.net.Uri
import android.provider.OpenableColumns
import androidx.annotation.PluralsRes
import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.wutz.apollo.R
import io.wutz.apollo.data.local.AuthManager
import io.wutz.apollo.data.local.InMemoryKanbanPreferencesStore
import io.wutz.apollo.data.local.KanbanPreferencesStore
import io.wutz.apollo.data.model.BoardExportResult
import io.wutz.apollo.data.model.BoardImportResult
import io.wutz.apollo.data.model.BulkTasksBody
import io.wutz.apollo.data.model.CreateBoardBody
import io.wutz.apollo.data.model.CreateTaskBody
import io.wutz.apollo.data.model.ExportBoardBody
import io.wutz.apollo.data.model.ImportBoardBody
import io.wutz.apollo.data.model.KanbanActiveWorker
import io.wutz.apollo.data.model.KanbanBoard
import io.wutz.apollo.data.model.KanbanBoardResponse
import io.wutz.apollo.data.model.KanbanColumn
import io.wutz.apollo.data.model.KanbanProfile
import io.wutz.apollo.data.model.KanbanProject
import io.wutz.apollo.data.model.KanbanTask
import io.wutz.apollo.data.model.ModelProvider
import io.wutz.apollo.data.model.OrchestrationSettings
import io.wutz.apollo.data.model.OrchestrationSettingsUpdate
import io.wutz.apollo.data.model.PinnedModel
import io.wutz.apollo.data.model.RenameBoardBody
import io.wutz.apollo.data.model.TaskEstimate
import io.wutz.apollo.data.model.UpdateTaskBody
import io.wutz.apollo.data.remote.ApiClient
import io.wutz.apollo.data.remote.GatewayFileClient
import io.wutz.apollo.data.remote.GatewayFileResult
import io.wutz.apollo.data.remote.NetworkError
import io.wutz.apollo.data.remote.NetworkResult
import io.wutz.apollo.data.remote.safeApiCall
import io.wutz.apollo.data.repository.KanbanRepository
import io.wutz.apollo.data.repository.KanbanRepositoryImpl
import io.wutz.apollo.data.ws.KanbanEventsClient
import io.wutz.apollo.data.ws.KanbanLiveStatus
import io.wutz.apollo.ui.common.ToastHost
import io.wutz.apollo.ui.common.clearToast
import io.wutz.apollo.ui.common.toUiText
import io.wutz.apollo.util.StreamingUriRequestBody
import io.wutz.apollo.util.UiText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import java.io.File

data class KanbanUiState(
    val isLoading: Boolean = false,
    val isCreatingTask: Boolean = false,
    val operatingTaskIds: Set<String> = emptySet(),
    val boards: List<KanbanBoard> = emptyList(),
    val selectedBoard: KanbanBoard? = null,
    val columns: List<KanbanColumn> = emptyList(),
    val tasks: List<KanbanTask> = emptyList(),
    val profiles: List<KanbanProfile> = emptyList(),
    val projects: List<KanbanProject> = emptyList(),
    val orchestration: OrchestrationSettings? = null,
    val isLoadingOrchestration: Boolean = false,
    val orchestrationLoadFailed: Boolean = false,
    val modelProviders: List<ModelProvider> = emptyList(),
    val pinnedModels: List<PinnedModel> = emptyList(),
    val isLive: Boolean = false,
    val includeArchived: Boolean = false,
    val groupRunning: Boolean = false,
    val columnCollapseOverrides: Map<String, Boolean> = emptyMap(),
    val errorMessage: UiText? = null,
    val toastMessage: UiText? = null,
    val selectedWorkflowTemplateId: String? = null,
    val selectedCurrentStepKey: String? = null,
    val activeWorkers: List<KanbanActiveWorker> = emptyList(),
    val isLoadingWorkers: Boolean = false,
) {
    /** Settings that may be edited: null until the server answered, so defaults are never saved over real values. */
    val editableOrchestration: OrchestrationSettings?
        get() = orchestration.takeUnless { isLoadingOrchestration || orchestrationLoadFailed }
}

fun filterKanbanTasks(
    tasks: List<KanbanTask>,
    workflowTemplateId: String?,
    currentStepKey: String?,
): List<KanbanTask> =
    tasks.filter { task ->
        (workflowTemplateId == null || task.workflowTemplateId.equals(workflowTemplateId, ignoreCase = true)) &&
            (currentStepKey == null || task.currentStepKey.equals(currentStepKey, ignoreCase = true))
    }

/**
 * Task actions mirroring the desktop kanban's transition-gated buttons.
 * Only moves the backend PATCH route accepts are offered: never `running`
 * (dispatcher-only, backend rejects with 400) and never `review` (not in
 * the dashboard whitelist).
 */
enum class KanbanTaskAction(
    val targetStatus: String,
    val needsConfirm: Boolean = false,
    val needsSummary: Boolean = false,
) {
    TRIAGE(targetStatus = "triage"),
    READY(targetStatus = "ready"),
    UNBLOCK(targetStatus = "ready"),
    BLOCK(targetStatus = "blocked", needsConfirm = true),
    COMPLETE(targetStatus = "done", needsConfirm = true, needsSummary = true),
    ARCHIVE(targetStatus = "archived", needsConfirm = true),
}

/** Desktop parity: which actions are valid from a given status. */
fun kanbanActionsForStatus(status: String): List<KanbanTaskAction> =
    when (status) {
        "triage" -> {
            listOf(KanbanTaskAction.READY, KanbanTaskAction.ARCHIVE)
        }

        "todo" -> {
            listOf(KanbanTaskAction.TRIAGE, KanbanTaskAction.READY, KanbanTaskAction.ARCHIVE)
        }

        "scheduled" -> {
            listOf(KanbanTaskAction.TRIAGE, KanbanTaskAction.READY, KanbanTaskAction.ARCHIVE)
        }

        "ready" -> {
            listOf(
                KanbanTaskAction.TRIAGE,
                KanbanTaskAction.BLOCK,
                KanbanTaskAction.COMPLETE,
                KanbanTaskAction.ARCHIVE,
            )
        }

        "running" -> {
            listOf(
                KanbanTaskAction.TRIAGE,
                KanbanTaskAction.READY,
                KanbanTaskAction.BLOCK,
                KanbanTaskAction.COMPLETE,
                KanbanTaskAction.ARCHIVE,
            )
        }

        "blocked" -> {
            listOf(
                KanbanTaskAction.TRIAGE,
                KanbanTaskAction.UNBLOCK,
                KanbanTaskAction.COMPLETE,
                KanbanTaskAction.ARCHIVE,
            )
        }

        "review" -> {
            listOf(KanbanTaskAction.TRIAGE, KanbanTaskAction.READY, KanbanTaskAction.ARCHIVE)
        }

        "done" -> {
            listOf(KanbanTaskAction.TRIAGE, KanbanTaskAction.READY, KanbanTaskAction.ARCHIVE)
        }

        "archived" -> {
            listOf(KanbanTaskAction.TRIAGE, KanbanTaskAction.READY)
        }

        else -> {
            emptyList()
        }
    }

class KanbanViewModel(
    private val repository: KanbanRepository = KanbanRepositoryImpl(),
    private val preferences: KanbanPreferencesStore = InMemoryKanbanPreferencesStore(),
    private val eventsClientProvider: () -> KanbanEventsClient = { KanbanEventsClient() },
    private val endpointProvider: () -> String = {
        runCatching { AuthManager.endpointForBuild().baseUrl.toString() }.getOrDefault("default")
    },
    private val exportDownloader: suspend (path: String, cacheDir: File) -> GatewayFileResult = { path, dir ->
        GatewayFileClient.fetch(path, dir)
    },
) : ViewModel(),
    ToastHost {
    private val _uiState =
        MutableStateFlow(
            KanbanUiState(
                includeArchived = preferences.getIncludeArchived(),
                groupRunning = preferences.getGroupRunning(),
            ),
        )
    val uiState: StateFlow<KanbanUiState> = _uiState.asStateFlow()

    private var eventsClient: KanbanEventsClient? = null
    private var eventsBoard: String? = null
    private var reloadJob: Job? = null
    private var orchestrationJob: Job? = null
    private var currentLoadGen: Int = 0
    internal var ioDispatcher: CoroutineDispatcher = Dispatchers.IO

    // This ViewModel is Activity-scoped (docs/ARCHITECTURE.md), so it outlives the screen. The events socket
    // runs only while the board screen is composed.
    private var attachedScreens = 0
    private var liveUpdatesPaused = false

    /** Called when the board screen enters composition. */
    fun attachScreen() {
        attachedScreens++
        liveUpdatesPaused = false
    }

    /** Called when the board screen leaves composition; the last one closes the events socket. */
    fun detachScreen() {
        attachedScreens = (attachedScreens - 1).coerceAtLeast(0)
        if (attachedScreens > 0) return
        liveUpdatesPaused = true
        reloadJob?.cancel()
        eventsClient?.disconnect()
        eventsBoard = null
        _uiState.update { it.copy(isLive = false) }
    }

    fun loadBoards() {
        val endpoint = endpointProvider()
        val savedSlug = preferences.getSelectedBoard(endpoint)
        val previouslySelectedId = _uiState.value.selectedBoard?.id ?: savedSlug

        val hasExistingContent = _uiState.value.columns.isNotEmpty() || _uiState.value.tasks.isNotEmpty()
        if (!hasExistingContent) {
            _uiState.update { it.copy(isLoading = true, errorMessage = null) }
        }
        loadProfiles()
        loadProjects()
        loadOrchestration()
        loadModelOptions()
        viewModelScope.launch {
            coroutineScope {
                val prefetchedBoardDeferred =
                    if (previouslySelectedId != null) {
                        async(ioDispatcher) {
                            repository.getBoard(
                                board = previouslySelectedId,
                                includeArchived = _uiState.value.includeArchived,
                            )
                        }
                    } else {
                        null
                    }

                when (val result = repository.getBoards(includeArchived = false)) {
                    is NetworkResult.Success -> {
                        val boards = result.data.boards
                        val targetBoard =
                            boards.find { it.id == previouslySelectedId }
                                ?: boards.find { it.id == result.data.current }
                                ?: boards.find { it.id.equals("default", ignoreCase = true) }
                                ?: boards.firstOrNull()

                        _uiState.update { it.copy(boards = boards) }

                        if (targetBoard != null) {
                            if (prefetchedBoardDeferred != null && targetBoard.id == previouslySelectedId) {
                                preferences.setSelectedBoard(endpoint, targetBoard.id)
                                val gen = ++currentLoadGen
                                _uiState.update { it.copy(selectedBoard = targetBoard) }
                                val prefetchedResult = prefetchedBoardDeferred.await()
                                applyBoardResult(targetBoard, prefetchedResult, gen)
                                connectEvents(targetBoard)
                            } else {
                                selectBoard(targetBoard)
                            }
                        } else {
                            _uiState.update {
                                it.copy(
                                    isLoading = false,
                                    selectedBoard = null,
                                    columns = emptyList(),
                                    tasks = emptyList(),
                                )
                            }
                        }
                    }

                    is NetworkResult.Failure -> {
                        if (!hasExistingContent) {
                            _uiState.update {
                                it.copy(
                                    isLoading = false,
                                    errorMessage =
                                        UiText.res(
                                            R.string.kanban_msg_load_boards_failed,
                                            result.error.toUiText(),
                                        ),
                                )
                            }
                        } else {
                            // A board create/rename/archive may have raised the spinner before this reload.
                            _uiState.update { it.copy(isLoading = false) }
                        }
                    }
                }
            }
        }
    }

    fun selectBoard(board: KanbanBoard) {
        val endpoint = endpointProvider()
        preferences.setSelectedBoard(endpoint, board.id)

        val gen = ++currentLoadGen
        _uiState.update {
            it.copy(
                selectedBoard = board,
                isLoading = true,
                errorMessage = null,
                activeWorkers = emptyList(),
                isLoadingWorkers = false,
            )
        }
        viewModelScope.launch {
            loadBoardIntoState(board, gen)
            connectEvents(board)
        }
    }

    fun setIncludeArchived(include: Boolean) {
        preferences.setIncludeArchived(include)
        _uiState.update { it.copy(includeArchived = include) }
        val board = _uiState.value.selectedBoard ?: return
        val gen = ++currentLoadGen
        viewModelScope.launch {
            loadBoardIntoState(board, gen)
        }
    }

    fun setGroupRunning(group: Boolean) {
        preferences.setGroupRunning(group)
        _uiState.update { it.copy(groupRunning = group) }
    }

    fun setWorkflowFilters(
        workflowTemplateId: String?,
        currentStepKey: String?,
    ) {
        _uiState.update {
            it.copy(
                selectedWorkflowTemplateId = workflowTemplateId,
                selectedCurrentStepKey = currentStepKey,
            )
        }
        _uiState.value.selectedBoard?.let { board ->
            val gen = ++currentLoadGen
            viewModelScope.launch { loadBoardIntoState(board, gen) }
        }
    }

    fun loadActiveWorkers() {
        val board = _uiState.value.selectedBoard ?: return
        _uiState.update { it.copy(isLoadingWorkers = true) }
        viewModelScope.launch {
            when (val result = repository.getActiveWorkers(board.id)) {
                is NetworkResult.Success -> {
                    _uiState.update {
                        if (it.selectedBoard?.id == board.id) {
                            it.copy(activeWorkers = result.data.workers, isLoadingWorkers = false)
                        } else {
                            it
                        }
                    }
                }

                is NetworkResult.Failure -> {
                    _uiState.update {
                        if (it.selectedBoard?.id == board.id) {
                            it.copy(
                                isLoadingWorkers = false,
                                activeWorkers = emptyList(),
                                toastMessage =
                                    UiText.failure(
                                        R.string.kanban_msg_load_workers_failed,
                                        result.error.toUiText(),
                                    ),
                            )
                        } else {
                            it
                        }
                    }
                }
            }
        }
    }

    fun toggleColumnCollapse(
        columnName: String,
        boardHasWork: Boolean,
        currentCount: Int,
    ) {
        _uiState.update { state ->
            val currentlyCollapsed =
                KanbanColumnCollapseHelper.isColumnCollapsed(
                    columnName = columnName,
                    columnTaskCount = currentCount,
                    boardHasWork = boardHasWork,
                    overrides = state.columnCollapseOverrides,
                )
            state.copy(
                columnCollapseOverrides = state.columnCollapseOverrides + (columnName to !currentlyCollapsed),
            )
        }
    }

    fun loadProfiles() {
        viewModelScope.launch {
            when (val result = repository.getProfiles()) {
                is NetworkResult.Success -> {
                    _uiState.update { it.copy(profiles = result.data.profiles) }
                }

                is NetworkResult.Failure -> {
                    // Do not block UI if profiles fetch fails
                }
            }
        }
    }

    fun loadProjects() {
        viewModelScope.launch {
            when (val result = repository.getProjects()) {
                is NetworkResult.Success -> {
                    _uiState.update { it.copy(projects = result.data.projects) }
                }

                is NetworkResult.Failure -> {
                    // Do not block UI if projects fetch fails
                }
            }
        }
    }

    fun loadOrchestration() {
        orchestrationJob?.cancel()
        _uiState.update { it.copy(isLoadingOrchestration = true, orchestrationLoadFailed = false) }
        orchestrationJob =
            viewModelScope.launch {
                when (val result = repository.getOrchestration()) {
                    is NetworkResult.Success -> {
                        _uiState.update { it.copy(orchestration = result.data, isLoadingOrchestration = false) }
                    }

                    is NetworkResult.Failure -> {
                        // The board stays usable; only the settings dialog reports this.
                        _uiState.update { it.copy(isLoadingOrchestration = false, orchestrationLoadFailed = true) }
                    }
                }
            }
    }

    fun loadModelOptions() {
        viewModelScope.launch {
            when (val res = safeApiCall { ApiClient.hermesApi.getModelOptions() }) {
                is NetworkResult.Success -> {
                    _uiState.update {
                        it.copy(
                            modelProviders = res.data.providers,
                            pinnedModels = AuthManager.getPinnedModels(),
                        )
                    }
                }

                is NetworkResult.Failure -> {
                    // Do not block UI if model options fetch fails
                }
            }
        }
    }

    fun updateOrchestration(body: OrchestrationSettingsUpdate) {
        viewModelScope.launch {
            when (val res = repository.updateOrchestration(body)) {
                is NetworkResult.Success -> {
                    _uiState.update {
                        it.copy(
                            orchestration = res.data,
                            toastMessage = UiText.res(R.string.kanban_msg_orchestration_saved),
                        )
                    }
                }

                is NetworkResult.Failure -> {
                    _uiState.update {
                        it.copy(
                            toastMessage =
                                UiText.failure(
                                    R.string.kanban_msg_orchestration_save_failed,
                                    res.error.toUiText(),
                                ),
                        )
                    }
                }
            }
        }
    }

    fun updateProfileDescription(
        name: String,
        description: String,
    ) {
        viewModelScope.launch {
            when (val res = repository.updateProfileDescription(name, description)) {
                is NetworkResult.Success -> {
                    _uiState.update {
                        it.copy(
                            toastMessage = UiText.res(R.string.kanban_msg_profile_description_saved),
                        )
                    }
                    loadProfiles()
                }

                is NetworkResult.Failure -> {
                    _uiState.update {
                        it.copy(
                            toastMessage =
                                UiText.failure(
                                    R.string.kanban_msg_profile_description_save_failed,
                                    res.error.toUiText(),
                                ),
                        )
                    }
                }
            }
        }
    }

    fun autoDescribeProfile(
        name: String,
        onComplete: ((String?) -> Unit)? = null,
    ) {
        viewModelScope.launch {
            when (val res = repository.autoDescribeProfile(name)) {
                is NetworkResult.Success -> {
                    if (res.data.ok) {
                        _uiState.update {
                            it.copy(
                                toastMessage = UiText.res(R.string.kanban_msg_profile_auto_described),
                            )
                        }
                        loadProfiles()
                        onComplete?.invoke(res.data.description)
                    } else {
                        _uiState.update {
                            it.copy(
                                toastMessage =
                                    res.data.reason?.let { UiText.raw(it) }
                                        ?: UiText.res(R.string.kanban_msg_auto_describe_failed),
                            )
                        }
                        onComplete?.invoke(null)
                    }
                }

                is NetworkResult.Failure -> {
                    _uiState.update {
                        it.copy(
                            toastMessage =
                                UiText.failure(
                                    R.string.kanban_msg_auto_describe_failed_reason,
                                    res.error.toUiText(),
                                ),
                        )
                    }
                    onComplete?.invoke(null)
                }
            }
        }
    }

    fun createTask(
        body: CreateTaskBody,
        targetStatus: String = "todo",
        onCreated: () -> Unit = {},
    ) {
        val board = _uiState.value.selectedBoard ?: return
        if (_uiState.value.isCreatingTask) return
        _uiState.update { it.copy(isCreatingTask = true) }
        viewModelScope.launch {
            val result =
                repository.createTask(
                    board = board.id,
                    body = body,
                )
            when (result) {
                is NetworkResult.Success -> {
                    val createdTask = result.data.task
                    val moveResult =
                        if (createdTask != null &&
                            targetStatus.isNotBlank() &&
                            !createdTask.status.equals(targetStatus, ignoreCase = true)
                        ) {
                            repository.updateTask(
                                taskId = createdTask.id,
                                board = board.id,
                                body = UpdateTaskBody(status = targetStatus),
                            )
                        } else {
                            null
                        }
                    val warning = result.data.warning
                    val msg =
                        when {
                            moveResult is NetworkResult.Failure -> {
                                UiText.failure(
                                    R.string.kanban_msg_task_created_move_failed,
                                    targetStatus,
                                    moveResult.error.toUiText(),
                                )
                            }

                            !warning.isNullOrBlank() -> {
                                UiText.res(R.string.kanban_msg_task_created_warning, warning)
                            }

                            else -> {
                                UiText.res(R.string.kanban_msg_task_created)
                            }
                        }
                    _uiState.update { it.copy(isCreatingTask = false, toastMessage = msg) }
                    onCreated()
                    reloadBoardSilently()
                }

                is NetworkResult.Failure -> {
                    _uiState.update {
                        it.copy(
                            isCreatingTask = false,
                            toastMessage =
                                UiText.failure(
                                    R.string.kanban_msg_task_create_failed,
                                    result.error.toUiText(),
                                ),
                        )
                    }
                }
            }
        }
    }

    fun createTask(
        title: String,
        description: String?,
        status: String = "todo",
    ) {
        val defaultAssignee =
            _uiState.value.orchestration
                ?.resolvedDefaultAssignee
                ?.ifBlank { null } ?: "default"
        createTask(
            body =
                CreateTaskBody(
                    title = title,
                    body = description,
                    assignee = defaultAssignee,
                ),
            targetStatus = status,
        )
    }

    suspend fun estimateNewTask(
        title: String,
        body: String?,
    ): TaskEstimate? =
        when (val result = repository.estimateNew(title, body)) {
            is NetworkResult.Success -> result.data
            is NetworkResult.Failure -> null
        }

    fun createBoard(
        slug: String,
        name: String? = null,
        description: String? = null,
        projectId: String? = null,
    ) {
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true) }
            val body =
                CreateBoardBody(
                    slug = slug,
                    name = name,
                    description = description,
                    projectId = projectId?.ifBlank { null },
                )
            when (val res = repository.createBoard(body)) {
                is NetworkResult.Success -> {
                    val boardName = res.data.board?.name ?: slug
                    _uiState.update { it.copy(toastMessage = UiText.res(R.string.kanban_msg_board_created, boardName)) }
                    loadBoards()
                }

                is NetworkResult.Failure -> {
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            toastMessage =
                                UiText.failure(
                                    R.string.kanban_msg_board_create_failed,
                                    res.error.toUiText(),
                                ),
                        )
                    }
                }
            }
        }
    }

    fun updateBoard(
        slug: String,
        body: RenameBoardBody,
    ) {
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true) }
            when (val res = repository.updateBoard(slug, body)) {
                is NetworkResult.Success -> {
                    val boardName = res.data.board?.displayName ?: slug
                    _uiState.update { it.copy(toastMessage = UiText.res(R.string.kanban_msg_board_updated, boardName)) }
                    loadBoards()
                }

                is NetworkResult.Failure -> {
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            toastMessage =
                                UiText.failure(
                                    R.string.kanban_msg_board_update_failed,
                                    res.error.toUiText(),
                                ),
                        )
                    }
                }
            }
        }
    }

    fun renameBoard(
        slug: String,
        newName: String,
    ) {
        updateBoard(slug, RenameBoardBody(name = newName))
    }

    fun deleteBoard(slug: String) {
        if (slug.equals("default", ignoreCase = true)) {
            _uiState.update { it.copy(toastMessage = UiText.res(R.string.kanban_msg_default_board_protected)) }
            return
        }
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true) }
            when (val res = repository.deleteBoard(slug, delete = false)) {
                is NetworkResult.Success -> {
                    val endpoint = endpointProvider()
                    preferences.clearSelectedBoard(endpoint)
                    _uiState.update {
                        it.copy(
                            selectedBoard = null,
                            toastMessage = UiText.res(R.string.kanban_msg_board_archived),
                        )
                    }
                    loadBoards()
                }

                is NetworkResult.Failure -> {
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            toastMessage =
                                UiText.failure(
                                    R.string.kanban_msg_board_archive_failed,
                                    res.error.toUiText(),
                                ),
                        )
                    }
                }
            }
        }
    }

    fun deleteTask(taskId: String) {
        val board = _uiState.value.selectedBoard ?: return
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true) }
            when (val res = repository.deleteTask(taskId = taskId, board = board.id)) {
                is NetworkResult.Success -> {
                    _uiState.update {
                        it.copy(isLoading = false, toastMessage = UiText.res(R.string.kanban_msg_task_deleted))
                    }
                    reloadBoardSilently()
                }

                is NetworkResult.Failure -> {
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            toastMessage = UiText.failure(R.string.kanban_msg_task_delete_failed, res.error.toUiText()),
                        )
                    }
                }
            }
        }
    }

    fun bulkMove(
        taskIds: List<String>,
        targetStatus: String,
        summary: String? = null,
        onComplete: ((failedIds: Set<String>) -> Unit)? = null,
    ) {
        val board = _uiState.value.selectedBoard ?: return
        val completionSummary = summary?.trim()?.takeIf { it.isNotEmpty() }
        if (targetStatus.equals("done", ignoreCase = true) && completionSummary == null) {
            _uiState.update { it.copy(toastMessage = UiText.res(R.string.kanban_msg_completion_summary_required)) }
            onComplete?.invoke(taskIds.toSet())
            return
        }
        runBulk(
            board = board,
            taskIds = taskIds,
            body =
                BulkTasksBody(
                    ids = taskIds,
                    status = targetStatus,
                    summary = completionSummary,
                    result = completionSummary,
                ),
            messages =
                BulkMessages(
                    all = { count -> UiText.plural(R.plurals.kanban_msg_bulk_moved, count, count, targetStatus) },
                    failedAll = R.string.kanban_msg_bulk_move_failed_all,
                    partial = R.plurals.kanban_msg_bulk_moved_partial,
                ),
            requestFailed = R.string.kanban_msg_bulk_move_failed,
            onComplete = onComplete,
        )
    }

    fun bulkArchive(
        taskIds: List<String>,
        onComplete: ((failedIds: Set<String>) -> Unit)? = null,
    ) {
        val board = _uiState.value.selectedBoard ?: return
        runBulk(
            board = board,
            taskIds = taskIds,
            body = BulkTasksBody(ids = taskIds, archive = true),
            messages =
                BulkMessages(
                    all = { count -> UiText.plural(R.plurals.kanban_msg_bulk_archived, count) },
                    failedAll = R.string.kanban_msg_bulk_archive_failed_all,
                    partial = R.plurals.kanban_msg_bulk_archived_partial,
                ),
            requestFailed = R.string.kanban_msg_bulk_archive_failed,
            onComplete = onComplete,
        )
    }

    fun bulkAssign(
        taskIds: List<String>,
        assignee: String?,
        onComplete: ((failedIds: Set<String>) -> Unit)? = null,
    ) {
        val board = _uiState.value.selectedBoard ?: return
        val assigned = !assignee.isNullOrBlank()
        runBulk(
            board = board,
            taskIds = taskIds,
            body =
                BulkTasksBody(
                    ids = taskIds,
                    assignee = assignee ?: "",
                    reclaimFirst = true,
                ),
            messages =
                BulkMessages(
                    all = { count ->
                        UiText.plural(
                            if (assigned) R.plurals.kanban_msg_bulk_assigned else R.plurals.kanban_msg_bulk_unassigned,
                            count,
                        )
                    },
                    failedAll = R.string.kanban_msg_bulk_assign_failed_all,
                    partial =
                        if (assigned) {
                            R.plurals.kanban_msg_bulk_assigned_partial
                        } else {
                            R.plurals.kanban_msg_bulk_unassigned_partial
                        },
                ),
            requestFailed = R.string.kanban_msg_bulk_assign_failed,
            onComplete = onComplete,
        )
    }

    fun bulkDelete(
        taskIds: List<String>,
        onComplete: ((failedIds: Set<String>) -> Unit)? = null,
    ) {
        val board = _uiState.value.selectedBoard ?: return
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true) }
            val succeeded = mutableSetOf<String>()
            val failed = mutableSetOf<String>()
            var firstError: UiText? = null

            taskIds.forEach { taskId ->
                when (val res = repository.deleteTask(taskId = taskId, board = board.id)) {
                    is NetworkResult.Success -> {
                        succeeded.add(taskId)
                    }

                    is NetworkResult.Failure -> {
                        failed.add(taskId)
                        if (firstError == null) firstError = res.error.toUiText()
                    }
                }
            }

            finishBulk(
                succeeded = succeeded,
                failed = failed,
                firstError = firstError,
                messages =
                    BulkMessages(
                        all = { count -> UiText.plural(R.plurals.kanban_msg_bulk_deleted, count) },
                        failedAll = R.string.kanban_msg_bulk_delete_failed_all,
                        partial = R.plurals.kanban_msg_bulk_deleted_partial,
                    ),
                onComplete = onComplete,
            )
        }
    }

    /** Toast texts of one bulk operation for: all tasks succeeded, all failed, and a partial result. */
    private class BulkMessages(
        val all: (succeeded: Int) -> UiText,
        @param:StringRes val failedAll: Int,
        @param:PluralsRes val partial: Int,
    )

    /** Sends one `bulkTasks` request and reports per-task results through [finishBulk]. */
    private fun runBulk(
        board: KanbanBoard,
        taskIds: List<String>,
        body: BulkTasksBody,
        messages: BulkMessages,
        @StringRes requestFailed: Int,
        onComplete: ((failedIds: Set<String>) -> Unit)?,
    ) {
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true) }
            when (val res = repository.bulkTasks(board.id, body)) {
                is NetworkResult.Success -> {
                    val results = res.data.results
                    finishBulk(
                        succeeded = results.filter { it.ok }.map { it.id }.toSet(),
                        failed = results.filter { !it.ok }.map { it.id }.toSet(),
                        firstError = results.firstOrNull { !it.ok }?.error?.let(UiText::raw),
                        messages = messages,
                        onComplete = onComplete,
                    )
                }

                is NetworkResult.Failure -> {
                    _uiState.update {
                        it.copy(isLoading = false, toastMessage = UiText.failure(requestFailed, res.error.toUiText()))
                    }
                    onComplete?.invoke(taskIds.toSet())
                }
            }
        }
    }

    private fun finishBulk(
        succeeded: Set<String>,
        failed: Set<String>,
        firstError: UiText?,
        messages: BulkMessages,
        onComplete: ((failedIds: Set<String>) -> Unit)?,
    ) {
        val msg =
            when {
                failed.isEmpty() -> messages.all(succeeded.size)
                succeeded.isEmpty() -> UiText.failure(messages.failedAll, bulkErrorText(firstError))
                else -> UiText.Failure(bulkPartial(messages.partial, succeeded.size, failed.size, firstError))
            }
        _uiState.update { it.copy(isLoading = false, toastMessage = msg) }
        reloadBoardSilently()
        onComplete?.invoke(failed)
    }

    suspend fun exportBoard(slug: String): NetworkResult<BoardExportResult> =
        repository.exportBoard(slug, ExportBoardBody(output = ""))

    suspend fun importBoard(serverArchive: String): NetworkResult<BoardImportResult> =
        repository.importBoard(ImportBoardBody(archive = serverArchive))

    /**
     * Has the server export [board] and downloads the archive into [cacheDir]. Returns the cached file,
     * or null after a toast. The caller then asks the user for a destination ([saveBoardExport]).
     */
    suspend fun prepareBoardExport(
        board: KanbanBoard,
        cacheDir: File,
    ): File? =
        when (val res = exportBoard(board.id)) {
            is NetworkResult.Success -> {
                when (val download = exportDownloader(res.data.archive, cacheDir)) {
                    is GatewayFileResult.Success -> {
                        download.file.cacheFile
                    }

                    else -> {
                        showToast(UiText.res(R.string.kanban_export_download_failed))
                        null
                    }
                }
            }

            is NetworkResult.Failure -> {
                showToast(UiText.failure(R.string.kanban_export_failed, res.error.toUiText()))
                null
            }
        }

    /**
     * Copies the export cached by [prepareBoardExport] to the user-picked [destination]. Runs in
     * [viewModelScope], so it finishes even when the board screen is left meanwhile.
     */
    fun saveBoardExport(
        contentResolver: ContentResolver,
        cachedPath: String?,
        destination: Uri,
    ): Job =
        viewModelScope.launch {
            val failure: UiText? =
                try {
                    if (cachedPath == null) {
                        UiText.res(R.string.kanban_msg_no_pending_export)
                    } else {
                        withContext(ioDispatcher) { copyExport(contentResolver, File(cachedPath), destination) }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    UiText.raw(e.message.orEmpty())
                }
            showToast(
                if (failure == null) {
                    UiText.res(R.string.kanban_export_success)
                } else {
                    UiText.res(R.string.kanban_export_save_failed, failure)
                },
            )
        }

    /** Returns null on success, otherwise why the copy failed. */
    private fun copyExport(
        contentResolver: ContentResolver,
        cachedFile: File,
        destination: Uri,
    ): UiText? {
        if (!cachedFile.isFile) return UiText.res(R.string.kanban_msg_cached_export_missing)
        val output =
            contentResolver.openOutputStream(destination)
                ?: return UiText.res(R.string.kanban_msg_open_destination_failed)
        output.use { out -> cachedFile.inputStream().use { input -> input.copyTo(out) } }
        return null
    }

    /**
     * Uploads the user-picked archive [source], imports it as a board and removes the uploaded
     * archive again. Runs in [viewModelScope], so leaving the board screen does not cancel it.
     */
    fun importBoardFrom(
        contentResolver: ContentResolver,
        source: Uri,
    ): Job =
        viewModelScope.launch {
            try {
                val (fileName, contentLength) =
                    withContext(
                        ioDispatcher,
                    ) { describeImportSource(contentResolver, source) }
                val archive =
                    StreamingUriRequestBody(
                        contentResolver = contentResolver,
                        uri = source,
                        contentType = "application/gzip".toMediaTypeOrNull(),
                        contentLength = contentLength,
                    )
                when (val upload = repository.uploadImportArchive("kanban-imports/$fileName", fileName, archive)) {
                    is NetworkResult.Success -> {
                        importUploadedArchive(upload.data)
                    }

                    is NetworkResult.Failure -> {
                        currentCoroutineContext().ensureActive()
                        showToast(UiText.failure(R.string.kanban_import_upload_failed, upload.error.toUiText()))
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                showToast(UiText.res(R.string.kanban_import_failed, e.message.orEmpty()))
            }
        }

    private suspend fun importUploadedArchive(serverPath: String) {
        withKanbanImportCleanup(
            cleanup = {
                val result = repository.deleteImportArchive(serverPath)
                if (result is NetworkResult.Failure) throw KanbanImportCleanupException(result.error)
            },
            onCleanupFailure = { e ->
                val reason =
                    ((e as? KanbanImportCleanupException)?.error as? NetworkError.Http)
                        ?.let { UiText.res(R.string.kanban_msg_archive_cleanup_failed_http, it.code) }
                        ?: UiText.raw(e.message.orEmpty())
                showToast(UiText.res(R.string.kanban_import_cleanup_failed, reason))
            },
            dispatcher = ioDispatcher,
        ) {
            val importResult = importBoard(serverPath)
            currentCoroutineContext().ensureActive()
            when (importResult) {
                is NetworkResult.Success -> {
                    val res = importResult.data
                    showToast(
                        if (res.renamed) {
                            UiText.res(R.string.kanban_import_success_renamed, res.name, res.board)
                        } else {
                            UiText.res(R.string.kanban_import_success, res.name)
                        },
                    )
                    loadBoards()
                }

                is NetworkResult.Failure -> {
                    showToast(UiText.failure(R.string.kanban_import_failed, importResult.error.toUiText()))
                }
            }
        }
    }

    /** Display name and size of the picked archive; falls back to `board.tar.gz` and an unknown size. */
    private fun describeImportSource(
        contentResolver: ContentResolver,
        source: Uri,
    ): Pair<String, Long> {
        val fileName =
            contentResolver.query(source, null, null, null, null)?.use { cursor ->
                val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (nameIndex != -1 && cursor.moveToFirst()) cursor.getString(nameIndex) else null
            } ?: DEFAULT_IMPORT_FILE_NAME
        val contentLength =
            contentResolver.query(source, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { cursor ->
                val sizeIndex = cursor.getColumnIndex(OpenableColumns.SIZE)
                if (sizeIndex != -1 && cursor.moveToFirst() && !cursor.isNull(sizeIndex)) {
                    cursor.getLong(sizeIndex).takeIf { it >= 0L }
                } else {
                    null
                }
            } ?: -1L
        return fileName to contentLength
    }

    /** A failed delete of the uploaded import archive, carrying the typed error for the toast. */
    private class KanbanImportCleanupException(
        val error: NetworkError,
    ) : Exception(error.message)

    fun moveTask(
        task: KanbanTask,
        action: KanbanTaskAction,
        summary: String? = null,
    ) {
        val board = _uiState.value.selectedBoard ?: return
        if (task.id in _uiState.value.operatingTaskIds) return
        val originalStatus = task.status

        // Optimistically update both tasks and columns, desktop-style
        _uiState.update { state ->
            val updatedTasks =
                state.tasks.map {
                    if (it.id == task.id) it.copy(status = action.targetStatus) else it
                }
            val updatedColumns =
                state.columns.map { col ->
                    val filtered = col.tasks.filter { it.id != task.id }
                    val newTasks =
                        if (col.name.equals(action.targetStatus, ignoreCase = true)) {
                            val moved = updatedTasks.find { it.id == task.id }
                            if (moved != null) filtered + moved else filtered
                        } else {
                            filtered
                        }
                    col.copy(tasks = newTasks)
                }
            state.copy(
                tasks = updatedTasks,
                columns = updatedColumns,
                operatingTaskIds = state.operatingTaskIds + task.id,
            )
        }

        viewModelScope.launch {
            val body =
                UpdateTaskBody(
                    status = action.targetStatus,
                    summary = if (action.needsSummary && !summary.isNullOrBlank()) summary else null,
                    result = if (action.needsSummary && !summary.isNullOrBlank()) summary else null,
                )
            val result = repository.updateTask(task.id, board = board.id, body = body)
            when (result) {
                is NetworkResult.Success -> {
                    val returnedTask = result.data.task
                    _uiState.update { state ->
                        val finalStatus = returnedTask?.status ?: action.targetStatus
                        val updatedTasks =
                            state.tasks.map {
                                if (it.id == task.id) (returnedTask ?: it.copy(status = finalStatus)) else it
                            }
                        val updatedColumns =
                            state.columns.map { col ->
                                val filtered = col.tasks.filter { it.id != task.id }
                                val newTasks =
                                    if (col.name.equals(finalStatus, ignoreCase = true)) {
                                        val moved = updatedTasks.find { it.id == task.id }
                                        if (moved != null) filtered + moved else filtered
                                    } else {
                                        filtered
                                    }
                                col.copy(tasks = newTasks)
                            }
                        state.copy(
                            tasks = updatedTasks,
                            columns = updatedColumns,
                            operatingTaskIds = state.operatingTaskIds - task.id,
                        )
                    }
                    reloadBoardSilently()
                }

                is NetworkResult.Failure -> {
                    val refusal =
                        (result.error as? NetworkError.Http)
                            ?.takeIf { it.code == 409 }
                            ?.let { kanbanTransitionRefusal(it.message) }
                    val message =
                        if (refusal != null) {
                            UiText.failure(
                                R.string.kanban_msg_move_blocked_by_parents,
                                refusal.blockingParentIds.joinToString(),
                                refusal.blockingParentStatuses.joinToString(),
                                result.error.toUiText(),
                            )
                        } else {
                            UiText.failure(R.string.kanban_msg_move_failed, result.error.toUiText())
                        }
                    revertTaskMove(task.id, originalStatus, message)
                }
            }
        }
    }

    private fun revertTaskMove(
        taskId: String,
        originalStatus: String,
        errorMsg: UiText,
    ) {
        _uiState.update { state ->
            val updatedTasks =
                state.tasks.map {
                    if (it.id == taskId) it.copy(status = originalStatus) else it
                }
            val updatedColumns =
                state.columns.map { col ->
                    val filtered = col.tasks.filter { it.id != taskId }
                    val newTasks =
                        if (col.name.equals(originalStatus, ignoreCase = true)) {
                            val moved = updatedTasks.find { it.id == taskId }
                            if (moved != null) filtered + moved else filtered
                        } else {
                            filtered
                        }
                    col.copy(tasks = newTasks)
                }
            state.copy(
                tasks = updatedTasks,
                columns = updatedColumns,
                operatingTaskIds = state.operatingTaskIds - taskId,
                toastMessage = errorMsg,
            )
        }
    }

    override fun onCleared() {
        eventsClient?.disconnect()
        super.onCleared()
    }

    // ── Live events (issue #775) ─────────────────────────────────────────

    /**
     * Tail the kanban events WebSocket for [board]. The backend pins the board
     * at the WS handshake, so a board switch opens a fresh stream; re-selecting
     * the already-live board is a no-op (the REST load already refreshed it).
     */
    private fun connectEvents(board: KanbanBoard) {
        if (liveUpdatesPaused) return
        // A slower load of a board that is no longer selected must not take the socket back.
        if (_uiState.value.selectedBoard?.id != board.id) return
        if (eventsBoard == board.id && _uiState.value.isLive) return
        eventsBoard = board.id
        val client = eventsClient ?: eventsClientProvider().also { eventsClient = it }
        client.connect(
            scope = viewModelScope,
            board = board.id,
            onEvents = { scheduleBoardReload() },
            onStatus = { status ->
                _uiState.update { it.copy(isLive = status == KanbanLiveStatus.CONNECTED) }
                if (status == KanbanLiveStatus.BOARD_UNAVAILABLE) reconcileUnavailableBoard(board)
            },
        )
    }

    /**
     * The events socket closed because [board] is no longer live (archived or deleted elsewhere). Re-read the
     * board list: if the board is gone, move to an available one; if it is still listed, leave it alone rather
     * than reconnecting into the same close.
     */
    private fun reconcileUnavailableBoard(board: KanbanBoard) {
        val endpoint = endpointProvider()
        viewModelScope.launch {
            val result = repository.getBoards(includeArchived = false)
            // Fence: ignore a late answer once the selection or server has moved on.
            if (_uiState.value.selectedBoard?.id != board.id || endpoint != endpointProvider()) return@launch
            if (result !is NetworkResult.Success) return@launch
            val boards = result.data.boards
            _uiState.update { it.copy(boards = boards) }
            if (boards.any { it.id == board.id }) return@launch

            eventsBoard = null
            val fallback =
                boards.find { it.id == result.data.current }
                    ?: boards.find { it.id.equals("default", ignoreCase = true) }
                    ?: boards.firstOrNull()
            _uiState.update {
                it.copy(
                    toastMessage =
                        UiText.res(
                            R.string.kanban_msg_board_unavailable,
                            board.name ?: board.id,
                        ),
                )
            }
            if (fallback != null) {
                selectBoard(fallback)
            } else {
                _uiState.update { it.copy(selectedBoard = null, columns = emptyList(), tasks = emptyList()) }
            }
        }
    }

    /** Debounced REST refresh after an events batch — mirrors the desktop pattern. */
    private fun scheduleBoardReload() {
        reloadJob?.cancel()
        reloadJob =
            viewModelScope.launch {
                delay(RELOAD_DEBOUNCE_MS)
                reloadBoardSilently()
            }
    }

    /** Re-fetch the current board without touching the loading spinner. */
    private fun reloadBoardSilently() {
        val board = _uiState.value.selectedBoard ?: return
        val gen = currentLoadGen
        viewModelScope.launch {
            val result =
                repository.getBoard(
                    board = board.id,
                    includeArchived = _uiState.value.includeArchived,
                    workflowTemplateId = _uiState.value.selectedWorkflowTemplateId,
                    currentStepKey = _uiState.value.selectedCurrentStepKey,
                )
            if (gen != currentLoadGen) return@launch
            if (result is NetworkResult.Success) {
                val body = result.data
                _uiState.update {
                    if (it.selectedBoard?.id != board.id) {
                        it
                    } else {
                        it.copy(
                            columns = body.columns,
                            tasks = body.columns.flatMap { col -> col.tasks },
                        )
                    }
                }
            }
        }
    }

    private fun applyBoardResult(
        board: KanbanBoard,
        result: NetworkResult<KanbanBoardResponse>,
        gen: Int,
    ) {
        if (gen != currentLoadGen) return
        when (result) {
            is NetworkResult.Success -> {
                val body = result.data
                val allTasks = body.columns.flatMap { it.tasks }
                _uiState.update {
                    if (it.selectedBoard?.id != board.id) {
                        it
                    } else {
                        it.copy(
                            isLoading = false,
                            columns = body.columns,
                            tasks = allTasks,
                            errorMessage = null,
                        )
                    }
                }
            }

            is NetworkResult.Failure -> {
                _uiState.update {
                    if (it.selectedBoard?.id != board.id) {
                        it
                    } else {
                        it.copy(
                            isLoading = false,
                            errorMessage = UiText.res(R.string.kanban_msg_load_tasks_failed, result.error.toUiText()),
                        )
                    }
                }
            }
        }
    }

    private suspend fun loadBoardIntoState(
        board: KanbanBoard,
        gen: Int = currentLoadGen,
    ) {
        val result =
            repository.getBoard(
                board = board.id,
                includeArchived = _uiState.value.includeArchived,
                workflowTemplateId = _uiState.value.selectedWorkflowTemplateId,
                currentStepKey = _uiState.value.selectedCurrentStepKey,
            )
        applyBoardResult(board, result, gen)
    }

    fun showToast(message: UiText) {
        _uiState.update { it.copy(toastMessage = message) }
    }

    /** Server error of a bulk result, or the localized "unknown error" when the server sent none. */
    private fun bulkErrorText(firstError: UiText?): UiText = firstError ?: UiText.res(R.string.kanban_msg_unknown_error)

    private fun bulkPartial(
        @PluralsRes id: Int,
        succeeded: Int,
        failed: Int,
        firstError: UiText?,
    ): UiText = UiText.plural(id, succeeded, succeeded, failed, firstError ?: "")

    override fun clearToast() {
        _uiState.clearToast { copy(toastMessage = it) }
    }

    private companion object {
        const val RELOAD_DEBOUNCE_MS = 250L
        const val DEFAULT_IMPORT_FILE_NAME = "board.tar.gz"
    }
}
