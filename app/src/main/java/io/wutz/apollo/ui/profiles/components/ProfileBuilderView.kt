package io.wutz.apollo.ui.profiles.components

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Delete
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
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import io.wutz.apollo.R
import io.wutz.apollo.data.model.CreateProfileRequest
import io.wutz.apollo.data.model.HubSkill
import io.wutz.apollo.data.model.McpServerConfigInput
import io.wutz.apollo.data.model.ModelProvider
import io.wutz.apollo.ui.common.Button
import io.wutz.apollo.ui.common.OutlinedButton
import io.wutz.apollo.ui.common.TextButton
import io.wutz.apollo.ui.profiles.ProfilesUiState
import io.wutz.apollo.ui.profiles.ProfilesViewModel
import io.wutz.apollo.util.SharedJson

@Composable
fun ProfileBuilderView(
    state: ProfilesUiState,
    viewModel: ProfilesViewModel,
    step: Int,
    onStepChange: (Int) -> Unit,
    onClose: () -> Unit,
) {
    // Everything entered survives Activity recreation (rotation, dark mode, language).
    // Step 1: Identity
    var name by rememberSaveable { mutableStateOf("") }
    var description by rememberSaveable { mutableStateOf("") }

    // Step 2: Model Config
    var selectedProvider by rememberSaveable { mutableStateOf("") }
    var selectedModel by rememberSaveable { mutableStateOf("") }

    // Step 3: Skills
    var useDefaultSkills by rememberSaveable { mutableStateOf(true) }
    var selectedSkills by rememberSaveable(stateSaver = StringSetSaver) { mutableStateOf(emptySet()) }
    var addedHubSkills by rememberSaveable(stateSaver = HubSkillsSaver) { mutableStateOf(emptyMap()) }

    // Step 4: MCP Servers
    var mcpServers by rememberSaveable(stateSaver = McpServersSaver) { mutableStateOf(emptyList()) }

    val nameError = if (name.isNotBlank()) validateProfileName(name) else null

    Column(
        modifier =
            Modifier
                .fillMaxSize()
                .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        // Step Indicator / Stepper Header
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.profiles_builder_step_indicator, step),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary,
            )
            Text(
                text =
                    when (step) {
                        1 -> stringResource(R.string.profiles_builder_step_identity)
                        2 -> stringResource(R.string.profiles_builder_step_model)
                        3 -> stringResource(R.string.profiles_builder_step_skills)
                        4 -> stringResource(R.string.profiles_builder_step_mcp)
                        else -> stringResource(R.string.profiles_builder_step_review)
                    },
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
            )
        }

        // Horizontal Progress indicator
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            for (i in 1..5) {
                Box(
                    modifier =
                        Modifier
                            .weight(1f)
                            .height(4.dp)
                            .clip(RoundedCornerShape(2.dp))
                            .background(
                                if (i <= step) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.surfaceVariant
                                },
                            ),
                )
            }
        }

        Box(
            modifier =
                Modifier
                    .weight(1f)
                    .fillMaxWidth(),
        ) {
            if (state.isLoadingBuilderData) {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator()
                }
            } else {
                when (step) {
                    1 -> {
                        IdentityStep(
                            name = name,
                            onNameChange = { name = it },
                            nameError = nameError,
                            description = description,
                            onDescriptionChange = { description = it },
                        )
                    }

                    2 -> {
                        ModelStep(
                            providers = state.modelProviders,
                            selectedProvider = selectedProvider,
                            onProviderChange = {
                                selectedProvider = it
                                selectedModel = ""
                            },
                            selectedModel = selectedModel,
                            onModelChange = { selectedModel = it },
                        )
                    }

                    3 -> {
                        SkillsStep(
                            availableSkills = state.availableSkills,
                            useDefaultSkills = useDefaultSkills,
                            onUseDefaultSkillsChange = { useDefaultSkills = it },
                            selectedSkills = selectedSkills,
                            onSelectedSkillsChange = { selectedSkills = it },
                            addedHubSkills = addedHubSkills,
                            onAddedHubSkillsChange = { addedHubSkills = it },
                            hubSearchResults = state.hubSearchResults,
                            isSearchingHub = state.isSearchingHub,
                            onSearchHub = viewModel::searchHub,
                        )
                    }

                    4 -> {
                        McpStep(
                            mcpServers = mcpServers,
                            onMcpServersChange = { mcpServers = it },
                        )
                    }

                    5 -> {
                        ReviewStep(
                            name = name,
                            description = description,
                            provider = selectedProvider,
                            model = selectedModel,
                            useDefaultSkills = useDefaultSkills,
                            selectedSkills = selectedSkills,
                            addedHubSkills = addedHubSkills,
                            mcpServers = mcpServers,
                        )
                    }
                }
            }
        }

        // Stepper Navigation Footer
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            if (step > 1) {
                OutlinedButton(onClick = { onStepChange(step - 1) }) {
                    Text(stringResource(R.string.profiles_builder_action_back))
                }
            } else {
                OutlinedButton(onClick = onClose) {
                    Text(stringResource(R.string.action_cancel))
                }
            }

            if (step < 5) {
                Button(
                    onClick = { onStepChange(step + 1) },
                    enabled =
                        when (step) {
                            1 -> name.isNotBlank() && nameError == null
                            else -> true
                        },
                ) {
                    Text(stringResource(R.string.profiles_builder_action_next))
                }
            } else {
                Button(
                    onClick = {
                        val req =
                            buildCreateProfileRequest(
                                name = name,
                                description = description,
                                provider = selectedProvider,
                                model = selectedModel,
                                selectedSkills = selectedSkills.takeUnless { useDefaultSkills },
                                hubSkills = addedHubSkills.keys.toList(),
                                mcpServers = mcpServers,
                            )
                        viewModel.createProfile(req)
                    },
                    enabled = !state.isLoading,
                ) {
                    if (state.isLoading) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            color = MaterialTheme.colorScheme.onPrimary,
                            strokeWidth = 2.dp,
                        )
                    } else {
                        Text(stringResource(R.string.profiles_builder_action_create))
                    }
                }
            }
        }
    }
}

