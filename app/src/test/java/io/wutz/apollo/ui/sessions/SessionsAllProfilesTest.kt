package io.wutz.apollo.ui.sessions

import androidx.lifecycle.viewModelScope
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkAll
import io.wutz.apollo.R
import io.wutz.apollo.data.local.AuthManager
import io.wutz.apollo.data.local.InMemorySessionsFilterPreferences
import io.wutz.apollo.data.model.ProfileInfo
import io.wutz.apollo.data.model.ProfilesResponse
import io.wutz.apollo.data.model.ProjectInfo
import io.wutz.apollo.data.model.SessionInfo
import io.wutz.apollo.data.model.SessionListResponse
import io.wutz.apollo.data.remote.ApiClient
import io.wutz.apollo.data.remote.HermesApiService
import io.wutz.apollo.data.remote.NetworkError
import io.wutz.apollo.data.remote.NetworkResult
import io.wutz.apollo.data.session.ProfileSwitchCoordinator
import io.wutz.apollo.data.ws.ConnectionStatus
import io.wutz.apollo.data.ws.HermesWsClient
import io.wutz.apollo.data.ws.HermesWsConnection
import io.wutz.apollo.data.ws.ProjectsSource
import io.wutz.apollo.data.ws.SessionLiveStatusSource
import io.wutz.apollo.data.ws.WsEvent
import io.wutz.apollo.util.UiText
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import retrofit2.Response

/** Issue #39: the unified "All profiles" History list and opening a row of another profile. */
@OptIn(ExperimentalCoroutinesApi::class)
class SessionsAllProfilesTest {
    private val testDispatcher = StandardTestDispatcher()
    private val mockApi = mockk<HermesApiService>(relaxed = true)
    private val preferences = InMemorySessionsFilterPreferences()
    private val switchedTo = mutableListOf<String>()
    private val opened = mutableListOf<String>()
    private var switchResult: NetworkResult<Unit> = NetworkResult.Success(Unit)

    private class QuietLiveStatusSource : SessionLiveStatusSource {
        override val events: Flow<WsEvent> = MutableSharedFlow(extraBufferCapacity = 1)
        override val connectionStatus: StateFlow<ConnectionStatus> = MutableStateFlow(ConnectionStatus.DISCONNECTED)

        override suspend fun fetchActiveSessionsSnapshot() = null
    }

    // ProfileSwitchCoordinator is a process-wide object, so a view model that outlives its test still reacts to a
    // later switch; every model made here is stopped in tearDown.
    private val created = mutableListOf<SessionsViewModel>()

