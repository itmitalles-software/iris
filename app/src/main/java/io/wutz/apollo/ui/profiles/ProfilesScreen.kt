package io.wutz.apollo.ui.profiles

import android.content.ClipData
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import io.wutz.apollo.R
import io.wutz.apollo.data.local.AuthManager
import io.wutz.apollo.data.model.ProfileInfo
import io.wutz.apollo.ui.common.Button
import io.wutz.apollo.ui.common.EmptyState
import io.wutz.apollo.ui.common.ErrorState
import io.wutz.apollo.ui.common.HermesScaffold
import io.wutz.apollo.ui.common.LocalDrawerGestureController
import io.wutz.apollo.ui.common.NavIcon
import io.wutz.apollo.ui.common.OutlinedButton
import io.wutz.apollo.ui.common.SkeletonListState
import io.wutz.apollo.ui.common.TextButton
import io.wutz.apollo.ui.common.ToastEffect
import io.wutz.apollo.ui.common.asString
import io.wutz.apollo.ui.common.clearOnScopeChange
import io.wutz.apollo.ui.model.components.ModelPickerDialog
import io.wutz.apollo.ui.profiles.components.ProfileBuilderView
import io.wutz.apollo.ui.profiles.components.SoulEditorDialog
import io.wutz.apollo.ui.profiles.components.validateProfileName
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProfilesScreen(
    modifier: Modifier = Modifier,
    onOpenDrawer: (() -> Unit)? = null,
    viewModel: ProfilesViewModel = viewModel { ProfilesViewModel() },
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val dataScope by AuthManager.dataScopeFlow.collectAsStateWithLifecycle()

    var modelEditProfileName by rememberSaveable { mutableStateOf<String?>(null) }
    var cloneProfileName by rememberSaveable { mutableStateOf<String?>(null) }
    var newCloneName by rememberSaveable { mutableStateOf("") }
    var descEditProfileName by rememberSaveable { mutableStateOf<String?>(null) }
    var tempDescription by rememberSaveable { mutableStateOf("") }
    var renameProfileName by rememberSaveable { mutableStateOf<String?>(null) }
    var newRenameName by rememberSaveable { mutableStateOf("") }
    var deleteProfileName by rememberSaveable { mutableStateOf<String?>(null) }
    var setupCmdProfileName by rememberSaveable { mutableStateOf<String?>(null) }
    var copiedSetupCmd by remember { mutableStateOf(false) }

    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()

    var isBuildingProfile by rememberSaveable { mutableStateOf(false) }
    var builderStep by rememberSaveable { mutableIntStateOf(1) }
    val closeBuilder: () -> Unit = {
        isBuildingProfile = false
        builderStep = 1
    }
    val builderBack: () -> Unit = { if (builderStep > 1) builderStep-- else closeBuilder() }
    val drawer = LocalDrawerGestureController.current
    BackHandler(enabled = isBuildingProfile && drawer?.isDrawerOpen != true, onBack = builderBack)
    LaunchedEffect(state.profileCreated) {
        if (state.profileCreated) {
            closeBuilder()
            viewModel.clearProfileCreated()
        }
    }
    LaunchedEffect(dataScope) {
        viewModel.clearOnScopeChange(dataScope, clear = viewModel::clearScopeOwnedState)
        viewModel.loadProfiles()
        val providers = viewModel.uiState.value.modelProviders
        if (isBuildingProfile && providers.isEmpty()) viewModel.loadBuilderData()
    }

    ToastEffect(toastMessage = state.toastMessage, onClearToast = viewModel::clearToast)

    HermesScaffold(
        title = {
            Text(
                if (isBuildingProfile) {
                    stringResource(R.string.profiles_builder_action_create)
                } else {
                    stringResource(R.string.screen_profiles)
                },
            )
        },
        navigationIcon =
            if (isBuildingProfile) {
                NavIcon.Back(builderBack)
            } else {
                onOpenDrawer?.let { NavIcon.Menu(it) }
            },
        isRefreshing = if (isBuildingProfile) false else state.isLoading,
        onRefresh =
            if (isBuildingProfile) {
                null
            } else {
                { viewModel.loadProfiles(forceRefresh = true) }
            },
        actions = {
            if (!isBuildingProfile) {
                ProfilesTopBarActions(
                    hasHiddenProfiles = state.hasHiddenProfiles,
                    showHidden = state.showHidden,
                    onToggleShowHidden = { viewModel.toggleShowHidden() },
                    onStartBuilder = {
                        isBuildingProfile = true
                        viewModel.loadBuilderData()
                    },
                )
            }
        },
    ) { paddingValues ->
        if (isBuildingProfile) {
            ProfileBuilderView(
                state = state,
                viewModel = viewModel,
                step = builderStep,
                onStepChange = { builderStep = it },
                onClose = closeBuilder,
            )
        } else {
            ProfilesBody(
                state = state,
                paddingValues = paddingValues,
                viewModel = viewModel,
                onRenameRequest = { name ->
                    renameProfileName = name
                    newRenameName = name
                },
                onEditDescriptionRequest = { name, current ->
                    descEditProfileName = name
                    tempDescription = current
                },
                onCloneRequest = { name ->
                    cloneProfileName = name
                    newCloneName = ""
                },
                onSetupCommandRequest = { name -> setupCmdProfileName = name },
                onDeleteRequest = { name -> deleteProfileName = name },
                onModelEditRequest = { name ->
                    modelEditProfileName = name
                    viewModel.loadModelOptions()
                },
            )
        }
    }

    state.soulEditProfileName?.let { soulProfileName ->
        SoulEditorDialog(
            profileName = soulProfileName,
            isLoading = state.isLoadingSoul,
            initialContent = state.selectedSoulContent,
            isSaving = state.isSavingSoul,
            onSave = { content -> viewModel.saveSoul(soulProfileName, content) },
            onDismiss = viewModel::closeSoulDialog,
        )
    }
    modelEditProfileName?.let { profileName ->
        ModelPickerDialog(
            providers = state.modelProviders,
            title = stringResource(R.string.profiles_title_set_model, profileName),
            isLoading = state.isLoadingBuilderData && state.modelProviders.isEmpty(),
            pinnedModels = state.modelPickerPinned,
            onPinToggle = viewModel::togglePinModel,
            onSelect = { provider, model ->
                viewModel.updateModel(profileName, provider, model)
                modelEditProfileName = null
            },
            onDismiss = { modelEditProfileName = null },
        )
    }
    cloneProfileName?.let { sourceName ->
        CloneProfileDialog(
            sourceName = sourceName,
            newName = newCloneName,
            onNewNameChange = { newCloneName = it },
            onConfirm = {
                viewModel.cloneProfile(sourceName, newCloneName)
                cloneProfileName = null
            },
            onDismiss = { cloneProfileName = null },
        )
    }
    descEditProfileName?.let { profileName ->
        EditDescriptionDialog(
            profileName = profileName,
            description = tempDescription,
            onDescriptionChange = { tempDescription = it },
            onConfirm = {
                viewModel.updateProfileDescription(profileName, tempDescription)
                descEditProfileName = null
            },
            onDismiss = { descEditProfileName = null },
        )
    }
    renameProfileName?.let { oldName ->
        RenameProfileDialog(
            oldName = oldName,
            newName = newRenameName,
            onNewNameChange = { newRenameName = it },
            onConfirm = {
                viewModel.renameProfile(oldName, newRenameName.trim())
                renameProfileName = null
            },
            onDismiss = { renameProfileName = null },
        )
    }
    deleteProfileName?.let { name ->
        DeleteProfileDialog(
            profileName = name,
            profile = state.profiles.firstOrNull { it.name == name },
            onConfirm = {
                viewModel.deleteProfile(name)
                deleteProfileName = null
            },
            onDismiss = { deleteProfileName = null },
        )
    }
    setupCmdProfileName?.let { name ->
        SetupCommandDialog(
            profileName = name,
            isLoading = state.isLoadingSetupCommand,
            setupCommand = state.setupCommand,
            copied = copiedSetupCmd,
            onStartLoad = {
                copiedSetupCmd = false
                viewModel.fetchSetupCommand(name)
            },
            onCopy = { command ->
                val text = AnnotatedString(command)
                scope.launch { clipboard.setClipEntry(ClipEntry(ClipData.newPlainText(null, text))) }
                copiedSetupCmd = true
            },
            onDismiss = { setupCmdProfileName = null },
        )
    }
}

