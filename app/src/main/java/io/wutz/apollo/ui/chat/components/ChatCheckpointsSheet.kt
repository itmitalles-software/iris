package io.wutz.apollo.ui.chat.components

import android.text.format.DateUtils
import androidx.annotation.PluralsRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SheetState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.wutz.apollo.R
import io.wutz.apollo.theme.LocalSpacing
import io.wutz.apollo.ui.chat.ChatCheckpointsUiState
import io.wutz.apollo.ui.chat.CheckpointChangedFile
import io.wutz.apollo.ui.chat.CheckpointChanges
import io.wutz.apollo.ui.chat.CheckpointDetailPhase
import io.wutz.apollo.ui.chat.CheckpointItem
import io.wutz.apollo.ui.chat.CheckpointsPhase
import io.wutz.apollo.ui.chat.PendingRestore
import io.wutz.apollo.ui.common.EmptyState
import io.wutz.apollo.ui.common.ErrorState
import io.wutz.apollo.ui.common.asString

/** Everything the checkpoint sheet can ask for; the host wires it to `ChatCheckpointsViewModel`. */
class CheckpointSheetActions(
    val onDismiss: () -> Unit,
    val onRefresh: () -> Unit,
    val onSelect: (CheckpointItem) -> Unit,
    val onBack: () -> Unit,
    val onRefreshDetail: () -> Unit,
    val onRestoreFile: (String) -> Unit,
    val onRestoreAll: () -> Unit,
    val onCancelRestore: () -> Unit,
    val onConfirmRestore: () -> Unit,
    val onDismissOutcome: () -> Unit,
)

/** The session menu entry; gone once the server turned out not to know `rollback.*`. */
@Composable
fun CheckpointsMenuItem(
    unsupported: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    if (unsupported) return
    DropdownMenuItem(
        text = { Text(stringResource(R.string.checkpoints_menu_item)) },
        leadingIcon = { Icon(imageVector = Icons.Filled.Restore, contentDescription = null) },
        enabled = enabled,
        onClick = onClick,
        modifier = Modifier.testTag("chat_menu_checkpoints"),
    )
}

