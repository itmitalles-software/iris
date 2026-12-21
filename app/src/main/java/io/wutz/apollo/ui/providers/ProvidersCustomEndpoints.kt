package io.wutz.apollo.ui.providers

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.wutz.apollo.R
import io.wutz.apollo.data.model.CustomEndpoint
import io.wutz.apollo.theme.LocalHermesStatusColors
import io.wutz.apollo.theme.LocalSpacing
import io.wutz.apollo.ui.common.ConfirmDialog
import io.wutz.apollo.ui.common.ExposedDropdownField
import io.wutz.apollo.ui.common.ManageableItemCard
import io.wutz.apollo.ui.common.StatusBadge
import io.wutz.apollo.ui.common.StatusBadgeType
import io.wutz.apollo.ui.common.asString

/** The "Custom endpoints" block of the Providers list (issue #38): header with Add, then one card per endpoint. */
internal fun LazyListScope.customEndpointsSection(
    state: CustomEndpointsUiState,
    onAdd: () -> Unit,
    onRetry: () -> Unit,
    onActivate: (CustomEndpoint) -> Unit,
    onDelete: (CustomEndpoint) -> Unit,
) {
    item(key = "custom-endpoints-header") {
        Row(
            modifier = Modifier.fillMaxWidth().padding(top = LocalSpacing.current.md),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.providers_custom_heading),
                modifier = Modifier.semantics { heading() },
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.SemiBold,
            )
            TextButton(onClick = onAdd) {
                Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                Text(
                    text = stringResource(R.string.providers_custom_add),
                    modifier = Modifier.padding(start = LocalSpacing.current.xs),
                )
            }
        }
    }
    val error = state.errorMessage
    when {
        error != null && state.endpoints.isEmpty() -> {
            item(key = "custom-endpoints-error") {
                Column(verticalArrangement = Arrangement.spacedBy(LocalSpacing.current.xs)) {
                    Text(
                        text = error.asString(),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                    OutlinedButton(onClick = onRetry) { Text(stringResource(R.string.action_retry)) }
                }
            }
        }

        state.endpoints.isEmpty() -> {
            item(key = "custom-endpoints-empty") {
                Text(
                    text =
                        stringResource(
                            if (state.isLoading) R.string.providers_custom_loading else R.string.providers_custom_empty,
                        ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        else -> {
            items(state.endpoints, key = { "custom-endpoint-${it.id}" }) { endpoint ->
                CustomEndpointCard(
                    endpoint = endpoint,
                    busy = state.actingId != null,
                    onActivate = { onActivate(endpoint) },
                    onDelete = { onDelete(endpoint) },
                )
            }
        }
    }
}

@Composable
private fun CustomEndpointCard(
    endpoint: CustomEndpoint,
    busy: Boolean,
    onActivate: () -> Unit,
    onDelete: () -> Unit,
) {
    ManageableItemCard(
        title = endpoint.displayName,
        subtitle = endpoint.baseUrl,
        badges = {
            if (endpoint.isCurrent) {
                StatusBadge(stringResource(R.string.providers_custom_badge_default), StatusBadgeType.SUCCESS)
            }
            StatusBadge(
                text =
                    stringResource(
                        if (endpoint.hasApiKey) {
                            R.string.providers_custom_badge_key_set
                        } else {
                            R.string.providers_custom_badge_no_key
                        },
                    ),
                status = if (endpoint.hasApiKey) StatusBadgeType.INFO else StatusBadgeType.NEUTRAL,
            )
        },
        body = {
            if (endpoint.model.isNotBlank()) {
                Text(
                    text = stringResource(R.string.providers_custom_model_line, endpoint.model),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        },
        actions = {
            TextButton(onClick = onDelete, enabled = !busy) {
                Icon(Icons.Filled.Delete, contentDescription = null, modifier = Modifier.size(18.dp))
                Text(
                    text = stringResource(R.string.action_delete),
                    modifier = Modifier.padding(start = LocalSpacing.current.xs),
                )
            }
            Button(onClick = onActivate, enabled = !busy && !endpoint.isCurrent) {
                Text(stringResource(R.string.providers_custom_action_activate))
            }
        },
    )
}

/** Activate and delete both wait here: activating replaces the server's default provider, deleting is permanent. */
@Composable
internal fun CustomEndpointConfirmDialog(
    state: CustomEndpointsUiState,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val confirm = state.confirm ?: return
    val endpoint = confirm.endpoint
    when (confirm) {
        is CustomEndpointConfirm.Activate -> {
            val currentLabel =
                listOf(state.current.provider, state.current.model)
                    .filter { it.isNotBlank() }
                    .joinToString(" / ")
                    .ifEmpty { stringResource(R.string.providers_custom_current_none) }
            ConfirmDialog(
                title = stringResource(R.string.providers_custom_activate_title, endpoint.displayName),
                message =
                    stringResource(
                        R.string.providers_custom_activate_message,
                        endpoint.model.ifBlank { stringResource(R.string.providers_custom_current_none) },
                        currentLabel,
                    ),
                confirmText = stringResource(R.string.providers_custom_action_activate),
                onConfirm = onConfirm,
                onDismiss = onDismiss,
            )
        }

        is CustomEndpointConfirm.Delete -> {
            ConfirmDialog(
                title = stringResource(R.string.providers_custom_delete_title, endpoint.displayName),
                message =
                    stringResource(
                        if (endpoint.isCurrent) {
                            R.string.providers_custom_delete_message_current
                        } else {
                            R.string.providers_custom_delete_message
                        },
                    ),
                confirmText = stringResource(R.string.action_delete),
                onConfirm = onConfirm,
                onDismiss = onDismiss,
                isDestructive = true,
                icon = Icons.Filled.Delete,
            )
        }
    }
}

/**
 * Add dialog: name, base URL, optional API key, then a required check (validate) before Save.
 *
 * Name, URL and model survive rotation ([rememberSaveable]); the API key deliberately does not: it is held
 * in plain [remember] state, masked on screen, handed to the view model only for one request and never put
 * into saved instance state. After a rotation the key is empty, so the dialog resets the check on first
 * composition and the user has to validate again.
 */
@Composable
internal fun AddCustomEndpointDialog(
    state: CustomEndpointsUiState,
    onValidate: (name: String, baseUrl: String, apiKey: String, model: String) -> Unit,
    onSave: (name: String, baseUrl: String, apiKey: String, model: String) -> Unit,
    onResetValidation: () -> Unit,
    onDismiss: () -> Unit,
) {
    val spacing = LocalSpacing.current
    var name by rememberSaveable { mutableStateOf("") }
    var baseUrl by rememberSaveable { mutableStateOf("") }
    var model by rememberSaveable { mutableStateOf("") }
    var apiKey by remember { mutableStateOf("") }
    var keyVisible by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) { onResetValidation() }

    val validation = state.validation
    val discovered = (validation as? EndpointValidationState.Done)?.result?.models.orEmpty()
    LaunchedEffect(discovered) {
        if (discovered.isNotEmpty() && model !in discovered) model = discovered.first()
    }

    val validated =
        validation is EndpointValidationState.Done && validation.probedBaseUrl == baseUrl.trim()
    val busy = state.saving || validation is EndpointValidationState.Running
    // The server overwrites the endpoint whose name slugs to the same id, so a taken name cannot be saved.
    val taken = remember(name, state.endpoints) { state.endpoints.firstOrNull { it.hasSameNameAs(name) } }
    val canSave = validated && !state.saving && name.isNotBlank() && model.isNotBlank() && taken == null

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.providers_custom_add_title)) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(spacing.sm),
            ) {
                Text(
                    text = stringResource(R.string.providers_custom_add_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text(stringResource(R.string.providers_custom_field_name)) },
                    singleLine = true,
                    enabled = !state.saving,
                    isError = taken != null,
                    supportingText =
                        taken?.let { { Text(stringResource(R.string.providers_custom_name_taken, it.displayName)) } },
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = baseUrl,
                    onValueChange = {
                        baseUrl = it
                        onResetValidation()
                    },
                    label = { Text(stringResource(R.string.providers_custom_field_url)) },
                    placeholder = { Text(stringResource(R.string.providers_custom_field_url_placeholder)) },
                    singleLine = true,
                    enabled = !state.saving,
                    keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Uri),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = apiKey,
                    onValueChange = {
                        apiKey = it
                        onResetValidation()
                    },
                    label = { Text(stringResource(R.string.providers_custom_field_key)) },
                    singleLine = true,
                    enabled = !state.saving,
                    visualTransformation =
                        if (keyVisible) VisualTransformation.None else PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Password),
                    trailingIcon = {
                        IconButton(onClick = { keyVisible = !keyVisible }) {
                            Icon(
                                imageVector = if (keyVisible) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                                contentDescription =
                                    stringResource(
                                        if (keyVisible) {
                                            R.string.providers_custom_key_hide
                                        } else {
                                            R.string.providers_custom_key_show
                                        },
                                    ),
                            )
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedButton(
                    onClick = { onValidate(name, baseUrl, apiKey, model) },
                    enabled = baseUrl.isNotBlank() && !busy,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(stringResource(R.string.providers_custom_action_validate))
                }
                ValidationStatus(validation)
                if (discovered.isNotEmpty()) {
                    ExposedDropdownField(
                        label = stringResource(R.string.providers_custom_field_model),
                        options = discovered,
                        selectedValue = model,
                        onOptionSelected = { model = it },
                        enabled = !state.saving,
                    )
                } else {
                    OutlinedTextField(
                        value = model,
                        onValueChange = { model = it },
                        label = { Text(stringResource(R.string.providers_custom_field_model)) },
                        singleLine = true,
                        enabled = !state.saving,
                        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                state.saveError?.let {
                    Text(
                        text = it.asString(),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        },
        confirmButton = {
            Button(onClick = { onSave(name, baseUrl, apiKey, model) }, enabled = canSave) {
                if (state.saving) {
                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                } else {
                    Text(stringResource(R.string.action_save))
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !state.saving) {
                Text(stringResource(R.string.action_cancel))
            }
        },
    )
}

@Composable
private fun ValidationStatus(validation: EndpointValidationState) {
    val statusColors = LocalHermesStatusColors.current
    val spacing = LocalSpacing.current
    when (validation) {
        EndpointValidationState.Idle -> {
            Text(
                text = stringResource(R.string.providers_custom_validate_required),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        EndpointValidationState.Running -> {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(spacing.sm),
            ) {
                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                Text(
                    text = stringResource(R.string.providers_custom_validate_running),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }

        is EndpointValidationState.Done -> {
            val result = validation.result
            if (result.ok) {
                StatusLine(
                    icon = Icons.Filled.CheckCircle,
                    tint = statusColors.success,
                    text = stringResource(R.string.providers_custom_validate_ok, result.models.size),
                )
            } else {
                StatusLine(
                    icon = Icons.Filled.Warning,
                    tint = statusColors.warning,
                    text =
                        stringResource(
                            R.string.providers_custom_validate_warning,
                            result.message.ifBlank { stringResource(R.string.providers_custom_validate_no_detail) },
                        ),
                )
            }
        }

        is EndpointValidationState.Failed -> {
            StatusLine(
                icon = Icons.Filled.Warning,
                tint = MaterialTheme.colorScheme.error,
                text = stringResource(R.string.providers_custom_validate_failed, validation.message.asString()),
            )
        }
    }
}

@Composable
private fun StatusLine(
    icon: ImageVector,
    tint: Color,
    text: String,
) {
    Row(
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(LocalSpacing.current.sm),
    ) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(18.dp))
        Text(text = text, style = MaterialTheme.typography.bodySmall)
    }
}
