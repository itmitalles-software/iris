package io.wutz.apollo.ui.git

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountTree
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.Commit
import androidx.compose.material.icons.filled.DeleteForever
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.FolderOff
import androidx.compose.material.icons.filled.SyncProblem
import androidx.compose.material.icons.filled.TaskAlt
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TriStateCheckbox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import io.wutz.apollo.R
import io.wutz.apollo.data.model.GitRepoStatus
import io.wutz.apollo.theme.LocalHermesStatusColors
import io.wutz.apollo.theme.LocalSpacing
import io.wutz.apollo.ui.chat.components.DiffViewCard
import io.wutz.apollo.ui.common.ConfirmDialog
import io.wutz.apollo.ui.common.EmptyState
import io.wutz.apollo.ui.common.ErrorState
import io.wutz.apollo.ui.common.HermesScaffold
import io.wutz.apollo.ui.common.NavIcon
import io.wutz.apollo.ui.common.SkeletonListState
import io.wutz.apollo.ui.common.StatusBadge
import io.wutz.apollo.ui.common.StatusBadgeType
import io.wutz.apollo.ui.common.ToastEffect
import io.wutz.apollo.ui.common.asString
import io.wutz.apollo.ui.common.expandToggleLabels
import io.wutz.apollo.ui.common.expandToggleSemantics
import io.wutz.apollo.ui.common.listContentPadding
import io.wutz.apollo.ui.common.listItemSpacing

/**
 * "Changes" (issue #35): the uncommitted changes in a session's working directory, with
 * stage/unstage, commit, push and discard. Every mutation asks first and says what happens.
 */
@Composable
fun GitReviewScreen(
    sessionId: String,
    onBack: () -> Unit,
    viewModel: GitReviewViewModel = viewModel { GitReviewViewModel() },
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()

    // Shared ViewModel (activity-level store): point it at this entry's session.
    LaunchedEffect(sessionId) {
        viewModel.setSession(sessionId)
        viewModel.load()
    }

    ToastEffect(toastMessage = state.toastMessage, onClearToast = viewModel::clearToast)

    HermesScaffold(
        title = { Text(stringResource(R.string.git_review_title)) },
        navigationIcon = NavIcon.Back(onBack),
        drawerGesturesEnabled = false,
        isRefreshing = state.isRefreshing,
        onRefresh = viewModel::load,
    ) { _ ->
        GitReviewBody(
            state = state,
            onRetry = viewModel::load,
            actions =
                GitReviewActions(
                    onToggleFile = viewModel::toggleFile,
                    onShowMoreDiff = viewModel::showMoreDiff,
                    onRetryDiff = viewModel::retryDiff,
                    onStage = viewModel::stage,
                    onUnstage = viewModel::unstage,
                    onDiscard = viewModel::discard,
                    onCommit = viewModel::commit,
                    onPush = viewModel::push,
                ),
        )
    }
}

/** Callbacks of the review content; the mutating ones run only after their dialog is confirmed. */
internal data class GitReviewActions(
    val onToggleFile: (String) -> Unit = {},
    val onShowMoreDiff: (String) -> Unit = {},
    val onRetryDiff: (String) -> Unit = {},
    val onStage: (String) -> Unit = {},
    val onUnstage: (String) -> Unit = {},
    val onDiscard: (String) -> Unit = {},
    val onCommit: (String) -> Unit = {},
    val onPush: () -> Unit = {},
)

/** The confirmation that is open, if any. */
private sealed interface GitConfirm {
    data class Stage(
        val path: String,
    ) : GitConfirm

    data class Unstage(
        val path: String,
    ) : GitConfirm

    data class Discard(
        val file: GitChangedFile,
    ) : GitConfirm

    data object Commit : GitConfirm

    data object Push : GitConfirm
}

