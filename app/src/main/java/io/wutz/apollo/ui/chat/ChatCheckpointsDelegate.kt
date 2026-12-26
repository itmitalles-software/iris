package io.wutz.apollo.ui.chat

import androidx.annotation.PluralsRes
import io.wutz.apollo.R
import io.wutz.apollo.data.session.ActiveSessionHolder
import io.wutz.apollo.data.ws.CHECKPOINT_ERR_BUSY
import io.wutz.apollo.data.ws.CHECKPOINT_ERR_NO_SESSION
import io.wutz.apollo.data.ws.CheckpointRepository
import io.wutz.apollo.data.ws.CheckpointResult
import io.wutz.apollo.data.ws.contract.RollbackCheckpointWire
import io.wutz.apollo.data.ws.contract.RollbackRestoreResult
import io.wutz.apollo.ui.common.UiText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.OffsetDateTime

/** What the checkpoint sheet shows for the list of checkpoints. */
sealed interface CheckpointsPhase {
    data object Initial : CheckpointsPhase

    data object Loading : CheckpointsPhase

    data object Loaded : CheckpointsPhase

    /** The gateway answered `enabled: false`: checkpointing is switched off on the server. */
    data object Disabled : CheckpointsPhase

    data object NoSession : CheckpointsPhase

    /** The gateway does not know `rollback.*`; the menu entry disappears. */
    data object Unsupported : CheckpointsPhase

    data class Error(
        val message: UiText,
    ) : CheckpointsPhase
}

/** What the detail view shows for the selected checkpoint. */
sealed interface CheckpointDetailPhase {
    data object Loading : CheckpointDetailPhase

    data class Loaded(
        val changes: CheckpointChanges,
    ) : CheckpointDetailPhase

    data class Error(
        val message: UiText,
    ) : CheckpointDetailPhase
}

data class CheckpointItem(
    val hash: String,
    val message: String,
    /** Commit time in epoch milliseconds, null when the gateway's timestamp could not be parsed. */
    val timestampMillis: Long?,
) {
    val shortHash: String get() = hash.take(8)
}

/** A restore waiting for the user's confirmation; [filePath] null means the whole working tree. */
data class PendingRestore(
    val checkpoint: CheckpointItem,
    val filePath: String?,
)

data class CheckpointOutcome(
    val message: UiText,
    val isError: Boolean,
    /** What a full restore left alone or could not do, one line each. */
    val details: List<UiText> = emptyList(),
)

data class ChatCheckpointsUiState(
    val isVisible: Boolean = false,
    val sessionId: String? = null,
    val phase: CheckpointsPhase = CheckpointsPhase.Initial,
    val items: List<CheckpointItem> = emptyList(),
    val selected: CheckpointItem? = null,
    val detail: CheckpointDetailPhase? = null,
    val pendingRestore: PendingRestore? = null,
    val isRestoring: Boolean = false,
    val outcome: CheckpointOutcome? = null,
    /** Set after a full restore rewound the live transcript; the chat reloads its history and acknowledges. */
    val historyRewound: Boolean = false,
    val historyRemoved: Int = 0,
    /** The server lacks `rollback.*`: the session menu hides its entry. */
    val unsupported: Boolean = false,
) {
    val isLoading: Boolean
        get() = phase is CheckpointsPhase.Loading
}

/**
 * Per-session checkpoint rollback (issue #36): lists the checkpoints of the live session's working directory,
 * previews what changed since one, and restores everything or one file. Every restore goes through
 * [requestRestore] and [confirmRestore], so the UI always asks first. A restore that already left for the server is
 * never cancelled by closing the sheet: its result still triggers the history reload.
 */