private val StringSetSaver = listSaver<Set<String>, String>(save = { it.toList() }, restore = { it.toSet() })

/** The chosen hub skills, install id to display name. */
internal val HubSkillsSaver =
    listSaver<Map<String, String>, String>(
        save = { skills -> skills.flatMap { (id, name) -> listOf(id, name) } },
        restore = { saved -> saved.chunked(2).associate { (id, name) -> id to name } },
    )

/** [McpServerConfigInput] is no Bundle type, so the list is saved as JSON. */
internal val McpServersSaver: Saver<List<McpServerConfigInput>, String> =
    Saver(
        save = { SharedJson.ignoreUnknownKeys.encodeToString(it) },
        restore = { SharedJson.ignoreUnknownKeys.decodeFromString<List<McpServerConfigInput>>(it) },
    )

/**
 * The request for the wizard's input. [selectedSkills] is null for the default skills. The server reads an empty
 * `keep_skills` list as "keep all", so choosing no skill at all is sent as `no_skills`. [hubSkills] are install ids
 * ([HubSkill.installId]), because a name can exist in several sources.
 */
internal fun buildCreateProfileRequest(
    name: String,
    description: String,
    provider: String,
    model: String,
    selectedSkills: Set<String>?,
    hubSkills: List<String>,
    mcpServers: List<McpServerConfigInput>,
): CreateProfileRequest =
    CreateProfileRequest(
        name = name,
        description = description.ifBlank { null },
        provider = provider.ifBlank { null },
        model = model.ifBlank { null },
        mcp_servers = mcpServers.ifEmpty { null },
        keep_skills = selectedSkills?.sorted()?.ifEmpty { null },
        no_skills = if (selectedSkills?.isEmpty() == true) true else null,
        hub_skills = hubSkills.ifEmpty { null },
    )

/** Returns the error message resource for an invalid profile name, or null when it is valid. */
@StringRes
internal fun validateProfileName(name: String): Int? {
    if (!name.matches(Regex("^[a-zA-Z0-9_-]+$"))) {
        return R.string.profiles_name_invalid_chars
    }
    return null
}

@Composable
private fun IdentityStep(
    name: String,
    onNameChange: (String) -> Unit,
    @StringRes nameError: Int?,
    description: String,
    onDescriptionChange: (String) -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        OutlinedTextField(
            value = name,
            onValueChange = onNameChange,
            label = { Text(stringResource(R.string.profiles_builder_label_profile_name)) },
            placeholder = { Text("my-agent-profile") },
            isError = nameError != null,
            supportingText = nameError?.let { { Text(stringResource(it)) } },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
        )

        OutlinedTextField(
            value = description,
            onValueChange = onDescriptionChange,
            label = { Text(stringResource(R.string.profiles_builder_label_description)) },
            placeholder = { Text(stringResource(R.string.profile_builder_placeholder)) },
            modifier = Modifier.fillMaxWidth(),
            maxLines = 4,
        )
    }
}

