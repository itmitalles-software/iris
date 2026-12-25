package io.wutz.apollo.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.wutz.apollo.R
import io.wutz.apollo.data.config.CleartextPolicy
import io.wutz.apollo.data.config.ConnectionProfile
import io.wutz.apollo.data.config.ServerEndpoint
import io.wutz.apollo.data.config.resolveBaseUrl
import io.wutz.apollo.data.local.AuthManager
import io.wutz.apollo.data.local.ComposerDraftStore
import io.wutz.apollo.data.local.SessionListCacheStore
import io.wutz.apollo.data.model.BusySendMode
import io.wutz.apollo.data.remote.ApiClient
import io.wutz.apollo.data.remote.NetworkResult
import io.wutz.apollo.data.remote.safeApiCall
import io.wutz.apollo.data.session.ProfileSwitchCoordinator
import io.wutz.apollo.data.ws.HermesWsClient
import io.wutz.apollo.data.ws.HermesWsConnection
import io.wutz.apollo.theme.AccentMode
import io.wutz.apollo.theme.DEFAULT_ACCENT_HUE
import io.wutz.apollo.theme.DEFAULT_ACCENT_MODE
import io.wutz.apollo.theme.ThemePreference
import io.wutz.apollo.theme.ThemePreset
import io.wutz.apollo.ui.common.toUiText
import io.wutz.apollo.util.UiText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class SettingsUiState(
    val baseUrl: String = ServerEndpoint.DEFAULT_BASE_URL,
    val transportWarning: String? = null,
    val token: String = "",
    val autoReconnect: Boolean = true,
    val restoreLastSession: Boolean = false,
    val themePreference: ThemePreference = ThemePreference.DARK,
    val useDynamicColors: Boolean = false,
    val themePreset: ThemePreset = ThemePreset.APOLLO,
    val accentMode: AccentMode = DEFAULT_ACCENT_MODE,
    val accentHue: Int = DEFAULT_ACCENT_HUE,
    val isTesting: Boolean = false,
    val testResult: UiText? = null,
    val isSaved: Boolean = false,
    val typingEffectEnabled: Boolean = false,
    val busySendMode: BusySendMode = BusySendMode.CORRECT,
    val typingEffectDelayMs: Int = 30,
    val chatFontScale: Float = 1.0f,
    val messageStatsEnabled: Boolean = false,
    val showUserMessageTokens: Boolean = true,
    val showAssistantMessageTokens: Boolean = true,
    val showTokensPerSecond: Boolean = true,
    val showModelProvider: Boolean = false,
    val keepConnectedInBackground: Boolean = false,
    val notifySessionCompletions: Boolean = false,
    val profiles: List<ConnectionProfile> = emptyList(),
    val selectedProfileId: String? = null,
    val renameProfileName: String = "",
    val appLanguage: String = "system",
    // Profile add/edit dialog
    val showProfileDialog: Boolean = false,
    val editingProfileId: String? = null,
    val dialogProfileName: String = "",
    val dialogProfileBaseUrl: String = ServerEndpoint.DEFAULT_BASE_URL,
    val dialogProfileToken: String = "",
    val dialogProfileError: String? = null,
    // Delete confirmation
    val showDeleteConfirm: Boolean = false,
    val profileToDeleteId: String? = null,
    val profileToDeleteName: String = "",
    val navigateToLogin: Boolean = false,
)

/** Outlives the settings pages, so closing them right after a logout does not cancel the cache wipe. */
private val logoutScope = CoroutineScope(SupervisorJob())