@Composable
private fun ProfilesTopBarActions(
    hasHiddenProfiles: Boolean,
    showHidden: Boolean,
    onToggleShowHidden: () -> Unit,
    onStartBuilder: () -> Unit,
) {
    if (hasHiddenProfiles) {
        IconButton(
            onClick = onToggleShowHidden,
            modifier = Modifier.testTag("profiles_action_toggle_hidden"),
        ) {
            Icon(
                imageVector = if (showHidden) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                contentDescription =
                    stringResource(if (showHidden) R.string.profiles_hide_hidden else R.string.profiles_show_hidden),
            )
        }
    }
    IconButton(onClick = onStartBuilder) {
        Icon(
            imageVector = Icons.Default.Add,
            contentDescription = stringResource(R.string.profiles_create),
        )
    }
}

@Composable
private fun ProfilesBody(
    state: ProfilesUiState,
    paddingValues: PaddingValues,
    viewModel: ProfilesViewModel,
    onRenameRequest: (String) -> Unit,
    onEditDescriptionRequest: (String, String) -> Unit,
    onCloneRequest: (String) -> Unit,
    onSetupCommandRequest: (String) -> Unit,
    onDeleteRequest: (String) -> Unit,
    onModelEditRequest: (String) -> Unit,
) {
    when {
        state.isLoading && state.profiles.isEmpty() -> {
            SkeletonListState(modifier = Modifier.padding(paddingValues))
        }

        state.errorMessage != null -> {
            ErrorState(
                message = state.errorMessage?.asString() ?: "",
                onRetry = { viewModel.loadProfiles() },
                modifier = Modifier.padding(paddingValues),
            )
        }

        state.profiles.isEmpty() -> {
            EmptyState(
                title = stringResource(R.string.profiles_empty_title),
                subtitle = stringResource(R.string.profiles_empty_desc),
                onAction = { viewModel.loadProfiles() },
                actionLabel = stringResource(R.string.content_desc_refresh),
                modifier = Modifier.padding(paddingValues),
            )
        }

        state.displayProfiles.isEmpty() -> {
            EmptyState(
                title = stringResource(R.string.profiles_empty_title),
                subtitle = stringResource(R.string.profiles_all_hidden_desc),
                onAction = { viewModel.toggleShowHidden() },
                actionLabel = stringResource(R.string.profiles_show_hidden),
                modifier = Modifier.padding(paddingValues),
            )
        }

        else -> {
            Box(Modifier.fillMaxSize()) {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    if (state.sharedGatewayProfiles.isNotEmpty()) {
                        item(key = "shared_gateway_summary") {
                            SharedGatewaySummary(state.sharedGatewayProfiles)
                        }
                    }
                    items(state.displayProfiles, key = { it.name }) { profile ->
                        val isActive = profile.name == state.activeProfileName
                        val isHidden = profile.name in state.hiddenProfiles || profile.botMeta()?.hidden == true
                        ProfileCard(
                            profile = profile,
                            isActive = isActive,
                            isHidden = isHidden,
                            isShared = profile.name in state.sharedGatewayProfiles,
                            isAutoDescribing = state.isAutoDescribing,
                            onActivate = { viewModel.selectActiveProfile(profile.name) },
                            onRename = { onRenameRequest(profile.name) },
                            onAutoDescribe = { viewModel.autoDescribeProfile(profile.name) },
                            onEditDescription = {
                                onEditDescriptionRequest(profile.name, profile.description ?: "")
                            },
                            onClone = { onCloneRequest(profile.name) },
                            onSetupCommand = { onSetupCommandRequest(profile.name) },
                            onToggleHidden = {
                                if (isHidden) {
                                    viewModel.unhideProfile(profile.name)
                                } else {
                                    viewModel.hideProfile(profile.name)
                                }
                            },
                            onDelete = { onDeleteRequest(profile.name) },
                            onEditSoul = { viewModel.loadSoul(profile.name) },
                            onSetModel = { onModelEditRequest(profile.name) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ProfileCard(
    profile: ProfileInfo,
    isActive: Boolean,
    isHidden: Boolean,
    isShared: Boolean,
    isAutoDescribing: Boolean,
    onActivate: () -> Unit,
    onRename: () -> Unit,
    onAutoDescribe: () -> Unit,
    onEditDescription: () -> Unit,
    onClone: () -> Unit,
    onSetupCommand: () -> Unit,
    onToggleHidden: () -> Unit,
    onDelete: () -> Unit,
    onEditSoul: () -> Unit,
    onSetModel: () -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors =
            CardDefaults.cardColors(
                containerColor =
                    if (isActive) {
                        MaterialTheme.colorScheme.primaryContainer
                    } else {
                        MaterialTheme.colorScheme.surfaceVariant
                    },
            ),
        onClick = { if (!isActive) onActivate() },
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = profile.name.replaceFirstChar { it.uppercase() },
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                        )
                        if (isHidden) {
                            Spacer(modifier = Modifier.width(8.dp))
                            ProfileBadge(
                                text = stringResource(R.string.profiles_hidden_badge),
                                containerColor = MaterialTheme.colorScheme.surfaceVariant,
                                contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        if (isShared) {
                            Spacer(modifier = Modifier.width(8.dp))
                            ProfileBadge(
                                text = stringResource(R.string.profiles_shared_gateway_badge),
                                containerColor = MaterialTheme.colorScheme.secondaryContainer,
                                contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                            )
                        }
                    }
                    val isPlaceholder = profile.description.isNullOrBlank()
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text =
                            if (!isPlaceholder) {
                                profile.description.orEmpty()
                            } else {
                                stringResource(R.string.profiles_description_placeholder)
                            },
                        style = MaterialTheme.typography.bodyMedium,
                        fontStyle = if (isPlaceholder) FontStyle.Italic else FontStyle.Normal,
                        color =
                            if (isPlaceholder) {
                                MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f)
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                    )
                    if (profile.description_auto == true) {
                        Spacer(modifier = Modifier.height(6.dp))
                        ProfileBadge(
                            text = stringResource(R.string.profiles_badge_auto_generated),
                            containerColor = MaterialTheme.colorScheme.errorContainer,
                            contentColor = MaterialTheme.colorScheme.onErrorContainer,
                        )
                    }
                }
                if (isActive) {
                    Icon(
                        imageVector = Icons.Filled.Check,
                        contentDescription = stringResource(R.string.profiles_content_desc_active),
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(start = 8.dp),
                    )
                }
                ProfileOverflowMenu(
                    isDefault = profile.is_default == true,
                    isHidden = isHidden,
                    isAutoDescribing = isAutoDescribing,
                    onRename = onRename,
                    onAutoDescribe = onAutoDescribe,
                    onEditDescription = onEditDescription,
                    onClone = onClone,
                    onSetupCommand = onSetupCommand,
                    onToggleHidden = onToggleHidden,
                    onDelete = onDelete,
                )
            }

            Spacer(modifier = Modifier.height(12.dp))
            ProfileMetadata(profile)
            Spacer(modifier = Modifier.height(16.dp))

            if (!isActive) {
                Button(
                    onClick = onActivate,
                    modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                ) {
                    Text(stringResource(R.string.profiles_action_activate))
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedButton(
                    onClick = onEditSoul,
                    modifier = Modifier.padding(end = 8.dp),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Edit,
                        contentDescription = null,
                        modifier = Modifier.width(16.dp),
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(stringResource(R.string.profiles_action_edit_soul))
                }
                Button(
                    onClick = onSetModel,
                    modifier = Modifier.padding(end = 8.dp),
                ) {
                    Text(stringResource(R.string.profiles_action_set_model))
                }
            }
        }
    }
}

@Composable
private fun ProfileBadge(
    text: String,
    containerColor: Color,
    contentColor: Color,
) {
    Box(
        modifier =
            Modifier
                .clip(MaterialTheme.shapes.extraSmall)
                .background(containerColor)
                .padding(horizontal = 6.dp, vertical = 2.dp),
    ) {
        Text(
            text = text,
            color = contentColor,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Bold,
        )
    }
}

@Composable
private fun ProfileOverflowMenu(
    isDefault: Boolean,
    isHidden: Boolean,
    isAutoDescribing: Boolean,
    onRename: () -> Unit,
    onAutoDescribe: () -> Unit,
    onEditDescription: () -> Unit,
    onClone: () -> Unit,
    onSetupCommand: () -> Unit,
    onToggleHidden: () -> Unit,
    onDelete: () -> Unit,
) {
    var showMenu by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { showMenu = true }) {
            Icon(
                imageVector = Icons.Default.MoreVert,
                contentDescription = stringResource(R.string.profiles_more_options),
            )
        }
        DropdownMenu(
            expanded = showMenu,
            onDismissRequest = { showMenu = false },
        ) {
            if (!isDefault) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.profiles_action_rename)) },
                    onClick = {
                        showMenu = false
                        onRename()
                    },
                )
            }
            DropdownMenuItem(
                text = { Text(stringResource(R.string.profiles_action_auto_describe)) },
                enabled = !isAutoDescribing,
                onClick = {
                    showMenu = false
                    onAutoDescribe()
                },
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.profiles_action_edit_description)) },
                onClick = {
                    showMenu = false
                    onEditDescription()
                },
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.profiles_action_clone)) },
                onClick = {
                    showMenu = false
                    onClone()
                },
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.profiles_action_setup_command)) },
                onClick = {
                    showMenu = false
                    onSetupCommand()
                },
            )
            DropdownMenuItem(
                text = {
                    Text(
                        stringResource(
                            if (isHidden) R.string.profiles_action_unhide else R.string.profiles_action_hide,
                        ),
                    )
                },
                onClick = {
                    showMenu = false
                    onToggleHidden()
                },
            )
            if (!isDefault) {
                HorizontalDivider()
                DropdownMenuItem(
                    text = {
                        Text(
                            stringResource(R.string.action_delete),
                            color = MaterialTheme.colorScheme.error,
                        )
                    },
                    onClick = {
                        showMenu = false
                        onDelete()
                    },
                )
            }
        }
    }
}

