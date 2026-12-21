package io.wutz.apollo.ui.connectors

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import io.wutz.apollo.R
import io.wutz.apollo.data.model.ConnectorAccount
import io.wutz.apollo.theme.LocalSpacing
import io.wutz.apollo.util.ConnectorAlias

/** Renames one connector account. The alias is required: the gateway cannot clear it, only replace it. */
@Composable
internal fun RenameAccountDialog(
    account: ConnectorAccount,
    onConfirm: (alias: String) -> Unit,
    onDismiss: () -> Unit,
) {
    var text by rememberSaveable(account.connectionId) { mutableStateOf(account.alias.orEmpty()) }
    val alias = ConnectorAlias.normalize(text)
    val canSave = ConnectorAlias.isValid(alias) && alias != account.alias
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.account_connectors_rename_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(LocalSpacing.current.sm)) {
                Text(account.label, style = MaterialTheme.typography.bodyMedium)
                AliasField(
                    value = text,
                    onValueChange = { text = it },
                    label = stringResource(R.string.account_connectors_alias_label),
                    onDone = { if (canSave) onConfirm(alias) },
                )
            }
        },
        confirmButton = {
            Button(onClick = { onConfirm(alias) }, enabled = canSave) {
                Text(stringResource(R.string.action_save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_cancel)) }
        },
    )
}

/**
 * Asks for the optional name of the account that the connect flow is about to authorize. Only offered when
 * the gateway is known to accept it (see [AccountConnectorsState.aliasOnConnectAvailable]).
 */
@Composable
internal fun ConnectWithAliasDialog(
    connectorName: String,
    reconnect: Boolean,
    onConfirm: (alias: String?) -> Unit,
    onDismiss: () -> Unit,
) {
    var text by rememberSaveable(connectorName) { mutableStateOf("") }
    val alias = ConnectorAlias.normalize(text)
    val canConnect = alias.isEmpty() || ConnectorAlias.isValid(alias)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.account_connectors_connect_dialog_title, connectorName)) },
        text = {
            AliasField(
                value = text,
                onValueChange = { text = it },
                label = stringResource(R.string.account_connectors_alias_label_optional),
                onDone = { if (canConnect) onConfirm(alias.ifEmpty { null }) },
            )
        },
        confirmButton = {
            Button(onClick = { onConfirm(alias.ifEmpty { null }) }, enabled = canConnect) {
                Text(
                    stringResource(
                        if (reconnect) R.string.account_connectors_reconnect else R.string.account_connectors_connect,
                    ),
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_cancel)) }
        },
    )
}

@Composable
private fun AliasField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    onDone: () -> Unit,
) {
    val alias = ConnectorAlias.normalize(value)
    val invalid = alias.isNotEmpty() && !ConnectorAlias.isValid(alias)
    OutlinedTextField(
        value = value,
        onValueChange = { onValueChange(it.lowercase()) },
        label = { Text(label) },
        singleLine = true,
        isError = invalid,
        supportingText = {
            Text(
                stringResource(
                    if (invalid) R.string.account_connectors_alias_invalid else R.string.account_connectors_alias_hint,
                ),
            )
        },
        keyboardOptions =
            KeyboardOptions(
                capitalization = KeyboardCapitalization.None,
                autoCorrectEnabled = false,
                imeAction = ImeAction.Done,
            ),
        keyboardActions = KeyboardActions(onDone = { onDone() }),
        modifier = Modifier.fillMaxWidth(),
    )
}
