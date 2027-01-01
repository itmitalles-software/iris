package io.wutz.apollo.ui.kanban.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenu
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import io.wutz.apollo.R
import io.wutz.apollo.data.model.CreateTaskBody
import io.wutz.apollo.data.model.KanbanColumn
import io.wutz.apollo.data.model.KanbanProfile
import io.wutz.apollo.data.model.KanbanTask
import io.wutz.apollo.data.model.ModelProvider
import io.wutz.apollo.data.model.PinnedModel
import io.wutz.apollo.data.model.TaskEstimate
import io.wutz.apollo.ui.common.Button
import io.wutz.apollo.ui.common.OutlinedButton
import io.wutz.apollo.ui.common.TextButton
import io.wutz.apollo.ui.common.expandToggleLabels
import io.wutz.apollo.ui.common.expandToggleSemantics
import io.wutz.apollo.ui.common.rememberSyncedTextFieldState
import io.wutz.apollo.ui.kanban.KanbanModelOverride
import io.wutz.apollo.ui.kanban.KanbanModelOverrideSaver
import io.wutz.apollo.ui.kanban.KanbanStatusConstraints
import kotlinx.coroutines.launch

private const val PARKED_VALUE = "__parked__"

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun KanbanCreateTaskDialog(
    columns: List<KanbanColumn>,
    defaultColumn: String,
    profiles: List<KanbanProfile>,
    existingTasks: List<KanbanTask>,
    isCreating: Boolean,
    onDismiss: () -> Unit,
    onConfirm: (body: CreateTaskBody, targetStatus: String) -> Unit,
    modifier: Modifier = Modifier,
    defaultAssignee: String? = null,
    boardDefaultWorkspaceKind: String? = null,
    boardDefaultWorkdir: String? = null,
    modelProviders: List<ModelProvider> = emptyList(),
    pinnedModels: List<PinnedModel> = emptyList(),
    onEstimate: (suspend (title: String, body: String?) -> TaskEstimate?)? = null,
) {
    var title by rememberSaveable { mutableStateOf("") }
    var desc by rememberSaveable { mutableStateOf("") }
    val descTextFieldState = rememberSyncedTextFieldState(desc) { desc = it }
    var selectedColumn by rememberSaveable(defaultColumn) { mutableStateOf(defaultColumn) }
    var selectedAssignee by rememberSaveable(defaultAssignee) {
        mutableStateOf(defaultAssignee.orEmpty())
    }
    var priority by rememberSaveable { mutableIntStateOf(0) }
    var goalMode by rememberSaveable { mutableStateOf(false) }

    var estimate by remember { mutableStateOf<TaskEstimate?>(null) }
    var isEstimating by remember { mutableStateOf(false) }
    val coroutineScope = rememberCoroutineScope()

    var showAdvanced by rememberSaveable { mutableStateOf(false) }
    var parentTaskId by rememberSaveable { mutableStateOf<String?>(null) }
    var modelOverride by rememberSaveable(stateSaver = KanbanModelOverrideSaver) {
        mutableStateOf(KanbanModelOverride.EMPTY)
    }
    var workspaceKind by rememberSaveable(boardDefaultWorkspaceKind) {
        mutableStateOf(boardDefaultWorkspaceKind ?: "scratch")
    }
    var workspacePath by rememberSaveable { mutableStateOf("") }
    var skillsText by rememberSaveable { mutableStateOf("") }

    var assigneeExpanded by remember { mutableStateOf(false) }
    var columnExpanded by remember { mutableStateOf(false) }
    var parentExpanded by remember { mutableStateOf(false) }

    val writableColumns =
        remember(columns) {
            columns.filter { KanbanStatusConstraints.isUserWritableTarget(it.name) }
        }

    AlertDialog(
        onDismissRequest = { if (!isCreating) onDismiss() },
        modifier = modifier,
        title = { Text(stringResource(R.string.kanban_add_new_task)) },
        text = {
            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState()),
            ) {
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    label = { Text(stringResource(R.string.kanban_task_title)) },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    enabled = !isCreating,
                )
                Spacer(modifier = Modifier.height(8.dp))
                OutlinedTextField(
                    state = descTextFieldState,
                    label = { Text(stringResource(R.string.kanban_task_desc)) },
                    modifier = Modifier.fillMaxWidth(),
                    lineLimits = TextFieldLineLimits.MultiLine(minHeightInLines = 3, maxHeightInLines = 5),
                    enabled = !isCreating,
                )
                Spacer(modifier = Modifier.height(12.dp))
                if (writableColumns.isNotEmpty()) {
                    KanbanColumnDropdown(
                        writableColumns = writableColumns,
                        selectedColumn = selectedColumn,
                        expanded = columnExpanded,
                        isCreating = isCreating,
                        onExpandedChange = { columnExpanded = it },
                        onSelectColumn = {
                            selectedColumn = it
                            columnExpanded = false
                        },
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                }
                KanbanAssigneeDropdown(
                    profiles = profiles,
                    selectedAssignee = selectedAssignee,
                    defaultAssignee = defaultAssignee,
                    expanded = assigneeExpanded,
                    isCreating = isCreating,
                    onExpandedChange = { assigneeExpanded = it },
                    onSelectAssignee = {
                        selectedAssignee = it
                        assigneeExpanded = false
                    },
                )
                Spacer(modifier = Modifier.height(12.dp))
                KanbanPrioritySelector(
                    priority = priority,
                    enabled = !isCreating,
                    onSelectPriority = { priority = it },
                )
                Spacer(modifier = Modifier.height(12.dp))
                KanbanGoalModeSwitch(
                    goalMode = goalMode,
                    enabled = !isCreating,
                    onToggle = { goalMode = it },
                )
                Spacer(modifier = Modifier.height(8.dp))
                KanbanAdvancedOptionsSection(
                    showAdvanced = showAdvanced,
                    onToggleAdvanced = { showAdvanced = !showAdvanced },
                    existingTasks = existingTasks,
                    parentTaskId = parentTaskId,
                    parentExpanded = parentExpanded,
                    onParentExpandedChange = { parentExpanded = it },
                    onSelectParent = {
                        parentTaskId = it
                        parentExpanded = false
                    },
                    modelOverride = modelOverride,
                    onModelOverrideChange = { modelOverride = it },
                    modelProviders = modelProviders,
                    pinnedModels = pinnedModels,
                    workspaceKind = workspaceKind,
                    onWorkspaceKindChange = { workspaceKind = it },
                    workspacePath = workspacePath,
                    onWorkspacePathChange = { workspacePath = it },
                    boardDefaultWorkdir = boardDefaultWorkdir,
                    skillsText = skillsText,
                    onSkillsTextChange = { skillsText = it },
                    isCreating = isCreating,
                )
                if (onEstimate != null) {
                    Spacer(modifier = Modifier.height(12.dp))
                    KanbanEstimateSection(
                        estimate = estimate,
                        isEstimating = isEstimating,
                        enabled = title.isNotBlank() && !isEstimating && !isCreating,
                        onEstimateClick = {
                            if (title.isNotBlank() && !isEstimating) {
                                isEstimating = true
                                coroutineScope.launch {
                                    estimate = onEstimate(title.trim(), desc.trim().ifBlank { null })
                                    isEstimating = false
                                }
                            }
                        },
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    if (title.isNotBlank()) {
                        onConfirm(
                            buildCreateTaskBody(
                                title = title,
                                desc = desc,
                                selectedAssignee = selectedAssignee,
                                selectedColumn = selectedColumn,
                                priority = priority,
                                goalMode = goalMode,
                                parentTaskId = parentTaskId,
                                modelOverride = modelOverride,
                                workspaceKind = workspaceKind,
                                workspacePath = workspacePath,
                                skillsText = skillsText,
                            ),
                            selectedColumn,
                        )
                    }
                },
                enabled = title.isNotBlank() && !isCreating,
            ) {
                if (isCreating) {
                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                    Spacer(modifier = Modifier.width(8.dp))
                }
                Text(stringResource(R.string.action_add))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !isCreating) {
                Text(stringResource(R.string.action_cancel))
            }
        },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun KanbanColumnDropdown(
    writableColumns: List<KanbanColumn>,
    selectedColumn: String,
    expanded: Boolean,
    isCreating: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    onSelectColumn: (String) -> Unit,
) {
    ExposedDropdownMenuBox(
        expanded = expanded,
        onExpandedChange = { if (!isCreating) onExpandedChange(it) },
    ) {
        OutlinedTextField(
            value = selectedColumn.uppercase(),
            onValueChange = {},
            readOnly = true,
            label = { Text(stringResource(R.string.kanban_target_column)) },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) },
            modifier = Modifier.menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable).fillMaxWidth(),
            enabled = !isCreating,
        )
        ExposedDropdownMenu(
            expanded = expanded,
            onDismissRequest = { onExpandedChange(false) },
        ) {
            writableColumns.forEach { col ->
                DropdownMenuItem(
                    text = { Text(col.name.uppercase()) },
                    onClick = { onSelectColumn(col.name) },
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun KanbanAssigneeDropdown(
    profiles: List<KanbanProfile>,
    selectedAssignee: String,
    defaultAssignee: String?,
    expanded: Boolean,
    isCreating: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    onSelectAssignee: (String) -> Unit,
) {
    ExposedDropdownMenuBox(
        expanded = expanded,
        onExpandedChange = { if (!isCreating) onExpandedChange(it) },
    ) {
        val displayAssignee =
            when {
                selectedAssignee == PARKED_VALUE -> {
                    stringResource(R.string.kanban_assignee_parked)
                }

                selectedAssignee == defaultAssignee && !defaultAssignee.isNullOrBlank() -> {
                    "$defaultAssignee (Default)"
                }

                selectedAssignee.isNullOrBlank() -> {
                    stringResource(R.string.kanban_assignee_unassigned)
                }

                else -> {
                    selectedAssignee
                }
            }
        OutlinedTextField(
            value = displayAssignee,
            onValueChange = {},
            readOnly = true,
            label = { Text(stringResource(R.string.kanban_assignee)) },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) },
            modifier = Modifier.menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable).fillMaxWidth(),
            enabled = !isCreating,
        )
        ExposedDropdownMenu(
            expanded = expanded,
            onDismissRequest = { onExpandedChange(false) },
        ) {
            profiles.forEach { profile ->
                val isDef = profile.name == defaultAssignee
                DropdownMenuItem(
                    text = {
                        Column {
                            Text(
                                if (isDef) {
                                    stringResource(R.string.kanban_assignee_default_suffix, profile.name)
                                } else {
                                    profile.name
                                },
                            )
                            if (profile.model != null) {
                                Text(
                                    profile.model,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    },
                    onClick = { onSelectAssignee(profile.name) },
                )
            }
            DropdownMenuItem(
                text = { Text(stringResource(R.string.kanban_assignee_parked)) },
                onClick = { onSelectAssignee(PARKED_VALUE) },
            )
        }
    }
}

@Composable
private fun KanbanPrioritySelector(
    priority: Int,
    enabled: Boolean,
    onSelectPriority: (Int) -> Unit,
) {
    Text(
        text = stringResource(R.string.kanban_priority),
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Spacer(modifier = Modifier.height(4.dp))
    Row(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
    ) {
        listOf(
            0 to stringResource(R.string.kanban_priority_normal),
            1 to stringResource(R.string.kanban_priority_med),
            2 to stringResource(R.string.kanban_priority_high),
            3 to stringResource(R.string.kanban_priority_urgent),
        ).forEach { (pVal, label) ->
            FilterChip(
                selected = priority == pVal,
                onClick = { onSelectPriority(pVal) },
                label = { Text(label) },
                enabled = enabled,
            )
        }
    }
}

@Composable
private fun KanbanGoalModeSwitch(
    goalMode: Boolean,
    enabled: Boolean,
    onToggle: (Boolean) -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
        modifier =
            Modifier
                .fillMaxWidth()
                .toggleable(value = goalMode, enabled = enabled, role = Role.Switch, onValueChange = onToggle),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = stringResource(R.string.kanban_goal_mode),
                style = MaterialTheme.typography.bodyMedium,
            )
            Text(
                text = stringResource(R.string.kanban_goal_mode_desc),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(
            checked = goalMode,
            onCheckedChange = null,
            enabled = enabled,
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun KanbanAdvancedOptionsSection(
    showAdvanced: Boolean,
    onToggleAdvanced: () -> Unit,
    existingTasks: List<KanbanTask>,
    parentTaskId: String?,
    parentExpanded: Boolean,
    onParentExpandedChange: (Boolean) -> Unit,
    onSelectParent: (String?) -> Unit,
    modelOverride: KanbanModelOverride,
    onModelOverrideChange: (KanbanModelOverride) -> Unit,
    modelProviders: List<ModelProvider>,
    pinnedModels: List<PinnedModel>,
    workspaceKind: String,
    onWorkspaceKindChange: (String) -> Unit,
    workspacePath: String,
    onWorkspacePathChange: (String) -> Unit,
    boardDefaultWorkdir: String?,
    skillsText: String,
    onSkillsTextChange: (String) -> Unit,
    isCreating: Boolean,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier =
            Modifier
                .fillMaxWidth()
                .expandToggleSemantics(expandToggleLabels(showAdvanced))
                .clickable { onToggleAdvanced() }
                .testTag("kanban_advanced_options")
                .padding(vertical = 8.dp),
    ) {
        Text(
            text = stringResource(R.string.kanban_advanced_options),
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.weight(1f),
        )
        Icon(
            imageVector = if (showAdvanced) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
        )
    }

    AnimatedVisibility(visible = showAdvanced) {
        Column {
            if (existingTasks.isNotEmpty()) {
                ExposedDropdownMenuBox(
                    expanded = parentExpanded,
                    onExpandedChange = { if (!isCreating) onParentExpandedChange(it) },
                ) {
                    val parentDisplay =
                        parentTaskId?.let { pid ->
                            existingTasks.find { it.id == pid }?.title ?: pid
                        } ?: stringResource(R.string.kanban_parent_none)
                    OutlinedTextField(
                        value = parentDisplay,
                        onValueChange = {},
                        readOnly = true,
                        label = { Text(stringResource(R.string.kanban_parent_task)) },
                        trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = parentExpanded) },
                        modifier = Modifier.menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable).fillMaxWidth(),
                        enabled = !isCreating,
                    )
                    ExposedDropdownMenu(
                        expanded = parentExpanded,
                        onDismissRequest = { onParentExpandedChange(false) },
                    ) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.kanban_parent_none)) },
                            onClick = { onSelectParent(null) },
                        )
                        existingTasks.forEach { task ->
                            DropdownMenuItem(
                                text = { Text(task.title, maxLines = 1) },
                                onClick = { onSelectParent(task.id) },
                            )
                        }
                    }
                }
                Spacer(modifier = Modifier.height(8.dp))
            }

            KanbanModelOverrideEditor(
                override = modelOverride,
                onOverrideChange = onModelOverrideChange,
                modelProviders = modelProviders,
                pinnedModels = pinnedModels,
                enabled = !isCreating,
            )

            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = stringResource(R.string.kanban_workspace_kind),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(modifier = Modifier.height(4.dp))
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .testTag("kanban_workspace_kinds"),
            ) {
                listOf(
                    "scratch" to stringResource(R.string.kanban_workspace_scratch),
                    "worktree" to stringResource(R.string.kanban_workspace_worktree),
                    "dir" to stringResource(R.string.kanban_workspace_dir),
                ).forEach { (kind, label) ->
                    FilterChip(
                        selected = workspaceKind == kind,
                        onClick = { onWorkspaceKindChange(kind) },
                        label = { Text(label) },
                        enabled = !isCreating,
                        modifier = Modifier.testTag("kanban_workspace_kind_$kind"),
                    )
                }
            }

            if (workspaceKind == "worktree" || workspaceKind == "dir") {
                Spacer(modifier = Modifier.height(8.dp))
                OutlinedTextField(
                    value = workspacePath,
                    onValueChange = onWorkspacePathChange,
                    label = { Text(stringResource(R.string.kanban_workspace_path)) },
                    placeholder = {
                        if (!boardDefaultWorkdir.isNullOrBlank()) {
                            Text(boardDefaultWorkdir)
                        } else {
                            Text(stringResource(R.string.kanban_workspace_path_hint))
                        }
                    },
                    modifier = Modifier.fillMaxWidth().testTag("kanban_workspace_path"),
                    singleLine = true,
                    enabled = !isCreating,
                )
            }

            Spacer(modifier = Modifier.height(8.dp))
            OutlinedTextField(
                value = skillsText,
                onValueChange = onSkillsTextChange,
                label = { Text(stringResource(R.string.kanban_skills)) },
                placeholder = { Text(stringResource(R.string.kanban_skills_placeholder)) },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                enabled = !isCreating,
            )
        }
    }
}