@Composable
private fun ProfileMetadata(profile: ProfileInfo) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            text =
                stringResource(
                    R.string.profiles_label_model,
                    profile.model ?: stringResource(R.string.profiles_value_none),
                ),
            style = MaterialTheme.typography.bodyMedium,
        )
        Text(
            text =
                stringResource(
                    R.string.profiles_label_provider,
                    profile.provider ?: stringResource(R.string.profiles_value_none),
                ),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = stringResource(R.string.profiles_label_skills, profile.skill_count ?: 0),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        profile.path?.let {
            Text(
                text = stringResource(R.string.profiles_label_path, it),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f),
            )
        }
    }
}

@Composable
private fun CloneProfileDialog(
    sourceName: String,
    newName: String,
    onNewNameChange: (String) -> Unit,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val errorMsg = if (newName.isNotEmpty()) validateProfileName(newName) else null
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(text = stringResource(R.string.profiles_title_clone, sourceName)) },
        text = {
            OutlinedTextField(
                value = newName,
                onValueChange = onNewNameChange,
                label = { Text(stringResource(R.string.profiles_label_new_name_input)) },
                isError = errorMsg != null,
                supportingText = errorMsg?.let { { Text(stringResource(it)) } },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
            )
        },
        confirmButton = {
            TextButton(
                onClick = onConfirm,
                enabled = newName.isNotBlank() && errorMsg == null,
            ) {
                Text(stringResource(R.string.profiles_action_clone))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) }
        },
    )
}

