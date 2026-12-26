package io.wutz.apollo.ui.model

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import io.wutz.apollo.NavigationController
import io.wutz.apollo.R
import io.wutz.apollo.SettingsConnection
import io.wutz.apollo.ui.common.Button
import io.wutz.apollo.ui.common.ConfirmDialog
import io.wutz.apollo.ui.common.EmptyState
import io.wutz.apollo.ui.common.ErrorState
import io.wutz.apollo.ui.common.HermesScaffold
import io.wutz.apollo.ui.common.NavIcon
import io.wutz.apollo.ui.common.OutlinedButton
import io.wutz.apollo.ui.common.SearchBar
import io.wutz.apollo.ui.common.SkeletonListState
import io.wutz.apollo.ui.common.TextButton
import io.wutz.apollo.ui.common.ToastEffect
import io.wutz.apollo.ui.common.asString
import io.wutz.apollo.ui.model.components.MoaConfigDialog
import io.wutz.apollo.ui.model.components.ModelCapabilitySummary
import io.wutz.apollo.ui.model.components.ModelPickerDialog

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ModelScreen(
    modifier: Modifier = Modifier,
    onOpenDrawer: (() -> Unit)? = null,
    viewModel: ModelViewModel = viewModel { ModelViewModel() },
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    var expandedProviderSlug by remember { mutableStateOf<String?>(null) }
    var query by remember { mutableStateOf("") }

    val filteredProviders =
        remember(query, state.providers) {
            state.providers.filter { provider ->
                provider.name.contains(query, ignoreCase = true) ||
                    provider.slug.contains(query, ignoreCase = true) ||
                    provider.models.orEmpty().any { model ->
                        model.contains(query, ignoreCase = true)
                    }
            }
        }

    LaunchedEffect(Unit) {
        viewModel.loadAll()
    }

    ToastEffect(toastMessage = state.toastMessage, onClearToast = viewModel::clearToast)

    HermesScaffold(
        title = { Text(stringResource(R.string.screen_models)) },
        navigationIcon = onOpenDrawer?.let { NavIcon.Menu(it) },
        isRefreshing = state.isLoading || state.catalogLoading,
        onRefresh = { viewModel.loadAll(refresh = true) },
    ) { paddingValues ->
        when {
            state.isLoading && state.mainModelProvider.isEmpty() && state.providers.isEmpty() &&
                state.pinnedModels.isEmpty() -> {
                SkeletonListState(modifier = Modifier.padding(paddingValues))
            }

            state.errorMessage != null && state.providers.isEmpty() && state.mainModelProvider.isEmpty() &&
                state.pinnedModels.isEmpty() -> {
                ErrorState(
                    message = state.errorMessage?.asString() ?: "",
                    onRetry = { viewModel.loadAll() },
                    modifier = Modifier.padding(paddingValues),
                )
            }

            !state.isLoading &&
                !state.catalogLoading &&
                state.providers.isEmpty() &&
                state.mainModelProvider.isEmpty() &&
                state.pinnedModels.isEmpty() -> {
                EmptyState(
                    title = stringResource(R.string.model_empty_title),
                    subtitle = stringResource(R.string.model_empty_desc),
                    actionLabel = stringResource(R.string.empty_action_configure_model),
                    onAction = { NavigationController.navigateTo(SettingsConnection) },
                    modifier = Modifier.padding(paddingValues),
                )
            }

            else -> {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 0.dp, bottom = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    // ── Model Settings Card ──
                    item {
                        ModelSettingsSection(
                            mainProvider = state.mainModelProvider,
                            mainModel = state.mainModelModel,
                            auxTasks = state.auxTasks,
                            moaEnabled = state.moaConfig != null,
                            moaSummary =
                                if (state.moaConfig != null) {
                                    val mc = state.moaConfig!!
                                    "${mc.reference_models.size} ref · ${mc.aggregator.provider}/${shortModelName(
                                        mc.aggregator.model,
                                    )}"
                                } else {
                                    ""
                                },
                            onSetMainModel = { viewModel.openMainModelPicker() },
                            onConfigureAux = { viewModel.openAuxDialog() },
                            onConfigureMoa = { viewModel.openMoaDialog() },
                        )
                    }

                    // ── Search Bar ──
                    item {
                        SearchBar(
                            query = query,
                            onQueryChange = { query = it },
                            placeholder = stringResource(R.string.model_search_placeholder),
                        )
                    }

                    // ── Pinned Models ──
                    if (state.pinnedModels.isNotEmpty()) {
                        item {
                            var isPinnedSectionExpanded by rememberSaveable { mutableStateOf(true) }
                            val filteredPinned =
                                remember(query, state.pinnedModels) {
                                    if (query.isBlank()) {
                                        state.pinnedModels
                                    } else {
                                        state.pinnedModels.filter {
                                            it.modelName.contains(query, ignoreCase = true) ||
                                                it.providerSlug.contains(query, ignoreCase = true)
                                        }
                                    }
                                }

                            if (filteredPinned.isNotEmpty()) {
                                PinnedSectionCard(
                                    pinnedModels = filteredPinned,
                                    isExpanded = isPinnedSectionExpanded,
                                    activeProfile = state.activeProfile,
                                    onToggleExpanded = { isPinnedSectionExpanded = !isPinnedSectionExpanded },
                                    onModelClick = { slug, model -> viewModel.selectModel(slug, model) },
                                    onUnpin = { slug, model -> viewModel.unpinModel(slug, model) },
                                )
                            }
                        }
                    }

                    // ── Provider List ──
                    if (state.catalogLoading && state.providers.isEmpty()) {
                        item {
                            Box(
                                modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 32.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                CircularProgressIndicator()
                            }
                        }
                    } else {
                        items(filteredProviders, key = { it.slug }) { provider ->
                            val isExpanded = expandedProviderSlug == provider.slug
                            val isCurrent = provider.is_current == true

                            ProviderCard(
                                provider = provider,
                                isExpanded = isExpanded,
                                isCurrent = isCurrent,
                                query = query,
                                activeProfile = state.activeProfile,
                                pinnedModels = state.pinnedModels,
                                onToggleExpand = {
                                    expandedProviderSlug = if (isExpanded) null else provider.slug
                                },
                                onModelClick = { slug, model -> viewModel.selectModel(slug, model) },
                                onPin = { slug, model -> viewModel.pinModel(slug, model) },
                                onUnpin = { slug, model -> viewModel.unpinModel(slug, model) },
                            )
                        }
                    }
                }
            }
        }
    }

    // ── Dialogs ──

    // Expensive model confirmation
    if (state.modelPickerConfirmMessage != null) {
        AlertDialog(
            onDismissRequest = { viewModel.dismissModelPickerConfirm() },
            title = { Text(stringResource(R.string.model_expensive_title)) },
            text = { Text(state.modelPickerConfirmMessage!!.asString()) },
            confirmButton = {
                Button(onClick = { viewModel.confirmModelPickerExpensive() }) {
                    Text(stringResource(R.string.model_confirm_continue))
                }
            },
            dismissButton = {
                TextButton(onClick = { viewModel.dismissModelPickerConfirm() }) {
                    Text(stringResource(R.string.action_cancel))
                }
            },
        )
    }

    // Main model picker dialog
    if (state.showMainModelPicker) {
        ModelPickerDialog(
            providers = state.providers,
            title = stringResource(R.string.model_set_main),
            isLoading = (state.isLoading || state.catalogLoading) && state.providers.isEmpty(),
            pinnedModels = state.pinnedModels,
            onPinToggle = { provider, model -> viewModel.togglePinModel(provider, model) },
            onSelect = { provider, model ->
                viewModel.setMainModel(provider, model)
            },
            onDismiss = { viewModel.closeMainModelPicker() },
        )
    }

    // Auxiliary tasks dialog
    if (state.showAuxDialog) {
        AuxTasksDialog(
            auxTasks = state.auxTasks,
            busy = state.modelPickerBusy,
            onSetTask = { task -> viewModel.openAuxModelPicker(task) },
            onResetAll = { viewModel.resetAllAuxTasks() },
            onDismiss = { viewModel.closeAuxDialog() },
        )
    }

    // Auxiliary model picker dialog
    if (state.showAuxModelPicker) {
        ModelPickerDialog(
            providers = state.providers,
            title = stringResource(R.string.model_set_aux, state.auxPickerTask),
            isLoading = (state.isLoading || state.catalogLoading) && state.providers.isEmpty(),
            pinnedModels = state.pinnedModels,
            onPinToggle = { provider, model -> viewModel.togglePinModel(provider, model) },
            onSelect = { provider, model ->
                viewModel.setAuxTask(state.auxPickerTask, provider, model)
            },
            onDismiss = { viewModel.closeAuxModelPicker() },
        )
    }

    // MOA config dialog
    if (state.showMoaDialog && state.moaConfig != null) {
        MoaConfigDialog(
            config = state.moaConfig!!,
            providers = state.providers,
            busy = state.modelPickerBusy,
            onSave = { viewModel.saveMoaConfig(it) },
            onDismiss = { viewModel.closeMoaDialog() },
        )
    }
}

