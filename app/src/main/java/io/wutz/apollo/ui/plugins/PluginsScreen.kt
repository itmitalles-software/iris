package io.wutz.apollo.ui.plugins

import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.InstallDesktop
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Switch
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import io.wutz.apollo.MemoryProviderDetailKey
import io.wutz.apollo.NavigationController
import io.wutz.apollo.R
import io.wutz.apollo.data.local.AuthManager
import io.wutz.apollo.data.model.PluginCatalogEntry
import io.wutz.apollo.data.model.PluginInfo
import io.wutz.apollo.ui.common.Button
import io.wutz.apollo.ui.common.DetailDialog
import io.wutz.apollo.ui.common.EmptyState
import io.wutz.apollo.ui.common.ErrorState
import io.wutz.apollo.ui.common.ExposedDropdownField
import io.wutz.apollo.ui.common.HermesScaffold
import io.wutz.apollo.ui.common.ManageableFilterRow
import io.wutz.apollo.ui.common.ManageableItemCard
import io.wutz.apollo.ui.common.ManageableToggle
import io.wutz.apollo.ui.common.NavIcon
import io.wutz.apollo.ui.common.OutlinedButton
import io.wutz.apollo.ui.common.SkeletonListState
import io.wutz.apollo.ui.common.StatusBadge
import io.wutz.apollo.ui.common.StatusBadgeType
import io.wutz.apollo.ui.common.StatusFilter
import io.wutz.apollo.ui.common.TextButton
import io.wutz.apollo.ui.common.ToastEffect
import io.wutz.apollo.ui.common.asString
import io.wutz.apollo.ui.common.clearOnScopeChange
import io.wutz.apollo.ui.common.listContentPadding
import io.wutz.apollo.ui.common.listItemSpacing
import io.wutz.apollo.ui.common.toDetailRows
import io.wutz.apollo.ui.plugins.components.CatalogPluginsView
import io.wutz.apollo.ui.plugins.components.PluginDetailDialog

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PluginsScreen(
    modifier: Modifier = Modifier,
    onOpenDrawer: (() -> Unit)? = null,
    viewModel: PluginsViewModel = viewModel { PluginsViewModel() },
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val dataScope by AuthManager.dataScopeFlow.collectAsStateWithLifecycle()

    var query by remember { mutableStateOf("") }
    var statusFilter by remember { mutableStateOf(StatusFilter.ALL) }
    var showDetail by remember { mutableStateOf<PluginInfo?>(null) }
    var catalogDetailKey by rememberSaveable { mutableStateOf<String?>(null) }
    val showCatalogDetail =
        catalogDetailKey?.let { key ->
            state.catalogEntries.firstOrNull { (it.catalogName ?: it.name) == key }
        }
    var showInstallSheet by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(dataScope) {
        viewModel.clearOnScopeChange(dataScope, clear = viewModel::clearScopeOwnedState)
        viewModel.loadPlugins()
    }

    val filteredPlugins =
        remember(query, statusFilter, state.plugins) {
            state.plugins.filter { plugin ->
                statusFilter.matches(plugin.enabled) &&
                    (
                        plugin.name.contains(query, ignoreCase = true) ||
                            plugin.description?.contains(query, ignoreCase = true) == true
                    )
            }
        }

    val filteredCatalogEntries =
        remember(state.catalogEntries, state.catalogQuery, state.catalogTierFilter) {
            state.catalogEntries.filter { entry ->
                val matchesQuery =
                    state.catalogQuery.isBlank() ||
                        entry.displayName.contains(state.catalogQuery, ignoreCase = true) ||
                        entry.description?.contains(state.catalogQuery, ignoreCase = true) == true ||
                        entry.maintainer?.contains(state.catalogQuery, ignoreCase = true) == true ||
                        entry.capabilities?.providesTools?.any {
                            it.contains(
                                state.catalogQuery,
                                ignoreCase = true,
                            )
                        } == true

                val matchesTier =
                    state.catalogTierFilter == null ||
                        entry.tier?.equals(state.catalogTierFilter, ignoreCase = true) == true

                matchesQuery && matchesTier
            }
        }

    ToastEffect(toastMessage = state.toastMessage, onClearToast = viewModel::clearToast)

    state.updateConsent?.let { consent ->
        AlertDialog(
            onDismissRequest = viewModel::cancelPluginUpdate,
            title = { Text(stringResource(R.string.plugins_update_consent_title)) },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(stringResource(R.string.plugins_update_consent_text, consent.name))
                    val lines = consent.result.capabilityDelta
                    if (lines.isEmpty()) {
                        Text(consent.result.error ?: stringResource(R.string.plugins_update_consent_missing))
                    } else {
                        lines.forEach { Text(it) }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = viewModel::confirmPluginUpdate, enabled = state.rowBusy == null) {
                    Text(stringResource(R.string.plugins_update_accept))
                }
            },
            dismissButton = {
                TextButton(onClick = viewModel::cancelPluginUpdate) {
                    Text(stringResource(R.string.common_cancel))
                }
            },
        )
    }

    // Remove confirmation dialog
    if (state.removeConfirmPlugin != null) {
        AlertDialog(
            onDismissRequest = { viewModel.cancelRemovePlugin() },
            title = { Text(stringResource(R.string.plugins_remove_confirm_title)) },
            text = {
                Text(
                    stringResource(
                        R.string.plugins_remove_confirm_text,
                        state.removeConfirmPlugin ?: "",
                    ),
                )
            },
            confirmButton = {
                TextButton(
                    onClick = { viewModel.confirmRemovePlugin() },
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                ) {
                    Text(stringResource(R.string.plugins_action_remove))
                }
            },
            dismissButton = {
                TextButton(onClick = { viewModel.cancelRemovePlugin() }) {
                    Text(stringResource(R.string.common_cancel))
                }
            },
        )
    }

    HermesScaffold(
        title = { Text(stringResource(R.string.screen_plugins)) },
        navigationIcon = onOpenDrawer?.let { NavIcon.Menu(it) },
        isRefreshing = if (state.selectedTab == PluginsTab.INSTALLED) state.isLoading else state.isCatalogLoading,
        onRefresh = {
            if (state.selectedTab == PluginsTab.INSTALLED) {
                viewModel.loadPlugins(forceRefresh = true)
            } else {
                viewModel.loadCatalog(isRefresh = true)
            }
        },
        actions = {
            if (state.selectedTab == PluginsTab.INSTALLED) {
                IconButton(onClick = { showInstallSheet = true }) {
                    Icon(
                        imageVector = Icons.Default.InstallDesktop,
                        contentDescription = stringResource(R.string.plugins_install_heading),
                    )
                }
            }
        },
    ) { _ ->
        Column(modifier = Modifier.fillMaxSize()) {
            SingleChoiceSegmentedButtonRow(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp),
            ) {
                SegmentedButton(
                    selected = state.selectedTab == PluginsTab.INSTALLED,
                    onClick = { viewModel.setTab(PluginsTab.INSTALLED) },
                    shape = SegmentedButtonDefaults.itemShape(0, 2, MaterialTheme.shapes.small),
                ) {
                    Text(stringResource(R.string.plugins_tab_installed))
                }
                SegmentedButton(
                    selected = state.selectedTab == PluginsTab.CATALOG,
                    onClick = { viewModel.setTab(PluginsTab.CATALOG) },
                    shape = SegmentedButtonDefaults.itemShape(1, 2, MaterialTheme.shapes.small),
                ) {
                    Text(stringResource(R.string.plugins_tab_catalog))
                }
            }

            when (state.selectedTab) {
                PluginsTab.INSTALLED -> {
                    when {
                        state.isLoading && state.plugins.isEmpty() -> {
                            SkeletonListState()
                        }

                        state.errorMessage != null && state.plugins.isEmpty() -> {
                            ErrorState(
                                message = state.errorMessage?.asString() ?: "",
                                onRetry = { viewModel.loadPlugins() },
                            )
                        }

                        state.plugins.isEmpty() && state.orphanPlugins.isEmpty() -> {
                            EmptyState(
                                title = stringResource(R.string.plugins_empty_title),
                                subtitle = stringResource(R.string.plugins_empty_desc),
                                onAction = { viewModel.loadPlugins() },
                                actionLabel = stringResource(R.string.content_desc_refresh),
                            )
                        }

                        else -> {
                            LazyColumn(
                                modifier = Modifier.fillMaxSize(),
                                contentPadding = listContentPadding,
                                verticalArrangement = listItemSpacing,
                            ) {
                                // Provider selection section
                                if (state.memoryOptions.isNotEmpty() || state.contextOptions.isNotEmpty()) {
                                    item(key = "providers") {
                                        ProviderSelectionSection(state, viewModel)
                                    }
                                }

                                // Search bar
                                item(key = "search") {
                                    ManageableFilterRow(
                                        query = query,
                                        onQueryChange = { query = it },
                                        placeholder = stringResource(R.string.plugins_search_placeholder),
                                        status = statusFilter,
                                        onStatusChange = { statusFilter = it },
                                    )
                                }

                                // Plugin list
                                items(filteredPlugins, key = { it.name }) { plugin ->
                                    PluginCard(
                                        plugin = plugin,
                                        state = state,
                                        viewModel = viewModel,
                                        onClick = { viewModel.openPluginDetail(plugin) },
                                    )
                                }

                                // Orphan dashboard plugins section
                                if (state.orphanPlugins.isNotEmpty()) {
                                    item(key = "orphan-header") {
                                        Spacer(modifier = Modifier.height(8.dp))
                                        Text(
                                            text = stringResource(R.string.plugins_orphan_heading),
                                            style = MaterialTheme.typography.titleSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.padding(vertical = 8.dp),
                                        )
                                    }
                                    items(state.orphanPlugins, key = { "orphan-${it.name}" }) { plugin ->
                                        OrphanPluginCard(
                                            plugin = plugin,
                                            onClick = { viewModel.openPluginDetail(plugin) },
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                PluginsTab.CATALOG -> {
                    CatalogPluginsView(
                        state = state,
                        filteredEntries = filteredCatalogEntries,
                        onQueryChange = viewModel::setCatalogQuery,
                        onTierFilterChange = viewModel::setCatalogTierFilter,
                        onInstall = { viewModel.installCatalogPlugin(it) },
                        onUpdate = { viewModel.installCatalogPlugin(it, force = true) },
                        onShowDetail = { catalogDetailKey = it.catalogName ?: it.name },
                        onRetry = { viewModel.loadCatalog(isRefresh = true) },
                    )
                }
            }
        }
    }

    if (showInstallSheet) {
        ModalBottomSheet(
            onDismissRequest = { showInstallSheet = false },
        ) {
            InstallSection(
                state = state,
                viewModel = viewModel,
            )
        }
    }

    state.activeDetailPlugin?.let { plugin ->
        PluginDetailDialog(
            plugin = plugin,
            agentPluginRow = state.pluginDetailRow,
            isLoading = state.isPluginDetailLoading,
            isSaving = state.isPluginDetailSaving,
            edits = state.pluginDetailEdits,
            onFieldChange = { key, value -> viewModel.setPluginDetailEdit(key, value) },
            onSaveSettings = { viewModel.savePluginSettings() },
            onDismiss = {
                showDetail = null
                viewModel.closePluginDetail()
            },
        )
    }

    showCatalogDetail?.let { entry ->
        DetailDialog(
            title = entry.displayName,
            rows = entry.toDetailRows(),
            onDismiss = { catalogDetailKey = null },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ProviderSelectionSection(
    state: PluginsUiState,
    viewModel: PluginsViewModel,
) {
    val providerDefaultsLabel = stringResource(R.string.plugins_provider_defaults)

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                text = stringResource(R.string.plugins_providers_heading),
                style = MaterialTheme.typography.titleMedium,
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = stringResource(R.string.plugins_providers_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(modifier = Modifier.height(12.dp))

            // Memory provider dropdown
            Text(
                text = stringResource(R.string.plugins_memory_provider_label),
                style = MaterialTheme.typography.labelMedium,
            )
            Spacer(modifier = Modifier.height(4.dp))
            ExposedDropdownField(
                label = stringResource(R.string.plugins_memory_provider_label),
                options =
                    listOf(
                        providerDefaultsLabel,
                    ) + state.memoryOptions.map { it.name },
                selectedValue =
                    if (state.isMemoryBuiltin) {
                        providerDefaultsLabel
                    } else {
                        state.memoryProvider
                    },
                onOptionSelected = { selected ->
                    if (selected == providerDefaultsLabel) {
                        viewModel.updateMemoryProvider(PluginsUiState.MEMORY_PROVIDER_BUILTIN)
                    } else {
                        viewModel.updateMemoryProvider(selected)
                    }
                },
            )

            // Manage the selected provider's config/setup (issue #783).
            if (!state.isMemoryBuiltin && state.memoryProvider.isNotBlank()) {
                Spacer(modifier = Modifier.height(4.dp))
                TextButton(
                    onClick = {
                        NavigationController.navigateTo(
                            MemoryProviderDetailKey(
                                name = state.memoryProvider,
                                label = state.memoryProvider,
                            ),
                        )
                    },
                ) {
                    Text(stringResource(R.string.plugins_memory_manage))
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            // Context engine dropdown
            Text(
                text = stringResource(R.string.plugins_context_engine_label),
                style = MaterialTheme.typography.labelMedium,
            )
            Spacer(modifier = Modifier.height(4.dp))
            ExposedDropdownField(
                label = stringResource(R.string.plugins_context_engine_label),
                options = listOf("compressor") + state.contextOptions.map { it.name },
                selectedValue = state.contextEngine,
                onOptionSelected = { viewModel.updateContextEngine(it) },
            )

            Spacer(modifier = Modifier.height(12.dp))

            Button(
                onClick = { viewModel.savePluginProviders() },
                enabled = !state.providerBusy,
            ) {
                if (state.providerBusy) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                }
                Text(stringResource(R.string.common_save))
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun InstallSection(
    state: PluginsUiState,
    viewModel: PluginsViewModel,
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                text = stringResource(R.string.plugins_install_heading),
                style = MaterialTheme.typography.titleMedium,
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = stringResource(R.string.plugins_install_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(modifier = Modifier.height(12.dp))

            OutlinedTextField(
                value = state.installUrl,
                onValueChange = { viewModel.updateInstallUrl(it) },
                modifier = Modifier.fillMaxWidth(),
                placeholder = { Text(stringResource(R.string.plugins_repo_placeholder)) },
                singleLine = true,
                enabled = !state.installBusy,
            )

            Spacer(modifier = Modifier.height(12.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    modifier =
                        Modifier
                            .toggleable(
                                value = state.installForce,
                                enabled = !state.installBusy,
                                role = Role.Switch,
                                onValueChange = { viewModel.updateInstallForce(it) },
                            ),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Switch(
                        checked = state.installForce,
                        onCheckedChange = null,
                        enabled = !state.installBusy,
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = stringResource(R.string.plugins_force_reinstall),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                Row(
                    modifier =
                        Modifier
                            .toggleable(
                                value = state.installEnable,
                                enabled = !state.installBusy,
                                role = Role.Switch,
                                onValueChange = { viewModel.updateInstallEnable(it) },
                            ),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Switch(
                        checked = state.installEnable,
                        onCheckedChange = null,
                        enabled = !state.installBusy,
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = stringResource(R.string.plugins_enable_after_install),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            Button(
                onClick = { viewModel.installPluginFromUrl() },
                enabled = !state.installBusy && state.installUrl.isNotBlank(),
            ) {
                if (state.installBusy) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                } else {
                    Icon(
                        Icons.Default.InstallDesktop,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                }
                Text(stringResource(R.string.plugins_action_install))
            }
        }
    }
}

@Composable
internal fun PluginCard(
    plugin: PluginInfo,
    state: PluginsUiState,
    viewModel: PluginsViewModel,
    onClick: () -> Unit,
) {
    val busy = state.rowBusy == plugin.name

    val subtitleParts =
        buildList {
            plugin.version?.let { add("v$it") }
            plugin.source?.let { add(it) }
        }
    val subtitleText = subtitleParts.takeIf { it.isNotEmpty() }?.joinToString(" • ")

    ManageableItemCard(
        title = plugin.name,
        subtitle = subtitleText,
        badges = {
            StatusBadge(
                text = plugin.runtimeStatus ?: "inactive",
                status =
                    if (plugin.enabled) {
                        StatusBadgeType.SUCCESS
                    } else {
                        StatusBadgeType.WARNING
                    },
            )
            if (plugin.authRequired) {
                StatusBadge(
                    text = stringResource(R.string.plugins_auth_required),
                    status = StatusBadgeType.ERROR,
                )
            }
        },
        toggle =
            if (plugin.installed) {
                ManageableToggle(
                    checked = plugin.enabled,
                    busy = false,
                    enabled = state.rowBusy != plugin.name,
                    onCheckedChange = { viewModel.togglePlugin(plugin) },
                )
            } else {
                null
            },
        onClick = onClick,
        body = {
            Text(
                text = plugin.description ?: stringResource(R.string.plugins_no_desc),
                style = MaterialTheme.typography.bodyMedium,
            )

            // Dashboard slots
            plugin.dashboardManifest?.slots?.let { slots ->
                if (slots.isNotEmpty()) {
                    Text(
                        text = stringResource(R.string.plugins_dashboard_slots, slots.joinToString(", ")),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            // Auth command hint
            if (plugin.authRequired && plugin.authCommand != null) {
                Text(
                    text = stringResource(R.string.plugins_auth_command_hint, plugin.authCommand),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        actions = {
            // Visibility toggle (only for active plugins with dashboard manifests)
            if (plugin.installed && plugin.hasDashboardManifest) {
                IconButton(
                    onClick = { viewModel.togglePluginVisibility(plugin) },
                    enabled = !busy,
                    modifier = Modifier.size(32.dp),
                ) {
                    Icon(
                        if (plugin.userHidden) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                        contentDescription =
                            if (plugin.userHidden) {
                                stringResource(R.string.plugins_show_in_sidebar)
                            } else {
                                stringResource(R.string.plugins_hide_from_sidebar)
                            },
                        modifier = Modifier.size(18.dp),
                    )
                }
            }

            // Existing update affordance for active Git installs.
            if (plugin.installed && plugin.canUpdateGit) {
                OutlinedButton(
                    onClick = { viewModel.updatePlugin(plugin.name) },
                    enabled = !busy,
                ) {
                    Text(stringResource(R.string.plugins_action_update))
                }
            }

            // Backend-provided removability, independent of runtime enabled state.
            if (plugin.removable) {
                OutlinedButton(
                    onClick = { viewModel.requestRemovePlugin(plugin.name) },
                    enabled = !busy,
                    colors =
                        ButtonDefaults.outlinedButtonColors(
                            contentColor = MaterialTheme.colorScheme.error,
                        ),
                ) {
                    Icon(
                        Icons.Default.Delete,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(stringResource(R.string.plugins_action_uninstall))
                }
            }

            if (!plugin.installed) {
                Button(
                    onClick = { viewModel.activatePlugin(plugin) },
                    enabled = !busy,
                ) {
                    Text(stringResource(R.string.plugins_action_enable))
                }
            }
        },
    )
}

@Composable
private fun OrphanPluginCard(
    plugin: PluginInfo,
    onClick: () -> Unit,
) {
    Card(modifier = Modifier.fillMaxWidth().clickable(onClick = onClick)) {
        Row(
            modifier = Modifier.padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = plugin.name,
                    style = MaterialTheme.typography.titleSmall,
                )
                plugin.description?.let {
                    Text(
                        text = it,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}