@Composable
private fun EditDescriptionDialog(
    profileName: String,
    description: String,
    onDescriptionChange: (String) -> Unit,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(text = stringResource(R.string.profiles_title_edit_description, profileName)) },
        text = {
            OutlinedTextField(
                value = description,
                onValueChange = onDescriptionChange,
                label = { Text(stringResource(R.string.profiles_label_description_input)) },
                modifier = Modifier.fillMaxWidth(),
                maxLines = 4,
            )
        },
        confirmButton = {
            TextButton(onClick = onConfirm) { Text(stringResource(R.string.action_ok)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) }
        },
    )
}

@Composable
private fun RenameProfileDialog(
    oldName: String,
    newName: String,
    onNewNameChange: (String) -> Unit,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val errorMsg = if (newName.isNotEmpty()) validateProfileName(newName) else null
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(text = stringResource(R.string.profiles_title_rename, oldName)) },
        text = {
            OutlinedTextField(
                value = newName,
                onValueChange = onNewNameChange,
                label = { Text(stringResource(R.string.profiles_label_new_name_input)) },
                isError = errorMsg != null,
                supportingText = errorMsg?.let { { Text(stringResource(it)) } },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
            )
        },
        confirmButton = {
            TextButton(
                onClick = onConfirm,
                enabled = newName.isNotBlank() && newName != oldName && errorMsg == null,
            ) {
                Text(stringResource(R.string.profiles_action_rename))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) }
        },
    )
}

