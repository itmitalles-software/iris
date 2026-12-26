package io.wutz.apollo.ui.billing

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountBalanceWallet
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import io.wutz.apollo.R
import io.wutz.apollo.data.local.AuthManager
import io.wutz.apollo.data.model.SubscriptionCurrent
import io.wutz.apollo.data.model.SubscriptionStateResponse
import io.wutz.apollo.ui.common.ConfirmDialog
import io.wutz.apollo.ui.common.ErrorState
import io.wutz.apollo.ui.common.HermesScaffold
import io.wutz.apollo.ui.common.LoadingState
import io.wutz.apollo.ui.common.NavIcon
import io.wutz.apollo.ui.common.OutlinedButton
import io.wutz.apollo.ui.common.asString
import io.wutz.apollo.ui.common.listContentPadding
import io.wutz.apollo.ui.common.listItemSpacing

@Composable
fun BillingScreen(
    modifier: Modifier = Modifier,
    onOpenDrawer: (() -> Unit)? = null,
    viewModel: BillingViewModel = viewModel { BillingViewModel() },
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val dataScope by AuthManager.dataScopeFlow.collectAsStateWithLifecycle()

    LaunchedEffect(dataScope) { viewModel.loadForCurrentScope() }

    HermesScaffold(
        title = { Text(stringResource(R.string.screen_billing)) },
        navigationIcon = onOpenDrawer?.let { NavIcon.Menu(it) },
        isRefreshing = state.isLoading,
        onRefresh = { viewModel.load() },
        modifier = modifier,
    ) {
        when {
            state.featureUnavailable -> {
                FeatureUnavailableState(onRetry = { viewModel.load() })
            }

            state.isLoading && state.subscription == null && state.usage == null -> {
                LoadingState(modifier = Modifier.fillMaxSize())
            }

            state.errorMessage != null && state.subscription == null && state.usage == null -> {
                ErrorState(
                    message = state.errorMessage?.asString() ?: stringResource(R.string.error_unknown),
                    onRetry = { viewModel.load() },
                )
            }

            else -> {
                BillingContent(
                    state = state,
                    onUpgrade = viewModel::upgrade,
                    onChange = viewModel::change,
                    onResume = viewModel::resume,
                    onPreview = viewModel::preview,
                )
            }
        }
    }
}

