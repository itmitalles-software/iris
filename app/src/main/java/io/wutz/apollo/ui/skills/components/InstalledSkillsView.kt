package io.wutz.apollo.ui.skills.components

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Extension
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.wutz.apollo.R
import io.wutz.apollo.data.model.Skill
import io.wutz.apollo.ui.common.ConfirmDialog
import io.wutz.apollo.ui.common.DetailDialog
import io.wutz.apollo.ui.common.EmptyState
import io.wutz.apollo.ui.common.ErrorState
import io.wutz.apollo.ui.common.FilterChipRow
import io.wutz.apollo.ui.common.SearchBar
import io.wutz.apollo.ui.common.SkeletonListState
import io.wutz.apollo.ui.common.asString
import io.wutz.apollo.ui.common.listItemSpacing
import io.wutz.apollo.ui.common.toDetailRows
import io.wutz.apollo.ui.skills.CATEGORY_ALL
import io.wutz.apollo.ui.skills.SkillFilter
import io.wutz.apollo.ui.skills.SkillListFilter
import io.wutz.apollo.ui.skills.SkillsUiState

@Composable
fun InstalledSkillsView(
    state: SkillsUiState,
    query: String,
    onQueryChange: (String) -> Unit,
    selectedStatus: SkillFilter,
    onStatusChange: (SkillFilter) -> Unit,
    selectedCategory: String?,
    onCategoryChange: (String) -> Unit,
    onToggle: (Skill) -> Unit,
    onEdit: (String) -> Unit,
    onUninstall: (String) -> Unit,
    onSetSourceFilter: (String?) -> Unit,
    sourceFilter: String?,
    isUninstalling: Boolean,
    uninstallingSkillName: String?,
    onRefresh: () -> Unit,
    onBrowseHub: () -> Unit,
) {
    var detailSkillName by rememberSaveable { mutableStateOf<String?>(null) }
    val showDetail = detailSkillName?.let { name -> state.skills.firstOrNull { it.name == name } }
    var skillToUninstall by rememberSaveable { mutableStateOf<String?>(null) }

    val categories =
        remember(state.skills) {
            SkillListFilter.extractCategories(state.skills)
        }
    val sources =
        remember(state.skills) {
            SkillListFilter.extractSources(state.skills)
        }

    val filteredSkills =
        remember(state.skills, query, selectedStatus, selectedCategory, sourceFilter) {
            SkillListFilter.filterSkills(
                skills = state.skills,
                query = query,
                selectedStatus = selectedStatus,
                selectedCategory = selectedCategory,
                sourceFilter = sourceFilter,
            )
        }

    Column(modifier = Modifier.fillMaxSize()) {
        SearchBar(
            query = query,
            onQueryChange = onQueryChange,
            placeholder = stringResource(R.string.skills_search_placeholder),
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
        )

        FilterChipRow(
            chips = SkillFilter.entries.toList(),
            selectedChip = selectedStatus,
            onChipSelected = onStatusChange,
            chipLabel = { chip ->
                Text(
                    text =
                        if (chip == SkillFilter.ALL_STATUSES) {
                            stringResource(R.string.skills_category_all)
                        } else {
                            stringResource(chip.labelRes)
                        },
                )
            },
        )

        if (categories.isNotEmpty() || sources.isNotEmpty()) {
            // The "all" chip keeps the CATEGORY_ALL key so the filter matches in every locale; only its label is translated.
            FilterChipRow(
                chips = listOf(CATEGORY_ALL) + categories,
                selectedChip = selectedCategory,
                onChipSelected = onCategoryChange,
                chipLabel = { category ->
                    Text(if (category == CATEGORY_ALL) stringResource(R.string.skills_category_all) else category)
                },
            )
            if (sources.isNotEmpty()) {
                FilterChipRow(
                    chips = listOf<String?>(null) + sources,
                    selectedChip = sourceFilter,
                    onChipSelected = onSetSourceFilter,
                    chipLabel = { source ->
                        Text(
                            text = source?.let { skillSourceLabel(it) } ?: stringResource(R.string.skills_source_all),
                            style = MaterialTheme.typography.labelSmall,
                        )
                    },
                )
            }
        }

        when {
            state.isLoading -> {
                SkeletonListState()
            }

            state.errorMessage != null -> {
                ErrorState(
                    message = state.errorMessage.asString(),
                    onRetry = onRefresh,
                )
            }

            filteredSkills.isEmpty() -> {
                EmptyState(
                    icon = Icons.Filled.Extension,
                    title = stringResource(R.string.skills_empty_message),
                    actionLabel = stringResource(R.string.empty_action_browse_hub),
                    onAction = onBrowseHub,
                )
            }

            else -> {
                LazyColumn(
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                    verticalArrangement = listItemSpacing,
                ) {
                    itemsIndexed(
                        filteredSkills,
                        key = { index, skill -> "${skill.name}:${skill.source ?: "unknown"}:$index" },
                    ) { _, skill ->
                        SkillCard(
                            skill = skill,
                            onToggle = { onToggle(skill) },
                            onAction = { onEdit(skill.name) },
                            onUninstall =
                                if (skill.source == "hub") {
                                    { skillToUninstall = skill.name }
                                } else {
                                    null
                                },
                            isUninstalling = isUninstalling && uninstallingSkillName == skill.name,
                            onClick = { detailSkillName = skill.name },
                        )
                    }
                }
            }
        }
    }

    skillToUninstall?.let { name ->
        ConfirmDialog(
            title = stringResource(R.string.skills_uninstall_confirm_title, name),
            message = stringResource(R.string.skills_uninstall_confirm_msg),
            onConfirm = {
                skillToUninstall = null
                onUninstall(name)
            },
            onDismiss = { skillToUninstall = null },
            confirmText = stringResource(R.string.plugins_action_uninstall),
            isDestructive = true,
        )
    }

    showDetail?.let { skill ->
        DetailDialog(
            title = skill.name,
            rows = skill.copy(source = skill.source?.let { skillSourceLabel(it) }).toDetailRows(),
            onDismiss = { detailSkillName = null },
        )
    }
}