@Composable
private fun ModelStep(
    providers: List<ModelProvider>,
    selectedProvider: String,
    onProviderChange: (String) -> Unit,
    selectedModel: String,
    onModelChange: (String) -> Unit,
) {
    Column(
        modifier =
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(
            text = stringResource(R.string.profiles_builder_title_provider),
            style = MaterialTheme.typography.titleSmall,
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            providers.forEach { provider ->
                val isSelected = selectedProvider == provider.slug
                OutlinedButton(
                    onClick = { onProviderChange(provider.slug) },
                    modifier = Modifier.weight(1f),
                    colors =
                        if (isSelected) {
                            ButtonDefaults.outlinedButtonColors(
                                containerColor = MaterialTheme.colorScheme.primaryContainer,
                            )
                        } else {
                            ButtonDefaults.outlinedButtonColors()
                        },
                ) {
                    Text(provider.name.uppercase())
                }
            }
        }

        if (selectedProvider.isNotBlank()) {
            val providerObj = providers.find { it.slug == selectedProvider }
            providerObj?.models?.let { models ->
                Text(
                    text = stringResource(R.string.profiles_builder_title_model),
                    style = MaterialTheme.typography.titleSmall,
                )
                Column(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    models.forEach { modelName ->
                        val isSelected = selectedModel == modelName
                        Card(
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .clickable { onModelChange(modelName) },
                            colors =
                                CardDefaults.cardColors(
                                    containerColor =
                                        if (isSelected) {
                                            MaterialTheme.colorScheme.secondaryContainer
                                        } else {
                                            MaterialTheme.colorScheme.surfaceVariant
                                        },
                                ),
                        ) {
                            Row(
                                modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .padding(16.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = modelName,
                                    style = MaterialTheme.typography.bodyLarge,
                                )
                                if (isSelected) {
                                    Icon(
                                        imageVector = Icons.Default.Check,
                                        contentDescription = stringResource(R.string.content_desc_selected),
                                        tint = MaterialTheme.colorScheme.secondary,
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

@Composable
private fun McpStep(
    mcpServers: List<McpServerConfigInput>,
    onMcpServersChange: (List<McpServerConfigInput>) -> Unit,
) {
    var showAddDialog by rememberSaveable { mutableStateOf(false) }

    Column(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.profiles_builder_mcp_title),
                style = MaterialTheme.typography.titleSmall,
            )
            Button(onClick = { showAddDialog = true }) {
                Text(stringResource(R.string.profiles_builder_mcp_add))
            }
        }

        if (mcpServers.isEmpty()) {
            Box(
                modifier =
                    Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = stringResource(R.string.profiles_builder_mcp_none),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            LazyColumn(
                modifier =
                    Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(mcpServers) { server ->
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Row(
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .padding(16.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column {
                                Text(
                                    text = server.name,
                                    style = MaterialTheme.typography.bodyLarge,
                                    fontWeight = FontWeight.Bold,
                                )
                                Text(
                                    text = stringResource(R.string.profile_transport, server.transport.uppercase()),
                                    style = MaterialTheme.typography.bodySmall,
                                )
                                if (server.transport == "sse") {
                                    Text(
                                        text = stringResource(R.string.profile_url, server.url.orEmpty()),
                                        style = MaterialTheme.typography.labelSmall,
                                    )
                                } else {
                                    Text(
                                        text = stringResource(R.string.profile_command, server.command ?: ""),
                                        style = MaterialTheme.typography.labelSmall,
                                    )
                                }
                            }
                            IconButton(
                                onClick = { onMcpServersChange(mcpServers - server) },
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Delete,
                                    contentDescription = stringResource(R.string.profile_remove_server),
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (showAddDialog) {
        AddMcpDialog(
            onDismiss = { showAddDialog = false },
            onAdd = { newServer ->
                onMcpServersChange(mcpServers + newServer)
                showAddDialog = false
            },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AddMcpDialog(
    onDismiss: () -> Unit,
    onAdd: (McpServerConfigInput) -> Unit,
) {
    var name by rememberSaveable { mutableStateOf("") }
    var transport by rememberSaveable { mutableStateOf("sse") }
    var url by rememberSaveable { mutableStateOf("") }
    var command by rememberSaveable { mutableStateOf("") }
    var argsInput by rememberSaveable { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.profiles_builder_mcp_dialog_title)) },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text(stringResource(R.string.profiles_builder_mcp_name)) },
                    placeholder = { Text("postgres-mcp") },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                )

                Text(
                    text = stringResource(R.string.profiles_builder_mcp_transport),
                    style = MaterialTheme.typography.labelMedium,
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(
                        onClick = { transport = "sse" },
                        modifier = Modifier.weight(1f),
                        colors =
                            if (transport == "sse") {
                                ButtonDefaults.outlinedButtonColors(
                                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                                )
                            } else {
                                ButtonDefaults.outlinedButtonColors()
                            },
                    ) {
                        Text(stringResource(R.string.profiles_builder_mcp_transport_sse))
                    }

                    OutlinedButton(
                        onClick = { transport = "stdio" },
                        modifier = Modifier.weight(1f),
                        colors =
                            if (transport == "stdio") {
                                ButtonDefaults.outlinedButtonColors(
                                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                                )
                            } else {
                                ButtonDefaults.outlinedButtonColors()
                            },
                    ) {
                        Text(stringResource(R.string.profiles_builder_mcp_transport_stdio))
                    }
                }

                if (transport == "sse") {
                    OutlinedTextField(
                        value = url,
                        onValueChange = { url = it },
                        label = { Text(stringResource(R.string.profiles_builder_mcp_sse_url)) },
                        placeholder = { Text("http://localhost:8000/sse") },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                    )
                } else {
                    OutlinedTextField(
                        value = command,
                        onValueChange = { command = it },
                        label = { Text(stringResource(R.string.profiles_builder_mcp_command)) },
                        placeholder = { Text("npx") },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                    )
                    OutlinedTextField(
                        value = argsInput,
                        onValueChange = { argsInput = it },
                        label = { Text(stringResource(R.string.profiles_builder_mcp_args)) },
                        placeholder = {
                            Text("-y, @modelcontextprotocol/server-postgres")
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val argsList =
                        if (argsInput.isNotBlank()) {
                            argsInput.split(",").map { it.trim() }
                        } else {
                            null
                        }
                    onAdd(
                        McpServerConfigInput(
                            name = name,
                            transport = transport,
                            url = if (transport == "sse") url else null,
                            command = if (transport == "stdio") command else null,
                            args = if (transport == "stdio") argsList else null,
                        ),
                    )
                },
                enabled =
                    name.isNotBlank() && (
                        (transport == "sse" && url.isNotBlank()) ||
                            (transport == "stdio" && command.isNotBlank())
                    ),
            ) {
                Text(stringResource(R.string.profiles_builder_action_add))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.action_cancel))
            }
        },
    )
}

@Composable
private fun ReviewStep(
    name: String,
    description: String,
    provider: String,
    model: String,
    useDefaultSkills: Boolean,
    selectedSkills: Set<String>,
    addedHubSkills: Map<String, String>,
    mcpServers: List<McpServerConfigInput>,
) {
    Column(
        modifier =
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp)) {
                Text(
                    text = stringResource(R.string.profiles_builder_review_name),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = name,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                )

                if (description.isNotBlank()) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = stringResource(R.string.profiles_builder_review_description),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = description,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp)) {
                Text(
                    text = stringResource(R.string.profiles_builder_review_model_settings),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (provider.isNotBlank() && model.isNotBlank()) {
                    Text(
                        text = stringResource(R.string.profiles_builder_review_provider, provider),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Text(
                        text = stringResource(R.string.profiles_builder_review_model, model),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                } else {
                    Text(
                        text = stringResource(R.string.profiles_builder_review_system_defaults),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp)) {
                Text(
                    text = stringResource(R.string.profiles_builder_review_skills_title),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (useDefaultSkills) {
                    Text(
                        text = stringResource(R.string.profiles_builder_review_skills_default),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                } else {
                    Text(
                        text = stringResource(R.string.profiles_builder_review_skills_local, selectedSkills.size),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }

                if (addedHubSkills.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = stringResource(R.string.profiles_builder_review_skills_hub, addedHubSkills.size),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp)) {
                Text(
                    text = stringResource(R.string.profiles_builder_review_mcp_title),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (mcpServers.isNotEmpty()) {
                    mcpServers.forEach { server ->
                        Text(
                            text = "- ${server.name} (${server.transport.uppercase()})",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                } else {
                    Text(
                        text = stringResource(R.string.profiles_builder_review_mcp_none),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
        }
    }
}