@Composable
internal fun BillingContent(
    state: BillingUiState,
    onUpgrade: (String) -> Unit,
    onChange: (String?, Boolean?) -> Unit,
    onResume: () -> Unit,
    onPreview: (String) -> Unit,
) {
    val subscription = state.subscription
    val usage = state.usage
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = listContentPadding,
        verticalArrangement = listItemSpacing,
    ) {
        val sub = subscription
        if (sub != null && sub.logged_in == true && sub.current != null) {
            item { PlanCard(sub.current) }
            if (sub.can_change_plan == true) {
                item {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (sub.current.cancel_at_period_end == true) {
                            OutlinedButton(
                                onClick = onResume,
                                enabled = !state.isActionInFlight,
                                modifier = Modifier.weight(1f),
                            ) {
                                Text(stringResource(R.string.billing_resume_subscription))
                            }
                        } else {
                            CancelSubscriptionButton(
                                enabled = !state.isActionInFlight,
                                onCancelSubscription = { onChange(null, true) },
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }
            }
        } else if (sub != null) {
            item { NoActivePlanCard(sub) }
        }

        if (state.errorMessage != null) {
            item {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                    shape = MaterialTheme.shapes.medium,
                ) {
                    Text(
                        text = state.errorMessage.asString(),
                        modifier = Modifier.padding(12.dp),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                    )
                }
            }
        }

        if (state.actionMessage != null) {
            item {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
                    shape = MaterialTheme.shapes.medium,
                ) {
                    Text(
                        text = state.actionMessage.asString(),
                        modifier = Modifier.padding(12.dp),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
        }

        if (usage != null && usage.available == true && (usage.plan_bar != null || usage.topup_bar != null)) {
            item { SectionTitle(stringResource(R.string.billing_usage)) }
            usage.plan_bar?.let { bar ->
                item { UsageBarRow(label = stringResource(R.string.billing_plan), bar = bar) }
            }
            usage.topup_bar?.let { bar ->
                item { UsageBarRow(label = stringResource(R.string.billing_topup), bar = bar) }
            }
        }
    }
}

/** Asks first: the button changes a paid subscription. */
@Composable
private fun CancelSubscriptionButton(
    enabled: Boolean,
    onCancelSubscription: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var confirming by rememberSaveable { mutableStateOf(false) }
    OutlinedButton(onClick = { confirming = true }, enabled = enabled, modifier = modifier) {
        Text(stringResource(R.string.billing_cancel_subscription))
    }
    if (confirming) {
        ConfirmDialog(
            title = stringResource(R.string.billing_cancel_confirm_title),
            message = stringResource(R.string.billing_cancel_confirm_desc),
            onConfirm = {
                confirming = false
                onCancelSubscription()
            },
            onDismiss = { confirming = false },
            confirmText = stringResource(R.string.billing_cancel_subscription),
            dismissText = stringResource(R.string.billing_keep_subscription),
            isDestructive = true,
        )
    }
}

/** The date the plan renews on, or ends on when its cancellation is scheduled. */
internal fun SubscriptionCurrent.periodEnd(): String? =
    if (cancel_at_period_end == true) {
        cancellation_effective_display ?: cancellation_effective_at ?: cycle_ends_at
    } else {
        cycle_ends_at
    }

@Composable
private fun PlanCard(subscription: SubscriptionCurrent) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
        shape = MaterialTheme.shapes.medium,
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                text = subscription.tier_name ?: stringResource(R.string.billing_free_plan),
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
            )
            if (subscription.credits_remaining != null) {
                Text(
                    text =
                        stringResource(
                            R.string.billing_credits_remaining,
                            subscription.credits_remaining,
                        ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
            val periodEnd = subscription.periodEnd()
            if (subscription.cancel_at_period_end == true || periodEnd != null) {
                Text(
                    text =
                        when {
                            subscription.cancel_at_period_end != true -> {
                                stringResource(R.string.billing_renews, periodEnd.orEmpty())
                            }

                            periodEnd != null -> {
                                stringResource(R.string.billing_cancelled_ends, periodEnd)
                            }

                            else -> {
                                stringResource(R.string.billing_cancelled)
                            }
                        },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
            if (subscription.pending_downgrade_display != null) {
                Text(
                    text = subscription.pending_downgrade_display,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
        }
    }
}

@Composable
private fun NoActivePlanCard(subscription: SubscriptionStateResponse) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
        shape = MaterialTheme.shapes.medium,
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                text = stringResource(R.string.billing_free_plan),
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
            )
            Text(
                text =
                    if (subscription.logged_in == true) {
                        stringResource(R.string.billing_no_active_plan)
                    } else {
                        stringResource(R.string.billing_login_required)
                    },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
    }
}

@Composable
private fun UsageBarRow(
    label: String,
    bar: io.wutz.apollo.data.model.UsageBar,
) {
    val fraction = (bar.fill_fraction ?: 0.0).toFloat().coerceIn(0f, 1f)
    val summary = bar.remaining_display ?: bar.total_display ?: ""
    Card(modifier = Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    text = summary,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            LinearProgressIndicator(
                progress = { fraction },
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp)
                        .height(8.dp)
                        .clip(MaterialTheme.shapes.extraSmall),
            )
        }
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleSmall,
        fontWeight = FontWeight.Bold,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 8.dp, bottom = 4.dp).semantics { heading() },
    )
}

@Composable
private fun FeatureUnavailableState(onRetry: () -> Unit) {
    Column(
        modifier = Modifier.fillMaxSize(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        androidx.compose.material3.Icon(
            imageVector = androidx.compose.material.icons.Icons.Filled.AccountBalanceWallet,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
            modifier = Modifier.padding(bottom = 16.dp).size(48.dp),
        )
        ErrorState(
            message = stringResource(R.string.billing_feature_unavailable),
            onRetry = onRetry,
        )
    }
}
