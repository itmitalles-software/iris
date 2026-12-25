package io.wutz.apollo.ui.config

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.wutz.apollo.R
import io.wutz.apollo.data.local.AuthManager
import io.wutz.apollo.data.local.DataScope
import io.wutz.apollo.data.local.SwrCache
import io.wutz.apollo.data.model.ConfigSchemaResponse
import io.wutz.apollo.data.model.ConfigUpdateRequest
import io.wutz.apollo.data.model.UpdateRawConfigRequest
import io.wutz.apollo.data.remote.ApiClient
import io.wutz.apollo.data.remote.NetworkResult
import io.wutz.apollo.data.remote.safeApiCall
import io.wutz.apollo.data.session.ProfileSwitchCoordinator
import io.wutz.apollo.ui.common.ToastHost
import io.wutz.apollo.ui.common.clearToast
import io.wutz.apollo.ui.common.currentDataScopeOrNull
import io.wutz.apollo.ui.common.toUiText
import io.wutz.apollo.util.UiText
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

data class ConfigUiState(
    val isLoading: Boolean = false,
    val isSaving: Boolean = false,
    /** Flattened dot-path → value map (see [flattenConfig]). */
    val values: Map<String, JsonElement>? = null,
    val schema: ConfigSchemaResponse? = null,
    val defaults: Map<String, JsonElement>? = null,
    /** Config paths present but not covered by the schema (the "Other" tab). */
    val uncoveredPaths: List<String> = emptyList(),
    val path: String? = null,
    /** The raw config of the current server and profile; null until it has loaded. */
    val yamlText: String? = null,
    val modifiedKeys: Set<String> = emptySet(),
    val activeCategory: String = "",
    val searchQuery: String = "",
    val yamlMode: Boolean = false,
    val yamlIsLoading: Boolean = false,
    val yamlIsSaving: Boolean = false,
    val yamlErrorMessage: UiText? = null,
    val errorMessage: UiText? = null,
    val toastMessage: UiText? = null,
)