@Composable
private fun DeleteProfileDialog(
    profileName: String,
    profile: ProfileInfo?,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(text = stringResource(R.string.profiles_title_delete, profileName)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(text = stringResource(R.string.profiles_delete_warning, profileName))
                profile?.path?.let {
                    Text(
                        text = stringResource(R.string.profiles_delete_path, it),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (profile?.gateway_running == true) {
                    Text(
                        text = stringResource(R.string.profiles_delete_gateway_warning),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text(
                    text = stringResource(R.string.action_delete),
                    color = MaterialTheme.colorScheme.error,
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) }
        },
    )
}

@Composable
private fun SetupCommandDialog(
    profileName: String,
    isLoading: Boolean,
    setupCommand: String?,
    copied: Boolean,
    onStartLoad: () -> Unit,
    onCopy: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    LaunchedEffect(profileName) { onStartLoad() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(text = stringResource(R.string.profiles_title_setup_command, profileName)) },
        text = {
            if (isLoading) {
                Box(
                    modifier = Modifier.fillMaxWidth().height(80.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator()
                }
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(
                        text = stringResource(R.string.profiles_setup_command_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Box(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .clip(MaterialTheme.shapes.small)
                                .background(MaterialTheme.colorScheme.surfaceVariant)
                                .padding(12.dp),
                    ) {
                        Text(
                            text = setupCommand.orEmpty(),
                            style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                        )
                    }
                }
            }
        },
        confirmButton = {
            if (!isLoading && setupCommand != null) {
                Button(onClick = { onCopy(setupCommand) }) {
                    Text(
                        text =
                            stringResource(
                                if (copied) R.string.profiles_action_copied else R.string.profiles_action_copy,
                            ),
                    )
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) }
        },
    )
}

@Composable
private fun SharedGatewaySummary(profiles: List<String>) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors =
            CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.secondaryContainer,
            ),
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                text = stringResource(R.string.profiles_shared_gateway_title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text =
                    pluralStringResource(
                        R.plurals.profiles_shared_gateway_count,
                        profiles.size,
                        profiles.size,
                    ),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = profiles.joinToString(" · "),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
            )
        }
    }
}