class ChatCheckpointsDelegate(
    private val scope: CoroutineScope,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val computeDispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val repository: CheckpointRepository = CheckpointRepository,
    private val runtimeSessionId: () -> String? = { ActiveSessionHolder.activeSessionId.value },
) {
    private val _uiState = MutableStateFlow(ChatCheckpointsUiState())
    val uiState: StateFlow<ChatCheckpointsUiState> = _uiState.asStateFlow()

    private var generation = 0L
    private var listJob: Job? = null
    private var detailJob: Job? = null

    fun show() {
        if (_uiState.value.isVisible) return
        val sid = runtimeSessionId()
        generation++
        _uiState.update {
            it.copy(
                isVisible = true,
                sessionId = sid,
                phase = if (sid.isNullOrBlank()) CheckpointsPhase.NoSession else CheckpointsPhase.Loading,
                items = emptyList(),
                selected = null,
                detail = null,
                pendingRestore = null,
                outcome = null,
            )
        }
        if (!sid.isNullOrBlank()) loadList(sid, silent = false)
    }

    /** Closes the sheet. A running restore keeps going; list and diff requests are dropped. */
    fun hide() {
        generation++
        listJob?.cancel()
        detailJob?.cancel()
        listJob = null
        detailJob = null
        _uiState.update {
            it.copy(
                isVisible = false,
                selected = null,
                detail = null,
                pendingRestore = null,
                outcome = null,
            )
        }
    }

    /**
     * The active session, profile or server changed: forget what belonged to the old one. Only a different
     * profile or server also forgets the "server lacks rollback.*" verdict.
     */
    fun onActiveSessionChanged(serverChanged: Boolean) {
        hide()
        _uiState.update {
            it.copy(
                sessionId = null,
                phase = CheckpointsPhase.Initial,
                items = emptyList(),
                unsupported = it.unsupported && !serverChanged,
            )
        }
    }

    fun refresh() {
        val sid = _uiState.value.sessionId?.takeIf { it.isNotBlank() } ?: return
        if (_uiState.value.isRestoring) return
        loadList(sid, silent = _uiState.value.items.isNotEmpty())
    }

    fun select(item: CheckpointItem) {
        val sid = _uiState.value.sessionId?.takeIf { it.isNotBlank() } ?: return
        _uiState.update { it.copy(selected = item, detail = CheckpointDetailPhase.Loading, outcome = null) }
        loadDetail(sid, item)
    }

    fun back() {
        detailJob?.cancel()
        detailJob = null
        _uiState.update { it.copy(selected = null, detail = null, pendingRestore = null) }
    }

    fun refreshDetail() {
        val sid = _uiState.value.sessionId?.takeIf { it.isNotBlank() } ?: return
        val item = _uiState.value.selected ?: return
        _uiState.update { it.copy(detail = CheckpointDetailPhase.Loading) }
        loadDetail(sid, item)
    }

    /** Asks for confirmation of a restore to the selected checkpoint; [filePath] null restores the whole tree. */
    fun requestRestore(filePath: String? = null) {
        val state = _uiState.value
        val item = state.selected ?: return
        if (state.isRestoring) return
        _uiState.update { it.copy(pendingRestore = PendingRestore(item, filePath), outcome = null) }
    }

    fun cancelRestore() {
        _uiState.update { it.copy(pendingRestore = null) }
    }

    fun dismissOutcome() {
        _uiState.update { it.copy(outcome = null) }
    }

    /** The chat reloaded its history after a full restore. */
    fun historyReloadHandled() {
        _uiState.update { it.copy(historyRewound = false, historyRemoved = 0) }
    }

    /** Runs the restore the user confirmed; a no-op unless [requestRestore] came first. */
    fun confirmRestore() {
        val pending = _uiState.value.pendingRestore ?: return
        val sid = _uiState.value.sessionId?.takeIf { it.isNotBlank() } ?: return
        if (_uiState.value.isRestoring) return
        _uiState.update { it.copy(pendingRestore = null, isRestoring = true, outcome = null) }
        scope.launch(ioDispatcher) {
            val result = repository.restore(sid, pending.checkpoint.hash, pending.filePath)
            val stillThere = runtimeSessionId() == sid
            when (result) {
                is CheckpointResult.Success -> {
                    onRestoreResult(sid, pending, result.value, stillThere)
                }

                is CheckpointResult.Unsupported -> {
                    finishRestore(CheckpointOutcome(unsupportedMessage(), true), unsupported = true)
                }

                is CheckpointResult.Failure -> {
                    // A full restore that failed without an answer may still have rewound the transcript.
                    val ambiguous = pending.filePath == null && result.code == 0
                    finishRestore(
                        CheckpointOutcome(failureMessage(result.code, result.message), true),
                        rewound = ambiguous && stillThere,
                    )
                }
            }
            if (stillThere && _uiState.value.isVisible && _uiState.value.sessionId == sid) loadList(sid, silent = true)
            if (stillThere && _uiState.value.isVisible && _uiState.value.selected == pending.checkpoint) {
                loadDetail(sid, pending.checkpoint)
            }
        }
    }

    private fun onRestoreResult(
        sid: String,
        pending: PendingRestore,
        result: RollbackRestoreResult,
        stillThere: Boolean,
    ) {
        if (!result.success) {
            finishRestore(
                CheckpointOutcome(
                    UiText.res(R.string.checkpoints_restore_failed, result.error ?: result.reason.orEmpty()),
                    true,
                ),
            )
            return
        }
        val removed = result.historyRemoved ?: 0
        val message =
            when {
                pending.filePath != null -> {
                    UiText.res(R.string.checkpoints_restored_file, pending.filePath, pending.checkpoint.shortHash)
                }

                nothingRestored(result) -> {
                    UiText.res(R.string.checkpoints_restored_nothing)
                }

                removed > 0 -> {
                    val hash = pending.checkpoint.shortHash
                    UiText.plural(R.plurals.checkpoints_restored_all_rewound, removed, hash, removed)
                }

                else -> {
                    UiText.res(R.string.checkpoints_restored_all, pending.checkpoint.shortHash)
                }
            }
        finishRestore(
            CheckpointOutcome(message, false, if (pending.filePath == null) restoreDetails(result) else emptyList()),
            rewound = pending.filePath == null && stillThere,
            removed = removed,
        )
    }

    /** Hermes 0.22.7 and newer keep files the user edited; when that is all of them, nothing is restored. */
    private fun nothingRestored(result: RollbackRestoreResult): Boolean =
        result.restoredFiles?.isEmpty() == true &&
            !result.skippedUserEdits.isNullOrEmpty() &&
            result.failedDeletes.isNullOrEmpty() &&
            result.skippedOversize.isNullOrEmpty()

    private fun restoreDetails(result: RollbackRestoreResult): List<UiText> =
        listOfNotNull(
            fileDetail(R.plurals.checkpoints_kept_user_edits, result.skippedUserEdits),
            fileDetail(R.plurals.checkpoints_kept_oversize, result.skippedOversize),
            fileDetail(R.plurals.checkpoints_failed_deletes, result.failedDeletes),
        )

    private fun fileDetail(
        @PluralsRes textRes: Int,
        files: List<String>?,
    ): UiText? {
        if (files.isNullOrEmpty()) return null
        val names = files.take(MAX_DETAIL_FILES).joinToString(", ") + if (files.size > MAX_DETAIL_FILES) ", …" else ""
        return UiText.plural(textRes, files.size, files.size, names)
    }

    private fun finishRestore(
        outcome: CheckpointOutcome,
        rewound: Boolean = false,
        removed: Int = 0,
        unsupported: Boolean = false,
    ) {
        _uiState.update {
            it.copy(
                isRestoring = false,
                outcome = outcome,
                historyRewound = it.historyRewound || rewound,
                historyRemoved = if (rewound) removed else it.historyRemoved,
                unsupported = it.unsupported || unsupported,
                phase = if (unsupported) CheckpointsPhase.Unsupported else it.phase,
            )
        }
    }

    private fun loadList(
        sid: String,
        silent: Boolean,
    ) {
        listJob?.cancel()
        val gen = generation
        if (!silent) _uiState.update { it.copy(phase = CheckpointsPhase.Loading) }
        listJob =
            scope.launch(ioDispatcher) {
                val result = repository.list(sid)
                if (gen != generation) return@launch
                _uiState.update { state ->
                    when (result) {
                        is CheckpointResult.Success -> {
                            if (!result.value.enabled) {
                                state.copy(phase = CheckpointsPhase.Disabled, items = emptyList())
                            } else {
                                state.copy(
                                    phase = CheckpointsPhase.Loaded,
                                    items =
                                        result.value.checkpoints
                                            .filter { it.hash.isNotBlank() }
                                            .map(::toItem),
                                )
                            }
                        }

                        is CheckpointResult.Unsupported -> {
                            state.copy(phase = CheckpointsPhase.Unsupported, items = emptyList(), unsupported = true)
                        }

                        is CheckpointResult.Failure -> {
                            if (silent && state.items.isNotEmpty()) {
                                state
                            } else {
                                state.copy(phase = CheckpointsPhase.Error(failureMessage(result.code, result.message)))
                            }
                        }
                    }
                }
            }
    }

    private fun loadDetail(
        sid: String,
        item: CheckpointItem,
    ) {
        detailJob?.cancel()
        val gen = generation
        detailJob =
            scope.launch(ioDispatcher) {
                val result = repository.diff(sid, item.hash)
                val phase =
                    when (result) {
                        is CheckpointResult.Success -> {
                            val changes =
                                withContext(computeDispatcher) {
                                    parseCheckpointChanges(result.value.stat, result.value.diff)
                                }
                            CheckpointDetailPhase.Loaded(changes)
                        }

                        is CheckpointResult.Unsupported -> {
                            CheckpointDetailPhase.Error(unsupportedMessage())
                        }

                        is CheckpointResult.Failure -> {
                            CheckpointDetailPhase.Error(failureMessage(result.code, result.message))
                        }
                    }
                if (gen != generation) return@launch
                _uiState.update { if (it.selected == item) it.copy(detail = phase) else it }
            }
    }

    private fun toItem(wire: RollbackCheckpointWire): CheckpointItem =
        CheckpointItem(
            hash = wire.hash,
            message = wire.message,
            timestampMillis = parseTimestamp(wire.timestamp),
        )

    private fun unsupportedMessage(): UiText = UiText.res(R.string.checkpoints_unsupported)

    private fun failureMessage(
        code: Int,
        message: String,
    ): UiText =
        when {
            code == CHECKPOINT_ERR_BUSY -> UiText.res(R.string.checkpoints_err_busy)
            code == CHECKPOINT_ERR_NO_SESSION -> UiText.res(R.string.checkpoints_err_session_gone)
            message.isBlank() -> UiText.res(R.string.checkpoints_err_generic)
            else -> UiText.res(R.string.checkpoints_err_with_detail, message)
        }

    internal companion object {
        /** How many file names one line of the restore result lists. */
        const val MAX_DETAIL_FILES = 5

        /** The gateway sends git's strict ISO 8601 author date (`%aI`); anything else yields no time. */
        fun parseTimestamp(raw: String): Long? =
            try {
                OffsetDateTime.parse(raw).toInstant().toEpochMilli()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
    }
}
