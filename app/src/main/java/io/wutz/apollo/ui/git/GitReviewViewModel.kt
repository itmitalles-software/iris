package io.wutz.apollo.ui.git

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.wutz.apollo.R
import io.wutz.apollo.data.model.GitCommitRequest
import io.wutz.apollo.data.model.GitFileRequest
import io.wutz.apollo.data.model.GitPathRequest
import io.wutz.apollo.data.model.GitRepoStatus
import io.wutz.apollo.data.model.toGitFileDiff
import io.wutz.apollo.data.model.toGitRepoStatus
import io.wutz.apollo.data.model.toGitReviewList
import io.wutz.apollo.data.model.toGitWorktrees
import io.wutz.apollo.data.remote.ApiClient
import io.wutz.apollo.data.remote.NetworkError
import io.wutz.apollo.data.remote.NetworkResult
import io.wutz.apollo.data.remote.safeApiCall
import io.wutz.apollo.ui.common.ToastHost
import io.wutz.apollo.ui.common.clearToast
import io.wutz.apollo.ui.common.currentDataScopeOrNull
import io.wutz.apollo.ui.common.toUiText
import io.wutz.apollo.util.UiText
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import retrofit2.Response

/** What the Changes screen can show for its session. */
sealed interface GitReviewPhase {
    data object Loading : GitReviewPhase

    /** The server answered 404/405 on the git routes (older Hermes or a build without them). */
    data object Unsupported : GitReviewPhase

    /** The session has no recorded working directory. */
    data object NoWorkingDirectory : GitReviewPhase

    data class NotARepository(
        val cwd: String,
    ) : GitReviewPhase

    data class Failed(
        val message: UiText,
    ) : GitReviewPhase

    data object Ready : GitReviewPhase
}

sealed interface GitDiffState {
    data object Loading : GitDiffState

    data class Loaded(
        val diff: String,
        val lineLimit: Int = DIFF_LINE_STEP,
    ) : GitDiffState

    data class Failed(
        val message: UiText,
    ) : GitDiffState
}

/** The one mutation in flight; every other mutation control is disabled meanwhile. */
sealed interface GitReviewAction {
    data class Stage(
        val path: String,
    ) : GitReviewAction

    data class Unstage(
        val path: String,
    ) : GitReviewAction

    data class Discard(
        val path: String,
    ) : GitReviewAction

    data object Commit : GitReviewAction

    data object Push : GitReviewAction
}

data class GitReviewUiState(
    val sessionId: String? = null,
    val phase: GitReviewPhase = GitReviewPhase.Loading,
    val isRefreshing: Boolean = false,
    /** The session's working directory as Hermes recorded it. */
    val cwd: String? = null,
    /** The work tree root the git routes are called with (the deepest worktree containing [cwd]). */
    val repoPath: String? = null,
    val status: GitRepoStatus? = null,
    val files: List<GitChangedFile> = emptyList(),
    val expanded: Set<String> = emptySet(),
    val diffs: Map<String, GitDiffState> = emptyMap(),
    val busy: GitReviewAction? = null,
    val toastMessage: UiText? = null,
)

/**
 * Per-session git review (issue #35) over the Hermes git routes. Read-only review first; staging,
 * commit, push and discard are explicit actions the screen only calls after a confirmation.
 * Every mutation is followed by a fresh status, and only one mutation runs at a time.
 *
 * Shared across entries like the other drill-down ViewModels (activity-level store), so the
 * screen drives [setSession] per entry and the session id is not a constructor argument.
 */