@Composable
internal fun GitReviewBody(
    state: GitReviewUiState,
    onRetry: () -> Unit,
    actions: GitReviewActions,
) {
    when (val phase = state.phase) {
        GitReviewPhase.Loading -> {
            SkeletonListState()
        }

        GitReviewPhase.Unsupported -> {
            EmptyState(
                title = stringResource(R.string.git_review_unsupported_title),
                subtitle = stringResource(R.string.git_review_unsupported_desc),
                icon = Icons.Filled.SyncProblem,
                art = null,
            )
        }

        GitReviewPhase.NoWorkingDirectory -> {
            EmptyState(
                title = stringResource(R.string.git_review_no_cwd_title),
                subtitle = stringResource(R.string.git_review_no_cwd_desc),
                icon = Icons.Filled.FolderOff,
                art = null,
                actionLabel = stringResource(R.string.content_desc_refresh),
                onAction = onRetry,
            )
        }

        is GitReviewPhase.NotARepository -> {
            EmptyState(
                title = stringResource(R.string.git_review_not_repo_title),
                subtitle = stringResource(R.string.git_review_not_repo_desc, phase.cwd),
                icon = Icons.Filled.FolderOff,
                art = null,
                actionLabel = stringResource(R.string.content_desc_refresh),
                onAction = onRetry,
            )
        }

        is GitReviewPhase.Failed -> {
            ErrorState(message = phase.message.asString(), onRetry = onRetry)
        }

        GitReviewPhase.Ready -> {
            GitReviewContent(state = state, actions = actions)
        }
    }
}

@Composable
internal fun GitReviewContent(
    state: GitReviewUiState,
    actions: GitReviewActions,
) {
    val status = state.status ?: return
    var confirm by remember { mutableStateOf<GitConfirm?>(null) }
    val idle = state.busy == null

    Column(modifier = Modifier.fillMaxSize()) {
        if (!idle) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth().testTag("git_review_busy"))
        }
        LazyColumn(
            modifier = Modifier.fillMaxSize().testTag("git_review_list"),
            contentPadding = listContentPadding,
            verticalArrangement = listItemSpacing,
        ) {
            item(key = "header") {
                GitRepoHeader(
                    state = state,
                    status = status,
                    idle = idle,
                    onCommit = { confirm = GitConfirm.Commit },
                    onPush = { confirm = GitConfirm.Push },
                )
            }
            if (state.files.isEmpty()) {
                item(key = "clean") { GitCleanTree() }
            }
            items(state.files, key = { "file:${it.path}" }) { file ->
                GitFileRow(
                    file = file,
                    expanded = file.path in state.expanded,
                    diff = state.diffs[file.path],
                    idle = idle,
                    actions = actions,
                    onRequestStage = { confirm = GitConfirm.Stage(file.path) },
                    onRequestUnstage = { confirm = GitConfirm.Unstage(file.path) },
                    onRequestDiscard = { confirm = GitConfirm.Discard(file) },
                )
            }
        }
    }

    when (val open = confirm) {
        null -> {}

        is GitConfirm.Stage -> {
            ConfirmDialog(
                title = stringResource(R.string.git_review_stage_title),
                message = stringResource(R.string.git_review_stage_message, open.path),
                confirmText = stringResource(R.string.git_review_action_stage),
                onConfirm = {
                    confirm = null
                    actions.onStage(open.path)
                },
                onDismiss = { confirm = null },
                modifier = Modifier.testTag("git_review_confirm_stage"),
            )
        }

        is GitConfirm.Unstage -> {
            ConfirmDialog(
                title = stringResource(R.string.git_review_unstage_title),
                message = stringResource(R.string.git_review_unstage_message, open.path),
                confirmText = stringResource(R.string.git_review_action_unstage),
                onConfirm = {
                    confirm = null
                    actions.onUnstage(open.path)
                },
                onDismiss = { confirm = null },
                modifier = Modifier.testTag("git_review_confirm_unstage"),
            )
        }

        is GitConfirm.Discard -> {
            GitDiscardDialog(
                file = open.file,
                onConfirm = {
                    confirm = null
                    actions.onDiscard(open.file.path)
                },
                onDismiss = { confirm = null },
            )
        }

        GitConfirm.Commit -> {
            GitCommitDialog(
                status = status,
                onConfirm = { message ->
                    confirm = null
                    actions.onCommit(message)
                },
                onDismiss = { confirm = null },
            )
        }

        GitConfirm.Push -> {
            GitPushDialog(
                status = status,
                onConfirm = {
                    confirm = null
                    actions.onPush()
                },
                onDismiss = { confirm = null },
            )
        }
    }
}