/**
 * Per-session checkpoint sheet (issue #36): the list of checkpoints, and for one of them the files that changed since
 * and the two restore actions. Each restore asks for confirmation first.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatCheckpointsSheet(
    state: ChatCheckpointsUiState,
    agentBusy: Boolean,
    actions: CheckpointSheetActions,
    modifier: Modifier = Modifier,
    sheetState: SheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
) {
    if (!state.isVisible) return
    ModalBottomSheet(
        onDismissRequest = actions.onDismiss,
        sheetState = sheetState,
        modifier = modifier.testTag("checkpoints_sheet"),
        containerColor = MaterialTheme.colorScheme.surface,
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        ChatCheckpointsContent(state = state, agentBusy = agentBusy, actions = actions)
    }
}

@Composable
fun ChatCheckpointsContent(
    state: ChatCheckpointsUiState,
    agentBusy: Boolean,
    actions: CheckpointSheetActions,
    modifier: Modifier = Modifier,
) {
    val selected = state.selected
    Column(modifier = modifier.fillMaxWidth().padding(bottom = 24.dp)) {
        CheckpointsHeader(state = state, actions = actions)
        HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
        if (state.isRestoring) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth().testTag("checkpoints_restoring"))
        }
        state.outcome?.let { outcome ->
            CheckpointOutcomeBanner(
                text = (listOf(outcome.message) + outcome.details).map { it.asString() }.joinToString("\n"),
                isError = outcome.isError,
                onDismiss = actions.onDismissOutcome,
            )
        }
        if (selected == null) {
            CheckpointList(state = state, actions = actions)
        } else {
            CheckpointDetail(state = state, agentBusy = agentBusy, actions = actions)
        }
    }
    state.pendingRestore?.let { pending ->
        CheckpointRestoreDialog(
            pending = pending,
            changes = (state.detail as? CheckpointDetailPhase.Loaded)?.changes,
            onConfirm = actions.onConfirmRestore,
            onDismiss = actions.onCancelRestore,
        )
    }
}

@Composable
private fun CheckpointsHeader(
    state: ChatCheckpointsUiState,
    actions: CheckpointSheetActions,
) {
    val selected = state.selected
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (selected != null) {
            IconButton(onClick = actions.onBack, modifier = Modifier.testTag("checkpoints_back")) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = stringResource(R.string.checkpoints_back),
                )
            }
        } else {
            Spacer(Modifier.size(8.dp))
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text =
                    selected?.message?.ifBlank { null }
                        ?: stringResource(R.string.checkpoints_title),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.testTag("checkpoints_title"),
            )
            Text(
                text =
                    if (selected != null) {
                        checkpointMeta(selected)
                    } else {
                        stringResource(R.string.checkpoints_subtitle)
                    },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        IconButton(
            onClick = if (selected != null) actions.onRefreshDetail else actions.onRefresh,
            enabled = !state.isRestoring && state.phase !is CheckpointsPhase.NoSession,
            modifier = Modifier.testTag("checkpoints_refresh"),
        ) {
            Icon(
                imageVector = Icons.Filled.Refresh,
                contentDescription = stringResource(R.string.checkpoints_refresh),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        IconButton(onClick = actions.onDismiss, modifier = Modifier.testTag("checkpoints_close")) {
            Icon(
                imageVector = Icons.Filled.Close,
                contentDescription = stringResource(R.string.checkpoints_close),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun checkpointMeta(item: CheckpointItem): String {
    val context = LocalContext.current
    val time =
        item.timestampMillis?.let {
            DateUtils.formatDateTime(
                context,
                it,
                DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_ABBREV_MONTH,
            )
        }
    return listOfNotNull(time, item.shortHash).joinToString(" · ")
}

@Composable
private fun CheckpointOutcomeBanner(
    text: String,
    isError: Boolean,
    onDismiss: () -> Unit,
) {
    Surface(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 6.dp)
                .testTag("checkpoints_outcome"),
        shape = MaterialTheme.shapes.small,
        color = if (isError) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.secondaryContainer,
        contentColor =
            if (isError) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSecondaryContainer,
    ) {
        Row(
            modifier = Modifier.padding(start = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = text,
                style = MaterialTheme.typography.bodySmall,
                modifier =
                    Modifier
                        .weight(1f)
                        .padding(vertical = 8.dp)
                        .semantics { liveRegion = LiveRegionMode.Polite },
            )
            IconButton(onClick = onDismiss) {
                Icon(
                    imageVector = Icons.Filled.Close,
                    contentDescription = stringResource(R.string.checkpoints_dismiss_message),
                )
            }
        }
    }
}

// ── List ─────────────────────────────────────────────────────────────

@Composable
private fun ColumnScope.CheckpointList(
    state: ChatCheckpointsUiState,
    actions: CheckpointSheetActions,
) {
    when (val phase = state.phase) {
        CheckpointsPhase.Initial,
        CheckpointsPhase.Loading,
        -> {
            SheetMessageBox(tag = "checkpoints_loading") { CircularProgressIndicator() }
        }

        CheckpointsPhase.NoSession -> {
            SheetMessageBox(tag = "checkpoints_no_session") {
                EmptyState(
                    title = stringResource(R.string.checkpoints_no_session),
                    icon = Icons.Filled.History,
                    art = null,
                )
            }
        }

        CheckpointsPhase.Disabled -> {
            SheetMessageBox(tag = "checkpoints_disabled", minHeight = 280.dp) {
                EmptyState(
                    title = stringResource(R.string.checkpoints_disabled_title),
                    subtitle = stringResource(R.string.checkpoints_disabled_desc),
                    icon = Icons.Filled.Restore,
                    art = null,
                )
            }
        }

        CheckpointsPhase.Unsupported -> {
            SheetMessageBox(tag = "checkpoints_unsupported") {
                EmptyState(
                    title = stringResource(R.string.checkpoints_unsupported),
                    icon = Icons.Filled.Restore,
                    art = null,
                )
            }
        }

        is CheckpointsPhase.Error -> {
            SheetMessageBox(tag = "checkpoints_error") {
                ErrorState(message = phase.message.asString(), onRetry = actions.onRefresh, art = null)
            }
        }

        CheckpointsPhase.Loaded -> {
            if (state.items.isEmpty()) {
                SheetMessageBox(tag = "checkpoints_empty", minHeight = 240.dp) {
                    EmptyState(
                        title = stringResource(R.string.checkpoints_empty_title),
                        subtitle = stringResource(R.string.checkpoints_empty_desc),
                        icon = Icons.Filled.History,
                        art = null,
                    )
                }
            } else {
                val rowAction = stringResource(R.string.checkpoints_row_action)
                val fallback = stringResource(R.string.checkpoints_row_fallback)
                LazyColumn(
                    modifier = Modifier.fillMaxWidth().weight(1f, fill = false).testTag("checkpoints_list"),
                ) {
                    items(items = state.items, key = { it.hash }) { item ->
                        ListItem(
                            headlineContent = {
                                Text(
                                    text = item.message.ifBlank { fallback },
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            },
                            supportingContent = { Text(checkpointMeta(item)) },
                            trailingContent = {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                    contentDescription = null,
                                )
                            },
                            modifier =
                                Modifier
                                    .heightIn(min = 56.dp)
                                    .clickable(onClickLabel = rowAction, role = Role.Button) { actions.onSelect(item) }
                                    .testTag("checkpoint_row_${item.hash}"),
                        )
                        HorizontalDivider()
                    }
                }
            }
        }
    }
}

/** A bounded box for the single-message states, because the state views fill their parent. */
@Composable
private fun SheetMessageBox(
    tag: String,
    minHeight: Dp = 200.dp,
    content: @Composable () -> Unit,
) {
    Box(
        modifier = Modifier.fillMaxWidth().height(minHeight).testTag(tag),
        contentAlignment = Alignment.Center,
    ) { content() }
}

