package io.wutz.apollo.ui.channels

import android.content.res.Resources
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import io.wutz.apollo.R
import io.wutz.apollo.data.model.EnvVarField
import io.wutz.apollo.data.model.MessagingPlatform
import io.wutz.apollo.data.model.MessagingPlatformUpdate
import io.wutz.apollo.theme.LocalHermesStatusColors
import io.wutz.apollo.ui.channels.components.PlatformCard
import io.wutz.apollo.ui.channels.components.TelegramOnboardingDialog
import io.wutz.apollo.ui.common.EmptyState
import io.wutz.apollo.ui.common.ErrorState
import io.wutz.apollo.ui.common.HermesScaffold
import io.wutz.apollo.ui.common.ManageableFilterRow
import io.wutz.apollo.ui.common.NavIcon
import io.wutz.apollo.ui.common.SkeletonListState
import io.wutz.apollo.ui.common.StatusFilter
import io.wutz.apollo.ui.common.ToastEffect
import io.wutz.apollo.ui.common.asString
import io.wutz.apollo.ui.common.listContentPadding
import io.wutz.apollo.ui.common.listItemSpacing
import io.wutz.apollo.util.formatLocalizedDateTime

// ── Validation helpers ──────────────────────────────────────────────────

private val SLACK_MEMBER_ID_RE = Regex("^[UW][A-Z0-9]{2,}$")
private val SLACK_TOKEN_PREFIXES =
    mapOf(
        "SLACK_BOT_TOKEN" to "xoxb-",
        "SLACK_APP_TOKEN" to "xapp-",
    )

private fun validateEnvField(
    field: EnvVarField,
    value: String,
    resources: Resources,
): String? {
    val trimmed = value.trim()
    if (!trimmed.isNotEmpty()) return null
    val expectedPrefix = SLACK_TOKEN_PREFIXES[field.key]
    if (expectedPrefix != null && !trimmed.startsWith(expectedPrefix)) {
        return resources.getString(R.string.channels_error_token_prefix, field.prompt ?: field.key, expectedPrefix)
    }
    if (field.key == "SLACK_ALLOWED_USERS") {
        val parts = trimmed.split(",").map { it.trim() }.filter { it.isNotEmpty() }
        val invalid = parts.firstOrNull { it != "*" && !SLACK_MEMBER_ID_RE.matches(it) }
        if (invalid != null) {
            return resources.getString(R.string.channels_error_slack_member_id, invalid)
        }
    }
    return null
}

// ── State → badge colour / label  ──────────────────────────────────────

// ── Main screen  ──────────────────────────────────────────────────────