@Composable
private fun KanbanEstimateSection(
    estimate: TaskEstimate?,
    isEstimating: Boolean,
    enabled: Boolean,
    onEstimateClick: () -> Unit,
) {
    estimate?.let { est ->
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(vertical = 4.dp),
        ) {
            Text(
                text =
                    stringResource(
                        R.string.kanban_estimated_tokens_label,
                        est.tokens?.toString() ?: stringResource(R.string.common_not_available),
                    ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary,
            )
            if (!est.complexity.isNullOrBlank()) {
                Text(
                    text = stringResource(R.string.kanban_complexity, est.complexity.orEmpty()),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            if (!est.rationale.isNullOrBlank()) {
                Text(
                    text = est.rationale,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
    OutlinedButton(
        onClick = onEstimateClick,
        enabled = enabled,
        modifier = Modifier.fillMaxWidth(),
    ) {
        if (isEstimating) {
            CircularProgressIndicator(modifier = Modifier.size(12.dp), strokeWidth = 1.5.dp)
            Spacer(modifier = Modifier.width(4.dp))
        }
        Text(
            stringResource(
                if (estimate != null) R.string.kanban_reestimate_action else R.string.kanban_estimate_tokens,
            ),
        )
    }
}

private fun buildCreateTaskBody(
    title: String,
    desc: String,
    selectedAssignee: String,
    selectedColumn: String,
    priority: Int,
    goalMode: Boolean,
    parentTaskId: String?,
    modelOverride: KanbanModelOverride,
    workspaceKind: String,
    workspacePath: String,
    skillsText: String,
): CreateTaskBody {
    val skillsList =
        skillsText
            .split(",")
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .takeIf { it.isNotEmpty() }
    val finalWorkspaceKind = if (workspaceKind == "scratch") null else workspaceKind
    val finalWorkspacePath =
        if (finalWorkspaceKind != null && workspacePath.isNotBlank()) workspacePath.trim() else null
    val finalModel = modelOverride.model.trim().ifBlank { null }
    val finalProvider =
        if (finalModel != null && modelOverride.provider.isNotBlank()) modelOverride.provider.trim() else null
    val finalEffort = modelOverride.effort.trim().ifBlank { null }
    return CreateTaskBody(
        title = title.trim(),
        body = desc.trim().ifBlank { null },
        assignee = if (selectedAssignee == PARKED_VALUE) null else selectedAssignee,
        priority = priority,
        goalMode = goalMode,
        parents = parentTaskId?.let { listOf(it) } ?: emptyList(),
        modelOverride = finalModel,
        providerOverride = finalProvider,
        reasoningEffort = finalEffort,
        workspaceKind = finalWorkspaceKind,
        workspacePath = finalWorkspacePath,
        skills = skillsList,
        triage = selectedColumn.equals("triage", ignoreCase = true),
    )
}