class ConfigViewModel(
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : ViewModel(),
    ToastHost {
    private val _uiState = MutableStateFlow(ConfigUiState())
    val uiState: StateFlow<ConfigUiState> = _uiState.asStateFlow()

    private var yamlLoadJob: Job? = null
    private val pendingChanges = mutableMapOf<String, JsonElement>()
    private val schemaCache = SwrCache<String, ConfigSchemaResponse>(maxCapacity = 10)
    private val defaultsCache = SwrCache<String, Map<String, JsonElement>>(maxCapacity = 10)

    init {
        // Scope transitions are driven by ProfileSwitchCoordinator (profile switch and
        // connection switch). An additional AuthManager.dataScopeFlow collector would
        // double-fire on the same transition and issue a duplicate loadAll().
        viewModelScope.launch {
            ProfileSwitchCoordinator.switched.collect {
                onDataScopeChanged(AuthManager.currentDataScope())
            }
        }
        viewModelScope.launch {
            ProfileSwitchCoordinator.connectionSwitched.collect {
                onDataScopeChanged(AuthManager.currentDataScope())
            }
        }
        loadAll()
    }

    private fun onDataScopeChanged(newScope: DataScope?) {
        pendingChanges.clear()
        _uiState.update {
            it.copy(
                values = null,
                schema = null,
                defaults = null,
                uncoveredPaths = emptyList(),
                path = null,
                yamlText = null,
                modifiedKeys = emptySet(),
                isSaving = false,
                yamlIsSaving = false,
                yamlIsLoading = false,
                yamlErrorMessage = null,
                errorMessage = null,
            )
        }
        // A scope switch must load the new context. The scoped caches mean this paints the
        // new scope's own entry instantly when one exists, then revalidates in the background.
        loadAll()
        // The editor must never show (or save) an empty or foreign text as the new scope's config.
        if (_uiState.value.yamlMode) loadYaml()
    }

    fun loadAll(forceRefresh: Boolean = false) {
        val requestScope = currentDataScopeOrNull()
        val scopeKey = requestScope?.inMemoryKey("schema") ?: ""
        if (forceRefresh && scopeKey.isNotBlank()) {
            schemaCache.remove(scopeKey)
            defaultsCache.remove(scopeKey)
        }
        val cachedSchema = if (scopeKey.isNotBlank()) schemaCache.get(scopeKey) else null
        val cachedDefaults = if (scopeKey.isNotBlank()) defaultsCache.get(scopeKey) else null
        val hasCachedData = _uiState.value.values != null
        if (!hasCachedData) {
            _uiState.update { it.copy(isLoading = true, errorMessage = null) }
        }
        viewModelScope.launch {
            try {
                coroutineScope {
                    val configDeferred = async(ioDispatcher) { safeApiCall { ApiClient.hermesApi.getConfig() } }
                    val schemaDeferred =
                        if (cachedSchema == null) {
                            async(ioDispatcher) { safeApiCall { ApiClient.hermesApi.getConfigSchema() } }
                        } else {
                            null
                        }
                    val defaultsDeferred =
                        if (cachedDefaults == null) {
                            async(ioDispatcher) { safeApiCall { ApiClient.hermesApi.getConfigDefaults() } }
                        } else {
                            null
                        }
                    val rawDeferred = async(ioDispatcher) { safeApiCall { ApiClient.hermesApi.getRawConfig() } }

                    val configResult = configDeferred.await()
                    val schema: ConfigSchemaResponse? =
                        (schemaDeferred?.await() as? NetworkResult.Success)?.data?.also {
                            if (scopeKey.isNotBlank()) schemaCache.put(scopeKey, it)
                        } ?: cachedSchema
                    val defaults: Map<String, JsonElement>? =
                        (defaultsDeferred?.await() as? NetworkResult.Success)?.data?.also {
                            if (scopeKey.isNotBlank()) defaultsCache.put(scopeKey, it)
                        } ?: cachedDefaults
                    val rawResult = rawDeferred.await()

                    val currentScope = currentDataScopeOrNull()
                    if (requestScope != null && currentScope != requestScope) return@coroutineScope

                    if (configResult is NetworkResult.Success) {
                        // Unsaved edits stay visible on top of the fresh server values, so the screen always
                        // shows exactly what the next Save sends (a reload never hides pending edits).
                        val values = withPendingChanges(flattenConfig(configResult.data))
                        val path = (rawResult as? NetworkResult.Success)?.data?.path

                        _uiState.update { state ->
                            val categories = schema?.category_order ?: emptyList()
                            val validCategory =
                                when {
                                    state.activeCategory.isNotBlank() && state.activeCategory in categories -> {
                                        state.activeCategory
                                    }

                                    categories.isNotEmpty() -> {
                                        categories.first()
                                    }

                                    else -> {
                                        state.activeCategory
                                    }
                                }
                            state.copy(
                                isLoading = false,
                                values = values,
                                schema = schema,
                                defaults = defaults,
                                uncoveredPaths =
                                    collectUncoveredPaths(
                                        values,
                                        schema?.fields?.keys ?: emptySet(),
                                    ),
                                path = path,
                                activeCategory = validCategory,
                                errorMessage = null,
                            )
                        }
                    } else if (!hasCachedData) {
                        val errorMsg =
                            (configResult as? NetworkResult.Failure)?.error?.toUiText()
                                ?: UiText.res(R.string.error_unknown)
                        _uiState.update {
                            it.copy(
                                isLoading = false,
                                errorMessage = UiText.res(R.string.config_msg_load_failed, errorMsg),
                            )
                        }
                    }
                }
            } catch (e: Exception) {
                val currentScope = currentDataScopeOrNull()
                if (requestScope != null && currentScope == requestScope && !hasCachedData) {
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            errorMessage = UiText.res(R.string.config_msg_load_failed, e.message.toString()),
                        )
                    }
                }
            }
        }
    }

    fun updateField(
        key: String,
        value: JsonElement,
    ) {
        pendingChanges[key] = value
        _uiState.update {
            it.copy(
                values = it.values?.toMutableMap()?.apply { this[key] = value },
                modifiedKeys = pendingChanges.keys.toSet(),
            )
        }
    }

    /** Reset ONE field to its default value (pending until Save). */
    fun resetField(key: String) {
        val state = _uiState.value
        val defaultVal = state.defaults?.get(key) ?: return
        pendingChanges[key] = defaultVal
        _uiState.update {
            it.copy(
                values = it.values?.toMutableMap()?.apply { this[key] = defaultVal },
                modifiedKeys = pendingChanges.keys.toSet(),
            )
        }
    }

    /** Clear a clearable field to blank (e.g. timezone → system default). */
    fun clearField(key: String) {
        val blank = JsonPrimitive("")
        pendingChanges[key] = blank
        _uiState.update {
            it.copy(
                values = it.values?.toMutableMap()?.apply { this[key] = blank },
                modifiedKeys = pendingChanges.keys.toSet(),
            )
        }
    }

    fun setActiveCategory(category: String) {
        _uiState.update { it.copy(activeCategory = category) }
    }

    fun setSearchQuery(query: String) {
        _uiState.update { it.copy(searchQuery = query) }
    }

    fun toggleYamlMode() {
        if (_uiState.value.yamlMode) {
            yamlLoadJob?.cancel()
            _uiState.update {
                it.copy(yamlMode = false, yamlText = null, yamlIsLoading = false, yamlErrorMessage = null)
            }
        } else {
            _uiState.update { it.copy(yamlMode = true) }
            loadYaml()
        }
    }

    /** Loads the raw config into the YAML editor. On failure [ConfigUiState.yamlText] stays null: nothing to edit. */
    fun loadYaml() {
        yamlLoadJob?.cancel()
        _uiState.update { it.copy(yamlText = null, yamlIsLoading = true, yamlErrorMessage = null) }
        yamlLoadJob =
            viewModelScope.launch {
                val result =
                    withContext(ioDispatcher) {
                        safeApiCall { ApiClient.hermesApi.getRawConfig() }
                    }
                val yaml = (result as? NetworkResult.Success)?.data?.yaml
                val error =
                    (result as? NetworkResult.Failure)?.error?.toUiText() ?: UiText.res(R.string.error_unknown)
                _uiState.update {
                    it.copy(
                        yamlIsLoading = false,
                        yamlText = yaml,
                        yamlErrorMessage =
                            if (yaml == null) UiText.res(R.string.config_msg_load_yaml_failed, error) else null,
                    )
                }
            }
    }

    /** Edits count only on top of a loaded config: a late keystroke must not stand in for one still loading. */
    fun setYamlText(text: String) {
        _uiState.update { if (it.yamlText == null) it else it.copy(yamlText = text) }
    }

    fun saveConfig() {
        if (pendingChanges.isEmpty()) return
        val requestScope = currentDataScopeOrNull()
        _uiState.update { it.copy(isSaving = true) }
        viewModelScope.launch {
            val changeset = buildChangeset(pendingChanges)
            val result =
                withContext(ioDispatcher) {
                    safeApiCall {
                        ApiClient.hermesApi.updateConfig(
                            ConfigUpdateRequest(config = changeset),
                        )
                    }
                }
            val currentScope = currentDataScopeOrNull()
            if (requestScope != null && currentScope != requestScope) return@launch
            when (result) {
                is NetworkResult.Success -> {
                    pendingChanges.clear()
                    val configResult =
                        withContext(ioDispatcher) {
                            safeApiCall { ApiClient.hermesApi.getConfig() }
                        }
                    val currentScopeAfterGet = currentDataScopeOrNull()
                    if (requestScope != null && currentScopeAfterGet != requestScope) return@launch
                    _uiState.update {
                        it.copy(
                            isSaving = false,
                            values =
                                (configResult as? NetworkResult.Success)?.data?.let(::flattenConfig)
                                    ?: it.values,
                            modifiedKeys = emptySet(),
                            toastMessage = UiText.res(R.string.config_msg_saved),
                        )
                    }
                }

                is NetworkResult.Failure -> {
                    _uiState.update {
                        it.copy(
                            isSaving = false,
                            toastMessage = UiText.failure(R.string.config_msg_save_failed, result.error.toUiText()),
                        )
                    }
                }
            }
        }
    }

    fun saveYamlConfig() {
        val yamlText = _uiState.value.yamlText ?: return
        val requestScope = currentDataScopeOrNull()
        _uiState.update { it.copy(yamlIsSaving = true) }
        viewModelScope.launch {
            val result =
                withContext(ioDispatcher) {
                    safeApiCall {
                        ApiClient.hermesApi.updateRawConfig(
                            UpdateRawConfigRequest(yaml_text = yamlText),
                        )
                    }
                }
            val currentScope = currentDataScopeOrNull()
            if (requestScope != null && currentScope != requestScope) return@launch
            when (result) {
                is NetworkResult.Success -> {
                    val configResult =
                        withContext(ioDispatcher) {
                            safeApiCall { ApiClient.hermesApi.getConfig() }
                        }
                    val currentScopeAfterGet = currentDataScopeOrNull()
                    if (requestScope != null && currentScopeAfterGet != requestScope) return@launch
                    _uiState.update {
                        it.copy(
                            yamlIsSaving = false,
                            values =
                                (configResult as? NetworkResult.Success)
                                    ?.data
                                    ?.let { data -> withPendingChanges(flattenConfig(data)) }
                                    ?: it.values,
                            toastMessage = UiText.res(R.string.config_msg_yaml_saved),
                        )
                    }
                }

                is NetworkResult.Failure -> {
                    _uiState.update {
                        it.copy(
                            yamlIsSaving = false,
                            toastMessage =
                                UiText.failure(
                                    R.string.config_msg_save_yaml_failed,
                                    result.error.toUiText(),
                                ),
                        )
                    }
                }
            }
        }
    }

    fun resetCategoryToDefaults(category: String) {
        val state = _uiState.value
        val schema = state.schema ?: return
        val defaults = state.defaults ?: return

        val categoryFields =
            schema.fields.filter { (_, field) ->
                (field.category ?: "general") == category
            }

        var count = 0
        val updatedValues = state.values?.toMutableMap()
        for ((key, _) in categoryFields) {
            val defaultVal = defaults[key]
            if (defaultVal != null) {
                pendingChanges[key] = defaultVal
                updatedValues?.set(key, defaultVal)
                count++
            }
        }
        _uiState.update {
            it.copy(
                values = updatedValues ?: it.values,
                modifiedKeys = pendingChanges.keys.toSet(),
            )
        }

        if (count > 0) {
            _uiState.update {
                it.copy(toastMessage = UiText.plural(R.plurals.config_msg_reset_fields, count))
            }
        }
    }

    /** [values] with the unsaved form edits applied, so displayed values match what Save will send. */
    private fun withPendingChanges(values: Map<String, JsonElement>): Map<String, JsonElement> =
        if (pendingChanges.isEmpty()) values else values + pendingChanges

    override fun clearToast() {
        _uiState.clearToast { copy(toastMessage = it) }
    }

    /** Build a nested JSON changeset from dot-path pending changes. */
    private fun buildChangeset(changes: Map<String, JsonElement>): Map<String, JsonElement> {
        val root = mutableMapOf<String, Any>()
        for ((dotPath, value) in changes) {
            val parts = dotPath.split(".")
            var current = root
            for (i in 0 until parts.size - 1) {
                val key = parts[i]
                val existing = current[key]
                if (existing !is MutableMap<*, *>) {
                    val newMap = mutableMapOf<String, Any>()
                    current[key] = newMap
                    current = newMap
                } else {
                    @Suppress("UNCHECKED_CAST")
                    current = existing as MutableMap<String, Any>
                }
            }
            current[parts.last()] = value
        }

        fun toJsonObject(map: Map<String, Any>): Map<String, JsonElement> =
            map.mapValues { (_, v) ->
                if (v is Map<*, *>) {
                    @Suppress("UNCHECKED_CAST")
                    JsonObject(toJsonObject(v as Map<String, Any>))
                } else {
                    v as JsonElement
                }
            }

        return toJsonObject(root)
    }
}
