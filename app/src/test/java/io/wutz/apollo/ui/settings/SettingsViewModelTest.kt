package io.wutz.apollo.ui.settings

import androidx.lifecycle.viewModelScope
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.slot
import io.mockk.unmockkAll
import io.mockk.verify
import io.mockk.verifyOrder
import io.wutz.apollo.R
import io.wutz.apollo.data.config.ConnectionProfile
import io.wutz.apollo.data.local.AuthManager
import io.wutz.apollo.data.model.BusySendMode
import io.wutz.apollo.data.model.StatusResponse
import io.wutz.apollo.data.remote.ApiClient
import io.wutz.apollo.data.remote.HermesApiService
import io.wutz.apollo.data.session.ProfileSwitchCoordinator
import io.wutz.apollo.data.ws.HermesWsClient
import io.wutz.apollo.testutil.MainDispatcherRule
import io.wutz.apollo.theme.AccentMode
import io.wutz.apollo.theme.DEFAULT_ACCENT_HUE
import io.wutz.apollo.theme.DEFAULT_ACCENT_MODE
import io.wutz.apollo.theme.ThemePreference
import io.wutz.apollo.theme.ThemePreset
import io.wutz.apollo.ui.common.UiText
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import retrofit2.Response

/**
 * Tests for [SettingsViewModel] profile operations.
 *
 * TEST-05 (issue #292)
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SettingsViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()
    private val testDispatcher = mainDispatcherRule.dispatcher

    private var storedSelectedProfileId: String? = null

    private val testProfiles =
        listOf(
            ConnectionProfile(id = "prof-1", name = "Work", baseUrl = "http://10.0.0.1:9119/"),
            ConnectionProfile(id = "prof-2", name = "Home", baseUrl = "http://10.0.0.2:9220/"),
        )

    private fun createViewModel(): SettingsViewModel {
        val vm = SettingsViewModel(ioDispatcher = testDispatcher)
        testDispatcher.scheduler.advanceUntilIdle()
        return vm
    }

    @Test
    fun busySendDefaultLoadsAndSaves() {
        every { AuthManager.getBusySendMode() } returns BusySendMode.GUIDE
        val viewModel = createViewModel()
        assertEquals(BusySendMode.GUIDE, viewModel.uiState.value.busySendMode)

        viewModel.onBusySendModeChange(BusySendMode.QUEUE)
        assertEquals(BusySendMode.QUEUE, viewModel.uiState.value.busySendMode)
        verify(exactly = 1) { AuthManager.setBusySendMode(BusySendMode.QUEUE) }
    }

    @Test
    fun accentDefaultsToRainbowAndTheSliderSwitchesToCustom() {
        val viewModel = createViewModel()
        assertEquals(DEFAULT_ACCENT_MODE, viewModel.uiState.value.accentMode)
        assertEquals(DEFAULT_ACCENT_HUE, viewModel.uiState.value.accentHue)

        viewModel.onAccentHueChange(48)
        assertEquals(AccentMode.CUSTOM, viewModel.uiState.value.accentMode)
        assertEquals(48, viewModel.uiState.value.accentHue)
        verify(exactly = 1) { AuthManager.setAccent(AccentMode.CUSTOM, 48) }

        viewModel.onColorfulAccentSelected()
        assertEquals(AccentMode.COLORFUL, viewModel.uiState.value.accentMode)
        assertEquals("the custom hue is kept", 48, viewModel.uiState.value.accentHue)
        verify(exactly = 1) { AuthManager.setAccent(AccentMode.COLORFUL, 48) }

        viewModel.onNeutralAccentSelected()
        assertEquals(AccentMode.NEUTRAL, viewModel.uiState.value.accentMode)
        assertEquals("the custom hue is kept", 48, viewModel.uiState.value.accentHue)
        verify(exactly = 1) { AuthManager.setAccent(AccentMode.NEUTRAL, 48) }
    }

    @Test
    fun storedCustomAccentLoads() {
        every { AuthManager.getAccentMode() } returns AccentMode.CUSTOM
        every { AuthManager.getAccentHue() } returns 140
        val viewModel = createViewModel()
        assertEquals(AccentMode.CUSTOM, viewModel.uiState.value.accentMode)
        assertEquals(140, viewModel.uiState.value.accentHue)
    }

    @Test
    fun logoutWipesCachedUserDataOnceEvenAfterTheViewModelIsGone() {
        mockkObject(HermesWsClient)
        every { HermesWsClient.disconnect(any()) } returns Unit
        every { AuthManager.setSessionCookie(any()) } returns Unit
        every { AuthManager.setWsAuthParam(any()) } returns Unit
        val viewModel = createViewModel()
        var wipes = 0

        viewModel.logout { wipes++ }
        // Closing the page right after the logout must not cancel the wipe.
        viewModel.viewModelScope.cancel()
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(1, wipes)
        verify(exactly = 1) { AuthManager.setToken(null) }
        verify(exactly = 1) { HermesWsClient.disconnect(true) }
    }

    @Test
    fun failingWipeDoesNotBreakLogout() {
        mockkObject(HermesWsClient)
        every { HermesWsClient.disconnect(any()) } returns Unit
        every { AuthManager.setSessionCookie(any()) } returns Unit
        every { AuthManager.setWsAuthParam(any()) } returns Unit
        val viewModel = createViewModel()

        viewModel.logout { throw IllegalStateException("database locked") }
        testDispatcher.scheduler.advanceUntilIdle()

        verify(exactly = 1) { AuthManager.setToken(null) }
    }

    @Before
    fun setUp() {
        mockkObject(AuthManager)
        mockkObject(ApiClient)

        // Default stubs
        storedSelectedProfileId = null

        every { AuthManager.getHost() } returns "127.0.0.1"
        every { AuthManager.getPort() } returns 9119
        every { AuthManager.getBaseUrl() } returns "https://127.0.0.1:9119/"
        every { AuthManager.getAppLanguage() } returns "system"
        every { AuthManager.getToken() } returns ""
        every { AuthManager.isAutoReconnect() } returns true
        every { AuthManager.isRestoreLastSession() } returns false
        every { AuthManager.setRestoreLastSession(any()) } returns Unit
        every { AuthManager.clearLastOpenedSessionIdsForConnection(any()) } returns Unit
        every { AuthManager.clearLastOpenedSessionId() } returns Unit
        every { AuthManager.getThemePreference() } returns ThemePreference.SYSTEM
        every { AuthManager.isUseDynamicColors() } returns true
        every { AuthManager.getThemePreset() } returns ThemePreset.DEFAULT
        every { AuthManager.isTypingEffectEnabled() } returns true
        every { AuthManager.getBusySendMode() } returns io.wutz.apollo.data.model.BusySendMode.CORRECT
        every { AuthManager.setBusySendMode(any()) } returns Unit
        every { AuthManager.getTypingEffectDelayMs() } returns 30
        every { AuthManager.getChatFontScale() } returns 1.0f
        every { AuthManager.isMessageStatsEnabled() } returns false
        every { AuthManager.isUserMessageTokensEnabled() } returns true
        every { AuthManager.isAssistantMessageTokensEnabled() } returns true
        every { AuthManager.isTokensPerSecondEnabled() } returns true
        every { AuthManager.isModelProviderShown() } returns false
        every { AuthManager.isKeepConnectedInBackground() } returns false
        every { AuthManager.isNotifySessionCompletions() } returns false
        every { AuthManager.setNotifySessionCompletions(any()) } returns Unit
        every { AuthManager.getConnectionProfiles() } returns emptyList()
        every { AuthManager.getSelectedProfileId() } answers { storedSelectedProfileId }
        every { AuthManager.baseUrl() } returns "http://127.0.0.1:9119/"
        every { AuthManager.setBaseUrl(any()) } returns Unit
        every { AuthManager.setToken(any()) } returns Unit
        every { AuthManager.setAutoReconnect(any()) } returns Unit
        every { AuthManager.setThemePreference(any()) } returns Unit
        every { AuthManager.setUseDynamicColors(any()) } returns Unit
        every { AuthManager.setThemePreset(any()) } returns Unit
        every { AuthManager.getAccentMode() } returns DEFAULT_ACCENT_MODE
        every { AuthManager.getAccentHue() } returns DEFAULT_ACCENT_HUE
        every { AuthManager.setAccent(any(), any()) } returns Unit
        every { AuthManager.setTypingEffectEnabled(any()) } returns Unit
        every { AuthManager.setTypingEffectDelayMs(any()) } returns Unit
        every { AuthManager.setChatFontScale(any()) } returns Unit
        every { AuthManager.setMessageStatsEnabled(any()) } returns Unit
        every { AuthManager.setUserMessageTokensEnabled(any()) } returns Unit
        every { AuthManager.setAssistantMessageTokensEnabled(any()) } returns Unit
        every { AuthManager.setTokensPerSecondEnabled(any()) } returns Unit
        every { AuthManager.setModelProviderShown(any()) } returns Unit
        every { AuthManager.setKeepConnectedInBackground(any()) } returns Unit
        every { AuthManager.setSelectedProfileId(any()) } answers {
            storedSelectedProfileId = firstArg()
        }
        every { AuthManager.saveConnectionProfiles(any()) } returns Unit
        every { AuthManager.setProfileToken(any(), any()) } returns Unit
        every { AuthManager.getProfileToken(any()) } returns null
        every { AuthManager.ensureDefaultProfile() } returns Unit
        every { AuthManager.setActiveProfileId(any()) } returns Unit
        every { AuthManager.setSessionCookie(any()) } returns Unit

        // selectProfile/deleteProfile route the switch through the coordinator
        // (selection + Retrofit + WebSocket re-dial). Mirror the selection
        // side-effect like the real coordinator's setSelectedProfileId does,
        // so loadSettings() observes the new selection.
        mockkObject(ProfileSwitchCoordinator)
        coEvery { ProfileSwitchCoordinator.switchConnectionProfile(any()) } answers {
            storedSelectedProfileId = firstArg()
            Unit
        }
        coEvery { ProfileSwitchCoordinator.prepareConnectionProfile(any()) } answers {
            storedSelectedProfileId = firstArg()
            Unit
        }
        every { ApiClient.rebuild() } returns Unit
    }

    @After
    fun tearDown() {
        unmockkAll()
    }

    @Test
    fun testLoadSettings_loadsProfiles() {
        every { AuthManager.getConnectionProfiles() } returns testProfiles
        storedSelectedProfileId = "prof-1"

        val viewModel = createViewModel()
        val state = viewModel.uiState.value

        assertEquals(2, state.profiles.size)
        assertEquals("prof-1", state.selectedProfileId)
        assertEquals("Work", state.renameProfileName)
    }

    @Test
    fun testLoadSettings_loadsAllProperties() =
        runTest {
            every { AuthManager.getSelectedProfileId() } answers { "prof-2" }
            every { AuthManager.getBaseUrl() } returns "https://192.168.1.10:9119/"
            every { AuthManager.getToken() } returns "dummy_token"
            every { AuthManager.isAutoReconnect() } returns false
            every { AuthManager.getThemePreference() } returns ThemePreference.DARK
            every { AuthManager.isUseDynamicColors() } returns false
            every { AuthManager.getThemePreset() } returns ThemePreset.CATPPUCCIN
            every { AuthManager.isTypingEffectEnabled() } returns false
            every { AuthManager.getTypingEffectDelayMs() } returns 15
            every { AuthManager.getChatFontScale() } returns 1.30f
            every { AuthManager.getConnectionProfiles() } returns testProfiles
            every { AuthManager.getAppLanguage() } returns "fr"

            val viewModel = SettingsViewModel(ioDispatcher = testDispatcher)
            testDispatcher.scheduler.advanceUntilIdle()

            val state = viewModel.uiState.value

            assertEquals("https://192.168.1.10:9119/", state.baseUrl)
            assertEquals("dummy_token", state.token)
            assertEquals(false, state.autoReconnect)
            assertEquals(ThemePreference.DARK, state.themePreference)
            assertEquals(false, state.useDynamicColors)
            assertEquals(ThemePreset.CATPPUCCIN, state.themePreset)
            assertEquals(false, state.typingEffectEnabled)
            assertEquals(15, state.typingEffectDelayMs)
            assertEquals(1.30f, state.chatFontScale)
            assertEquals(testProfiles, state.profiles)
            assertEquals("prof-2", state.selectedProfileId)
            assertEquals("Home", state.renameProfileName)
            assertEquals("fr", state.appLanguage)
        }

    @Test
    fun testOnChatFontScaleChange_updatesStateAndAuthManager() {
        val viewModel = createViewModel()

        viewModel.onChatFontScaleChange(1.15f)

        assertEquals(1.15f, viewModel.uiState.value.chatFontScale)
        verify { AuthManager.setChatFontScale(1.15f) }
    }

    @Test
    fun testMessageStats_loadsAndTogglesIndependently() =
        runTest {
            every { AuthManager.isMessageStatsEnabled() } returns false
            every { AuthManager.isUserMessageTokensEnabled() } returns false
            every { AuthManager.isAssistantMessageTokensEnabled() } returns true
            every { AuthManager.isTokensPerSecondEnabled() } returns false

            val viewModel = SettingsViewModel(ioDispatcher = testDispatcher)
            testDispatcher.scheduler.advanceUntilIdle()
            assertEquals(false, viewModel.uiState.value.messageStatsEnabled)
            assertEquals(false, viewModel.uiState.value.showUserMessageTokens)
            assertEquals(true, viewModel.uiState.value.showAssistantMessageTokens)
            assertEquals(false, viewModel.uiState.value.showTokensPerSecond)

            viewModel.onMessageStatsEnabledChange(true)
            assertEquals(true, viewModel.uiState.value.messageStatsEnabled)
            verify { AuthManager.setMessageStatsEnabled(true) }
            verify(exactly = 0) { AuthManager.setUserMessageTokensEnabled(any()) }
            verify(exactly = 0) { AuthManager.setAssistantMessageTokensEnabled(any()) }
            verify(exactly = 0) { AuthManager.setTokensPerSecondEnabled(any()) }

            viewModel.onUserMessageTokensChange(true)
            viewModel.onAssistantMessageTokensChange(false)
            viewModel.onTokensPerSecondChange(true)
            assertEquals(true, viewModel.uiState.value.showUserMessageTokens)
            assertEquals(false, viewModel.uiState.value.showAssistantMessageTokens)
            assertEquals(true, viewModel.uiState.value.showTokensPerSecond)
            verify { AuthManager.setUserMessageTokensEnabled(true) }
            verify { AuthManager.setAssistantMessageTokensEnabled(false) }
            verify { AuthManager.setTokensPerSecondEnabled(true) }

            viewModel.onMessageStatsEnabledChange(false)
            assertEquals(false, viewModel.uiState.value.messageStatsEnabled)
            assertEquals(true, viewModel.uiState.value.showUserMessageTokens)
            assertEquals(false, viewModel.uiState.value.showAssistantMessageTokens)
            assertEquals(true, viewModel.uiState.value.showTokensPerSecond)
            verify(exactly = 2) { AuthManager.setMessageStatsEnabled(any()) }
        }

    @Test
    fun testLoadSettings_noSelectedProfile_renameEmpty() {
        every { AuthManager.getConnectionProfiles() } returns testProfiles

        val viewModel = createViewModel()
        assertEquals("", viewModel.uiState.value.renameProfileName)
    }

    @Test
    fun testSelectProfile_updatesAndRebuildsApi() {
        every { AuthManager.getConnectionProfiles() } returns testProfiles

        val viewModel = createViewModel()

        viewModel.selectProfile("prof-2")
        testDispatcher.scheduler.advanceUntilIdle()

        coVerify { ProfileSwitchCoordinator.switchConnectionProfile("prof-2") }
        assertEquals("prof-2", viewModel.uiState.value.selectedProfileId)
        assertEquals("Home", viewModel.uiState.value.renameProfileName)
    }

    @Test
    fun testSelectProfile_nullFallsBackToDefault() {
        every { AuthManager.getConnectionProfiles() } returns testProfiles
        storedSelectedProfileId = "prof-1"

        val viewModel = createViewModel()

        viewModel.selectProfile(AuthManager.DEFAULT_PROFILE_ID)
        testDispatcher.scheduler.advanceUntilIdle()

        coVerify { ProfileSwitchCoordinator.switchConnectionProfile(AuthManager.DEFAULT_PROFILE_ID) }
        assertEquals(AuthManager.DEFAULT_PROFILE_ID, viewModel.uiState.value.selectedProfileId)
    }

    @Test
    fun testDeleteProfile_removesProfileAndToken() {
        every { AuthManager.getConnectionProfiles() } returns testProfiles
        storedSelectedProfileId = "prof-1"
        // Like the store (selfHealed): a saved list without the selected profile clears the selection.
        every { AuthManager.saveConnectionProfiles(any()) } answers {
            val ids = firstArg<List<ConnectionProfile>>().map { it.id }
            storedSelectedProfileId = storedSelectedProfileId.takeIf { it in ids }
        }

        val viewModel = createViewModel()

        viewModel.deleteProfile("prof-1")
        // The deleted server's login must not stay active until the switch has run.
        assertEquals("prof-2", storedSelectedProfileId)
        verifyOrder {
            AuthManager.setSessionCookie(null)
            AuthManager.saveConnectionProfiles(any())
            AuthManager.setProfileToken("prof-1", null)
            AuthManager.setSelectedProfileId("prof-2")
        }
        testDispatcher.scheduler.advanceUntilIdle()

        verify { AuthManager.saveConnectionProfiles(any()) }
        verify { AuthManager.setProfileToken("prof-1", null) }
        // The deleted profile was selected — the fallback switch re-homes
        // everything (selection + Retrofit + WebSocket) to the remaining profile.
        coVerify { ProfileSwitchCoordinator.switchConnectionProfile("prof-2") }
    }

    @Test
    fun testDeleteProfile_nonSelected_doesNotChangeSelectedId() {
        every { AuthManager.getConnectionProfiles() } returns testProfiles
        every { AuthManager.getSelectedProfileId() } returns "prof-1"

        val viewModel = createViewModel()

        viewModel.deleteProfile("prof-2")
        testDispatcher.scheduler.advanceUntilIdle()

        verify { AuthManager.saveConnectionProfiles(any()) }
        verify { AuthManager.setProfileToken("prof-2", null) }
        // Selected profile (prof-1) was NOT deleted — should NOT change selection
        verify(exactly = 0) { AuthManager.setSelectedProfileId(any()) }
        verify(exactly = 0) { AuthManager.setSessionCookie(any()) }
        coVerify(exactly = 0) { ProfileSwitchCoordinator.switchConnectionProfile(any()) }
        verify { ApiClient.rebuild() }
    }

    @Test
    fun testSaveProfileFromDialog_addsNewProfileAndTriggersLoginRedirection() {
        every { AuthManager.getConnectionProfiles() } returns emptyList()
        val savedProfiles = slot<List<ConnectionProfile>>()
        every { AuthManager.saveConnectionProfiles(capture(savedProfiles)) } returns Unit
        val viewModel = createViewModel()

        viewModel.openAddProfile()
        viewModel.onDialogProfileNameChange("Test Profile")
        viewModel.onDialogProfileBaseUrlChange("https://192.168.1.100:9999/")

        viewModel.saveProfileFromDialog()
        testDispatcher.scheduler.advanceUntilIdle()

        verify { AuthManager.saveConnectionProfiles(any()) }
        verify { AuthManager.setProfileToken(savedProfiles.captured.single().id, "") }
        assertEquals("token", savedProfiles.captured.single().wsAuthParam)
        assertEquals(true, viewModel.uiState.value.navigateToLogin)
    }

    @Test
    fun testSaveProfileFromDialog_activeEditPreparesConnectionAndInactiveEditDoesNotDial() {
        every { AuthManager.getConnectionProfiles() } returns testProfiles
        storedSelectedProfileId = "prof-1"
        val viewModel = createViewModel()

        viewModel.openEditProfile("prof-1")
        viewModel.onDialogProfileNameChange("Work LAN")
        viewModel.saveProfileFromDialog()
        testDispatcher.scheduler.advanceUntilIdle()
        coVerify { ProfileSwitchCoordinator.switchConnectionProfile("prof-1") }

        io.mockk.clearMocks(ProfileSwitchCoordinator, answers = false)
        viewModel.openEditProfile("prof-2")
        viewModel.onDialogProfileNameChange("Home LAN")
        viewModel.saveProfileFromDialog()
        testDispatcher.scheduler.advanceUntilIdle()
        coVerify(exactly = 0) { ProfileSwitchCoordinator.switchConnectionProfile(any()) }
    }

    @Test
    fun testRestoreLastSession_loadsAndUpdatesState() {
        every { AuthManager.isRestoreLastSession() } returns true
        val viewModel = createViewModel()

        assertEquals(true, viewModel.uiState.value.restoreLastSession)

        viewModel.onRestoreLastSessionChange(false)
        assertEquals(false, viewModel.uiState.value.restoreLastSession)
        verify { AuthManager.setRestoreLastSession(false) }
    }

    @Test
    fun testDeleteProfile_clearsStoredSessionIdsForConnection() {
        val viewModel = createViewModel()

        viewModel.deleteProfile("prof-1")
        testDispatcher.scheduler.advanceUntilIdle()

        verify { AuthManager.clearLastOpenedSessionIdsForConnection("prof-1") }
    }

    @Test
    fun testShowModelProvider_loadsAndTogglesImmediately() =
        runTest {
            every { AuthManager.isModelProviderShown() } returns false

            val viewModel = SettingsViewModel(ioDispatcher = testDispatcher)
            testDispatcher.scheduler.advanceUntilIdle()
            assertEquals(false, viewModel.uiState.value.showModelProvider)

            viewModel.onShowModelProviderChange(true)
            assertEquals(true, viewModel.uiState.value.showModelProvider)
            assertEquals(false, viewModel.uiState.value.isSaved)
            verify { AuthManager.setModelProviderShown(true) }

            viewModel.onShowModelProviderChange(false)
            assertEquals(false, viewModel.uiState.value.showModelProvider)
            verify { AuthManager.setModelProviderShown(false) }
        }

    @Test
    fun testSave_persistsShowModelProvider() =
        runTest {
            val viewModel = SettingsViewModel(ioDispatcher = testDispatcher)
            testDispatcher.scheduler.advanceUntilIdle()

            viewModel.onShowModelProviderChange(true)
            viewModel.save()
            testDispatcher.scheduler.advanceUntilIdle()

            verify { AuthManager.setModelProviderShown(true) }
            assertEquals(true, viewModel.uiState.value.isSaved)
        }

    @Test
    fun testKeepConnectedInBackground_loadsAndToggles() =
        runTest {
            every { AuthManager.isKeepConnectedInBackground() } returns false

            val viewModel = SettingsViewModel(ioDispatcher = testDispatcher)
            testDispatcher.scheduler.advanceUntilIdle()
            assertEquals(false, viewModel.uiState.value.keepConnectedInBackground)

            viewModel.onKeepConnectedInBackgroundChange(true)
            assertEquals(true, viewModel.uiState.value.keepConnectedInBackground)
            verify { AuthManager.setKeepConnectedInBackground(true) }

            viewModel.onKeepConnectedInBackgroundChange(false)
            assertEquals(false, viewModel.uiState.value.keepConnectedInBackground)
            verify { AuthManager.setKeepConnectedInBackground(false) }
        }

    @Test
    fun testKeepConnectedInBackground_refreshesBothDirectionsFromPersistedSetting() =
        runTest {
            var persisted = false
            every { AuthManager.isKeepConnectedInBackground() } answers { persisted }
            every { AuthManager.setKeepConnectedInBackground(any()) } answers {
                persisted = firstArg()
            }
            val viewModel = SettingsViewModel(ioDispatcher = testDispatcher)
            testDispatcher.scheduler.advanceUntilIdle()

            // An edit from Settings becomes visible when chat opens its menu.
            persisted = true
            viewModel.refreshKeepConnectedInBackground()
            assertEquals(true, viewModel.uiState.value.keepConnectedInBackground)

            // Both menu directions use the existing Settings action and persistence path.
            viewModel.onKeepConnectedInBackgroundChange(false)
            assertEquals(false, persisted)
            assertEquals(false, viewModel.uiState.value.keepConnectedInBackground)
            viewModel.onKeepConnectedInBackgroundChange(true)
            assertEquals(true, persisted)

            persisted = false
            viewModel.refreshKeepConnectedInBackground()
            assertEquals(false, viewModel.uiState.value.keepConnectedInBackground)
        }

    @Test
    fun testSave_persistsKeepConnectedInBackground() =
        runTest {
            val viewModel = SettingsViewModel(ioDispatcher = testDispatcher)
            testDispatcher.scheduler.advanceUntilIdle()

            viewModel.onKeepConnectedInBackgroundChange(true)
            viewModel.save()
            testDispatcher.scheduler.advanceUntilIdle()

            verify { AuthManager.setKeepConnectedInBackground(true) }
            assertEquals(true, viewModel.uiState.value.isSaved)
        }

    @Test
    fun testTestConnection_probesWithoutPersistingTheLoadedSnapshot() =
        runTest {
            // Cookie login: no bearer token is stored.
            every { AuthManager.getToken() } returns ""
            val api = mockk<HermesApiService>(relaxed = true)
            coEvery { api.getStatus() } returns Response.success(mockk<StatusResponse>(relaxed = true))
            every { ApiClient.hermesApi } returns api

            val viewModel = SettingsViewModel(ioDispatcher = testDispatcher)
            testDispatcher.scheduler.advanceUntilIdle()
            viewModel.testConnection()
            testDispatcher.scheduler.advanceUntilIdle()

            coVerify(exactly = 1) { api.getStatus() }
            verify(exactly = 0) { AuthManager.setToken(any()) }
            verify(exactly = 0) { AuthManager.setBaseUrl(any()) }
            verify(exactly = 0) { AuthManager.setKeepConnectedInBackground(any()) }
            verify(exactly = 0) { ApiClient.rebuild() }
            assertEquals(false, viewModel.uiState.value.isTesting)
            assertEquals(UiText.res(R.string.settings_test_connection_success), viewModel.uiState.value.testResult)

            viewModel.selectProfile("prof-2")
            assertNull(viewModel.uiState.value.testResult)
            testDispatcher.scheduler.advanceUntilIdle()
        }

    @Test
    fun connectionTestLocalizesFailuresAndPreservesServerDetail() {
        val api = mockk<HermesApiService>()
        every { ApiClient.hermesApi } returns api
        coEvery { api.getStatus() } returns Response.error(401, "".toResponseBody())
        val viewModel = createViewModel()

        viewModel.testConnection()
        testDispatcher.scheduler.advanceUntilIdle()
        assertEquals(
            UiText.failure(R.string.connect_error_connection_failed, UiText.res(R.string.network_error_auth_expired)),
            viewModel.uiState.value.testResult,
        )

        coEvery { api.getStatus() } returns Response.error(403, """{"detail":"Denied by policy"}""".toResponseBody())
        viewModel.testConnection()
        assertNull(viewModel.uiState.value.testResult)
        testDispatcher.scheduler.advanceUntilIdle()
        assertEquals(
            UiText.failure(R.string.connect_error_connection_failed, UiText.raw("Denied by policy")),
            viewModel.uiState.value.testResult,
        )
        assertEquals(false, viewModel.uiState.value.isTesting)
    }

    @Test
    fun switchingProfilesCancelsOldProbeAndWaitsForNewClient() {
        val api = mockk<HermesApiService>()
        every { ApiClient.hermesApi } returns api
        val oldResponse = CompletableDeferred<Response<StatusResponse>>()
        coEvery { api.getStatus() } coAnswers { oldResponse.await() }
        val switched = CompletableDeferred<Unit>()
        coEvery { ProfileSwitchCoordinator.switchConnectionProfile("prof-2") } coAnswers { switched.await() }
        val viewModel = createViewModel()

        viewModel.testConnection()
        testDispatcher.scheduler.runCurrent()
        coVerify(exactly = 1) { api.getStatus() }
        viewModel.selectProfile("prof-2")
        assertEquals(false, viewModel.uiState.value.isTesting)

        // A second switch must not let a probe race past the first client rebuild.
        viewModel.selectProfile("prof-1")
        coEvery { api.getStatus() } returns Response.success(mockk<StatusResponse>(relaxed = true))
        viewModel.testConnection()
        oldResponse.complete(Response.error(403, "".toResponseBody()))
        testDispatcher.scheduler.runCurrent()
        coVerify(exactly = 1) { api.getStatus() }
        assertNull(viewModel.uiState.value.testResult)
        assertEquals(true, viewModel.uiState.value.isTesting)

        switched.complete(Unit)
        testDispatcher.scheduler.advanceUntilIdle()
        assertEquals("prof-1", viewModel.uiState.value.selectedProfileId)
        coVerify(exactly = 2) { api.getStatus() }
        assertEquals(UiText.res(R.string.settings_test_connection_success), viewModel.uiState.value.testResult)
    }
}