// ── Detail ───────────────────────────────────────────────────────────

@Composable
private fun ColumnScope.CheckpointDetail(
    state: ChatCheckpointsUiState,
    agentBusy: Boolean,
    actions: CheckpointSheetActions,
) {
    when (val detail = state.detail) {
        null,
        CheckpointDetailPhase.Loading,
        -> {
            SheetMessageBox(tag = "checkpoints_detail_loading") { CircularProgressIndicator() }
        }

        is CheckpointDetailPhase.Error -> {
            SheetMessageBox(tag = "checkpoints_detail_error") {
                ErrorState(message = detail.message.asString(), onRetry = actions.onRefreshDetail, art = null)
            }
        }

        is CheckpointDetailPhase.Loaded -> {
            val changes = detail.changes
            val spacing = LocalSpacing.current
            LazyColumn(
                modifier = Modifier.fillMaxWidth().weight(1f, fill = false).testTag("checkpoints_detail"),
                verticalArrangement = Arrangement.spacedBy(spacing.sm),
            ) {
                item(key = "intro") {
                    Column(modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp)) {
                        Text(
                            text = stringResource(R.string.checkpoints_detail_intro),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text =
                                if (changes.files.isEmpty()) {
                                    stringResource(R.string.checkpoints_no_changes)
                                } else {
                                    pluralStringResource(
                                        R.plurals.checkpoints_changes_summary,
                                        changes.files.size,
                                        changes.files.size,
                                    )
                                },
                            style = MaterialTheme.typography.titleSmall,
                            modifier = Modifier.testTag("checkpoints_summary"),
                        )
                        if (changes.truncated) {
                            Spacer(Modifier.height(4.dp))
                            Text(
                                text = stringResource(R.string.checkpoints_truncated),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.testTag("checkpoints_truncated"),
                            )
                        }
                    }
                }
                items(items = changes.files, key = { "file:" + it.path }) { file ->
                    CheckpointFileItem(
                        file = file,
                        enabled = !state.isRestoring,
                        onRestore = { actions.onRestoreFile(file.path) },
                    )
                }
                item(key = "restore-all") {
                    Column(modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp)) {
                        Button(
                            onClick = actions.onRestoreAll,
                            enabled = !state.isRestoring && !agentBusy,
                            colors =
                                ButtonDefaults.buttonColors(
                                    containerColor = MaterialTheme.colorScheme.error,
                                    contentColor = MaterialTheme.colorScheme.onError,
                                ),
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("checkpoints_restore_all"),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Restore,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.size(8.dp))
                            Text(stringResource(R.string.checkpoints_restore_all))
                        }
                        if (agentBusy) {
                            Spacer(Modifier.height(4.dp))
                            Text(
                                text = stringResource(R.string.checkpoints_restore_all_busy),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.testTag("checkpoints_restore_all_busy"),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CheckpointFileItem(
    file: CheckpointChangedFile,
    enabled: Boolean,
    onRestore: () -> Unit,
) {
    val spacing = LocalSpacing.current
    Column(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).testTag("checkpoint_file_${file.path}"),
        verticalArrangement = Arrangement.spacedBy(spacing.xs),
    ) {
        if (file.diffText != null && !file.binary) {
            DiffViewCard(diffText = file.diffText, filePath = file.path)
        } else {
            Text(
                text = file.path,
                style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                modifier = Modifier.padding(horizontal = 4.dp),
            )
        }
        val note =
            when {
                file.binary -> stringResource(R.string.checkpoints_file_binary)
                file.diffText == null -> stringResource(R.string.checkpoints_file_no_preview)
                file.diffCut -> stringResource(R.string.checkpoints_file_preview_cut)
                else -> null
            }
        note?.let { NoteText(it) }
        if (file.diffText == null && !file.binary && file.changedLines != null) {
            NoteText(
                pluralStringResource(R.plurals.checkpoints_file_lines_changed, file.changedLines, file.changedLines),
            )
        }
        when {
            file.created -> NoteText(stringResource(R.string.checkpoints_file_created))
            file.renamed -> NoteText(stringResource(R.string.checkpoints_file_renamed))
            !file.pathExact -> NoteText(stringResource(R.string.checkpoints_file_path_shortened))
        }
        if (file.canRestoreAlone) {
            OutlinedButton(
                onClick = onRestore,
                enabled = enabled,
                modifier = Modifier.heightIn(min = 48.dp).testTag("checkpoint_restore_file_${file.path}"),
            ) {
                Icon(imageVector = Icons.Filled.Restore, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.size(6.dp))
                Text(stringResource(R.string.checkpoints_restore_file))
            }
        }
        HorizontalDivider(modifier = Modifier.padding(top = spacing.sm))
    }
}

@Composable
private fun NoteText(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 4.dp),
    )
}

// ── Confirmation ─────────────────────────────────────────────────────

/** How many file names the full-restore confirmation lists before it says "and N more". */
private const val CONFIRM_FILE_NAMES = 6

/** The files one part of the full-restore confirmation is about; nothing when there are none. */
@Composable
private fun ConfirmFileList(
    @PluralsRes headerRes: Int,
    paths: List<String>,
) {
    if (paths.isEmpty()) return
    Text(
        text = pluralStringResource(headerRes, paths.size, paths.size),
        style = MaterialTheme.typography.labelLarge,
    )
    paths.take(CONFIRM_FILE_NAMES).forEach {
        Text(
            text = it,
            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
        )
    }
    if (paths.size > CONFIRM_FILE_NAMES) {
        val more = paths.size - CONFIRM_FILE_NAMES
        Text(
            text = pluralStringResource(R.plurals.checkpoints_confirm_files_more, more, more),
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

/**
 * The confirmation every restore waits for. It says exactly what is overwritten: for the whole tree the files known
 * from the diff, the files that can be deleted and that the chat can be rewound by one turn; for one file that file
 * and that the chat stays as is. Hermes changed what a full restore does (0.22.7: keeps the user's own edits, deletes
 * files the agent created; 0.23.6: rewinds only a turn that belongs to the checkpoint), so the text names the worst case.
 */
@Composable
fun CheckpointRestoreDialog(
    pending: PendingRestore,
    changes: CheckpointChanges?,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val checkpointName = pending.checkpoint.message.ifBlank { stringResource(R.string.checkpoints_row_fallback) }
    val destructive =
        ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)
    if (pending.filePath != null) {
        AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text(stringResource(R.string.checkpoints_confirm_file_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        stringResource(
                            R.string.checkpoints_confirm_file_body,
                            pending.filePath,
                            pending.checkpoint.shortHash,
                        ),
                    )
                    Text(stringResource(R.string.checkpoints_confirm_snapshot))
                }
            },
            confirmButton = {
                TextButton(
                    onClick = onConfirm,
                    colors = destructive,
                    modifier = Modifier.heightIn(min = 48.dp).testTag("checkpoints_confirm_restore"),
                ) { Text(stringResource(R.string.checkpoints_confirm_file_action)) }
            },
            dismissButton = {
                TextButton(
                    onClick = onDismiss,
                    modifier = Modifier.heightIn(min = 48.dp).testTag("checkpoints_cancel_restore"),
                ) { Text(stringResource(R.string.action_cancel)) }
            },
        )
        return
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.checkpoints_confirm_all_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    stringResource(
                        R.string.checkpoints_confirm_all_body,
                        pending.checkpoint.shortHash,
                        checkpointName,
                    ),
                )
                val (created, changed) = changes?.files.orEmpty().partition { it.created }
                ConfirmFileList(R.plurals.checkpoints_confirm_files_header, changed.map { it.path })
                ConfirmFileList(R.plurals.checkpoints_confirm_created_header, created.map { it.path })
                Text(stringResource(R.string.checkpoints_confirm_created))
                Text(stringResource(R.string.checkpoints_confirm_snapshot))
                Text(
                    text = stringResource(R.string.checkpoints_confirm_rewind),
                    fontWeight = FontWeight.Bold,
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = onConfirm,
                colors = destructive,
                modifier = Modifier.heightIn(min = 48.dp).testTag("checkpoints_confirm_restore"),
            ) { Text(stringResource(R.string.checkpoints_confirm_all_action)) }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.heightIn(min = 48.dp).testTag("checkpoints_cancel_restore"),
            ) { Text(stringResource(R.string.action_cancel)) }
        },
    )
}