    private fun createViewModel(): SessionsViewModel {
        val vm =
            SessionsViewModel(
                liveStatusSource = QuietLiveStatusSource(),
                projectsSource =
                    object : ProjectsSource {
                        override suspend fun fetchProjects(): List<ProjectInfo>? = emptyList()
                    },
                filterPreferences = preferences,
                profileSwitcher = { name ->
                    switchedTo += name
                    switchResult
                },
                chatOpener = { opened += it },
            )
        created += vm
        testDispatcher.scheduler.advanceUntilIdle()
        return vm
    }

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        mockkObject(ApiClient)
        every { ApiClient.hermesApi } returns mockApi
        coEvery { mockApi.getProfiles() } returns Response.success(profiles("default", "work"))
        coEvery { mockApi.getSessions(any(), any(), any(), any(), any(), any()) } returns
            Response.success(SessionListResponse(listOf(SessionInfo("own-plain")), total = 1))
        coEvery { mockApi.getProfilesSessions(any(), any(), any(), any(), any(), any(), any()) } returns
            Response.success(unifiedList())
    }

    @After
    fun tearDown() {
        created.forEach { it.viewModelScope.cancel() }
        created.clear()
        Dispatchers.resetMain()
        unmockkAll()
    }

    private fun profiles(vararg names: String) = ProfilesResponse(names.map { ProfileInfo(name = it) })

    private fun unifiedList() =
        SessionListResponse(
            sessions =
                listOf(
                    SessionInfo("d1", title = "Default chat", profile = "default"),
                    SessionInfo("w1", title = "Work chat", profile = "work"),
                ),
            total = 2,
            limit = 50,
            offset = 0,
        )

    private fun failure(code: Int): Response<SessionListResponse> = Response.error(code, "{}".toResponseBody(null))

    @Test
    fun `the plain list is the default and never touches the unified route`() {
        val vm = createViewModel()
        vm.loadSessions()
        testDispatcher.scheduler.advanceUntilIdle()

        assertFalse(vm.uiState.value.allProfiles)
        assertEquals(
            listOf("own-plain"),
            vm.uiState.value.sessions
                .map { it.id },
        )
        coVerify(exactly = 0) { mockApi.getProfilesSessions(any(), any(), any(), any(), any(), any(), any()) }
    }

    @Test
    fun `switching it on requests every profile and keeps each row's profile`() {
        val vm = createViewModel()
        vm.loadSessions()
        testDispatcher.scheduler.advanceUntilIdle()

        vm.toggleAllProfiles()
        testDispatcher.scheduler.advanceUntilIdle()

        assertTrue(vm.uiState.value.listsAllProfiles)
        assertEquals(
            listOf("d1", "w1"),
            vm.uiState.value.sessions
                .map { it.id },
        )
        assertEquals(
            listOf("default", "work"),
            vm.uiState.value.sessions
                .map { it.profile },
        )
        coVerify(exactly = 1) {
            mockApi.getProfilesSessions(
                limit = 50,
                offset = 0,
                order = "recent",
                source = null,
                excludeSources = "cron",
                archived = null,
                profile = "all",
            )
        }
    }

    @Test
    fun `the choice is saved and a new view model starts with it`() {
        val first = createViewModel()
        first.toggleAllProfiles()
        testDispatcher.scheduler.advanceUntilIdle()
        assertTrue(preferences.getAllProfiles())

        val second = createViewModel()
        second.loadSessions()
        testDispatcher.scheduler.advanceUntilIdle()
        assertTrue(second.uiState.value.allProfiles)
        assertEquals(
            listOf("d1", "w1"),
            second.uiState.value.sessions
                .map { it.id },
        )

        second.toggleAllProfiles()
        testDispatcher.scheduler.advanceUntilIdle()
        assertFalse(preferences.getAllProfiles())
        assertEquals(
            listOf("own-plain"),
            second.uiState.value.sessions
                .map { it.id },
        )
    }

    @Test
    fun `the automations section sends its source filter to the unified route`() {
        val vm = createViewModel()
        vm.toggleAllProfiles()
        testDispatcher.scheduler.advanceUntilIdle()
        vm.selectSection(HistorySection.AUTOMATIONS)
        testDispatcher.scheduler.advanceUntilIdle()

        coVerify(exactly = 1) {
            mockApi.getProfilesSessions(50, 0, "recent", "cron", null, null, "all")
        }
    }

    @Test
    fun `a server without the route falls back to the plain list and hides the filter`() {
        coEvery { mockApi.getProfilesSessions(any(), any(), any(), any(), any(), any(), any()) } returns failure(404)
        val vm = createViewModel()
        vm.loadSessions()
        testDispatcher.scheduler.advanceUntilIdle()

        vm.toggleAllProfiles()
        testDispatcher.scheduler.advanceUntilIdle()

        val state = vm.uiState.value
        assertFalse(state.allProfilesSupported)
        assertFalse(state.listsAllProfiles)
        assertFalse(state.showAllProfilesFilter)
        assertNull(state.errorMessage)
        assertEquals(listOf("own-plain"), state.sessions.map { it.id })
        // The unified route is asked once; the fallback is the plain list, not a retry loop.
        coVerify(exactly = 1) { mockApi.getProfilesSessions(any(), any(), any(), any(), any(), any(), any()) }
    }

    @Test
    fun `405 counts as a missing route and a server error does not`() {
        assertTrue(NetworkError.Http(405, "x").isMissingRoute())
        assertTrue(NetworkError.Http(404, "x").isMissingRoute())
        assertFalse(NetworkError.Http(500, "x").isMissingRoute())
        assertFalse(NetworkError.AuthExpired().isMissingRoute())

        coEvery { mockApi.getProfilesSessions(any(), any(), any(), any(), any(), any(), any()) } returns failure(500)
        val vm = createViewModel()
        vm.toggleAllProfiles()
        testDispatcher.scheduler.advanceUntilIdle()

        val state = vm.uiState.value
        assertTrue(state.allProfilesSupported)
        assertTrue(state.allProfiles)
        assertTrue(state.errorMessage is UiText)
        assertTrue(state.sessions.isEmpty())
    }

    @Test
    fun `the filter needs several profiles unless it is already on`() {
        coEvery { mockApi.getProfiles() } returns Response.success(profiles("default"))
        val single = createViewModel()
        single.loadSessions()
        testDispatcher.scheduler.advanceUntilIdle()
        assertEquals(1, single.uiState.value.profileCount)
        assertFalse(single.uiState.value.showAllProfilesFilter)

        coEvery { mockApi.getProfiles() } returns Response.success(profiles("default", "work"))
        val several = createViewModel()
        several.loadSessions()
        testDispatcher.scheduler.advanceUntilIdle()
        assertEquals(2, several.uiState.value.profileCount)
        assertTrue(several.uiState.value.showAllProfilesFilter)

        // A failed profile list keeps the chip hidden, but a switched-on filter stays reachable to turn off.
        coEvery { mockApi.getProfiles() } returns Response.error(500, "{}".toResponseBody(null))
        preferences.setAllProfiles(true)
        val unknown = createViewModel()
        unknown.loadSessions()
        testDispatcher.scheduler.advanceUntilIdle()
        assertEquals(0, unknown.uiState.value.profileCount)
        assertTrue(unknown.uiState.value.showAllProfilesFilter)
    }

    @Test
    fun `opening a row of another profile switches first and then opens it`() {
        val vm = createViewModel()
        vm.toggleAllProfiles()
        testDispatcher.scheduler.advanceUntilIdle()

        vm.openSession("w1")
        assertTrue(vm.uiState.value.isSwitchingProfile)
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(listOf("work"), switchedTo)
        assertEquals(listOf("w1"), opened)
        assertFalse(vm.uiState.value.isSwitchingProfile)
    }

    @Test
    fun `a row of the active profile and a plain row open without a switch`() {
        val vm = createViewModel()
        vm.toggleAllProfiles()
        testDispatcher.scheduler.advanceUntilIdle()

        vm.openSession("d1")
        vm.openSession("not-in-the-list")
        testDispatcher.scheduler.advanceUntilIdle()

        assertTrue(switchedTo.isEmpty())
        assertEquals(listOf("d1", "not-in-the-list"), opened)
    }

    @Test
    fun `a failed switch stays on the list and says why`() {
        switchResult = NetworkResult.Failure(NetworkError.Http(500, "boom"))
        val vm = createViewModel()
        vm.toggleAllProfiles()
        testDispatcher.scheduler.advanceUntilIdle()

        vm.openSession("w1")
        testDispatcher.scheduler.advanceUntilIdle()

        assertTrue(opened.isEmpty())
        assertFalse(vm.uiState.value.isSwitchingProfile)
        val toast = vm.uiState.value.toastMessage as UiText.Failure
        assertEquals(R.string.sessions_msg_profile_switch_failed, (toast.text as UiText.Resource).id)
    }

    @Test
    fun `a second tap while the switch runs is ignored`() {
        val vm = createViewModel()
        vm.toggleAllProfiles()
        testDispatcher.scheduler.advanceUntilIdle()

        vm.openSession("w1")
        vm.openSession("w1")
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(listOf("work"), switchedTo)
        assertEquals(listOf("w1"), opened)
    }

    @Test
    fun `rows of another profile cannot be selected pinned archived renamed or deleted`() {
        val vm = createViewModel()
        vm.toggleAllProfiles()
        testDispatcher.scheduler.advanceUntilIdle()

        vm.toggleSessionSelection("w1")
        vm.selectAll(setOf("d1", "w1"))
        assertEquals(setOf("d1"), vm.uiState.value.selectedIds)

        vm.togglePin("w1")
        vm.toggleArchive("w1")
        vm.openRenameDialog("w1", "Work chat")
        vm.requestDeleteSession("w1")
        testDispatcher.scheduler.advanceUntilIdle()

        val state = vm.uiState.value
        assertNull(state.renamingSessionId)
        assertNull(state.sessionToDeleteConfirm)
        coVerify(exactly = 0) { mockApi.setSessionPinned(any(), any()) }
        coVerify(exactly = 0) { mockApi.setSessionArchived(any(), any()) }

        // The same actions still work on the active profile's own row.
        vm.openRenameDialog("d1", "Default chat")
        vm.requestDeleteSession("d1")
        assertEquals("d1", vm.uiState.value.renamingSessionId)
        assertEquals("d1", vm.uiState.value.sessionToDeleteConfirm)
    }

    @Test
    fun `a profile switch reloads the unified list under the new active profile`() {
        val active = MutableStateFlow<String?>("default")
        mockkObject(AuthManager)
        every { AuthManager.activeProfileId } returns active
        every { AuthManager.setActiveProfileId(any()) } answers { active.value = firstArg() }
        val mockWs = mockk<HermesWsConnection>(relaxed = true)
        ProfileSwitchCoordinator.wsClient = mockWs
        ProfileSwitchCoordinator.ioDispatcher = testDispatcher
        coEvery { mockApi.setActiveProfile(any()) } returns Response.success(Unit)
        try {
            val vm = createViewModel()
            vm.toggleAllProfiles()
            testDispatcher.scheduler.advanceUntilIdle()
            assertEquals("default", vm.uiState.value.activeProfile)
            assertTrue(vm.uiState.value.isOtherProfile(SessionInfo("w1", profile = "work")))

            var calls = 0
            coEvery { mockApi.getProfilesSessions(any(), any(), any(), any(), any(), any(), any()) } answers {
                calls++
                Response.success(unifiedList())
            }
            CoroutineScope(testDispatcher).launch { ProfileSwitchCoordinator.switchProfile("work") }
            testDispatcher.scheduler.advanceUntilIdle()

            val state = vm.uiState.value
            assertEquals("work", state.activeProfile)
            assertTrue(state.listsAllProfiles)
            // Models left behind by other test classes of this JVM also reload, so only "at least once" is certain.
            assertTrue(calls >= 1)
            assertFalse(state.isOtherProfile(SessionInfo("w1", profile = "work")))
            assertTrue(state.isOtherProfile(SessionInfo("d1", profile = "default")))
        } finally {
            ProfileSwitchCoordinator.wsClient = HermesWsClient
            ProfileSwitchCoordinator.ioDispatcher = Dispatchers.IO
        }
    }

    @Test
    fun `rows without a profile tag always belong to the active scope`() {
        assertFalse(SessionInfo("a").isOfOtherProfile("work"))
        assertFalse(SessionInfo("a", profile = "").isOfOtherProfile("work"))
        assertFalse(SessionInfo("a", profile = "work").isOfOtherProfile("work"))
        assertTrue(SessionInfo("a", profile = "default").isOfOtherProfile("work"))
    }
}
