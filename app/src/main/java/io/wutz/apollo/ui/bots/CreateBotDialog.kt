package io.wutz.apollo.ui.bots

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.wutz.apollo.R
import io.wutz.apollo.ui.common.Button
import io.wutz.apollo.ui.common.TextButton

@Composable
fun CreateBotDialog(
    onDismiss: () -> Unit,
    onCreate: (name: String, title: String, description: String, shape: String, color: String) -> Unit,
) {
    var name by rememberSaveable { mutableStateOf("") }
    var title by rememberSaveable { mutableStateOf("") }
    var description by rememberSaveable { mutableStateOf("") }
    var selectedShape by rememberSaveable { mutableStateOf(BotFormDefaults.AVAILABLE_SHAPES[0]) }
    var selectedColor by rememberSaveable { mutableStateOf(BotFormDefaults.PALETTE_COLORS[0]) }

    val isValid = BotFormDefaults.isValidBotName(name)

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = stringResource(R.string.bots_create_title),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
            )
        },
        text = {
            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState()),
            ) {
                BotFormAvatarPreview(
                    name = name.ifBlank { "bot" },
                    shape = selectedShape,
                    color = selectedColor,
                    verticalPadding = 8.dp,
                )

                OutlinedTextField(
                    value = name,
                    onValueChange = { name = BotFormDefaults.sanitizeBotName(it) },
                    label = { Text(stringResource(R.string.bots_create_name_label)) },
                    placeholder = { Text(stringResource(R.string.bots_create_name_placeholder)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )

                Spacer(modifier = Modifier.height(8.dp))

                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    label = { Text(stringResource(R.string.bots_create_title_label)) },
                    placeholder = { Text(stringResource(R.string.bots_create_title_placeholder)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )

                Spacer(modifier = Modifier.height(8.dp))

                OutlinedTextField(
                    value = description,
                    onValueChange = { description = it },
                    label = { Text(stringResource(R.string.bots_create_desc_label)) },
                    placeholder = { Text(stringResource(R.string.bots_create_desc_placeholder)) },
                    maxLines = 3,
                    modifier = Modifier.fillMaxWidth(),
                )

                Spacer(modifier = Modifier.height(12.dp))

                BotFormAvatarPickers(
                    selectedShape = selectedShape,
                    onShapeSelected = { selectedShape = it },
                    selectedColor = selectedColor,
                    onColorSelected = { selectedColor = it },
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    if (isValid) {
                        onCreate(name.trim(), title.trim(), description.trim(), selectedShape, selectedColor)
                    }
                },
                enabled = isValid,
            ) {
                Text(stringResource(R.string.bots_create_button))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.action_cancel))
            }
        },
    )
}