@Composable
private fun GitRepoHeader(
    state: GitReviewUiState,
    status: GitRepoStatus,
    idle: Boolean,
    onCommit: () -> Unit,
    onPush: () -> Unit,
) {
    val spacing = LocalSpacing.current
    val statusColors = LocalHermesStatusColors.current
    Card(modifier = Modifier.fillMaxWidth().testTag("git_review_header")) {
        Column(
            modifier = Modifier.padding(spacing.md),
            verticalArrangement = Arrangement.spacedBy(spacing.sm),
        ) {
            GitHeaderLine(
                icon = { Icon(Icons.Filled.Folder, contentDescription = null, modifier = Modifier.size(18.dp)) },
                label = stringResource(R.string.git_review_cwd_label),
                value = state.cwd.orEmpty(),
                monospace = true,
            )
            val repoPath = state.repoPath
            if (repoPath != null && repoPath != state.cwd) {
                GitHeaderLine(
                    icon = { Spacer(Modifier.size(18.dp)) },
                    label = stringResource(R.string.git_review_repo_label),
                    value = repoPath,
                    monospace = true,
                )
            }
            val branch = status.branch
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.AccountTree, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(spacing.sm))
                Text(
                    text =
                        if (status.detached || branch == null) {
                            stringResource(R.string.git_review_branch_detached)
                        } else {
                            branch
                        },
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false).testTag("git_review_branch"),
                )
                if (branch != null && branch == status.defaultBranch) {
                    Spacer(Modifier.width(spacing.sm))
                    StatusBadge(stringResource(R.string.git_review_default_branch_badge), StatusBadgeType.WARNING)
                }
            }
            val summary =
                buildList {
                    add(pluralStringResource(R.plurals.git_review_changed_count, status.changed, status.changed))
                    if (status.ahead > 0) {
                        add(pluralStringResource(R.plurals.git_review_ahead, status.ahead, status.ahead))
                    }
                    if (status.behind > 0) {
                        add(pluralStringResource(R.plurals.git_review_behind, status.behind, status.behind))
                    }
                }.joinToString(" · ")
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = summary,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (status.added > 0 || status.removed > 0) {
                    Spacer(Modifier.width(spacing.sm))
                    Text("+${status.added}", style = MaterialTheme.typography.labelMedium, color = statusColors.success)
                    Spacer(Modifier.width(spacing.xs))
                    Text("−${status.removed}", style = MaterialTheme.typography.labelMedium, color = statusColors.error)
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(spacing.sm)) {
                Button(
                    onClick = onCommit,
                    enabled = idle && status.changed > 0,
                    modifier = Modifier.heightIn(min = 48.dp).testTag("git_review_commit"),
                ) {
                    Icon(Icons.Filled.Commit, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(spacing.sm))
                    Text(stringResource(R.string.git_review_action_commit))
                }
                OutlinedButton(
                    onClick = onPush,
                    enabled = idle && branch != null && !status.detached,
                    modifier = Modifier.heightIn(min = 48.dp).testTag("git_review_push"),
                ) {
                    Icon(Icons.Filled.CloudUpload, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(spacing.sm))
                    Text(stringResource(R.string.git_review_action_push))
                }
            }
        }
    }
}