// ────────────────────────────────────────────────────────────────────
// Model Settings Panel
// ────────────────────────────────────────────────────────────────────

@Composable
private fun ModelSettingsSection(
    mainProvider: String,
    mainModel: String,
    auxTasks: List<io.wutz.apollo.data.model.AuxiliaryTaskAssignment>,
    moaEnabled: Boolean,
    moaSummary: String,
    onSetMainModel: () -> Unit,
    onConfigureAux: () -> Unit,
    onConfigureMoa: () -> Unit,
) {
    val auxOverrideCount = auxTasks.count { it.provider.isNotBlank() && it.provider != "auto" }

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors =
            CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
            ),
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(16.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = Icons.Filled.Settings,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(16.dp),
                )
                Text(
                    text = stringResource(R.string.model_settings),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    text = stringResource(R.string.model_new_sessions),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            Spacer(modifier = Modifier.height(12.dp))

            // Main model row
            SettingsRow(
                icon = {
                    Icon(
                        Icons.Filled.Star,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(16.dp),
                    )
                },
                label = stringResource(R.string.model_main_label),
                value =
                    if (mainProvider.isNotBlank()) {
                        "$mainProvider · $mainModel"
                    } else {
                        stringResource(R.string.model_unset)
                    },
                actionLabel = stringResource(R.string.model_action_change),
                onAction = onSetMainModel,
            )

            Spacer(modifier = Modifier.height(8.dp))

            // Auxiliary tasks row
            SettingsRow(
                icon = {
                    Icon(
                        Icons.Filled.Build,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(16.dp),
                    )
                },
                label = stringResource(R.string.model_aux_tasks_label),
                value =
                    if (auxTasks.isEmpty()) {
                        stringResource(R.string.model_moa_not_loaded)
                    } else if (auxOverrideCount > 0) {
                        stringResource(
                            R.string.model_aux_summary_overrides,
                            auxOverrideCount,
                            auxTasks.size - auxOverrideCount,
                        )
                    } else {
                        pluralStringResource(R.plurals.model_aux_summary_all_auto, auxTasks.size, auxTasks.size)
                    },
                actionLabel = stringResource(R.string.model_action_configure),
                onAction = onConfigureAux,
            )

            Spacer(modifier = Modifier.height(8.dp))

            // MOA row
            SettingsRow(
                icon = {
                    Icon(
                        Icons.Filled.Psychology,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(16.dp),
                    )
                },
                label = stringResource(R.string.model_moa_label),
                value = if (moaEnabled) moaSummary else stringResource(R.string.model_moa_not_loaded),
                actionLabel = stringResource(R.string.model_action_configure),
                onAction = onConfigureMoa,
                actionEnabled = moaEnabled,
            )
        }
    }
}

