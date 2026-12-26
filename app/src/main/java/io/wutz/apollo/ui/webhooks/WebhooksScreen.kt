package io.wutz.apollo.ui.webhooks

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import io.wutz.apollo.R
import io.wutz.apollo.data.local.AuthManager
import io.wutz.apollo.data.model.WebhookSubscription
import io.wutz.apollo.theme.flatCardBorder
import io.wutz.apollo.ui.common.Button
import io.wutz.apollo.ui.common.DetailDialog
import io.wutz.apollo.ui.common.EmptyState
import io.wutz.apollo.ui.common.ErrorState
import io.wutz.apollo.ui.common.HermesScaffold
import io.wutz.apollo.ui.common.NavIcon
import io.wutz.apollo.ui.common.SearchBar
import io.wutz.apollo.ui.common.SkeletonListState
import io.wutz.apollo.ui.common.StatusBadge
import io.wutz.apollo.ui.common.StatusBadgeType
import io.wutz.apollo.ui.common.TextButton
import io.wutz.apollo.ui.common.ToastEffect
import io.wutz.apollo.ui.common.asString
import io.wutz.apollo.ui.common.clearOnScopeChange
import io.wutz.apollo.ui.common.listContentPadding
import io.wutz.apollo.ui.common.listItemSpacing
import io.wutz.apollo.ui.common.toDetailRows
import io.wutz.apollo.ui.keys.sensitivePlainClip
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WebhooksScreen(
    modifier: Modifier = Modifier,
    onOpenDrawer: (() -> Unit)? = null,
    viewModel: WebhooksViewModel = viewModel { WebhooksViewModel() },
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val dataScope by AuthManager.dataScopeFlow.collectAsStateWithLifecycle()

    var query by remember { mutableStateOf("") }
    var detailSubName by rememberSaveable { mutableStateOf<String?>(null) }
    val showDetail = detailSubName?.let { name -> state.subscriptions.firstOrNull { it.name == name } }

    val filteredSubscriptions =
        remember(query, state.subscriptions) {
            state.subscriptions.filter { sub ->
                sub.name.contains(query, ignoreCase = true) ||
                    sub.description?.contains(query, ignoreCase = true) == true ||
                    (sub.events?.any { it.contains(query, ignoreCase = true) } == true)
            }
        }

    LaunchedEffect(dataScope) {
        viewModel.clearOnScopeChange(dataScope, clear = viewModel::clearScopeOwnedState)
        viewModel.loadWebhooks()
    }

    ToastEffect(toastMessage = state.toastMessage, onClearToast = viewModel::clearToast)

    // ── Delete Confirmation Dialog ──
    state.deleteTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { viewModel.dismissDeleteDialog() },
            title = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Filled.Delete,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(20.dp),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(stringResource(R.string.webhooks_dialog_delete_title))
                }
            },
            text = {
                Text(stringResource(R.string.webhooks_dialog_delete_message, target.name))
            },
            confirmButton = {
                Button(
                    onClick = { viewModel.confirmDeleteSubscription() },
                    enabled = !state.isDeleting,
                    colors =
                        ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.error,
                        ),
                ) {
                    if (state.isDeleting) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.onError,
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                    }
                    Text(stringResource(R.string.webhooks_action_delete))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { viewModel.dismissDeleteDialog() },
                    enabled = !state.isDeleting,
                ) {
                    Text(stringResource(R.string.action_cancel))
                }
            },
        )
    }

    // ── Create Subscription Dialog ──
    if (state.showCreateDialog) {
        AlertDialog(
            onDismissRequest = { viewModel.dismissCreateDialog() },
            title = { Text(stringResource(R.string.webhooks_dialog_create_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    OutlinedTextField(
                        value = state.createFormName,
                        onValueChange = viewModel::updateCreateFormName,
                        label = { Text(stringResource(R.string.webhooks_field_name)) },
                        placeholder = { Text(stringResource(R.string.webhooks_hint_name)) },
                        singleLine = true,
                        isError = state.createFormError != null,
                        modifier = Modifier.fillMaxWidth(),
                    )

                    OutlinedTextField(
                        value = state.createFormDescription,
                        onValueChange = viewModel::updateCreateFormDescription,
                        label = { Text(stringResource(R.string.webhooks_field_description)) },
                        placeholder = { Text(stringResource(R.string.webhooks_placeholder)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )

                    OutlinedTextField(
                        value = state.createFormEvents,
                        onValueChange = viewModel::updateCreateFormEvents,
                        label = { Text(stringResource(R.string.webhooks_field_events)) },
                        placeholder = { Text(stringResource(R.string.webhooks_hint_events)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )

                    OutlinedTextField(
                        value = state.createFormDeliver,
                        onValueChange = viewModel::updateCreateFormDeliver,
                        label = { Text(stringResource(R.string.webhooks_field_deliver)) },
                        placeholder = { Text(stringResource(R.string.webhooks_hint_deliver)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )

                    OutlinedTextField(
                        value = state.createFormSecret,
                        onValueChange = viewModel::updateCreateFormSecret,
                        label = { Text(stringResource(R.string.webhooks_field_secret)) },
                        placeholder = { Text(stringResource(R.string.webhooks_hint_secret)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )

                    state.createFormError?.let { error ->
                        Text(
                            text = error.asString(),
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = { viewModel.createSubscription() },
                    enabled = !state.isActionRunning,
                ) {
                    if (state.isActionRunning) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                    }
                    Text(stringResource(R.string.webhooks_action_create))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { viewModel.dismissCreateDialog() },
                    enabled = !state.isActionRunning,
                ) {
                    Text(stringResource(R.string.action_cancel))
                }
            },
        )
    }

    // ── Generated secret, returned by the server only once ──
    state.createdSecret?.let { created ->
        CreatedSecretDialog(created = created, onDismiss = viewModel::dismissCreatedSecret)
    }

    HermesScaffold(
        title = { Text(stringResource(R.string.screen_webhooks)) },
        navigationIcon = onOpenDrawer?.let { NavIcon.Menu(it) },
        isRefreshing = state.isLoading,
        onRefresh = { viewModel.loadWebhooks(forceRefresh = true) },
        actions = {
            IconButton(onClick = { viewModel.showCreateDialog() }) {
                Icon(
                    imageVector = Icons.Filled.Add,
                    contentDescription = stringResource(R.string.webhooks_action_add),
                )
            }
        },
    ) { paddingValues ->
        when {
            state.isLoading && state.baseUrl == null -> {
                SkeletonListState(modifier = Modifier.padding(paddingValues))
            }

            state.errorMessage != null && state.baseUrl == null -> {
                ErrorState(
                    message = state.errorMessage?.asString() ?: "",
                    onRetry = { viewModel.loadWebhooks() },
                    modifier = Modifier.padding(paddingValues),
                )
            }

            else -> {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = listContentPadding,
                    verticalArrangement = listItemSpacing,
                ) {
                    // Global Status Switch
                    item {
                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            colors =
                                CardDefaults.cardColors(
                                    containerColor =
                                        if (state.enabled) {
                                            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.15f)
                                        } else {
                                            MaterialTheme.colorScheme.surfaceVariant
                                        },
                                ),
                        ) {
                            Row(
                                modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .toggleable(
                                            value = state.enabled,
                                            role = Role.Switch,
                                            onValueChange = { viewModel.toggleWebhooks(it) },
                                        ).padding(16.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = stringResource(R.string.webhooks_sec_status),
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.Bold,
                                    )
                                    state.baseUrl?.let {
                                        Text(
                                            text = stringResource(R.string.webhooks_receiver_url, it),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                                Spacer(modifier = Modifier.width(12.dp))
                                Switch(
                                    checked = state.enabled,
                                    onCheckedChange = null,
                                )
                            }
                        }
                    }

                    // Subscriptions header
                    item {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = stringResource(R.string.webhooks_sec_subscriptions),
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                            )
                            Text(
                                text = "(${state.subscriptions.size})",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }

                    item {
                        SearchBar(
                            query = query,
                            onQueryChange = { query = it },
                            placeholder = stringResource(R.string.webhooks_search_placeholder),
                        )
                    }

                    if (filteredSubscriptions.isEmpty()) {
                        item {
                            EmptyState(
                                title =
                                    if (state.subscriptions.isEmpty()) {
                                        stringResource(R.string.webhooks_empty_title)
                                    } else {
                                        stringResource(R.string.webhooks_no_matching)
                                    },
                                subtitle =
                                    if (state.subscriptions.isEmpty()) {
                                        stringResource(R.string.webhooks_empty_desc)
                                    } else {
                                        stringResource(R.string.webhooks_no_matching_desc)
                                    },
                                actionLabel =
                                    if (state.subscriptions.isEmpty()) {
                                        stringResource(R.string.webhooks_action_add)
                                    } else {
                                        null
                                    },
                                onAction =
                                    if (state.subscriptions.isEmpty()) {
                                        { viewModel.showCreateDialog() }
                                    } else {
                                        null
                                    },
                            )
                        }
                    } else {
                        items(filteredSubscriptions, key = { it.name }) { sub ->
                            SubscriptionCard(
                                sub = sub,
                                isToggling = state.togglingName == sub.name,
                                onToggle = { enabled -> viewModel.toggleSubscription(sub.name, enabled) },
                                onDelete = { viewModel.promptDeleteSubscription(sub) },
                                onClick = { detailSubName = sub.name },
                            )
                        }
                    }
                }
            }
        }
    }

    showDetail?.let { sub ->
        DetailDialog(
            title = sub.name,
            rows = sub.toDetailRows(),
            onDismiss = { detailSubName = null },
        )
    }
}

/** Closes only through its button: a stray tap outside would lose the secret for good. */
@Composable
private fun CreatedSecretDialog(
    created: CreatedWebhookSecret,
    onDismiss: () -> Unit,
) {
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    var copied by remember(created) { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false),
        title = { Text(stringResource(R.string.webhooks_dialog_secret_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(R.string.webhooks_dialog_secret_message, created.webhookName))
                Text(
                    text = created.secret,
                    style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
        },
        confirmButton = {
            Button(onClick = onDismiss) { Text(stringResource(R.string.action_done)) }
        },
        dismissButton = {
            TextButton(
                onClick = {
                    scope.launch {
                        clipboard.setClipEntry(ClipEntry(sensitivePlainClip(created.secret)))
                        copied = true
                    }
                },
            ) {
                Text(
                    stringResource(if (copied) R.string.profiles_action_copied else R.string.profiles_action_copy),
                )
            }
        },
    )
}

@Composable
private fun SubscriptionCard(
    sub: WebhookSubscription,
    isToggling: Boolean,
    onToggle: (Boolean) -> Unit,
    onDelete: () -> Unit,
    onClick: () -> Unit,
) {
    val isEnabled = sub.enabled ?: true

    Card(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick),
        colors =
            CardDefaults.cardColors(
                containerColor =
                    if (isEnabled) {
                        MaterialTheme.colorScheme.surface
                    } else {
                        MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f)
                    },
            ),
        border = if (isEnabled) flatCardBorder(MaterialTheme.colorScheme.surface) else null,
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            // Header row: Name + Toggle + Delete
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f),
                ) {
                    Text(
                        text = sub.name.replaceFirstChar { it.uppercase() },
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color =
                            if (isEnabled) {
                                MaterialTheme.colorScheme.onSurface
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (sub.secret_set == true) {
                        Spacer(modifier = Modifier.width(6.dp))
                        Icon(
                            imageVector = Icons.Filled.Lock,
                            contentDescription = stringResource(R.string.webhooks_secret_configured),
                            modifier = Modifier.size(14.dp),
                            tint = MaterialTheme.colorScheme.primary,
                        )
                    }
                    // Delivery target badge
                    sub.deliver?.let { deliver ->
                        if (deliver.isNotBlank() && deliver != "log") {
                            Spacer(modifier = Modifier.width(6.dp))
                            StatusBadge(
                                text = deliver,
                                status = StatusBadgeType.INFO,
                            )
                        }
                    }
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (isToggling) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                        )
                    } else {
                        Switch(
                            checked = isEnabled,
                            onCheckedChange = onToggle,
                            modifier = Modifier.semantics { contentDescription = sub.name },
                        )
                    }
                    Spacer(modifier = Modifier.width(4.dp))
                    IconButton(
                        onClick = onDelete,
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Delete,
                            contentDescription = stringResource(R.string.webhooks_delete_subscription),
                            modifier = Modifier.size(18.dp),
                            tint = MaterialTheme.colorScheme.error.copy(alpha = 0.7f),
                        )
                    }
                }
            }

            // Description
            sub.description?.let { desc ->
                if (desc.isNotBlank()) {
                    Text(
                        text = desc,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            // Event chips
            sub.events?.let { events ->
                if (events.isNotEmpty()) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        events.forEach { event ->
                            SuggestionChip(
                                onClick = {},
                                label = {
                                    Text(
                                        text = event,
                                        style = MaterialTheme.typography.labelSmall,
                                    )
                                },
                            )
                        }
                    }
                }
            }

            // URL
            Text(
                text = sub.url,
                style =
                    MaterialTheme.typography.bodySmall.copy(
                        fontFamily = FontFamily.Monospace,
                    ),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