class GitReviewViewModel :
    ViewModel(),
    ToastHost {
    private val _uiState = MutableStateFlow(GitReviewUiState())
    val uiState: StateFlow<GitReviewUiState> = _uiState.asStateFlow()

    private var loadJob: Job? = null

    /** Bumped on every snapshot; diff responses of an older snapshot are dropped. */
    private var snapshotGeneration = 0L

    fun setSession(sessionId: String) {
        if (_uiState.value.sessionId == sessionId) return
        loadJob?.cancel()
        snapshotGeneration++
        _uiState.value = GitReviewUiState(sessionId = sessionId)
    }

    fun load() {
        val sessionId = _uiState.value.sessionId ?: return
        if (_uiState.value.busy != null) return
        loadJob?.cancel()
        _uiState.update { it.copy(isRefreshing = true) }
        loadJob = viewModelScope.launch { refresh(sessionId) }
    }

    override fun clearToast() {
        _uiState.clearToast { copy(toastMessage = it) }
    }

    // ── Review ──────────────────────────────────────────────────────────

    fun toggleFile(path: String) {
        val state = _uiState.value
        if (path in state.expanded) {
            _uiState.update { it.copy(expanded = it.expanded - path) }
            return
        }
        _uiState.update { it.copy(expanded = it.expanded + path) }
        if (state.diffs[path] !is GitDiffState.Loaded) loadDiff(path)
    }

    fun showMoreDiff(path: String) {
        _uiState.update { state ->
            val diff = state.diffs[path] as? GitDiffState.Loaded ?: return@update state
            state.copy(diffs = state.diffs + (path to diff.copy(lineLimit = diff.lineLimit + DIFF_LINE_STEP)))
        }
    }

    fun retryDiff(path: String) = loadDiff(path)

    private fun loadDiff(path: String) {
        val state = _uiState.value
        val repoPath = state.repoPath ?: return
        val file = state.files.firstOrNull { it.path == path } ?: return
        if (file.isFolder) return
        val generation = snapshotGeneration
        _uiState.update { it.copy(diffs = it.diffs + (path to GitDiffState.Loading)) }
        viewModelScope.launch {
            val result = safeApiCall { ApiClient.hermesApi.getGitFileDiff(repoPath, path) }
            if (generation != snapshotGeneration) return@launch
            val diffState =
                when (result) {
                    is NetworkResult.Success -> {
                        GitDiffState.Loaded(relativizeDiffHeaders(result.data.toGitFileDiff().diff, repoPath))
                    }

                    is NetworkResult.Failure -> {
                        GitDiffState.Failed(UiText.res(R.string.git_review_diff_failed, result.error.toUiText()))
                    }
                }
            _uiState.update { it.copy(diffs = it.diffs + (path to diffState)) }
        }
    }

    // ── Mutations (each one is confirmed by the screen first) ───────────

    fun stage(path: String) =
        mutate(
            action = GitReviewAction.Stage(path),
            call = { repo -> ApiClient.hermesApi.stageGitFile(GitFileRequest(path = repo, file = path)) },
            onSuccess = { UiText.res(R.string.git_review_msg_staged, path) },
            onFailure = { UiText.failure(R.string.git_review_msg_stage_failed, path, it) },
        )

    fun unstage(path: String) =
        mutate(
            action = GitReviewAction.Unstage(path),
            call = { repo -> ApiClient.hermesApi.unstageGitFile(GitFileRequest(path = repo, file = path)) },
            onSuccess = { UiText.res(R.string.git_review_msg_unstaged, path) },
            onFailure = { UiText.failure(R.string.git_review_msg_unstage_failed, path, it) },
        )

    /**
     * Discards the changes to one file. Hermes answers `ok` even when git failed, so the fresh
     * status decides what the user is told: the file must be gone from the list.
     */
    fun discard(path: String) {
        val file = _uiState.value.files.firstOrNull { it.path == path } ?: return
        if (!file.canDiscard) return
        mutate(
            action = GitReviewAction.Discard(path),
            call = { repo -> ApiClient.hermesApi.revertGitFile(GitFileRequest(path = repo, file = path)) },
            onSuccess = { state ->
                if (state.files.any { it.path == path }) {
                    UiText.failure(R.string.git_review_msg_discard_unconfirmed, path)
                } else {
                    UiText.res(R.string.git_review_msg_discarded, path)
                }
            },
            onFailure = { UiText.failure(R.string.git_review_msg_discard_failed, path, it) },
        )
    }

    /**
     * Commits with [message]. A blank message is refused here: Hermes stages every change before
     * it runs `git commit`, so a commit that fails on an empty message would still stage all.
     */
    fun commit(message: String) {
        val trimmed = message.trim()
        if (trimmed.isEmpty()) return
        val branch = branchLabelArg()
        mutate(
            action = GitReviewAction.Commit,
            call = { repo -> ApiClient.hermesApi.commitGitChanges(GitCommitRequest(path = repo, message = trimmed)) },
            onSuccess = { UiText.res(R.string.git_review_msg_committed, branch) },
            onFailure = { UiText.failure(R.string.git_review_msg_commit_failed, it) },
            collapse = true,
        )
    }

    fun push() {
        val status = _uiState.value.status ?: return
        val branch = status.branch
        if (branch == null || status.detached) return
        mutate(
            action = GitReviewAction.Push,
            call = { repo -> ApiClient.hermesApi.pushGitBranch(GitPathRequest(path = repo)) },
            onSuccess = { UiText.res(R.string.git_review_msg_pushed, branch) },
            onFailure = { UiText.failure(R.string.git_review_msg_push_failed, it) },
        )
    }

    private fun branchLabelArg(): Any =
        _uiState.value.status
            ?.branch
            ?.takeUnless { _uiState.value.status?.detached == true }
            ?: UiText.res(R.string.git_review_branch_detached)

    private fun mutate(
        action: GitReviewAction,
        call: suspend (repoPath: String) -> Response<Unit>,
        onSuccess: (GitReviewUiState) -> UiText,
        onFailure: (UiText) -> UiText,
        collapse: Boolean = false,
    ) {
        val state = _uiState.value
        val sessionId = state.sessionId ?: return
        val repoPath = state.repoPath ?: return
        if (state.busy != null || state.phase != GitReviewPhase.Ready) return
        loadJob?.cancel()
        _uiState.update { it.copy(busy = action, isRefreshing = false) }
        loadJob =
            viewModelScope
                .launch {
                    val requestScope = currentDataScopeOrNull()
                    val result = safeApiCall { call(repoPath) }
                    if (currentDataScopeOrNull() != requestScope || _uiState.value.sessionId != sessionId) return@launch
                    if (collapse) _uiState.update { it.copy(expanded = emptySet()) }
                    // Refresh after failures too: a failed commit may already have staged everything.
                    refresh(sessionId)
                    if (_uiState.value.sessionId != sessionId) return@launch
                    val message =
                        when (result) {
                            is NetworkResult.Success -> onSuccess(_uiState.value)
                            is NetworkResult.Failure -> onFailure(result.error.toUiText())
                        }
                    _uiState.update { it.copy(busy = null, toastMessage = message) }
                }.also { job -> job.invokeOnCompletion { if (it != null) clearBusy(action) } }
    }

    private fun clearBusy(action: GitReviewAction) {
        _uiState.update { if (it.busy == action) it.copy(busy = null) else it }
    }

    // ── Snapshot ────────────────────────────────────────────────────────

    private suspend fun refresh(sessionId: String) {
        val requestScope = currentDataScopeOrNull()
        val generation = ++snapshotGeneration
        val outcome = fetchSnapshot(sessionId)
        if (currentDataScopeOrNull() != requestScope || _uiState.value.sessionId != sessionId) return
        if (generation != snapshotGeneration) return
        if (outcome.phase == GitReviewPhase.Unsupported) {
            currentDataScopeOrNull()?.baseUrl?.let(GitReviewSupport::markUnsupported)
        }
        val phase = outcome.phase
        _uiState.update { state ->
            if (phase is GitReviewPhase.Failed && state.phase == GitReviewPhase.Ready) {
                // Keep the last good list on a failed refresh and say why in a toast.
                return@update state.copy(isRefreshing = false, toastMessage = phase.message)
            }
            val paths = outcome.files.mapTo(HashSet()) { it.path }
            state.copy(
                phase = outcome.phase,
                isRefreshing = false,
                cwd = outcome.cwd ?: state.cwd,
                repoPath = outcome.repoPath ?: state.repoPath,
                status = outcome.status,
                files = outcome.files,
                expanded = state.expanded.filterTo(HashSet()) { it in paths },
                diffs = emptyMap(),
            )
        }
        // Diffs of the previous snapshot are stale; reload the ones still open.
        _uiState.value.expanded.forEach(::loadDiff)
    }

    private data class Snapshot(
        val phase: GitReviewPhase,
        val cwd: String? = null,
        val repoPath: String? = null,
        val status: GitRepoStatus? = null,
        val files: List<GitChangedFile> = emptyList(),
    )

    private suspend fun fetchSnapshot(sessionId: String): Snapshot {
        val known = _uiState.value
        val cwd: String
        val repoPath: String
        if (known.cwd != null && known.repoPath != null) {
            cwd = known.cwd
            repoPath = known.repoPath
        } else {
            val resolved = resolveRepoPath(sessionId)
            cwd = resolved.cwd ?: return resolved
            repoPath = resolved.repoPath ?: return resolved
        }
        val status =
            when (val result = safeApiCall { ApiClient.hermesApi.getGitStatus(repoPath) }) {
                is NetworkResult.Success -> result.data.toGitRepoStatus()
                is NetworkResult.Failure -> return failureSnapshot(result.error, cwd, repoPath)
            } ?: return Snapshot(GitReviewPhase.NotARepository(cwd), cwd, repoPath)
        val review =
            when (val result = safeApiCall { ApiClient.hermesApi.getGitReviewList(repoPath) }) {
                is NetworkResult.Success -> result.data.toGitReviewList()
                is NetworkResult.Failure -> return failureSnapshot(result.error, cwd, repoPath)
            }
        return Snapshot(GitReviewPhase.Ready, cwd, repoPath, status, mergeChangedFiles(review.files, status))
    }

    /**
     * The session's cwd and the work tree root to call the routes with. Deliberately not the
     * session's `git_repo_root`: Hermes records the MAIN repository there, which for a session in
     * a linked worktree is a different checkout than the one the agent changed.
     */
    private suspend fun resolveRepoPath(sessionId: String): Snapshot {
        val info =
            when (val result = safeApiCall { ApiClient.hermesApi.getSessionInfo(sessionId) }) {
                is NetworkResult.Success -> {
                    result.data
                }

                // Not failureSnapshot: a 404 here means "session not found", not a missing route.
                is NetworkResult.Failure -> {
                    return Snapshot(
                        GitReviewPhase.Failed(UiText.res(R.string.git_review_load_failed, result.error.toUiText())),
                    )
                }
            }
        val cwd = info.cwd?.trim()?.takeIf { it.isNotEmpty() } ?: return Snapshot(GitReviewPhase.NoWorkingDirectory)
        val root =
            when (val result = safeApiCall { ApiClient.hermesApi.getGitWorktrees(cwd) }) {
                is NetworkResult.Success -> {
                    repoRootFor(
                        cwd,
                        result.data
                            .toGitWorktrees()
                            .worktrees
                            .map { it.path },
                    )
                }

                is NetworkResult.Failure -> {
                    if (result.error.isMissingRoute()) return Snapshot(GitReviewPhase.Unsupported, cwd)
                    // Fall back to the cwd; the status call below reports the real problem.
                    null
                }
            }
        return Snapshot(GitReviewPhase.Loading, cwd, root ?: cwd)
    }

    private fun failureSnapshot(
        error: NetworkError,
        cwd: String?,
        repoPath: String?,
    ): Snapshot =
        if (error.isMissingRoute()) {
            Snapshot(GitReviewPhase.Unsupported, cwd, repoPath)
        } else {
            Snapshot(
                GitReviewPhase.Failed(UiText.res(R.string.git_review_load_failed, error.toUiText())),
                cwd,
                repoPath,
            )
        }
}

/** 404/405 on a git route: the server does not have it (the route itself never answers 404). */
internal fun NetworkError.isMissingRoute(): Boolean = this is NetworkError.Http && (code == 404 || code == 405)
