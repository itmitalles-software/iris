package io.wutz.apollo.ui.pairing

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import io.wutz.apollo.R
import io.wutz.apollo.data.local.AuthManager
import io.wutz.apollo.data.model.PairingItem
import io.wutz.apollo.ui.common.Button
import io.wutz.apollo.ui.common.ConfirmDialog
import io.wutz.apollo.ui.common.EmptyState
import io.wutz.apollo.ui.common.ErrorState
import io.wutz.apollo.ui.common.HermesScaffold
import io.wutz.apollo.ui.common.NavIcon
import io.wutz.apollo.ui.common.OutlinedButton
import io.wutz.apollo.ui.common.SkeletonListState
import io.wutz.apollo.ui.common.ToastEffect
import io.wutz.apollo.ui.common.asString
import io.wutz.apollo.ui.common.clearOnScopeChange
import io.wutz.apollo.ui.common.listContentPadding
import io.wutz.apollo.ui.common.listItemSpacing

@Composable
fun PairingScreen(
    modifier: Modifier = Modifier,
    onOpenDrawer: (() -> Unit)? = null,
    viewModel: PairingViewModel = viewModel { PairingViewModel() },
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val dataScope by AuthManager.dataScopeFlow.collectAsStateWithLifecycle()
    var confirmClearPending by rememberSaveable { mutableStateOf(false) }
    var revokeTarget by remember { mutableStateOf<PairingItem?>(null) }

    LaunchedEffect(dataScope) {
        viewModel.clearOnScopeChange(dataScope, clear = viewModel::clearScopeOwnedState)
        viewModel.loadPairing()
    }

    ToastEffect(toastMessage = state.toastMessage, onClearToast = viewModel::clearToast)

    HermesScaffold(
        title = { Text(stringResource(R.string.screen_pairing)) },
        navigationIcon = onOpenDrawer?.let { NavIcon.Menu(it) },
        isRefreshing = state.isLoading,
        onRefresh = { viewModel.loadPairing(forceRefresh = true) },
        modifier = modifier,
    ) { paddingValues ->
        val pairing = state.pairing
        when {
            state.isLoading && pairing == null -> {
                SkeletonListState(modifier = Modifier.padding(paddingValues))
            }

            state.errorMessage != null && pairing == null -> {
                ErrorState(
                    message = state.errorMessage?.asString() ?: "",
                    onRetry = { viewModel.loadPairing() },
                    modifier = Modifier.padding(paddingValues),
                )
            }

            pairing == null ||
                (pairing.pending.isEmpty() && pairing.approved.isEmpty()) -> {
                EmptyState(
                    title = stringResource(R.string.pairing_empty_title),
                    subtitle = stringResource(R.string.pairing_empty_desc),
                    modifier = Modifier.padding(paddingValues),
                )
            }

            else -> {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = listContentPadding,
                    verticalArrangement = listItemSpacing,
                ) {
                    if (pairing.pending.isNotEmpty()) {
                        item(key = "pending_header") {
                            PendingHeader(
                                isClearing = state.actionKey == "clear",
                                onClearAll = { confirmClearPending = true },
                            )
                        }

                        items(pairing.pending, key = { it.key() }) { item ->
                            PendingCard(
                                item = item,
                                isActing = state.actionKey == "approve:${item.requestId}",
                                onApprove = {
                                    item.requestId?.let { viewModel.approvePairing(item.platform, it) }
                                },
                            )
                        }
                    }

                    item(key = "approved_header") {
                        SectionHeader(text = stringResource(R.string.pairing_sec_approved))
                    }

                    if (pairing.approved.isEmpty()) {
                        item(key = "approved_empty") {
                            Card(
                                modifier = Modifier.fillMaxWidth(),
                                shape = MaterialTheme.shapes.small,
                            ) {
                                Box(
                                    modifier = Modifier.fillMaxWidth().padding(24.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        text = stringResource(R.string.pairing_empty_approved),
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    } else {
                        items(pairing.approved, key = { it.key() }) { item ->
                            ApprovedCard(
                                item = item,
                                isActing = state.actionKey == "revoke:${item.platform}:${item.userId}",
                                onRevoke = { if (item.userId != null) revokeTarget = item },
                            )
                        }
                    }
                }
            }
        }
    }

    if (confirmClearPending) {
        ConfirmDialog(
            title = stringResource(R.string.pairing_confirm_clear_title),
            message = stringResource(R.string.pairing_confirm_clear_msg),
            confirmText = stringResource(R.string.pairing_action_clear_all),
            isDestructive = true,
            onConfirm = {
                confirmClearPending = false
                viewModel.clearPending()
            },
            onDismiss = { confirmClearPending = false },
        )
    }

    revokeTarget?.let { item ->
        val userId = item.userId ?: return@let
        ConfirmDialog(
            title = stringResource(R.string.pairing_confirm_revoke_title),
            message =
                stringResource(
                    R.string.pairing_confirm_revoke_msg,
                    item.userName?.takeIf { it.isNotBlank() } ?: userId,
                    item.platform,
                ),
            confirmText = stringResource(R.string.pairing_action_revoke),
            isDestructive = true,
            onConfirm = {
                revokeTarget = null
                viewModel.revokePairing(item.platform, userId)
            },
            onDismiss = { revokeTarget = null },
        )
    }
}

@Composable
private fun SectionHeader(text: String) {
    Text(
        text = text,
        modifier = Modifier.semantics { heading() },
        style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.Bold,
    )
}

@Composable
private fun PendingHeader(
    isClearing: Boolean,
    onClearAll: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SectionHeader(text = stringResource(R.string.pairing_sec_pending))
        OutlinedButton(
            onClick = onClearAll,
            enabled = !isClearing,
            colors =
                ButtonDefaults.outlinedButtonColors(
                    contentColor = MaterialTheme.colorScheme.error,
                ),
        ) {
            if (isClearing) {
                CircularProgressIndicator(
                    modifier = Modifier.size(14.dp),
                    strokeWidth = 2.dp,
                )
                Spacer(modifier = Modifier.width(4.dp))
            }
            Text(
                text = stringResource(R.string.pairing_action_clear_all),
                style = MaterialTheme.typography.labelSmall,
            )
        }
    }
}

@Composable
private fun PendingCard(
    item: PairingItem,
    isActing: Boolean,
    onApprove: () -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.small,
        colors =
            CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.2f),
            ),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = item.platform.uppercase(),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                item.userName?.takeIf { it.isNotBlank() }?.let { name ->
                    Text(
                        text = name,
                        style = MaterialTheme.typography.bodyMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Text(
                    text = item.userId ?: stringResource(R.string.pairing_label_unknown_user),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                item.ageMinutes?.let { age ->
                    Text(
                        text = formatAge(age),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Spacer(modifier = Modifier.width(12.dp))
            Button(
                onClick = onApprove,
                enabled = !isActing,
            ) {
                if (isActing) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(14.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onPrimary,
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                }
                Text(
                    text = stringResource(R.string.pairing_action_approve),
                    style = MaterialTheme.typography.labelSmall,
                )
            }
        }
    }
}

@Composable
private fun ApprovedCard(
    item: PairingItem,
    isActing: Boolean,
    onRevoke: () -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.small,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = item.platform.uppercase(),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                item.userName?.takeIf { it.isNotBlank() }?.let { name ->
                    Text(
                        text = name,
                        style = MaterialTheme.typography.bodyMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Text(
                    text = item.userId ?: stringResource(R.string.pairing_label_unknown_user),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(modifier = Modifier.width(12.dp))
            OutlinedButton(
                onClick = onRevoke,
                enabled = !isActing,
                colors =
                    ButtonDefaults.outlinedButtonColors(
                        contentColor = MaterialTheme.colorScheme.error,
                    ),
            ) {
                if (isActing) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(14.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.error,
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                }
                Text(
                    text = stringResource(R.string.pairing_action_revoke),
                    style = MaterialTheme.typography.labelSmall,
                )
            }
        }
    }
}

@Composable
private fun formatAge(ageMinutes: Int): String =
    if (ageMinutes < 60) {
        stringResource(R.string.pairing_label_request_age_m, ageMinutes)
    } else {
        stringResource(R.string.pairing_label_request_age_hm, ageMinutes / 60, ageMinutes % 60)
    }