@Composable
private fun GitHeaderLine(
    icon: @Composable () -> Unit,
    label: String,
    value: String,
    monospace: Boolean,
) {
    val spacing = LocalSpacing.current
    Row(verticalAlignment = Alignment.Top) {
        icon()
        Spacer(Modifier.width(spacing.sm))
        Column {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = value,
                style = MaterialTheme.typography.bodySmall,
                fontFamily = if (monospace) FontFamily.Monospace else null,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun GitCleanTree() {
    val spacing = LocalSpacing.current
    Column(
        modifier = Modifier.fillMaxWidth().padding(vertical = spacing.xl).testTag("git_review_clean"),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(spacing.sm),
    ) {
        Icon(
            Icons.Filled.TaskAlt,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(40.dp),
        )
        Text(stringResource(R.string.git_review_clean_title), style = MaterialTheme.typography.titleMedium)
        Text(
            stringResource(R.string.git_review_clean_desc),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun GitFileRow(
    file: GitChangedFile,
    expanded: Boolean,
    diff: GitDiffState?,
    idle: Boolean,
    actions: GitReviewActions,
    onRequestStage: () -> Unit,
    onRequestUnstage: () -> Unit,
    onRequestDiscard: () -> Unit,
) {
    val spacing = LocalSpacing.current
    val statusColors = LocalHermesStatusColors.current
    val name = file.path.trimEnd('/').substringAfterLast('/') + if (file.isFolder) "/" else ""
    val dir = file.path.trimEnd('/').substringBeforeLast('/', missingDelimiterValue = "")
    val stageState =
        when (file.stage) {
            GitStageState.STAGED -> ToggleableState.On
            GitStageState.PARTIAL -> ToggleableState.Indeterminate
            GitStageState.UNSTAGED -> ToggleableState.Off
        }
    val stageDescription =
        if (file.stage == GitStageState.STAGED) {
            stringResource(R.string.git_review_unstage_file, file.path)
        } else {
            stringResource(R.string.git_review_stage_file, file.path)
        }
    val stageStateText =
        stringResource(
            when (file.stage) {
                GitStageState.STAGED -> R.string.git_review_state_staged
                GitStageState.PARTIAL -> R.string.git_review_state_partial
                GitStageState.UNSTAGED -> R.string.git_review_state_unstaged
            },
        )

    Card(modifier = Modifier.fillMaxWidth().testTag("git_review_file:${file.path}")) {
        Column {
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 56.dp)
                        .expandToggleSemantics(expandToggleLabels(expanded))
                        .clickable { actions.onToggleFile(file.path) }
                        .padding(end = spacing.md),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TriStateCheckbox(
                    state = stageState,
                    onClick = if (file.stage == GitStageState.STAGED) onRequestUnstage else onRequestStage,
                    enabled = idle && !file.conflicted,
                    modifier =
                        Modifier
                            .testTag("git_review_stage_toggle:${file.path}")
                            .semantics {
                                contentDescription = stageDescription
                                stateDescription = stageStateText
                            },
                )
                GitStatusLetter(file)
                Spacer(Modifier.width(spacing.sm))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = name,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (dir.isNotEmpty()) {
                        Text(
                            text = dir,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.StartEllipsis,
                        )
                    }
                }
                if (file.added > 0) {
                    Text("+${file.added}", style = MaterialTheme.typography.labelMedium, color = statusColors.success)
                    Spacer(Modifier.width(spacing.xs))
                }
                if (file.removed > 0) {
                    Text("−${file.removed}", style = MaterialTheme.typography.labelMedium, color = statusColors.error)
                    Spacer(Modifier.width(spacing.xs))
                }
                Icon(
                    imageVector = if (expanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (expanded) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = spacing.md, vertical = spacing.sm),
                    verticalArrangement = Arrangement.spacedBy(spacing.sm),
                ) {
                    GitFileDiff(file = file, diff = diff, actions = actions)
                    OutlinedButton(
                        onClick = onRequestDiscard,
                        enabled = idle && file.canDiscard,
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                        modifier = Modifier.heightIn(min = 48.dp).testTag("git_review_discard:${file.path}"),
                    ) {
                        Icon(Icons.Filled.DeleteForever, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(spacing.sm))
                        Text(stringResource(R.string.git_review_action_discard))
                    }
                    if (!file.canDiscard) {
                        Text(
                            stringResource(R.string.git_review_discard_unstage_first),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

/** One-letter git status (M, A, D, R, ?, U) with a spoken label. */
@Composable
private fun GitStatusLetter(file: GitChangedFile) {
    val statusColors = LocalHermesStatusColors.current
    val (labelRes, color) =
        when {
            file.conflicted -> R.string.git_review_status_conflicted to statusColors.error
            file.untracked -> R.string.git_review_status_untracked to statusColors.success
            file.status == "A" -> R.string.git_review_status_added to statusColors.success
            file.status == "D" -> R.string.git_review_status_deleted to statusColors.error
            file.status == "R" || file.status == "C" -> R.string.git_review_status_renamed to statusColors.info
            else -> R.string.git_review_status_modified to statusColors.warning
        }
    val label = stringResource(labelRes)
    Surface(
        shape = MaterialTheme.shapes.extraSmall,
        color = MaterialTheme.colorScheme.surface,
        contentColor = color,
        modifier = Modifier.semantics { contentDescription = label },
    ) {
        Text(
            text = if (file.untracked) "N" else file.status.take(1),
            style = MaterialTheme.typography.labelMedium,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
        )
    }
}

@Composable
private fun GitFileDiff(
    file: GitChangedFile,
    diff: GitDiffState?,
    actions: GitReviewActions,
) {
    val spacing = LocalSpacing.current
    if (file.isFolder) {
        Text(
            stringResource(R.string.git_review_diff_folder),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        return
    }
    when (diff) {
        null, GitDiffState.Loading -> {
            Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                Spacer(Modifier.width(spacing.sm))
                Text(stringResource(R.string.git_review_diff_loading), style = MaterialTheme.typography.bodySmall)
            }
        }

        is GitDiffState.Failed -> {
            Text(
                diff.message.asString(),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
            TextButton(onClick = { actions.onRetryDiff(file.path) }, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(R.string.action_retry))
            }
        }

        is GitDiffState.Loaded -> {
            val window = remember(diff.diff, diff.lineLimit) { diffWindow(diff.diff, diff.lineLimit) }
            if (window.totalLines == 0) {
                Text(
                    stringResource(R.string.git_review_diff_empty),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                DiffViewCard(diffText = window.text, filePath = file.path)
                if (window.hasMore) {
                    val next = minOf(DIFF_LINE_STEP, window.remainingLines)
                    TextButton(
                        onClick = { actions.onShowMoreDiff(file.path) },
                        modifier = Modifier.heightIn(min = 48.dp).testTag("git_review_diff_more:${file.path}"),
                    ) {
                        Text(
                            pluralStringResource(
                                R.plurals.git_review_diff_show_more,
                                next,
                                next,
                                window.remainingLines,
                            ),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun GitDiscardDialog(
    file: GitChangedFile,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val message =
        when {
            file.isFolder -> stringResource(R.string.git_review_discard_folder, file.path)
            file.untracked -> stringResource(R.string.git_review_discard_untracked, file.path)
            else -> stringResource(R.string.git_review_discard_tracked, file.path)
        }
    ConfirmDialog(
        title = stringResource(R.string.git_review_discard_title),
        message = message,
        confirmText = stringResource(R.string.git_review_discard_confirm),
        onConfirm = onConfirm,
        onDismiss = onDismiss,
        isDestructive = true,
        icon = Icons.Filled.DeleteForever,
        modifier = Modifier.testTag("git_review_confirm_discard"),
    )
}

@Composable
private fun GitCommitDialog(
    status: GitRepoStatus,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var message by rememberSaveable { mutableStateOf("") }
    val branch = branchLabel(status)
    val what =
        if (status.staged > 0) {
            pluralStringResource(R.plurals.git_review_commit_staged, status.staged, status.staged, branch)
        } else {
            pluralStringResource(R.plurals.git_review_commit_all, status.changed, status.changed, branch)
        }
    ConfirmDialog(
        title = stringResource(R.string.git_review_commit_title),
        message = what + "\n\n" + stringResource(R.string.git_review_commit_local_note),
        confirmText = stringResource(R.string.git_review_action_commit),
        confirmEnabled = message.isNotBlank(),
        onConfirm = { onConfirm(message) },
        onDismiss = onDismiss,
        icon = Icons.Filled.Commit,
        modifier = Modifier.testTag("git_review_confirm_commit"),
        extraContent = {
            OutlinedTextField(
                value = message,
                onValueChange = { message = it },
                label = { Text(stringResource(R.string.git_review_commit_message_label)) },
                minLines = 2,
                maxLines = 6,
                modifier = Modifier.fillMaxWidth().testTag("git_review_commit_message"),
            )
        },
    )
}

@Composable
private fun GitPushDialog(
    status: GitRepoStatus,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val branch = branchLabel(status)
    val text =
        buildList {
            add(stringResource(R.string.git_review_push_message, branch))
            if (status.ahead > 0) {
                add(pluralStringResource(R.plurals.git_review_push_ahead, status.ahead, status.ahead))
            }
            if (status.branch != null && status.branch == status.defaultBranch) {
                add(stringResource(R.string.git_review_push_default_branch, branch))
            }
        }.joinToString("\n\n")
    ConfirmDialog(
        title = stringResource(R.string.git_review_push_title),
        message = text,
        confirmText = stringResource(R.string.git_review_action_push),
        onConfirm = onConfirm,
        onDismiss = onDismiss,
        icon = Icons.Filled.CloudUpload,
        modifier = Modifier.testTag("git_review_confirm_push"),
    )
}

@Composable
private fun branchLabel(status: GitRepoStatus): String =
    status.branch?.takeUnless { status.detached } ?: stringResource(R.string.git_review_branch_detached)
