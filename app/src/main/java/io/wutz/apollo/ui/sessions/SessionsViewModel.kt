package io.wutz.apollo.ui.sessions

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.wutz.apollo.NavigationController
import io.wutz.apollo.R
import io.wutz.apollo.data.local.AuthManager
import io.wutz.apollo.data.local.DataScope
import io.wutz.apollo.data.local.SessionListCacheStore
import io.wutz.apollo.data.local.SessionsFilterPreferences
import io.wutz.apollo.data.local.SessionsFilterPreferencesStore
import io.wutz.apollo.data.local.SwrCache
import io.wutz.apollo.data.model.BulkDeleteRequest
import io.wutz.apollo.data.model.ProjectInfo
import io.wutz.apollo.data.model.PruneRequest
import io.wutz.apollo.data.model.SessionInfo
import io.wutz.apollo.data.model.SessionListResponse
import io.wutz.apollo.data.model.SessionLiveStatus
import io.wutz.apollo.data.model.SessionRenameRequest
import io.wutz.apollo.data.model.SessionSearchResult
import io.wutz.apollo.data.remote.ApiClient
import io.wutz.apollo.data.remote.NetworkError
import io.wutz.apollo.data.remote.NetworkResult
import io.wutz.apollo.data.remote.safeApiCall
import io.wutz.apollo.data.session.ProfileSwitchCoordinator
import io.wutz.apollo.data.ws.ChangeEventHub
import io.wutz.apollo.data.ws.ChangeEvents
import io.wutz.apollo.data.ws.ConnectionStatus
import io.wutz.apollo.data.ws.HermesProjectsSource
import io.wutz.apollo.data.ws.HermesSessionLiveStatusSource
import io.wutz.apollo.data.ws.ProjectsSource
import io.wutz.apollo.data.ws.SessionLiveStatusSource
import io.wutz.apollo.data.ws.WsEvent
import io.wutz.apollo.shortcuts.SessionShortcuts
import io.wutz.apollo.ui.common.ToastHost
import io.wutz.apollo.ui.common.UiText
import io.wutz.apollo.ui.common.currentDataScopeOrNull
import io.wutz.apollo.ui.common.refreshOnChange
import io.wutz.apollo.ui.common.safeLaunchLoad
import io.wutz.apollo.ui.common.toUiText
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.Locale

data class SessionStats(
    val total: Int = 0,
    val messages: Int = 0,
)

enum class HistorySection {
    CONVERSATIONS,
    AUTOMATIONS,
}

/**
 * Compact count for stat cards: max 3 digits + unit letter.
 * 987 → "987", 100987 → "100k", 1234567 → "1.23m", 100000000 → "100m".
 */
internal fun formatCompactCount(value: Int): String {
    if (value < 1_000) return value.toString()
    val (divisor, suffix) =
        when {
            value < 1_000_000 -> 1_000 to "k"
            value < 1_000_000_000 -> 1_000_000 to "m"
            else -> 1_000_000_000 to "b"
        }
    val scaled = value.toDouble() / divisor
    val digits =
        when {
            scaled >= 100 -> scaled.toInt().toString()
            scaled >= 10 -> String.format(Locale.US, "%.1f", scaled).trimZeroes()
            else -> String.format(Locale.US, "%.2f", scaled).trimZeroes()
        }
    return "$digits$suffix"
}

/** The profile the app is scoped to, with the same fallback the data scope uses. */
private fun currentActiveProfile(): String =
    AuthManager.activeProfileId.value?.takeIf { it.isNotBlank() } ?: AuthManager.DEFAULT_PROFILE_ID

private fun String.trimZeroes(): String = dropLastWhile { it == '0' }.trimEnd('.')

/** The inverse of a pin or archive change, offered as "Undo" next to its message. */
sealed interface SessionUndo {
    data class Pin(
        val sessionId: String,
        val pinned: Boolean,
    ) : SessionUndo

    data class Archive(
        val sessionId: String,
        val archived: Boolean,
    ) : SessionUndo
}

data class SessionsUiState(
    val section: HistorySection = HistorySection.CONVERSATIONS,
    val isLoading: Boolean = false,
    val isLoadingMore: Boolean = false,
    val sessions: List<SessionInfo> = emptyList(),
    val total: Int = 0,
    val hasMore: Boolean = false,
    val errorMessage: UiText? = null,
    val corruptStorageProfiles: Set<String> = emptySet(),
    val stats: SessionStats = SessionStats(),
    val isLoadingStats: Boolean = false,
    val statsError: UiText? = null,
    val isSelecting: Boolean = false,
    val selectedIds: Set<String> = emptySet(),
    val renamingSessionId: String? = null,
    val renameDraft: String = "",
    val deletingSessionIds: Set<String> = emptySet(),
    val showPruneDialog: Boolean = false,
    val isPruning: Boolean = false,
    // Empty-session cleanup (issue #787): count of empty, ended, non-archived
    // sessions — button is disabled/grey when 0.
    val emptyCount: Int = 0,
    val showEmptyCleanupDialog: Boolean = false,
    val isCleaningEmpty: Boolean = false,
    val isDeletingBulk: Boolean = false,
    val toastMessage: UiText? = null,
    /** The inverse of the change [toastMessage] reports, offered as "Undo". */
    val toastUndo: SessionUndo? = null,
    val sessionToDeleteConfirm: String? = null,
    val showBulkDeleteConfirm: Boolean = false,
    val searchQuery: String = "",
    val isSearching: Boolean = false,
    val searchResults: List<SessionSearchResult> = emptyList(),
    val searchError: UiText? = null,
    val isLoadingMoreSearch: Boolean = false,
    val searchHasMore: Boolean = false,
    val searchNextOffset: Int? = null,
    val searchLoadMoreError: UiText? = null,
    val showHidden: Boolean = false,
    // Archived view (issue #1496): lists only archived rows (backend archived=only).
    val showArchived: Boolean = false,
    val sourceFilter: String? = null,
    val pinnedExpanded: Boolean = true,
    // Project filter (issue #1526): a [sessionProjectKey], or null for all projects.
    val projectFilter: String? = null,
    val groupByProject: Boolean = false,
    val collapsedProjectGroups: Set<String> = emptySet(),
    val liveStatuses: Map<String, SessionLiveStatus> = emptyMap(),
    // Named projects used to label each row with the workspace it belongs to.
    val projects: List<ProjectInfo> = emptyList(),
    // "All profiles" list (issue #39): rows of every profile, each tagged with its owner.
    val allProfiles: Boolean = false,
    // False once the server answered the unified route with 404/405 (older Hermes): the filter disappears.
    val allProfilesSupported: Boolean = true,
    // Profiles on the server; 0 until the first answer. A single profile has nothing to combine.
    val profileCount: Int = 0,
    // The profile the app is scoped to: rows of any other profile are read-only here.
    val activeProfile: String = AuthManager.DEFAULT_PROFILE_ID,
    // A tap on a row of another profile is switching to that profile first.
    val isSwitchingProfile: Boolean = false,
) {
    val isSearchMode: Boolean get() = searchQuery.isNotBlank()

    /** The unified list is what is actually requested: switched on and offered by the server. */
    val listsAllProfiles: Boolean get() = allProfiles && allProfilesSupported

    /** The filter chip: only where it can matter (several profiles) or must stay reachable (already on). */
    val showAllProfilesFilter: Boolean get() = allProfilesSupported && (profileCount > 1 || allProfiles)

    /** Rows of another profile can only be opened (which switches profile), not changed from this list. */
    fun isOtherProfile(session: SessionInfo): Boolean = session.isOfOtherProfile(activeProfile)

    val archivedQuery: String? get() = if (showArchived) "only" else null

    val hasHiddenSessions: Boolean
        get() = sessions.any { it.hidden == true }

    // Source chips only exist for sources present in the rows currently loaded.
    val availableSources: List<String>
        get() {
            val rows = if (isSearchMode) searchResults.map { it.source } else visibleBySource.map { it.source }
            return rows
                .mapNotNull { it?.lowercase()?.takeIf(String::isNotBlank) }
                .groupingBy { it }
                .eachCount()
                .entries
                .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
                .map { it.key }
        }

    val activeSourceFilter: String?
        get() = sourceFilter?.takeIf { it in availableSources }

    private val visibleBySource: List<SessionInfo>
        get() = if (showHidden) sessions else sessions.filter { it.hidden != true }

    private val sourceFiltered: List<SessionInfo>
        get() =
            activeSourceFilter?.let { f -> visibleBySource.filter { it.source?.lowercase() == f } }
                ?: visibleBySource

    // Project chips only exist for projects present in the rows currently shown (after the source filter).
    val availableProjects: List<ProjectChoice>
        get() {
            if (isSearchMode) return emptyList()
            val resolved = sourceFiltered.map { resolveSessionProject(it, projects) }
            return resolved
                .groupBy { it?.label ?: NO_PROJECT_KEY }
                .map { (key, rows) -> ProjectChoice(key, rows.firstNotNullOfOrNull { it?.color }, rows.size) }
                .sortedWith(
                    compareBy<ProjectChoice> { it.key == NO_PROJECT_KEY }
                        .thenByDescending { it.count }
                        .thenBy { it.key },
                )
        }

    val activeProjectFilter: String?
        get() = projectFilter?.takeIf { f -> availableProjects.any { it.key == f } }

    val displaySessions: List<SessionInfo>
        get() =
            activeProjectFilter?.let { f -> sourceFiltered.filter { sessionProjectKey(it, projects) == f } }
                ?: sourceFiltered

    val pinnedSessions: List<SessionInfo>
        get() = displaySessions.filter { it.pinned == true }
}

