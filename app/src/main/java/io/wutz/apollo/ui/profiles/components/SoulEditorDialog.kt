package io.wutz.apollo.ui.profiles.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.wutz.apollo.R
import io.wutz.apollo.ui.common.ConfirmDialog
import io.wutz.apollo.ui.common.TextButton
import io.wutz.apollo.ui.common.rememberEditorTextFieldState

/**
 * SOUL.md editor. It stays open until the save succeeded, so a failed save keeps the text, and asks before
 * closing discards changes.
 */
@Composable
internal fun SoulEditorDialog(
    profileName: String,
    isLoading: Boolean,
    initialContent: String?,
    isSaving: Boolean,
    onSave: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val textFieldState = rememberEditorTextFieldState(initialContent.orEmpty())
    var showDiscardConfirm by rememberSaveable { mutableStateOf(false) }
    val requestDismiss: () -> Unit = {
        if (textFieldState.text.toString() != initialContent.orEmpty()) {
            showDiscardConfirm = true
        } else {
            onDismiss()
        }
    }

    AlertDialog(
        onDismissRequest = requestDismiss,
        title = { Text(stringResource(R.string.profiles_title_edit_soul, profileName)) },
        text = {
            if (isLoading) {
                Box(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .height(100.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator()
                }
            } else {
                OutlinedTextField(
                    state = textFieldState,
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !isSaving,
                    label = { Text(stringResource(R.string.profiles_soul_field_label)) },
                    lineLimits = TextFieldLineLimits.MultiLine(maxHeightInLines = 10),
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onSave(textFieldState.text.toString()) },
                enabled = !isLoading && !isSaving && initialContent != null,
            ) {
                if (isSaving) {
                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                } else {
                    Text(stringResource(R.string.action_ok))
                }
            }
        },
        dismissButton = {
            TextButton(onClick = requestDismiss) {
                Text(stringResource(R.string.action_cancel))
            }
        },
    )

    if (showDiscardConfirm) {
        ConfirmDialog(
            title = stringResource(R.string.skills_discard_title),
            message = stringResource(R.string.skills_discard_message),
            confirmText = stringResource(R.string.action_discard),
            isDestructive = true,
            onConfirm = {
                showDiscardConfirm = false
                onDismiss()
            },
            onDismiss = { showDiscardConfirm = false },
        )
    }
}