@Composable
fun ChannelsScreen(
    modifier: Modifier = Modifier,
    onOpenDrawer: (() -> Unit)? = null,
    viewModel: ChannelsViewModel = viewModel { ChannelsViewModel() },
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    var query by remember { mutableStateOf("") }
    var statusFilter by remember { mutableStateOf(StatusFilter.ALL) }

    val filteredPlatforms =
        remember(query, statusFilter, state.platforms) {
            state.platforms.filter { platform ->
                statusFilter.matches(platform.enabled) &&
                    platform.name.contains(query, ignoreCase = true)
            }
        }

    LaunchedEffect(Unit) {
        viewModel.loadPlatforms()
    }

    ToastEffect(toastMessage = state.toastMessage, onClearToast = viewModel::clearToast)

    // ── Telegram onboarding dialog ────────────────────────────────
    if (state.onboardingPhase != OnboardingPhase.IDLE) {
        TelegramOnboardingDialog(
            state = state,
            onDismiss = { viewModel.cancelTelegramOnboarding() },
            onAddAllowedId = { viewModel.addOnboardingAllowedId() },
            onRemoveAllowedId = { viewModel.removeOnboardingAllowedId(it) },
            onNewAllowedIdChange = { viewModel.setOnboardingNewAllowedId(it) },
            onApply = { viewModel.applyTelegramOnboarding() },
        )
    }

    HermesScaffold(
        title = { Text(stringResource(R.string.screen_channels)) },
        navigationIcon = onOpenDrawer?.let { NavIcon.Menu(it) },
        isRefreshing = state.isLoading,
        onRefresh = { viewModel.loadPlatforms() },
    ) { paddingValues ->
        when {
            state.isLoading && state.platforms.isEmpty() -> {
                SkeletonListState(modifier = Modifier.padding(paddingValues))
            }

            state.errorMessage != null && state.platforms.isEmpty() -> {
                ErrorState(
                    message = state.errorMessage?.asString() ?: "",
                    onRetry = { viewModel.loadPlatforms() },
                    modifier = Modifier.padding(paddingValues),
                )
            }

            state.platforms.isEmpty() -> {
                EmptyState(
                    title = stringResource(R.string.channels_empty_title),
                    subtitle = stringResource(R.string.channels_empty_desc),
                    actionLabel = stringResource(R.string.empty_action_connect_telegram),
                    onAction = { viewModel.startTelegramOnboarding() },
                    modifier = Modifier.padding(paddingValues),
                )
            }

            else -> {
                val gatewayRunning = state.platforms.firstOrNull()?.gatewayRunning ?: false

                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = listContentPadding,
                    verticalArrangement = listItemSpacing,
                ) {
                    // ── Restart banner ──
                    if (state.restartNeeded) {
                        item(key = "restart_banner") {
                            RestartBanner(
                                isRestarting = state.isRestarting,
                                onRestart = viewModel::restartGateway,
                            )
                        }
                    }

                    // ── Gateway-not-running hint ──
                    if (!gatewayRunning && !state.restartNeeded) {
                        item(key = "gateway_offline") {
                            GatewayOfflineBanner(gatewayCommand = state.gatewayStartCommand)
                        }
                    }

                    // ── Search bar ──
                    item(key = "search") {
                        ManageableFilterRow(
                            query = query,
                            onQueryChange = { query = it },
                            placeholder = stringResource(R.string.channels_search_placeholder),
                            status = statusFilter,
                            onStatusChange = { statusFilter = it },
                        )
                    }

                    // ── Channel cards ──
                    items(filteredPlatforms, key = { it.id }) { platform ->
                        PlatformCard(
                            platform = platform,
                            isToggling = state.togglingId == platform.id,
                            isTesting = state.testingId == platform.id,
                            isRemoving = state.removingId == platform.id,
                            onToggle = { enabled -> viewModel.togglePlatform(platform.id, enabled) },
                            onTest = { viewModel.testPlatform(platform.id) },
                            onSave = { env -> viewModel.configurePlatform(platform.id, env) },
                            onRemove = { viewModel.removePlatform(platform.id) },
                            onStartOnboarding = { viewModel.startTelegramOnboarding() },
                        )
                    }

                    // ── Admin section ──
                    item(key = "admin_section") {
                        AdminSection(
                            envPath = state.envPath,
                        )
                    }
                }
            }
        }
    }
}

// ── Restart banner  ───────────────────────────────────────────────────

@Composable
private fun RestartBanner(
    isRestarting: Boolean,
    onRestart: () -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(8.dp),
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = stringResource(R.string.channels_restart_banner),
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.weight(1f),
            )
            Spacer(modifier = Modifier.width(12.dp))
            Button(
                onClick = onRestart,
                enabled = !isRestarting,
            ) {
                if (isRestarting) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(14.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onPrimary,
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                }
                Text(
                    text = stringResource(R.string.channels_action_restart_now),
                    style = MaterialTheme.typography.labelSmall,
                )
            }
        }
    }
}

// ── Gateway offline banner  ───────────────────────────────────────────

@Composable
private fun GatewayOfflineBanner(gatewayCommand: String) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(8.dp),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Filled.Warning,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = stringResource(R.string.channels_gateway_offline_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(modifier = Modifier.height(8.dp))
            Surface(
                color = LocalHermesStatusColors.current.warningContainer,
                shape = RoundedCornerShape(4.dp),
            ) {
                Text(
                    text = "  $gatewayCommand",
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                )
            }
        }
    }
}