/** One project filter chip: its [key] (see [sessionProjectKey]), color and how many rows carry it. */
data class ProjectChoice(
    val key: String,
    val color: String?,
    val count: Int,
)

class SessionsViewModel(
    private val liveStatusSource: SessionLiveStatusSource = HermesSessionLiveStatusSource(),
    private val projectsSource: ProjectsSource = HermesProjectsSource(),
    private val filterPreferences: SessionsFilterPreferences = SessionsFilterPreferencesStore,
    private val profileSwitcher: suspend (
        String,
    ) -> NetworkResult<Unit> = { ProfileSwitchCoordinator.switchProfile(it) },
    private val chatOpener: (String) -> Unit = { NavigationController.openChatSession(it) },
) : ViewModel(),
    ToastHost {
    private val _uiState =
        MutableStateFlow(
            SessionsUiState(
                allProfiles = filterPreferences.getAllProfiles(),
                activeProfile = currentActiveProfile(),
            ),
        )
    val uiState: StateFlow<SessionsUiState> = _uiState.asStateFlow()

    private var loadJob: Job? = null
    private var pageJob: Job? = null
    private var statsJob: Job? = null
    private var trackingJob: Job? = null
    private var projectsJob: Job? = null
    private var trackingGeneration: Long = 0
    private var liveTrackingState = SessionLiveTrackingState()
    private var liveStatusRefreshInFlight = false
    private var liveStatusRefreshPending = false
    private var generation: Long = 0
    private var rawPaginationOffset: Int = 0

    /** The list length the server reported for the loaded rows. */
    private var serverTotal: Int = 0
    private var profilesJob: Job? = null
    private var profilesLoaded = false
    private val sessionsPageCache = SwrCache<String, SessionListResponse>()

    init {
        // Scope transitions are driven by ProfileSwitchCoordinator (profile switch and
        // connection switch). An additional AuthManager.dataScopeFlow collector would
        // double-fire on the same transition and reset/refetch History twice.
        viewModelScope.launch {
            ProfileSwitchCoordinator.switched.collect {
                onDataScopeChanged(AuthManager.currentDataScope())
            }
        }
        viewModelScope.launch {
            ProfileSwitchCoordinator.connectionSwitched.collect {
                onDataScopeChanged(AuthManager.currentDataScope())
            }
        }

        // Issue #784: gateway broadcasts sessions.changed — refresh the list
        // silently (no spinner, no selection reset) instead of blind polling.
        refreshOnChange(
            eventType = ChangeEvents.SESSIONS,
            apiCall = {
                val requestGeneration = generation
                val capturedSection = _uiState.value.section
                val requestScope = currentDataScopeOrNull()
                when (val result = requestLoadedPages(capturedSection)) {
                    is NetworkResult.Success -> {
                        NetworkResult.Success(
                            Triple(requestGeneration, Pair(requestScope, capturedSection), result.data),
                        )
                    }

                    is NetworkResult.Failure -> {
                        result
                    }
                }
            },
            onSuccess = { (requestGeneration, scopeAndSection, pages) ->
                val (requestScope, capturedSection) = scopeAndSection
                val currentScope = currentDataScopeOrNull()
                if (requestGeneration == generation && currentScope == requestScope) {
                    // A page still loading was requested for the old rows; it is requested again below.
                    val wasLoadingMore = _uiState.value.isLoadingMore
                    pageJob?.cancel()
                    _uiState.update { it.copy(isLoadingMore = false) }
                    if (pages.any(::handleStorageHealth)) return@refreshOnChange
                    val data = pages.first()
                    val localKey = listKey(capturedSection)
                    val inMemoryKey = requestScope?.inMemoryKey(localKey)
                    val persistentKey = requestScope?.persistentKey(localKey)
                    if (inMemoryKey != null) sessionsPageCache.put(inMemoryKey, data)
                    if (persistentKey != null) SessionListCacheStore.put(persistentKey, data)
                    showRefreshedPages(pages)
                    stitchMissingParents(requestGeneration)
                    if (wasLoadingMore) loadMore()
                }
            },
        )
    }

    /**
     * Page one for a silent refresh, plus any further already-loaded pages (up to [MAX_SILENT_REFRESH_PAGES]) so
     * rows deleted on page 2+ disappear even when new sessions keep the backend total unchanged or growing.
     */
    private suspend fun requestLoadedPages(section: HistorySection): NetworkResult<List<SessionListResponse>> {
        val archived = _uiState.value.archivedQuery
        val all = _uiState.value.listsAllProfiles
        val pages = mutableListOf<SessionListResponse>()
        var offset = 0
        do {
            when (val result = requestSessions(section, archived, offset, all)) {
                is NetworkResult.Success -> pages += result.data
                is NetworkResult.Failure -> return result
            }
            val requested = offset
            offset = pages.last().nextOffset(requested)
            // A server that does not report its offset must not keep this loop going.
        } while (offset > requested && offset < rawPaginationOffset && pages.size < MAX_SILENT_REFRESH_PAGES)
        return NetworkResult.Success(pages)
    }

    private fun showRefreshedPages(pages: List<SessionListResponse>) {
        val first = pages.first()
        val pagesEnd = pages.fold(0) { offset, page -> page.nextOffset(offset) }
        val refreshed = pages.flatMap { it.sessions }.distinctBy { it.id }
        val coveredLoadedWindow =
            pagesEnd >= rawPaginationOffset || pages.last().sessions.size < PAGE_SIZE || first.total < serverTotal
        val sessions =
            if (coveredLoadedWindow) {
                refreshed
            } else {
                SessionsPaging.mergeFirstPage(_uiState.value.sessions, refreshed, PAGE_SIZE)
            }
        rawPaginationOffset = if (coveredLoadedWindow) pagesEnd else maxOf(rawPaginationOffset, pagesEnd)
        serverTotal = first.total
        val paging =
            SessionsPaging.resolveInitialPaging(
                receivedCount = minOf(pages.last().sessions.size, PAGE_SIZE),
                pageSize = PAGE_SIZE,
                backendTotal = first.total,
                accumulatedCount = sessions.size,
            )
        _uiState.update { it.copy(sessions = sessions, total = paging.total, hasMore = paging.hasMore) }
    }

    private fun onDataScopeChanged(newScope: DataScope? = AuthManager.currentDataScope()) {
        generation++
        searchGeneration++
        trackingGeneration++
        loadJob?.cancel()
        pageJob?.cancel()
        statsJob?.cancel()
        searchJob?.cancel()
        searchPageJob?.cancel()
        projectsJob?.cancel()
        profilesJob?.cancel()
        profilesLoaded = false
        rawPaginationOffset = 0
        resolvedParentCache.clear()
        _uiState.update {
            it.copy(
                // A new server may offer the unified route even if the last one did not; the saved choice returns.
                allProfiles = filterPreferences.getAllProfiles(),
                allProfilesSupported = true,
                profileCount = 0,
                activeProfile = currentActiveProfile(),
                isSwitchingProfile = false,
                sessions = emptyList(),
                total = 0,
                hasMore = false,
                selectedIds = emptySet(),
                isSelecting = false,
                errorMessage = null,
                corruptStorageProfiles = emptySet(),
                searchResults = emptyList(),
                searchError = null,
                searchLoadMoreError = null,
                searchHasMore = false,
                searchNextOffset = null,
                isSearching = false,
                isLoadingMoreSearch = false,
                stats = SessionStats(),
                emptyCount = 0,
                projects = emptyList(),
            )
        }
        loadSessions()
    }

    /**
     * Page size sent to the server. Matches the desktop sidebar's
     * SIDEBAR_SESSIONS_PAGE_SIZE (50); the backend caps `limit` at 100.
     */
    private companion object {
        const val PAGE_SIZE = 50
        const val MAX_SILENT_REFRESH_PAGES = 10
        const val SEARCH_DEBOUNCE_MS = 300L
        const val MAX_STITCH_PER_PAGE = 8
        const val MAX_STITCH_ROUNDS = 3
        const val LIVE_STATUS_POLL_INTERVAL_MS = 30_000L
    }

    private val resolvedParentCache = mutableMapOf<String, SessionInfo>()

    /** Changes reach the active profile only, so a row of another profile is never the target of one. */
    private fun isOtherProfileRow(sessionId: String): Boolean {
        val state = _uiState.value
        return state.sessions.find { it.id == sessionId }?.let(state::isOtherProfile) == true
    }

    fun togglePinnedExpanded() {
        _uiState.update { it.copy(pinnedExpanded = !it.pinnedExpanded) }
    }

    private fun stitchMissingParents(requestGeneration: Long) =
        viewModelScope.launch {
            // A parent that is not on the page may belong to another profile, which this scope cannot read.
            if (_uiState.value.listsAllProfiles) return@launch
            repeat(MAX_STITCH_ROUNDS) {
                val loaded = _uiState.value.sessions
                val known =
                    buildSet {
                        loaded.forEach {
                            add(it.id)
                            it.lineageRootId?.let(::add)
                        }
                    }
                val missing =
                    loaded
                        .mapNotNull { it.parent_session_id?.trim()?.takeIf(String::isNotEmpty) }
                        .filter { it !in known }
                        .distinct()
                        .take(MAX_STITCH_PER_PAGE)
                if (missing.isEmpty()) return@launch

                val fetched =
                    missing.mapNotNull { pid ->
                        resolvedParentCache[pid] ?: when (
                            val r =
                                safeApiCall { ApiClient.hermesApi.getSessionInfo(pid) }
                        ) {
                            is NetworkResult.Success -> r.data?.also { resolvedParentCache[pid] = it }
                            is NetworkResult.Failure -> null
                        }
                    }
                if (requestGeneration != generation || fetched.isEmpty()) return@launch

                _uiState.update { st ->
                    st.copy(sessions = (st.sessions + fetched).distinctBy { it.id })
                }
            }
        }

    private val HistorySection.source: String?
        get() = if (this == HistorySection.AUTOMATIONS) "cron" else null

    private val HistorySection.excludeSources: String?
        get() = if (this == HistorySection.CONVERSATIONS) "cron" else null

    private fun io.wutz.apollo.data.model.SessionListResponse.nextOffset(requestOffset: Int): Int =
        if (limit > 0) offset + limit else requestOffset + PAGE_SIZE

    /** One page of the list: the unified route when [all] is set, otherwise the active profile's own. */
    private suspend fun requestSessions(
        section: HistorySection,
        archived: String?,
        offset: Int,
        all: Boolean,
    ): NetworkResult<SessionListResponse> =
        safeApiCall {
            if (all) {
                ApiClient.hermesApi.getProfilesSessions(
                    limit = PAGE_SIZE,
                    offset = offset,
                    order = "recent",
                    source = section.source,
                    excludeSources = section.excludeSources,
                    archived = archived,
                )
            } else {
                ApiClient.hermesApi.getSessions(
                    limit = PAGE_SIZE,
                    offset = offset,
                    order = "recent",
                    source = section.source,
                    excludeSources = section.excludeSources,
                    archived = archived,
                )
            }
        }

    fun selectSection(section: HistorySection) {
        if (_uiState.value.section == section) return
        generation++
        loadJob?.cancel()
        pageJob?.cancel()
        searchJob?.cancel()
        searchPageJob?.cancel()
        searchGeneration++
        rawPaginationOffset = 0
        val query = _uiState.value.searchQuery
        _uiState.update {
            it.copy(
                section = section,
                sourceFilter = null,
                projectFilter = null,
                isLoading = false,
                isLoadingMore = false,
                sessions = emptyList(),
                total = 0,
                hasMore = false,
                errorMessage = null,
                corruptStorageProfiles = emptySet(),
                isSelecting = false,
                selectedIds = emptySet(),
                isSearching = false,
                searchResults = emptyList(),
                searchError = null,
            )
        }
        if (query.isBlank()) loadSessions() else setSearchQuery(query)
    }

    // #1286: a partial/empty damaged-store page is not an authoritative replacement.
    private fun handleStorageHealth(data: SessionListResponse): Boolean {
        val corruptProfiles = data.storage.filterValues { it == "corrupt" }.keys
        _uiState.update { state ->
            if (corruptProfiles.isEmpty()) {
                state.copy(corruptStorageProfiles = emptySet())
            } else {
                state.copy(
                    isLoading = false,
                    isLoadingMore = false,
                    errorMessage = null,
                    corruptStorageProfiles = corruptProfiles,
                    sessions = (state.sessions + data.sessions).distinctBy { it.id },
                    hasMore = false,
                )
            }
        }
        return corruptProfiles.isNotEmpty()
    }

    /** Load (or reload) sessions from page 0. Used by pull-to-refresh and initial load. */
    fun loadSessions(forceRefresh: Boolean = false) {
        val requestGeneration = generation
        val requestScope = currentDataScopeOrNull()
        val section = _uiState.value.section
        // Capture the archived filter with the cache key so the request and the key always agree.
        val archivedQuery = _uiState.value.archivedQuery
        val all = _uiState.value.listsAllProfiles
        val localKey = listKey(section)
        _uiState.update { it.copy(activeProfile = currentActiveProfile()) }
        val inMemoryKey = requestScope?.inMemoryKey(localKey)
        val persistentKey = requestScope?.persistentKey(localKey)
        // #1286: keep the last good cache until a healthy refresh replaces it.
        val cached =
            if (!forceRefresh && inMemoryKey != null && persistentKey != null) {
                sessionsPageCache.get(inMemoryKey)
                    ?: SessionListCacheStore.get(persistentKey)?.also { sessionsPageCache.put(inMemoryKey, it) }
            } else {
                null
            }
        if (cached != null) {
            val sessionsList = cached.sessions.orEmpty()
            val paging =
                SessionsPaging.resolveInitialPaging(
                    receivedCount = minOf(cached.sessions.size, PAGE_SIZE),
                    pageSize = PAGE_SIZE,
                    backendTotal = cached.total,
                    accumulatedCount = sessionsList.size,
                )
            _uiState.update {
                it.copy(
                    isLoading = false,
                    sessions = sessionsList,
                    total = paging.total,
                    hasMore = paging.hasMore,
                    errorMessage = null,
                )
            }
        }
        pageJob?.cancel()
        loadEmptyCount()
        loadProfileCount()
        if (trackingJob?.isActive == true) {
            refreshLiveStatuses()
            loadProjects()
        }
        loadJob =
            safeLaunchLoad(
                currentJob = loadJob,
                apiCall = { requestSessions(section, archivedQuery, offset = 0, all = all) },
                onStart = {
                    if (cached == null) {
                        _uiState.update { it.copy(isLoading = true, errorMessage = null) }
                    }
                },
                onSuccess = { data ->
                    val currentScope = currentDataScopeOrNull()
                    if (requestGeneration != generation || currentScope != requestScope) return@safeLaunchLoad
                    if (handleStorageHealth(data)) return@safeLaunchLoad
                    if (inMemoryKey != null) sessionsPageCache.put(inMemoryKey, data)
                    if (persistentKey != null) SessionListCacheStore.put(persistentKey, data)
                    rawPaginationOffset = data.nextOffset(0)
                    serverTotal = data.total
                    val sessionsList = data.sessions.orEmpty()
                    // Launcher and share-sheet shortcuts follow the first page of active conversations.
                    // The shortcuts open through the active profile, so only its own list may feed them.
                    if (section == HistorySection.CONVERSATIONS && archivedQuery == null && !all) {
                        SessionShortcuts.publish(requestScope, sessionsList)
                    }
                    val paging =
                        SessionsPaging.resolveInitialPaging(
                            receivedCount = minOf(data.sessions.size, PAGE_SIZE),
                            pageSize = PAGE_SIZE,
                            backendTotal = data.total,
                            accumulatedCount = sessionsList.size,
                        )
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            isLoadingMore = false,
                            sessions = sessionsList,
                            total = paging.total,
                            hasMore = paging.hasMore,
                            selectedIds = emptySet(),
                        )
                    }
                    stitchMissingParents(requestGeneration)
                },
                onError = { errorMsg ->
                    val currentScope = currentDataScopeOrNull()
                    if (requestGeneration != generation || currentScope != requestScope) return@safeLaunchLoad
                    if (all && errorMsg.isMissingRoute()) {
                        fallBackToOwnProfile()
                        return@safeLaunchLoad
                    }
                    if (cached == null || forceRefresh) {
                        _uiState.update {
                            it.copy(
                                isLoading = false,
                                errorMessage = UiText.res(R.string.sessions_msg_load_failed, errorMsg.toUiText()),
                            )
                        }
                    }
                },
            )
    }

    /**
     * Refresh the project list; a failed fetch keeps the last good one so labels don't flicker.
     * Like live statuses, it only runs while the screen tracks the gateway (visible + connected).
     */
    private fun loadProjects() {
        projectsJob?.cancel()
        projectsJob =
            viewModelScope.launch {
                val projects = projectsSource.fetchProjects() ?: return@launch
                _uiState.update { it.copy(projects = projects) }
            }
    }

    /** Load the next page and append to the existing session list. */
    fun loadMore() {
        val state = _uiState.value
        if (state.isLoading || state.isLoadingMore || !state.hasMore || state.isSearchMode) return
        val requestGeneration = generation
        val requestScope = currentDataScopeOrNull()
        val offset = rawPaginationOffset

        _uiState.update { it.copy(isLoadingMore = true) }
        pageJob =
            viewModelScope.launch {
                val result =
                    requestSessions(state.section, state.archivedQuery, offset, all = state.listsAllProfiles)
                val currentScope = currentDataScopeOrNull()
                if (requestGeneration != generation || currentScope != requestScope) return@launch
                when (result) {
                    is NetworkResult.Success -> {
                        val data = result.data
                        if (handleStorageHealth(data)) return@launch
                        rawPaginationOffset = data.nextOffset(offset)
                        // Only a refresh may notice a shorter list, because it then reads the loaded pages again.
                        serverTotal = maxOf(serverTotal, data.total)
                        _uiState.update {
                            val newSessions =
                                (it.sessions + data.sessions)
                                    .distinctBy { s -> s.id }
                            val addedNewItems = newSessions.size > it.sessions.size
                            val paging =
                                SessionsPaging.resolveLoadMorePaging(
                                    receivedCount = minOf(data.sessions.size, PAGE_SIZE),
                                    pageSize = PAGE_SIZE,
                                    addedNewItems = addedNewItems,
                                    backendTotal = data.total,
                                    accumulatedCount = newSessions.size,
                                )
                            it.copy(
                                isLoadingMore = false,
                                sessions = newSessions,
                                total = paging.total,
                                hasMore = paging.hasMore,
                            )
                        }
                        stitchMissingParents(requestGeneration)
                    }

                    is NetworkResult.Failure -> {
                        _uiState.update {
                            it.copy(
                                isLoadingMore = false,
                                errorMessage =
                                    UiText.res(
                                        R.string.sessions_msg_load_more_failed_reason,
                                        result.error.toUiText(),
                                    ),
                            )
                        }
                    }
                }
            }
    }

    // ── Search (server-backed FTS5) ──────────────────────────────────

    private var searchJob: Job? = null
    private var searchPageJob: Job? = null
    private var searchGeneration = 0L

    /**
     * Debounced server-side session search. A non-blank query schedules a search
     * call after [SEARCH_DEBOUNCE_MS]; a blank query returns to the normal
     * paginated list mode.
     */
    fun setSearchQuery(query: String) {
        val requestGeneration = ++searchGeneration
        val section = _uiState.value.section
        searchJob?.cancel()
        searchPageJob?.cancel()
        _uiState.update {
            it.copy(
                searchQuery = query,
                searchResults = emptyList(),
                isSearching = query.isNotBlank(),
                searchError = null,
                isLoadingMoreSearch = false,
                searchHasMore = false,
                searchNextOffset = null,
                searchLoadMoreError = null,
                isSelecting = false,
                selectedIds = emptySet(),
            )
        }
        if (query.isBlank()) {
            if (_uiState.value.sessions.isEmpty()) loadSessions()
            return
        }
        val requestScope = currentDataScopeOrNull()
        searchJob =
            viewModelScope.launch {
                delay(SEARCH_DEBOUNCE_MS)
                requestSearchPage(query, section, requestGeneration, requestScope, 0)
            }
    }

    fun loadMoreSearch() {
        val state = _uiState.value
        val offset = state.searchNextOffset ?: return
        if (!state.isSearchMode || state.isSearching || state.isLoadingMoreSearch || !state.searchHasMore) return
        val requestGeneration = searchGeneration
        val requestScope = currentDataScopeOrNull()
        _uiState.update { it.copy(isLoadingMoreSearch = true, searchLoadMoreError = null) }
        searchPageJob =
            viewModelScope.launch {
                requestSearchPage(state.searchQuery, state.section, requestGeneration, requestScope, offset)
            }
    }

    private suspend fun requestSearchPage(
        query: String,
        section: HistorySection,
        requestGeneration: Long,
        requestScope: DataScope?,
        offset: Int,
    ) {
        val result =
            safeApiCall {
                ApiClient.hermesApi.searchSessions(
                    q = query,
                    profile = null,
                    source = section.source,
                    excludeSources = section.excludeSources,
                    limit = 20,
                    offset = offset,
                )
            }
        val currentScope = currentDataScopeOrNull()
        if (requestGeneration != searchGeneration || _uiState.value.section != section ||
            currentScope != requestScope
        ) {
            return
        }
        when (result) {
            is NetworkResult.Success -> {
                _uiState.update { state ->
                    val previous = if (offset == 0) emptyList() else state.searchResults
                    // Dedup by final surfaced session id: legacy backends can return
                    // the same continuation twice (distinct lineage roots), and
                    // LazyList keys session ids — duplicates crash the screen.
                    val results = (previous + result.data.results).distinctBy { it.session_id }
                    val next =
                        result.data.next_offset?.takeIf {
                            result.data.hasMore && it > offset && results.size > previous.size
                        }
                    state.copy(
                        isSearching = false,
                        isLoadingMoreSearch = false,
                        searchResults = results,
                        searchError = null,
                        searchLoadMoreError = null,
                        searchHasMore = next != null,
                        searchNextOffset = next,
                    )
                }
            }

            is NetworkResult.Failure -> {
                _uiState.update {
                    if (offset == 0) {
                        it.copy(
                            isSearching = false,
                            searchError = UiText.res(R.string.sessions_msg_search_failed, result.error.toUiText()),
                        )
                    } else {
                        it.copy(
                            isLoadingMoreSearch = false,
                            searchLoadMoreError = UiText.res(R.string.sessions_msg_load_more_failed),
                        )
                    }
                }
            }
        }
    }

    // ── Stats ────────────────────────────────────────────────────────────

    fun loadStats() {
        statsJob =
            safeLaunchLoad(
                currentJob = statsJob,
                apiCall = {
                    safeApiCall { ApiClient.hermesApi.getSessionStats() }
                },
                onStart = { _uiState.update { it.copy(isLoadingStats = true, statsError = null) } },
                onSuccess = { data ->
                    _uiState.update {
                        it.copy(
                            isLoadingStats = false,
                            stats =
                                SessionStats(total = data.total, messages = data.messages),
                        )
                    }
                },
                onError = { errorMsg ->
                    _uiState.update {
                        it.copy(
                            isLoadingStats = false,
                            statsError = errorMsg.toUiText(),
                        )
                    }
                },
            )
    }

    // ── All profiles (issue #39) ─────────────────────────────────────────

    /** Switch between the active profile's list and the list across every profile; the choice is kept. */
    fun toggleAllProfiles() {
        val enabled = !_uiState.value.allProfiles
        filterPreferences.setAllProfiles(enabled)
        // Same as the archived switch: the other list's in-flight answer must not fill (or be cached for) this one.
        generation++
        loadJob?.cancel()
        pageJob?.cancel()
        rawPaginationOffset = 0
        _uiState.update {
            it.copy(
                allProfiles = enabled,
                sessions = emptyList(),
                total = 0,
                hasMore = false,
                selectedIds = emptySet(),
                isSelecting = false,
                isLoadingMore = false,
                errorMessage = null,
                corruptStorageProfiles = emptySet(),
            )
        }
        loadSessions()
    }

    /** The server has no unified route (older Hermes): show the plain list again and drop the filter. */
    private fun fallBackToOwnProfile() {
        generation++
        pageJob?.cancel()
        rawPaginationOffset = 0
        _uiState.update {
            it.copy(allProfiles = false, allProfilesSupported = false, sessions = emptyList(), isLoadingMore = false)
        }
        // This runs inside the failed load; releasing its job lets the plain reload start.
        loadJob = null
        loadSessions()
    }

    /** How many profiles the server has, once per scope; a failed answer leaves the filter hidden. */
    private fun loadProfileCount() {
        if (profilesLoaded || profilesJob?.isActive == true) return
        val requestGeneration = generation
        val requestScope = currentDataScopeOrNull()
        profilesJob =
            viewModelScope.launch {
                val result = safeApiCall { ApiClient.hermesApi.getProfiles() }
                val currentScope = currentDataScopeOrNull()
                if (requestGeneration != generation || currentScope != requestScope) return@launch
                if (result is NetworkResult.Success) {
                    profilesLoaded = true
                    _uiState.update { it.copy(profileCount = result.data.profiles.size) }
                }
            }
    }

    /**
     * Opens a conversation. One of another profile first switches to that profile (the same atomic switch
     * as the Profiles screen), because chat, REST and the socket all follow the active profile; a failed
     * switch stays on the list with a message instead of opening a conversation the scope cannot read.
     */
    fun openSession(sessionId: String) {
        val state = _uiState.value
        if (state.isSwitchingProfile) return
        val row = state.sessions.find { it.id == sessionId }
        val target = row?.profile?.takeIf { row.isOfOtherProfile(state.activeProfile) }
        if (target == null) {
            chatOpener(sessionId)
            return
        }
        _uiState.update { it.copy(isSwitchingProfile = true) }
        viewModelScope.launch {
            val result = profileSwitcher(target)
            // The switch itself resets this list (scope change), which also clears the flag.
            _uiState.update { it.copy(isSwitchingProfile = false) }
            when (result) {
                is NetworkResult.Success -> {
                    chatOpener(sessionId)
                }

                is NetworkResult.Failure -> {
                    _uiState.update {
                        it.copy(
                            toastMessage =
                                UiText.failure(R.string.sessions_msg_profile_switch_failed, result.error.toUiText()),
                        )
                    }
                }
            }
        }
    }

    // ── Bulk selection ───────────────────────────────────────────────────

    fun selectSourceFilter(source: String?) {
        _uiState.update { it.copy(sourceFilter = if (it.sourceFilter == source) null else source) }
    }

    fun selectProjectFilter(key: String?) {
        _uiState.update { it.copy(projectFilter = if (it.projectFilter == key) null else key) }
    }

    fun toggleGroupByProject() {
        _uiState.update { it.copy(groupByProject = !it.groupByProject) }
    }

    fun toggleProjectGroup(key: String) {
        _uiState.update {
            val collapsed = it.collapsedProjectGroups
            it.copy(collapsedProjectGroups = if (key in collapsed) collapsed - key else collapsed + key)
        }
    }

    fun toggleShowHidden() {
        _uiState.update { it.copy(showHidden = !it.showHidden) }
    }

    fun toggleSelecting() {
        _uiState.update {
            it.copy(
                isSelecting = !it.isSelecting,
                selectedIds = if (it.isSelecting) emptySet() else it.selectedIds,
            )
        }
    }

    fun toggleSessionSelection(id: String) {
        if (isOtherProfileRow(id)) return
        _uiState.update {
            val updated = it.selectedIds.toMutableSet()
            if (updated.contains(id)) updated.remove(id) else updated.add(id)
            it.copy(selectedIds = updated)
        }
    }

    fun selectAll(sessionIds: Set<String> = _uiState.value.sessions.mapTo(linkedSetOf()) { it.id }) {
        _uiState.update { state ->
            // Bulk delete reaches the active profile only, so rows of other profiles are never selected.
            val others = state.sessions.filter(state::isOtherProfile).mapTo(hashSetOf()) { it.id }
            state.copy(selectedIds = sessionIds.filterNotTo(linkedSetOf()) { it in others })
        }
    }

    fun clearSelection() {
        _uiState.update { it.copy(selectedIds = emptySet()) }
    }

    // ── Rename ───────────────────────────────────────────────────────────

    fun openRenameDialog(
        sessionId: String,
        currentTitle: String,
    ) {
        if (isOtherProfileRow(sessionId)) return
        _uiState.update { it.copy(renamingSessionId = sessionId, renameDraft = currentTitle) }
    }

    fun updateRenameDraft(value: String) {
        _uiState.update { it.copy(renameDraft = value) }
    }

    fun closeRenameDialog() {
        _uiState.update { it.copy(renamingSessionId = null, renameDraft = "") }
    }

    fun renameSession(
        sessionId: String,
        newTitle: String,
    ) {
        if (newTitle.isBlank()) {
            _uiState.update {
                it.copy(
                    renamingSessionId = null,
                    renameDraft = "",
                    toastMessage = UiText.res(R.string.sessions_msg_title_empty),
                )
            }
            return
        }
        viewModelScope.launch {
            val result =
                safeApiCall {
                    ApiClient.hermesApi.renameSession(
                        sessionId = sessionId,
                        body = SessionRenameRequest(title = newTitle),
                    )
                }
            when (result) {
                is NetworkResult.Success -> {
                    _uiState.update {
                        it.copy(
                            renamingSessionId = null,
                            renameDraft = "",
                            sessions =
                                it.sessions.map { s ->
                                    if (s.id == sessionId) s.copy(title = newTitle) else s
                                },
                            searchResults =
                                it.searchResults.map { s ->
                                    if (s.session_id == sessionId) s.copy(title = newTitle) else s
                                },
                            toastMessage = UiText.res(R.string.sessions_msg_renamed),
                        )
                    }
                }

                is NetworkResult.Failure -> {
                    _uiState.update {
                        it.copy(
                            renamingSessionId = null,
                            renameDraft = "",
                            toastMessage = UiText.failure(R.string.sessions_msg_rename_failed, result.error.toUiText()),
                        )
                    }
                }
            }
        }
    }

    // ── Pin / unpin (durable "keep" flag, exempts from auto-archive) ──────

    /**
     * Toggle the pinned flag on a session via PATCH /api/sessions/{id}
     * ({pinned}). On success the session is flagged and re-sorted to the top
     * of the history list immediately; the backend back-fills pins into
     * page 1 on every load, so the pinned-first sort stays consistent.
     */
    fun togglePin(sessionId: String) {
        val session = _uiState.value.sessions.find { it.id == sessionId } ?: return
        if (_uiState.value.isOtherProfile(session)) return
        setPinned(sessionId, pinned = session.pinned != true, offerUndo = true)
    }

    /** Runs the inverse of the change reported by the last message ("Undo" in the snackbar). */
    fun undo(action: SessionUndo) {
        when (action) {
            is SessionUndo.Pin -> setPinned(action.sessionId, action.pinned, offerUndo = false)
            is SessionUndo.Archive -> setArchived(action.sessionId, action.archived, offerUndo = false)
        }
    }

    private fun setPinned(
        sessionId: String,
        pinned: Boolean,
        offerUndo: Boolean,
    ) {
        viewModelScope.launch {
            val result =
                safeApiCall {
                    ApiClient.hermesApi.setSessionPinned(
                        sessionId = sessionId,
                        body = SessionRenameRequest(pinned = pinned),
                    )
                }
            when (result) {
                is NetworkResult.Success -> {
                    _uiState.update {
                        it.copy(
                            sessions =
                                it.sessions
                                    .map { s -> if (s.id == sessionId) s.copy(pinned = pinned) else s },
                            toastMessage =
                                if (pinned) {
                                    UiText.res(R.string.sessions_msg_pinned)
                                } else {
                                    UiText.res(R.string.sessions_msg_unpinned)
                                },
                            toastUndo = SessionUndo.Pin(sessionId, pinned = !pinned).takeIf { offerUndo },
                        )
                    }
                }

                is NetworkResult.Failure -> {
                    _uiState.update {
                        it.copy(
                            toastMessage = UiText.failure(R.string.sessions_msg_pin_failed, result.error.toUiText()),
                            toastUndo = null,
                        )
                    }
                }
            }
        }
    }

    // ── Archive / unarchive (issue #1496) ────────────────────────────────

    /**
     * Toggle the archived flag on a session via PATCH /api/sessions/{id} ({archived}).
     * The list is filtered server-side by archived state, so on success the row leaves
     * the current view (active list on archive, archived list on unarchive).
     */
    fun toggleArchive(sessionId: String) {
        val session = _uiState.value.sessions.find { it.id == sessionId } ?: return
        if (_uiState.value.isOtherProfile(session)) return
        setArchived(sessionId, archived = session.archived != true, offerUndo = true)
    }

    /**
     * A row in the current list leaves it; a row that is not listed (the undo of an archive that
     * removed it) comes back with a reload, because only the server knows its place in the list.
     */
    private fun setArchived(
        sessionId: String,
        archived: Boolean,
        offerUndo: Boolean,
    ) {
        viewModelScope.launch {
            val result =
                safeApiCall {
                    ApiClient.hermesApi.setSessionArchived(
                        sessionId = sessionId,
                        body = SessionRenameRequest(archived = archived),
                    )
                }
            when (result) {
                is NetworkResult.Success -> {
                    val wasListed = _uiState.value.sessions.any { it.id == sessionId }
                    _uiState.update {
                        it.copy(
                            sessions = it.sessions.filterNot { s -> s.id == sessionId },
                            total = if (wasListed) (it.total - 1).coerceAtLeast(0) else it.total,
                            toastMessage =
                                if (archived) {
                                    UiText.res(R.string.sessions_msg_archived)
                                } else {
                                    UiText.res(R.string.sessions_msg_unarchived)
                                },
                            toastUndo = SessionUndo.Archive(sessionId, archived = !archived).takeIf { offerUndo },
                        )
                    }
                    invalidateListCache()
                    if (!wasListed) loadSessions(forceRefresh = true)
                }

                is NetworkResult.Failure -> {
                    _uiState.update {
                        it.copy(
                            toastMessage =
                                UiText.failure(R.string.sessions_msg_archive_failed, result.error.toUiText()),
                            toastUndo = null,
                        )
                    }
                }
            }
        }
    }

    /** Switch between the active list and the archived-only list. */
    fun toggleShowArchived() {
        // Invalidate the in-flight load of the other list; otherwise safeLaunchLoad would reuse it and its
        // response would fill (and be cached for) the wrong view.
        generation++
        loadJob?.cancel()
        pageJob?.cancel()
        rawPaginationOffset = 0
        _uiState.update {
            it.copy(
                showArchived = !it.showArchived,
                sessions = emptyList(),
                selectedIds = emptySet(),
                isLoadingMore = false,
            )
        }
        loadSessions()
    }

    // The unified list has its own entry: it holds other profiles' rows and must never answer the plain list.
    private fun listKey(section: HistorySection) =
        "${section.name}:${section.source}:${section.excludeSources}:${_uiState.value.showArchived}" +
            if (_uiState.value.listsAllProfiles) ":all-profiles" else ""

    private fun invalidateListCache() {
        val section = _uiState.value.section
        val localKey = listKey(section)
        val scope = currentDataScopeOrNull() ?: return
        sessionsPageCache.remove(scope.inMemoryKey(localKey))
        SessionListCacheStore.remove(scope.persistentKey(localKey))
    }

    // ── Delete (single) ──────────────────────────────────────────────────

    fun requestDeleteSession(sessionId: String) {
        if (isOtherProfileRow(sessionId)) return
        _uiState.update { it.copy(sessionToDeleteConfirm = sessionId) }
    }

    fun cancelDeleteSession() {
        _uiState.update { it.copy(sessionToDeleteConfirm = null) }
    }

    fun confirmDeleteSession() {
        val sessionId = _uiState.value.sessionToDeleteConfirm ?: return
        _uiState.update {
            it.copy(
                sessionToDeleteConfirm = null,
                deletingSessionIds = it.deletingSessionIds + sessionId,
            )
        }
        viewModelScope.launch {
            val result =
                safeApiCall {
                    ApiClient.hermesApi.deleteSession(sessionId)
                }
            when (result) {
                is NetworkResult.Success -> {
                    if (AuthManager.getLastOpenedSessionId() == sessionId) {
                        AuthManager.clearLastOpenedSessionId()
                    }
                    _uiState.update {
                        val updatedSessions = it.sessions.filter { s -> s.id != sessionId }
                        val newTotal = (it.total - 1).coerceAtLeast(0)
                        it.copy(
                            deletingSessionIds = it.deletingSessionIds - sessionId,
                            sessions = updatedSessions,
                            searchResults = it.searchResults.filter { it.session_id != sessionId },
                            total = newTotal,
                            hasMore = it.hasMore && newTotal > updatedSessions.size,
                            toastMessage = UiText.res(R.string.sessions_msg_deleted),
                        )
                    }
                }

                is NetworkResult.Failure -> {
                    _uiState.update {
                        it.copy(
                            deletingSessionIds = it.deletingSessionIds - sessionId,
                            toastMessage = UiText.failure(R.string.sessions_msg_delete_failed, result.error.toUiText()),
                        )
                    }
                }
            }
        }
    }

    // ── Bulk delete ──────────────────────────────────────────────────────

    fun requestBulkDelete() {
        _uiState.update { it.copy(showBulkDeleteConfirm = true) }
    }

    fun cancelBulkDelete() {
        _uiState.update { it.copy(showBulkDeleteConfirm = false) }
    }

    fun confirmBulkDelete() {
        val ids = _uiState.value.selectedIds.toList()
        if (ids.isEmpty()) return

        _uiState.update { it.copy(showBulkDeleteConfirm = false, isDeletingBulk = true) }
        viewModelScope.launch {
            val result =
                safeApiCall {
                    ApiClient.hermesApi.bulkDeleteSessions(
                        body =
                            BulkDeleteRequest(
                                ids = ids,
                                // Destructive POSTs scope by BODY profile; the
                                // ?profile= query rewrite never reaches them.
                                profile = AuthManager.activeProfileId.value,
                            ),
                    )
                }
            when (result) {
                is NetworkResult.Success -> {
                    // Sessions guarded by an active write survive; only the rest are gone.
                    val skipped = result.data.skippedActive.toSet()
                    val removedIds = ids.filterNot { it in skipped }.toSet()
                    val lastOpened = AuthManager.getLastOpenedSessionId()
                    if (lastOpened != null && lastOpened in removedIds) {
                        AuthManager.clearLastOpenedSessionId()
                    }
                    val toastMsg = bulkDeleteToast(result.data.deleted, skipped.size)
                    _uiState.update {
                        it.copy(
                            isDeletingBulk = false,
                            isSelecting = false,
                            selectedIds = emptySet(),
                            searchResults = it.searchResults.filter { hit -> hit.session_id !in removedIds },
                            toastMessage = toastMsg,
                        )
                    }
                    loadSessions()
                    loadStats()
                }

                is NetworkResult.Failure -> {
                    _uiState.update {
                        it.copy(
                            isDeletingBulk = false,
                            toastMessage = UiText.failure(R.string.sessions_msg_delete_failed, result.error.toUiText()),
                        )
                    }
                }
            }
        }
    }

    private fun bulkDeleteToast(
        deleted: Int,
        skipped: Int,
    ): UiText {
        val deletedText =
            if (deleted > 0) {
                UiText.plural(R.plurals.sessions_msg_bulk_deleted, deleted)
            } else {
                UiText.res(R.string.sessions_msg_bulk_none_deleted)
            }
        return if (skipped > 0) {
            UiText.plural(R.plurals.sessions_msg_bulk_skipped_active, skipped, deletedText, skipped)
        } else {
            deletedText
        }
    }

    // ── Prune ────────────────────────────────────────────────────────────

    fun showPruneDialog() {
        _uiState.update { it.copy(showPruneDialog = true) }
    }

    fun hidePruneDialog() {
        _uiState.update { it.copy(showPruneDialog = false) }
    }

    fun pruneSessions(days: Int) {
        if (days < 1) return
        _uiState.update { it.copy(isPruning = true, showPruneDialog = false) }
        viewModelScope.launch {
            val result =
                safeApiCall {
                    ApiClient.hermesApi.pruneSessions(
                        body =
                            PruneRequest(
                                // The server model is `older_than_days`; the
                                // old `days` key was silently ignored and the
                                // backend pruned its own 90-day default.
                                olderThanDays = days,
                                // Destructive POSTs scope by BODY profile; the
                                // ?profile= query rewrite never reaches them.
                                profile = AuthManager.activeProfileId.value,
                            ),
                    )
                }
            when (result) {
                is NetworkResult.Success -> {
                    _uiState.update {
                        it.copy(
                            isPruning = false,
                            toastMessage = UiText.res(R.string.sessions_msg_pruned),
                        )
                    }
                    loadSessions()
                    loadStats()
                }

                is NetworkResult.Failure -> {
                    _uiState.update {
                        it.copy(
                            isPruning = false,
                            toastMessage = UiText.failure(R.string.sessions_msg_prune_failed, result.error.toUiText()),
                        )
                    }
                }
            }
        }
    }

    // ── Empty-session cleanup (issue #787) ───────────────────────────────

    /** Refresh the empty-session count (REST; auxiliary — failures are silent). */
    fun loadEmptyCount() {
        val requestGeneration = generation
        val requestScope = currentDataScopeOrNull()
        viewModelScope.launch {
            val result =
                runCatching {
                    safeApiCall { ApiClient.hermesApi.getEmptySessionCount() }
                }.getOrNull()
            val currentScope = currentDataScopeOrNull()
            if (requestGeneration != generation || currentScope != requestScope) return@launch
            val count = (result as? NetworkResult.Success)?.data?.count
            if (count != null) {
                _uiState.update { it.copy(emptyCount = count) }
            }
        }
    }

    fun requestEmptyCleanup() {
        _uiState.update { it.copy(showEmptyCleanupDialog = true) }
    }

    fun hideEmptyCleanupDialog() {
        _uiState.update { it.copy(showEmptyCleanupDialog = false) }
    }

    fun confirmEmptyCleanup() {
        _uiState.update { it.copy(isCleaningEmpty = true, showEmptyCleanupDialog = false) }
        viewModelScope.launch {
            val result =
                runCatching {
                    safeApiCall { ApiClient.hermesApi.deleteEmptySessions() }
                }.getOrNull()
            when (result) {
                is NetworkResult.Success -> {
                    val deleted = result.data.deleted
                    _uiState.update {
                        it.copy(
                            isCleaningEmpty = false,
                            emptyCount = 0,
                            toastMessage =
                                if (deleted > 0) {
                                    UiText.plural(R.plurals.sessions_msg_empty_deleted, deleted)
                                } else {
                                    UiText.res(R.string.sessions_msg_no_empty_sessions)
                                },
                        )
                    }
                    loadSessions()
                }

                else -> {
                    val message =
                        (result as? NetworkResult.Failure)?.error?.toUiText()
                            ?: UiText.res(R.string.error_unknown)
                    _uiState.update {
                        it.copy(
                            isCleaningEmpty = false,
                            toastMessage = UiText.failure(R.string.sessions_msg_cleanup_failed, message),
                        )
                    }
                }
            }
        }
    }

    // ── Toast ────────────────────────────────────────────────────────────

    override fun clearToast() {
        _uiState.update { it.copy(toastMessage = null, toastUndo = null) }
    }

    // ── Live Session Status Tracking (issue #1101) ───────────────────────

    fun startLiveStatusTracking() {
        if (trackingJob?.isActive == true) return
        trackingJob =
            viewModelScope.launch {
                // Connection status observer: non-connected clears immediately, CONNECTED rehydrates.
                launch {
                    liveStatusSource.connectionStatus.collect { status ->
                        if (status != ConnectionStatus.CONNECTED) {
                            trackingGeneration++
                            liveTrackingState = SessionLiveStatusReducer.clear()
                            _uiState.update { it.copy(liveStatuses = emptyMap()) }
                        } else {
                            requestLiveStatusSnapshot(++trackingGeneration)
                            loadProjects()
                        }
                    }
                }

                // Live WebSocket events observer.
                launch {
                    liveStatusSource.events.collect { event ->
                        liveTrackingState = SessionLiveStatusReducer.applyWsEvent(liveTrackingState, event)
                        _uiState.update { it.copy(liveStatuses = liveTrackingState.liveStatuses) }
                        if (event is WsEvent.SessionTitle) applySessionTitle(event)
                    }
                }

                // Change events observer: sessions.changed triggers a snapshot refresh.
                launch {
                    ChangeEventHub.events
                        .filter { it.type == ChangeEvents.SESSIONS }
                        .collect {
                            requestLiveStatusSnapshot(trackingGeneration)
                        }
                }

                // projects.changed: refresh the project labels on the rows.
                launch {
                    ChangeEventHub.events
                        .filter { it.type == ChangeEvents.PROJECTS }
                        .collect { loadProjects() }
                }

                // Visible-only 30s poll backstop
                launch {
                    while (true) {
                        delay(LIVE_STATUS_POLL_INTERVAL_MS)
                        requestLiveStatusSnapshot(trackingGeneration)
                    }
                }
            }
    }

    /**
     * Issue #1463: apply an auto-title push to the loaded rows in place (no spinner, selection or paging reset) and
     * drop only the current scope+section cache entries so a cache-first reopen can't resurrect the old title.
     */
    private fun applySessionTitle(event: WsEvent.SessionTitle) {
        _uiState.update { state ->
            if (state.sessions.none { it.id == event.storedSessionId }) {
                state
            } else {
                state.copy(
                    sessions =
                        state.sessions.map {
                            if (it.id == event.storedSessionId) it.copy(title = event.title) else it
                        },
                )
            }
        }
        val section = _uiState.value.section
        val localKey = listKey(section)
        val scope = currentDataScopeOrNull() ?: return
        sessionsPageCache.remove(scope.inMemoryKey(localKey))
        SessionListCacheStore.remove(scope.persistentKey(localKey))
    }

    fun stopLiveStatusTracking() {
        trackingGeneration++
        trackingJob?.cancel()
        trackingJob = null
        projectsJob?.cancel()
        projectsJob = null
        liveStatusRefreshInFlight = false
        liveStatusRefreshPending = false
        liveTrackingState = SessionLiveStatusReducer.clear()
        _uiState.update { it.copy(liveStatuses = emptyMap()) }
    }

    fun refreshLiveStatuses() {
        requestLiveStatusSnapshot(trackingGeneration)
    }

    private fun requestLiveStatusSnapshot(gen: Long) {
        if (trackingJob?.isActive != true ||
            gen != trackingGeneration ||
            liveStatusSource.connectionStatus.value != ConnectionStatus.CONNECTED
        ) {
            return
        }
        if (liveStatusRefreshInFlight) {
            liveStatusRefreshPending = true
            return
        }
        liveStatusRefreshInFlight = true
        viewModelScope.launch {
            try {
                val snapshot = liveStatusSource.fetchActiveSessionsSnapshot()
                if (trackingJob?.isActive == true &&
                    gen == trackingGeneration &&
                    liveStatusSource.connectionStatus.value == ConnectionStatus.CONNECTED &&
                    snapshot != null
                ) {
                    liveTrackingState = SessionLiveStatusReducer.applySnapshot(liveTrackingState, snapshot)
                    _uiState.update { it.copy(liveStatuses = liveTrackingState.liveStatuses) }
                }
            } finally {
                liveStatusRefreshInFlight = false
                if (liveStatusRefreshPending &&
                    trackingJob?.isActive == true &&
                    gen == trackingGeneration &&
                    liveStatusSource.connectionStatus.value == ConnectionStatus.CONNECTED
                ) {
                    liveStatusRefreshPending = false
                    requestLiveStatusSnapshot(gen)
                }
            }
        }
    }

    override fun onCleared() {
        super.onCleared()
        stopLiveStatusTracking()
    }
}