class SettingsViewModel(
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val wsClient: HermesWsConnection = HermesWsClient,
) : ViewModel() {
    private val _uiState = MutableStateFlow(SettingsUiState())
    val uiState: StateFlow<SettingsUiState> = _uiState.asStateFlow()
    private var connectionUpdate: Job? = null
    private var connectionTest: Job? = null

    init {
        viewModelScope.launch(ioDispatcher) {
            loadSettings()
        }
    }

    private suspend fun loadSettings() {
        val selectedId = AuthManager.getSelectedProfileId()
        val baseUrl = AuthManager.getBaseUrl()
        val token = AuthManager.getToken() ?: ""
        val autoReconnect = AuthManager.isAutoReconnect()
        val restoreLastSession = AuthManager.isRestoreLastSession()
        val themePreference = AuthManager.getThemePreference()
        val useDynamicColors = AuthManager.isUseDynamicColors()
        val themePreset = AuthManager.getThemePreset()
        val accentMode = AuthManager.getAccentMode()
        val accentHue = AuthManager.getAccentHue()
        val typingEffectEnabled = AuthManager.isTypingEffectEnabled()
        val busySendMode = AuthManager.getBusySendMode()
        val typingEffectDelayMs = AuthManager.getTypingEffectDelayMs()
        val chatFontScale = AuthManager.getChatFontScale()
        val messageStatsEnabled = AuthManager.isMessageStatsEnabled()
        val showUserMessageTokens = AuthManager.isUserMessageTokensEnabled()
        val showAssistantMessageTokens = AuthManager.isAssistantMessageTokensEnabled()
        val showTokensPerSecond = AuthManager.isTokensPerSecondEnabled()
        val showModelProvider = AuthManager.isModelProviderShown()
        val keepConnectedInBackground = AuthManager.isKeepConnectedInBackground()
        val notifySessionCompletions = AuthManager.isNotifySessionCompletions()
        val profiles = AuthManager.getConnectionProfiles()
        val appLanguage = AuthManager.getAppLanguage()
        val renameProfileName =
            profiles.firstOrNull { p -> p.id == selectedId }?.name ?: ""
        val transportWarning =
            runCatching {
                ServerEndpoint.parse(baseUrl, CleartextPolicy.ALLOW_WITH_WARNING).securityWarning
            }.getOrNull()
        _uiState.update {
            it.copy(
                baseUrl = baseUrl,
                transportWarning = transportWarning,
                token = token,
                autoReconnect = autoReconnect,
                restoreLastSession = restoreLastSession,
                themePreference = themePreference,
                useDynamicColors = useDynamicColors,
                themePreset = themePreset,
                accentMode = accentMode,
                accentHue = accentHue,
                typingEffectEnabled = typingEffectEnabled,
                busySendMode = busySendMode,
                typingEffectDelayMs = typingEffectDelayMs,
                chatFontScale = chatFontScale,
                messageStatsEnabled = messageStatsEnabled,
                showUserMessageTokens = showUserMessageTokens,
                showAssistantMessageTokens = showAssistantMessageTokens,
                showTokensPerSecond = showTokensPerSecond,
                showModelProvider = showModelProvider,
                keepConnectedInBackground = keepConnectedInBackground,
                notifySessionCompletions = notifySessionCompletions,
                profiles = profiles,
                selectedProfileId = selectedId,
                renameProfileName = renameProfileName,
                appLanguage = appLanguage,
            )
        }
    }

    // #62: a probe belongs to one connection. Invalidate it immediately on a change and let
    // any new probe wait for the coordinator to finish rebuilding the client.
    private fun updateConnection(update: suspend () -> Unit) {
        clearConnectionTest()
        val previous = connectionUpdate
        connectionUpdate =
            viewModelScope.launch(ioDispatcher) {
                // Preserve tap order even when IO dispatches two profile switches out of order.
                previous?.join()
                update()
                loadSettings()
            }
    }

    fun selectProfile(profileId: String?) {
        updateConnection {
            // The coordinator re-homes EVERYTHING: selection + Retrofit +
            // WebSocket re-dial, so chat doesn't stay glued to the previous
            // server (issue: split-brain after connection-profile switch).
            ProfileSwitchCoordinator.switchConnectionProfile(profileId)
        }
    }

    fun deleteProfile(profileId: String) {
        // Read before saving: a list without the selected profile clears the selection (selfHealed).
        val wasSelected = AuthManager.getSelectedProfileId() == profileId
        val updatedProfiles = AuthManager.getConnectionProfiles().filter { it.id != profileId }
        // Never leave selection null (issue #478): if the deleted profile was selected, fall back to the
        // default profile, or to the first one left when there is no default.
        val fallbackId =
            updatedProfiles.firstOrNull { it.id == AuthManager.DEFAULT_PROFILE_ID }?.id
                ?: updatedProfiles.firstOrNull()?.id
                ?: AuthManager.DEFAULT_PROFILE_ID
        // The deleted server's session cookie goes with it, while its cookie store is still the active one.
        if (wasSelected) AuthManager.setSessionCookie(null)
        AuthManager.saveConnectionProfiles(updatedProfiles)
        AuthManager.setProfileToken(profileId, null)
        AuthManager.clearLastOpenedSessionIdsForConnection(profileId)
        if (wasSelected) {
            if (updatedProfiles.isEmpty()) AuthManager.ensureDefaultProfile()
            // Right away, not only in the coordinator below: until then the deleted server's token stays in
            // memory and would go to the fallback server.
            AuthManager.setSelectedProfileId(fallbackId)
            // The active Hermes profile existed only on the deleted server.
            AuthManager.setActiveProfileId(null)
        }
        updateConnection {
            if (wasSelected) {
                // Same re-home as a manual switch: the WebSocket must leave
                // the deleted server too, or chat keeps its stale socket.
                ProfileSwitchCoordinator.switchConnectionProfile(fallbackId)
            } else {
                ApiClient.rebuild()
            }
        }
    }

    // ── Profile add/edit dialog ──────────────────────────────────────────

    fun openAddProfile() {
        _uiState.update {
            it.copy(
                showProfileDialog = true,
                editingProfileId = null,
                dialogProfileName = "",
                dialogProfileBaseUrl = ServerEndpoint.DEFAULT_BASE_URL,
                dialogProfileToken = "",
                dialogProfileError = null,
            )
        }
    }

    fun openEditProfile(profileId: String) {
        val profile = AuthManager.getConnectionProfiles().firstOrNull { it.id == profileId } ?: return
        val token = AuthManager.getProfileToken(profileId) ?: ""
        _uiState.update {
            it.copy(
                showProfileDialog = true,
                editingProfileId = profileId,
                dialogProfileName = profile.name,
                dialogProfileBaseUrl = profile.resolveBaseUrl(AuthManager.getBaseUrl()),
                dialogProfileToken = token,
                dialogProfileError = null,
            )
        }
    }

    fun closeProfileDialog() {
        _uiState.update { it.copy(showProfileDialog = false, editingProfileId = null) }
    }

    fun onDialogProfileNameChange(value: String) {
        _uiState.update { it.copy(dialogProfileName = value) }
    }

    fun onDialogProfileBaseUrlChange(value: String) {
        val trimmed = value.trim()
        val error =
            runCatching {
                ServerEndpoint.parse(trimmed, CleartextPolicy.ALLOW_WITH_WARNING)
            }.exceptionOrNull()?.message
        _uiState.update { it.copy(dialogProfileBaseUrl = trimmed, dialogProfileError = error) }
    }

    fun onDialogProfileTokenChange(value: String) {
        _uiState.update { it.copy(dialogProfileToken = value.trim()) }
    }

    fun saveProfileFromDialog() {
        val state = _uiState.value
        val name = state.dialogProfileName.trim()
        val baseUrl = state.dialogProfileBaseUrl.trim()

        if (name.isBlank()) return
        val normalized =
            runCatching {
                ServerEndpoint.parse(baseUrl, CleartextPolicy.ALLOW_WITH_WARNING).baseUrl.toString()
            }.getOrNull() ?: return
        val token = state.dialogProfileToken

        val profiles = AuthManager.getConnectionProfiles().toMutableList()
        val editingId = state.editingProfileId
        val activeEndpointChanged =
            editingId != null &&
                editingId == AuthManager.getSelectedProfileId() &&
                profiles.firstOrNull { it.id == editingId }?.resolveBaseUrl(AuthManager.getBaseUrl()) != normalized

        if (editingId != null) {
            // Update existing profile
            val index = profiles.indexOfFirst { it.id == editingId }
            if (index == -1) return
            val oldToken = AuthManager.getProfileToken(editingId)
            profiles[index] = profiles[index].copy(name = name, baseUrl = normalized)
            AuthManager.saveConnectionProfiles(profiles)
            if (token != oldToken) {
                AuthManager.setProfileToken(editingId, token)
            }
        } else {
            // Add new profile
            val newProfile =
                ConnectionProfile(
                    name = name,
                    baseUrl = normalized,
                    wsAuthParam = "token",
                )
            profiles.add(newProfile)
            AuthManager.saveConnectionProfiles(profiles)
            AuthManager.setProfileToken(newProfile.id, "")
            _uiState.update { it.copy(navigateToLogin = true) }
        }

        closeProfileDialog()
        updateConnection {
            withContext(NonCancellable) {
                if (editingId == null) {
                    ProfileSwitchCoordinator.prepareConnectionProfile(profiles.last().id)
                } else if (editingId == AuthManager.getSelectedProfileId()) {
                    if (activeEndpointChanged) AuthManager.setActiveProfileId(null)
                    // Endpoint/auth changes on the active connection must move the socket too.
                    ProfileSwitchCoordinator.switchConnectionProfile(editingId)
                } else {
                    ApiClient.rebuild()
                }
            }
        }
    }

    fun onCustomHeadersSaved() {
        val editedEndpoint = ServerEndpoint.parseForBuild(_uiState.value.dialogProfileBaseUrl)
        if (editedEndpoint.baseUrl == AuthManager.endpointForBuild().baseUrl) {
            clearConnectionTest()
            ApiClient.rebuild()
            wsClient.disconnect()
            wsClient.connect()
        }
    }

    // ── Delete confirmation ──────────────────────────────────────────────

    fun requestDeleteProfile(profileId: String) {
        val profile = AuthManager.getConnectionProfiles().firstOrNull { it.id == profileId }
        _uiState.update {
            it.copy(
                showDeleteConfirm = true,
                profileToDeleteId = profileId,
                profileToDeleteName = profile?.name ?: "",
            )
        }
    }

    fun confirmDeleteProfile() {
        val profileId = _uiState.value.profileToDeleteId ?: return
        deleteProfile(profileId)
        _uiState.update {
            it.copy(showDeleteConfirm = false, profileToDeleteId = null, profileToDeleteName = "")
        }
    }

    fun cancelDeleteProfile() {
        _uiState.update {
            it.copy(showDeleteConfirm = false, profileToDeleteId = null, profileToDeleteName = "")
        }
    }

    fun onBaseUrlChange(value: String) {
        val trimmed = value.trim()
        val transportWarning =
            runCatching {
                ServerEndpoint.parse(trimmed, CleartextPolicy.ALLOW_WITH_WARNING).securityWarning
            }.getOrNull()
        _uiState.update { it.copy(baseUrl = trimmed, transportWarning = transportWarning, isSaved = false) }
    }

    fun onTokenChange(value: String) {
        _uiState.update { it.copy(token = value.trim(), isSaved = false) }
    }

    fun onAutoReconnectChange(enabled: Boolean) {
        _uiState.update { it.copy(autoReconnect = enabled, isSaved = false) }
        AuthManager.setAutoReconnect(enabled)
    }

    fun onRestoreLastSessionChange(enabled: Boolean) {
        _uiState.update { it.copy(restoreLastSession = enabled, isSaved = false) }
        AuthManager.setRestoreLastSession(enabled)
    }

    fun onThemeChange(theme: ThemePreference) {
        _uiState.update { it.copy(themePreference = theme, isSaved = false) }
        AuthManager.setThemePreference(theme)
    }

    fun onUseDynamicColorsChange(enabled: Boolean) {
        _uiState.update { it.copy(useDynamicColors = enabled, isSaved = false) }
        AuthManager.setUseDynamicColors(enabled)
    }

    fun onThemePresetChange(preset: ThemePreset) {
        _uiState.update { it.copy(themePreset = preset, isSaved = false) }
        AuthManager.setThemePreset(preset)
    }

    /** The neutral default; the stored custom hue stays for the next slider move. */
    fun onNeutralAccentSelected() {
        _uiState.update { it.copy(accentMode = AccentMode.NEUTRAL, isSaved = false) }
        AuthManager.setAccent(AccentMode.NEUTRAL, _uiState.value.accentHue)
    }

    /** One accent per screen; the stored custom hue stays for the next slider move. */
    fun onColorfulAccentSelected() {
        _uiState.update { it.copy(accentMode = AccentMode.COLORFUL, isSaved = false) }
        AuthManager.setAccent(AccentMode.COLORFUL, _uiState.value.accentHue)
    }

    /** A hue from the rainbow slider: switches to the custom accent. */
    fun onAccentHueChange(hue: Int) {
        val normalized = hue.mod(360)
        _uiState.update { it.copy(accentMode = AccentMode.CUSTOM, accentHue = normalized, isSaved = false) }
        AuthManager.setAccent(AccentMode.CUSTOM, normalized)
    }

    fun onAppLanguageChange(code: String) {
        _uiState.update { it.copy(appLanguage = code, isSaved = false) }
        AuthManager.setAppLanguage(code)
    }

    fun onTypingEffectEnabledChange(enabled: Boolean) {
        _uiState.update { it.copy(typingEffectEnabled = enabled, isSaved = false) }
        AuthManager.setTypingEffectEnabled(enabled)
    }

    fun onBusySendModeChange(mode: BusySendMode) {
        _uiState.update { it.copy(busySendMode = mode, isSaved = false) }
        AuthManager.setBusySendMode(mode)
    }

    fun onTypingEffectDelayMsChange(delayMs: Int) {
        _uiState.update { it.copy(typingEffectDelayMs = delayMs, isSaved = false) }
        AuthManager.setTypingEffectDelayMs(delayMs)
    }

    fun onChatFontScaleChange(scale: Float) {
        _uiState.update { it.copy(chatFontScale = scale, isSaved = false) }
        AuthManager.setChatFontScale(scale)
    }

    fun onMessageStatsEnabledChange(enabled: Boolean) {
        _uiState.update { it.copy(messageStatsEnabled = enabled, isSaved = false) }
        AuthManager.setMessageStatsEnabled(enabled)
    }

    fun onUserMessageTokensChange(enabled: Boolean) {
        _uiState.update { it.copy(showUserMessageTokens = enabled, isSaved = false) }
        AuthManager.setUserMessageTokensEnabled(enabled)
    }

    fun onAssistantMessageTokensChange(enabled: Boolean) {
        _uiState.update { it.copy(showAssistantMessageTokens = enabled, isSaved = false) }
        AuthManager.setAssistantMessageTokensEnabled(enabled)
    }

    fun onTokensPerSecondChange(enabled: Boolean) {
        _uiState.update { it.copy(showTokensPerSecond = enabled, isSaved = false) }
        AuthManager.setTokensPerSecondEnabled(enabled)
    }

    fun onShowModelProviderChange(enabled: Boolean) {
        _uiState.update { it.copy(showModelProvider = enabled, isSaved = false) }
        AuthManager.setModelProviderShown(enabled)
    }

    fun onKeepConnectedInBackgroundChange(enabled: Boolean) {
        _uiState.update { it.copy(keepConnectedInBackground = enabled) }
        AuthManager.setKeepConnectedInBackground(enabled)
    }

    fun onNotifySessionCompletionsChange(enabled: Boolean) {
        _uiState.update { it.copy(notifySessionCompletions = enabled) }
        AuthManager.setNotifySessionCompletions(enabled)
    }

    /** Reconcile the chat shortcut with changes made through Settings or another screen. */
    fun refreshKeepConnectedInBackground() {
        val enabled = AuthManager.isKeepConnectedInBackground()
        _uiState.update { it.copy(keepConnectedInBackground = enabled) }
    }

    /**
     * Clear all auth credentials — logs out and returns to landing screen. [clearCachedUserData]
     * then removes the cached transcripts and analytics (see `clearCachedUserDataOnLogout`).
     */
    fun logout(clearCachedUserData: suspend () -> Unit) {
        clearConnectionTest()
        wsClient.disconnect(clearPendingMessages = true)
        AuthManager.setToken(null)
        AuthManager.setSessionCookie(null)
        AuthManager.setWsAuthParam("token")
        AuthManager.clearLastOpenedSessionId()
        SessionListCacheStore.clear()
        ComposerDraftStore.clear()
        // Not viewModelScope: the page closes right after a logout, which must not cancel the wipe.
        logoutScope.launch(ioDispatcher) {
            try {
                clearCachedUserData()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Best effort: the credentials are gone either way.
            }
        }
        // Don't rebuild ApiClient here — let the navigation complete first
    }

    fun save() {
        clearConnectionTest()
        val state = _uiState.value
        val normalized =
            runCatching {
                ServerEndpoint.parse(state.baseUrl, CleartextPolicy.ALLOW_WITH_WARNING).baseUrl.toString()
            }.getOrNull() ?: ServerEndpoint.DEFAULT_BASE_URL

        AuthManager.setBaseUrl(normalized)
        AuthManager.setToken(state.token)
        AuthManager.setAutoReconnect(state.autoReconnect)
        AuthManager.setRestoreLastSession(state.restoreLastSession)
        // B6 (Jun 18 2026, kanban t_86e9be9b): persist theme choice so it
        // survives a cold start (was previously dropped on save()).
        AuthManager.setThemePreference(state.themePreference)
        AuthManager.setUseDynamicColors(state.useDynamicColors)
        AuthManager.setThemePreset(state.themePreset)
        AuthManager.setAccent(state.accentMode, state.accentHue)
        AuthManager.setTypingEffectEnabled(state.typingEffectEnabled)
        AuthManager.setTypingEffectDelayMs(state.typingEffectDelayMs)
        AuthManager.setMessageStatsEnabled(state.messageStatsEnabled)
        AuthManager.setUserMessageTokensEnabled(state.showUserMessageTokens)
        AuthManager.setAssistantMessageTokensEnabled(state.showAssistantMessageTokens)
        AuthManager.setTokensPerSecondEnabled(state.showTokensPerSecond)
        AuthManager.setModelProviderShown(state.showModelProvider)
        AuthManager.setKeepConnectedInBackground(state.keepConnectedInBackground)
        ApiClient.rebuild()

        viewModelScope.launch(ioDispatcher) {
            loadSettings()
            _uiState.update { it.copy(isSaved = true) }
        }
    }

    fun clearConnectionTest() {
        connectionTest?.cancel()
        connectionTest = null
        _uiState.update { it.copy(isTesting = false, testResult = null) }
    }

    /**
     * Probe the active connection as it is persisted right now. It must not call [save]: that would write back
     * the snapshot loaded when this Activity-scoped ViewModel was created (an old token after a re-login, a
     * stale background-connection switch) and rebuild the client with it. Cookie logins have no token, so a
     * blank token is not an error here either.
     */
    fun testConnection() {
        connectionTest?.cancel()
        _uiState.update { it.copy(isTesting = true, testResult = null) }

        connectionTest =
            viewModelScope.launch {
                connectionUpdate?.join()
                val result =
                    withContext(ioDispatcher) {
                        safeApiCall { ApiClient.hermesApi.getStatus() }
                    }
                ensureActive()
                val message =
                    when (result) {
                        is NetworkResult.Success -> {
                            UiText.res(R.string.settings_test_connection_success)
                        }

                        is NetworkResult.Failure -> {
                            UiText.failure(R.string.connect_error_connection_failed, result.error.toUiText())
                        }
                    }
                _uiState.update { it.copy(isTesting = false, testResult = message) }
            }
    }
}