// ── Platform card  ────────────────────────────────────────────────────

// ── Configure form  ───────────────────────────────────────────────────

@Composable
internal fun ConfigureForm(
    platform: MessagingPlatform,
    onSave: (MessagingPlatformUpdate) -> Unit,
    onClose: () -> Unit,
) {
    val envFields = platform.envVars.orEmpty()
    val inputValues = remember { mutableStateMapOf<String, String>() }
    val fieldErrors = remember { mutableStateMapOf<String, String>() }

    Spacer(modifier = Modifier.height(16.dp))
    Text(
        text = stringResource(R.string.channels_sec_settings),
        style = MaterialTheme.typography.titleSmall,
    )
    Spacer(modifier = Modifier.height(8.dp))

    envFields.forEach { field ->
        OutlinedTextField(
            value = inputValues[field.key].orEmpty(),
            onValueChange = {
                inputValues[field.key] = it
                fieldErrors.remove(field.key)
            },
            label = { Text(field.prompt ?: field.key) },
            placeholder = {
                if (field.isSet) {
                    Text(field.redactedValue ?: stringResource(R.string.channels_already_configured))
                }
            },
            supportingText = {
                fieldErrors[field.key]?.let { error ->
                    Text(
                        text = error,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                if (field.help != null && !fieldErrors.containsKey(field.key)) {
                    Text(
                        text = field.help,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.labelSmall,
                    )
                }
                field.expiresAt?.let { expiry ->
                    Text(
                        text = stringResource(R.string.channels_expiry_format, formatTimestamp(expiry)),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.labelSmall,
                    )
                }
            },
            singleLine = true,
            visualTransformation =
                if (field.isPassword) {
                    PasswordVisualTransformation()
                } else {
                    androidx.compose.ui.text.input.VisualTransformation.None
                },
            modifier = Modifier.fillMaxWidth(),
            isError = fieldErrors.containsKey(field.key),
        )
        Spacer(modifier = Modifier.height(8.dp))
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.End,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        OutlinedButton(
            onClick = onClose,
        ) {
            Text(
                text = stringResource(R.string.action_cancel),
                style = MaterialTheme.typography.labelSmall,
            )
        }
        Spacer(modifier = Modifier.width(8.dp))
        val resources = LocalResources.current
        Button(
            onClick = {
                val errors = mutableMapOf<String, String>()
                envFields.forEach { field ->
                    val value = inputValues[field.key].orEmpty()
                    val error = validateEnvField(field, value, resources)
                    if (error != null) errors[field.key] = error
                }
                if (errors.isNotEmpty()) {
                    fieldErrors.putAll(errors)
                    return@Button
                }
                val filledEnv = inputValues.filterValues { it.isNotBlank() }
                val update =
                    MessagingPlatformUpdate(
                        enabled = platform.enabled,
                        env = filledEnv,
                    )
                onSave(update)
                onClose()
            },
        ) {
            Text(
                text = stringResource(R.string.channels_action_save_settings),
                style = MaterialTheme.typography.labelSmall,
            )
        }
    }
}

// ── Admin section  ────────────────────────────────────────────────────

@Composable
private fun AdminSection(envPath: String) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(8.dp),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
        ) {
            Text(
                text = stringResource(R.string.channels_admin),
                style = MaterialTheme.typography.titleSmall,
            )
            Spacer(modifier = Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Filled.Info,
                    contentDescription = null,
                    modifier = Modifier.size(14.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = stringResource(R.string.channels_creds_path_format, envPath),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

// ── Telegram Onboarding Dialog ────────────────────────────────────────

private val isoTimestampParser =
    java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", java.util.Locale.US).apply {
        timeZone = java.util.TimeZone.getTimeZone("UTC")
    }

@Composable
private fun formatTimestamp(isoDate: String): String {
    val locale = LocalConfiguration.current.locales[0]
    return try {
        val parsed = isoTimestampParser.parse(isoDate) ?: return ""
        formatLocalizedDateTime(parsed.time, locale)
    } catch (_: Exception) {
        ""
    }
}