@Composable
private fun SettingsRow(
    icon: @Composable () -> Unit,
    label: String,
    value: String,
    actionLabel: String,
    onAction: () -> Unit,
    actionEnabled: Boolean = true,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.weight(1f),
        ) {
            icon()
            Column {
                Text(
                    text = label,
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.Medium,
                )
                Text(
                    text = value,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        OutlinedButton(
            onClick = onAction,
            enabled = actionEnabled,
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
        ) {
            Text(actionLabel, style = MaterialTheme.typography.labelSmall)
        }
    }
}

// ────────────────────────────────────────────────────────────────────
// Auxiliary Tasks Dialog
// ────────────────────────────────────────────────────────────────────

@Composable
private fun AuxTasksDialog(
    auxTasks: List<io.wutz.apollo.data.model.AuxiliaryTaskAssignment>,
    busy: Boolean,
    onSetTask: (String) -> Unit,
    onResetAll: () -> Unit,
    onDismiss: () -> Unit,
) {
    var confirmResetAll by rememberSaveable { mutableStateOf(false) }
    if (confirmResetAll) {
        ConfirmDialog(
            title = stringResource(R.string.model_reset_all_auto_confirm_title),
            message = stringResource(R.string.model_reset_all_auto_confirm_msg),
            confirmText = stringResource(R.string.model_reset_all_auto),
            isDestructive = true,
            onConfirm = {
                confirmResetAll = false
                onResetAll()
            },
            onDismiss = { confirmResetAll = false },
        )
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.model_aux_tasks_title)) },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                Text(
                    text = stringResource(R.string.model_aux_tasks_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(modifier = Modifier.height(12.dp))

                if (auxTasks.isEmpty()) {
                    Text(
                        text = stringResource(R.string.model_moa_not_loaded),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                auxTasks.forEach { cur ->
                    val info = auxTaskInfo(cur.task)
                    val hint = info?.let { stringResource(it.hintRes) } ?: cur.hint.orEmpty()
                    val isAuto = cur.provider.isBlank() || cur.provider == "auto"

                    Row(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Text(
                                    text = info?.let { stringResource(it.labelRes) } ?: cur.task,
                                    style = MaterialTheme.typography.bodySmall,
                                    fontWeight = FontWeight.Medium,
                                )
                                Text(
                                    text = hint,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Text(
                                text =
                                    if (isAuto) {
                                        stringResource(R.string.model_aux_auto_main)
                                    } else {
                                        "${cur.provider} · ${cur.model.ifBlank {
                                            stringResource(
                                                R.string.model_provider_default,
                                            )
                                        }}"
                                    },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        OutlinedButton(
                            onClick = { onSetTask(cur.task) },
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                        ) {
                            Text(
                                stringResource(R.string.model_action_change),
                                style = MaterialTheme.typography.labelSmall,
                            )
                        }
                    }
                    HorizontalDivider(modifier = Modifier.padding(vertical = 2.dp))
                }

                Spacer(modifier = Modifier.height(8.dp))
                OutlinedButton(
                    onClick = { confirmResetAll = true },
                    enabled = !busy,
                    colors =
                        ButtonDefaults.outlinedButtonColors(
                            contentColor = MaterialTheme.colorScheme.error,
                        ),
                ) {
                    Icon(Icons.Filled.Delete, contentDescription = null, modifier = Modifier.size(14.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(stringResource(R.string.model_reset_all_auto))
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_close)) }
        },
    )
}

// ────────────────────────────────────────────────────────────────────
// MOA Config Dialog
// ────────────────────────────────────────────────────────────────────

// ────────────────────────────────────────────────────────────────────
// Model Picker Dialog
// ────────────────────────────────────────────────────────────────────

// ────────────────────────────────────────────────────────────────────
// Pinned Section Card — extracted from existing screen
// ────────────────────────────────────────────────────────────────────

@Composable
private fun PinnedSectionCard(
    pinnedModels: List<io.wutz.apollo.data.model.PinnedModel>,
    isExpanded: Boolean,
    activeProfile: io.wutz.apollo.data.model.ProfileInfo?,
    onToggleExpanded: () -> Unit,
    onModelClick: (String, String) -> Unit,
    onUnpin: (String, String) -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth().animateContentSize().padding(bottom = 8.dp),
        colors =
            CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
            ),
        onClick = onToggleExpanded,
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = Icons.Filled.PushPin,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                    )
                    Text(
                        text = stringResource(R.string.model_section_pinned),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                    )
                }

                IconButton(onClick = onToggleExpanded) {
                    Icon(
                        imageVector = if (isExpanded) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown,
                        contentDescription = stringResource(R.string.content_desc_pinned_section_toggle),
                    )
                }
            }

            AnimatedVisibility(visible = isExpanded) {
                Column(modifier = Modifier.padding(top = 8.dp)) {
                    pinnedModels.forEach { pinned ->
                        val isActive =
                            activeProfile?.provider == pinned.providerSlug &&
                                activeProfile.model == pinned.modelName

                        Card(
                            onClick = { onModelClick(pinned.providerSlug, pinned.modelName) },
                            modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                            colors =
                                CardDefaults.cardColors(
                                    containerColor =
                                        if (isActive) {
                                            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.3f)
                                        } else {
                                            MaterialTheme.colorScheme.surface
                                        },
                                ),
                            border =
                                BorderStroke(
                                    width = 1.dp,
                                    color =
                                        if (isActive) {
                                            MaterialTheme.colorScheme.primary
                                        } else {
                                            MaterialTheme.colorScheme.outline.copy(alpha = 0.2f)
                                        },
                                ),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(12.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = pinned.modelName,
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = if (isActive) FontWeight.Bold else FontWeight.Normal,
                                        color =
                                            if (isActive) {
                                                MaterialTheme.colorScheme.onPrimaryContainer
                                            } else {
                                                MaterialTheme.colorScheme.onSurface
                                            },
                                    )
                                    Text(
                                        text = pinned.providerSlug,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }

                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    if (isActive) {
                                        Icon(
                                            imageVector = Icons.Filled.Check,
                                            contentDescription = stringResource(R.string.content_desc_active_model),
                                            tint = MaterialTheme.colorScheme.primary,
                                        )
                                    }
                                    IconButton(
                                        onClick = { onUnpin(pinned.providerSlug, pinned.modelName) },
                                    ) {
                                        Icon(
                                            imageVector = Icons.Filled.PushPin,
                                            contentDescription = stringResource(R.string.content_desc_unpin_model),
                                            tint = MaterialTheme.colorScheme.primary,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

// ────────────────────────────────────────────────────────────────────
// Provider Card — extracted from existing screen
// ────────────────────────────────────────────────────────────────────

@Composable
private fun ProviderCard(
    provider: io.wutz.apollo.data.model.ModelProvider,
    isExpanded: Boolean,
    isCurrent: Boolean,
    query: String,
    activeProfile: io.wutz.apollo.data.model.ProfileInfo?,
    pinnedModels: List<io.wutz.apollo.data.model.PinnedModel>,
    onToggleExpand: () -> Unit,
    onModelClick: (String, String) -> Unit,
    onPin: (String, String) -> Unit,
    onUnpin: (String, String) -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        onClick = onToggleExpand,
        colors =
            CardDefaults.cardColors(
                containerColor =
                    if (isCurrent) {
                        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.2f)
                    } else {
                        MaterialTheme.colorScheme.surfaceVariant
                    },
            ),
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = provider.name,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        text = stringResource(R.string.model_label_slug, provider.slug),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    if (isCurrent) {
                        Text(
                            text = stringResource(R.string.model_status_current),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                    Icon(
                        imageVector =
                            if (isExpanded) {
                                Icons.Filled.KeyboardArrowUp
                            } else {
                                Icons.Filled.KeyboardArrowDown
                            },
                        contentDescription =
                            stringResource(
                                if (isExpanded) {
                                    R.string.content_desc_collapse_provider
                                } else {
                                    R.string.content_desc_expand_provider
                                },
                                provider.name,
                            ),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(24.dp),
                    )
                }
            }

            provider.warning?.let {
                if (it.isNotBlank()) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = it,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }

            AnimatedVisibility(visible = isExpanded) {
                Column(modifier = Modifier.padding(top = 16.dp)) {
                    Text(
                        text = stringResource(R.string.model_label_available),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(bottom = 8.dp),
                    )

                    val models = provider.models.orEmpty()
                    val filteredModels =
                        if (query.isBlank()) {
                            models
                        } else {
                            models.filter { it.contains(query, ignoreCase = true) }
                        }

                    if (filteredModels.isEmpty()) {
                        Text(
                            text = stringResource(R.string.model_no_models),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else {
                        filteredModels.forEach { model ->
                            val isActive =
                                activeProfile?.provider == provider.slug &&
                                    activeProfile.model == model
                            val caps = provider.capabilities?.get(model)
                            Card(
                                onClick = { onModelClick(provider.slug, model) },
                                modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                                colors =
                                    CardDefaults.cardColors(
                                        containerColor =
                                            if (isActive) {
                                                MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.3f)
                                            } else {
                                                MaterialTheme.colorScheme.surface
                                            },
                                    ),
                                border =
                                    BorderStroke(
                                        width = 1.dp,
                                        color =
                                            if (isActive) {
                                                MaterialTheme.colorScheme.primary
                                            } else {
                                                MaterialTheme.colorScheme.outline.copy(alpha = 0.2f)
                                            },
                                    ),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(12.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Column(
                                        modifier = Modifier.weight(1f),
                                    ) {
                                        Text(
                                            text = model,
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = if (isActive) FontWeight.Bold else FontWeight.Normal,
                                            color =
                                                if (isActive) {
                                                    MaterialTheme.colorScheme.onPrimaryContainer
                                                } else {
                                                    MaterialTheme.colorScheme.onSurface
                                                },
                                            // Weight + wrap: a long model name grows
                                            // the row vertically instead of pushing
                                            // the check/pin buttons off-screen.
                                        )
                                        ModelCapabilitySummary(caps)
                                    }
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        if (isActive) {
                                            Icon(
                                                imageVector = Icons.Filled.Check,
                                                contentDescription = stringResource(R.string.content_desc_active_model),
                                                tint = MaterialTheme.colorScheme.primary,
                                            )
                                        }
                                        val isPinned =
                                            pinnedModels.any {
                                                it.providerSlug == provider.slug && it.modelName == model
                                            }
                                        IconButton(
                                            onClick = {
                                                if (isPinned) {
                                                    onUnpin(provider.slug, model)
                                                } else {
                                                    onPin(provider.slug, model)
                                                }
                                            },
                                            modifier = Modifier.size(24.dp),
                                        ) {
                                            Icon(
                                                imageVector =
                                                    if (isPinned) {
                                                        Icons.Filled.PushPin
                                                    } else {
                                                        Icons.Outlined.PushPin
                                                    },
                                                contentDescription =
                                                    if (isPinned) {
                                                        stringResource(R.string.content_desc_unpin_model)
                                                    } else {
                                                        stringResource(R.string.content_desc_pin_model)
                                                    },
                                                tint = MaterialTheme.colorScheme.primary,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Shorten a model name for display. */
private fun shortModelName(model: String): String {
    val parts = model.split("/")
    return parts.lastOrNull() ?: model
}
