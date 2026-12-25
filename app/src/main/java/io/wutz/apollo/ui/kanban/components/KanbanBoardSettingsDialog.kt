package io.wutz.apollo.ui.kanban.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenu
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.wutz.apollo.R
import io.wutz.apollo.data.model.KanbanBoard
import io.wutz.apollo.data.model.KanbanProject
import io.wutz.apollo.data.model.RenameBoardBody
import io.wutz.apollo.ui.common.Button
import io.wutz.apollo.ui.common.TextButton

/** The server leaves a field that is null (not sent) unchanged and clears it on an empty string. */
internal fun boardSettingsBody(
    name: String,
    description: String,
    defaultWorkdir: String,
    projectId: String?,
): RenameBoardBody =
    RenameBoardBody(
        name = name.trim().ifBlank { null },
        description = description.trim(),
        defaultWorkdir = defaultWorkdir.trim(),
        projectId = projectId.orEmpty(),
    )

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun KanbanBoardSettingsDialog(
    board: KanbanBoard,
    projects: List<KanbanProject>,
    onSave: (RenameBoardBody) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var name by rememberSaveable(board.id) { mutableStateOf(board.name ?: "") }
    var description by rememberSaveable(board.id) { mutableStateOf(board.description ?: "") }
    var defaultWorkdir by rememberSaveable(board.id) { mutableStateOf(board.defaultWorkdir ?: "") }
    var selectedProjectId by rememberSaveable(board.id) { mutableStateOf(board.projectId) }

    var projectExpanded by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = modifier,
        title = { Text(stringResource(R.string.kanban_board_settings)) },
        text = {
            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text(stringResource(R.string.kanban_board_name)) },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                )

                OutlinedTextField(
                    value = description,
                    onValueChange = { description = it },
                    label = { Text(stringResource(R.string.kanban_description)) },
                    modifier = Modifier.fillMaxWidth(),
                    minLines = 2,
                )

                // Project Selector
                ExposedDropdownMenuBox(
                    expanded = projectExpanded,
                    onExpandedChange = { projectExpanded = it },
                ) {
                    val displayProject =
                        projects.find { it.id == selectedProjectId }?.name
                            ?: stringResource(R.string.kanban_no_project)

                    OutlinedTextField(
                        value = displayProject,
                        onValueChange = {},
                        readOnly = true,
                        label = { Text(stringResource(R.string.kanban_project)) },
                        trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = projectExpanded) },
                        modifier =
                            Modifier
                                .menuAnchor(
                                    ExposedDropdownMenuAnchorType.PrimaryNotEditable,
                                ).fillMaxWidth(),
                    )
                    ExposedDropdownMenu(
                        expanded = projectExpanded,
                        onDismissRequest = { projectExpanded = false },
                    ) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.kanban_no_project)) },
                            onClick = {
                                selectedProjectId = null
                                projectExpanded = false
                            },
                        )
                        projects.forEach { proj ->
                            DropdownMenuItem(
                                text = { Text(proj.name) },
                                onClick = {
                                    selectedProjectId = proj.id
                                    projectExpanded = false
                                },
                            )
                        }
                    }
                }

                OutlinedTextField(
                    value = defaultWorkdir,
                    onValueChange = { defaultWorkdir = it },
                    label = { Text(stringResource(R.string.kanban_default_workdir)) },
                    placeholder = { Text(stringResource(R.string.kanban_workdir_example)) },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    onSave(
                        boardSettingsBody(
                            name = name,
                            description = description,
                            defaultWorkdir = defaultWorkdir,
                            projectId = selectedProjectId,
                        ),
                    )
                    onDismiss()
                },
                enabled = name.isNotBlank(),
            ) {
                Text(stringResource(R.string.action_save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.action_cancel))
            }
        },
    )
}
