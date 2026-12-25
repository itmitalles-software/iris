package io.wutz.apollo

import android.app.Application
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.NavKey
import io.mockk.*
import io.wutz.apollo.data.config.CleartextPolicy
import io.wutz.apollo.data.config.ServerEndpoint
import io.wutz.apollo.data.local.AuthManager
import io.wutz.apollo.data.model.ActionResponse
import io.wutz.apollo.data.model.ActionStatusResponse
import io.wutz.apollo.data.model.ActiveProfileResponse
import io.wutz.apollo.data.model.AuxiliaryModelsResponse
import io.wutz.apollo.data.model.BackupTriggerRequest
import io.wutz.apollo.data.model.CheckpointsResponse
import io.wutz.apollo.data.model.CredentialPoolResponse
import io.wutz.apollo.data.model.CronJob
import io.wutz.apollo.data.model.CuratorResponse
import io.wutz.apollo.data.model.DoctorResponse
import io.wutz.apollo.data.model.EnvVarConfig
import io.wutz.apollo.data.model.HookResponse
import io.wutz.apollo.data.model.HubSkill
import io.wutz.apollo.data.model.KanbanBoard
import io.wutz.apollo.data.model.KanbanBoardResponse
import io.wutz.apollo.data.model.KanbanBoardsResponse
import io.wutz.apollo.data.model.KanbanColumn
import io.wutz.apollo.data.model.KanbanTask
import io.wutz.apollo.data.model.LogResponse
import io.wutz.apollo.data.model.MainModelAssignment
import io.wutz.apollo.data.model.MemoryResponse
import io.wutz.apollo.data.model.MemoryStats
import io.wutz.apollo.data.model.MessagingPlatform
import io.wutz.apollo.data.model.MessagingPlatformResponse
import io.wutz.apollo.data.model.MessagingPlatformUpdateResponse
import io.wutz.apollo.data.model.MoaConfigResponse
import io.wutz.apollo.data.model.MoaModelSlot
import io.wutz.apollo.data.model.ModelOptionsResponse
import io.wutz.apollo.data.model.ModelProvider
import io.wutz.apollo.data.model.PluginInfo
import io.wutz.apollo.data.model.PluginsHubResponse
import io.wutz.apollo.data.model.PortalResponse
import io.wutz.apollo.data.model.ProfileInfo
import io.wutz.apollo.data.model.ProfilesResponse
import io.wutz.apollo.data.model.SessionInfo
import io.wutz.apollo.data.model.SessionListResponse
import io.wutz.apollo.data.model.Skill
import io.wutz.apollo.data.model.SkillHubSearchResponse
import io.wutz.apollo.data.model.StatusResponse
import io.wutz.apollo.data.model.SystemStatsResponse
import io.wutz.apollo.data.model.ToggleSkillRequest
import io.wutz.apollo.data.model.UpdateCheckResponse
import io.wutz.apollo.data.remote.ApiClient
import io.wutz.apollo.data.remote.HermesApiService
import io.wutz.apollo.data.remote.mapHttpError
import io.wutz.apollo.data.repository.KanbanDispatcherNudger
import io.wutz.apollo.data.repository.KanbanRepositoryImpl
import io.wutz.apollo.data.ws.KanbanEventsClient
import io.wutz.apollo.data.ws.ModelCatalogStore
import io.wutz.apollo.data.ws.ModelOptionsRepository
import io.wutz.apollo.testutil.MainDispatcherRule
import io.wutz.apollo.ui.channels.ChannelsViewModel
import io.wutz.apollo.ui.common.UiText
import io.wutz.apollo.ui.common.toUiText
import io.wutz.apollo.ui.cron.CronJobsViewModel
import io.wutz.apollo.ui.kanban.KanbanTaskAction
import io.wutz.apollo.ui.kanban.KanbanViewModel
import io.wutz.apollo.ui.keys.KeysViewModel
import io.wutz.apollo.ui.logs.LogsViewModel
import io.wutz.apollo.ui.model.ModelViewModel
import io.wutz.apollo.ui.plugins.PluginsViewModel
import io.wutz.apollo.ui.sessions.SessionsViewModel
import io.wutz.apollo.ui.skills.SkillsViewModel
import io.wutz.apollo.ui.system.SystemViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.*
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import retrofit2.Response
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class E2eIntegrationTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()
    private val testDispatcher = mainDispatcherRule.dispatcher
    private lateinit var mockApiService: HermesApiService
    private val mockApp = mockk<Application>(relaxed = true)
    private val createdViewModels = mutableListOf<ViewModel>()

    @Before
    fun setUp() {
        // No mockkStatic(Dispatchers): it bleeds into later classes in the same fork. The ViewModels get
        // testDispatcher injected as their IO dispatcher instead (see onTestIo()).

        mockkObject(AuthManager)
        mockkObject(ApiClient)

        mockApiService = mockk()
        every { ApiClient.hermesApi } returns mockApiService
        every { ApiClient.createTempService(any(), any()) } returns mockApiService
        every { ApiClient.rebuild() } returns Unit

        // Default AuthManager stubs
        every { AuthManager.getToken() } returns "mock-token"
        every { AuthManager.getHost() } returns "127.0.0.1"
        every { AuthManager.getPort() } returns 9119
        every { AuthManager.getBaseUrl() } returns "https://127.0.0.1:9119/"
        every { AuthManager.setToken(any()) } returns Unit
        every { AuthManager.setBaseUrl(any()) } returns Unit
        every {
            AuthManager.endpoint()
        } answers { ServerEndpoint.parse("https://127.0.0.1:9119/", CleartextPolicy.ALLOW_WITH_WARNING) }
        every { AuthManager.getConnectionProfiles() } returns emptyList()
        every { AuthManager.getSelectedProfileId() } returns null

        // Mock Application string resources (no real resources in unit tests)
        // ViewModel messages are UiText (resource id + args), so only enum labels need stubs.
        every { mockApp.getString(any<Int>()) } returns ""
        every { AuthManager.setSelectedProfileId(any()) } returns Unit
        every { AuthManager.ensureDefaultSelected() } returns Unit
        every { AuthManager.getProfileToken(any()) } returns null
        every { AuthManager.setProfileToken(any(), any()) } returns Unit
        every { AuthManager.saveConnectionProfiles(any()) } returns Unit
        every { AuthManager.getPinnedModels() } returns emptyList()
        every { AuthManager.savePinnedModels(any()) } returns Unit
    }

    @After
    fun tearDown() {
        createdViewModels.forEach { it.viewModelScope.cancel() }
        createdViewModels.clear()
        testDispatcher.scheduler.advanceUntilIdle()
        unmockkAll()
        NavigationController.backStack = null
    }

    private fun <T : ViewModel> T.tracked(): T = also { createdViewModels += it }

    private fun SkillsViewModel.onTestIo() = also { it.ioDispatcher = testDispatcher }

    private fun CronJobsViewModel.onTestIo() = tracked().also { it.ioDispatcher = testDispatcher }

    private fun KeysViewModel.onTestIo() = also { it.ioDispatcher = testDispatcher }

    /** Connection failures carry the data layer's raw message as the only format argument. */
    private fun assertConnectionFailure(
        expectedId: Int,
        actual: UiText?,
        rawFragment: String,
    ) {
        val resource = actual as UiText.Resource
        assertEquals(expectedId, resource.id)
        assertEquals(1, resource.args.size)
        assertTrue(resource.args[0].toString().contains(rawFragment))
    }

    private fun <T> createErrorResponse(code: Int): Response<T> {
        val errorBody = "".toResponseBody(null)
        return Response.error(code, errorBody)
    }

    // ── Tier 1: Feature Coverage (>=5 per feature) ───────────────────────

    // Skills Management Screen:
    @Test
    fun testSkillsListing_success() =
        runTest {
            val skill1 = Skill("Skill 1", "Description 1", "Category 1", true)
            val skill2 = Skill("Skill 2", "Description 2", "Category 2", false)
            coEvery { mockApiService.getSkills() } returns Response.success(listOf(skill1, skill2))

            val viewModel = SkillsViewModel(mockApp).onTestIo()
            viewModel.loadSkills()

            assertTrue(viewModel.uiState.value.isLoading)
            assertNull(viewModel.uiState.value.errorMessage)

            advanceUntilIdle()

            assertFalse(viewModel.uiState.value.isLoading)
            assertNull(viewModel.uiState.value.errorMessage)
            assertEquals(2, viewModel.uiState.value.skills.size)
            assertEquals(
                "Skill 1",
                viewModel.uiState.value.skills[0]
                    .name,
            )
            assertEquals(
                "Description 1",
                viewModel.uiState.value.skills[0]
                    .description,
            )
            assertEquals(
                "Category 1",
                viewModel.uiState.value.skills[0]
                    .category,
            )
            assertTrue(
                viewModel.uiState.value.skills[0]
                    .enabled,
            )
            assertEquals(
                "Skill 2",
                viewModel.uiState.value.skills[1]
                    .name,
            )
            assertFalse(
                viewModel.uiState.value.skills[1]
                    .enabled,
            )
        }

    @Test
    fun testSkillsToggle_success() =
        runTest {
            val skill = Skill("Skill 1", "Description 1", "Category 1", false)
            coEvery { mockApiService.getSkills() } returns Response.success(listOf(skill))
            coEvery { mockApiService.toggleSkill(ToggleSkillRequest("Skill 1", true)) } returns Response.success(Unit)

            val viewModel = SkillsViewModel(mockApp).onTestIo()
            viewModel.loadSkills()
            advanceUntilIdle()

            assertFalse(
                viewModel.uiState.value.skills[0]
                    .enabled,
            )

            viewModel.toggleSkill(viewModel.uiState.value.skills[0])
            // Verify optimistic update
            assertTrue(
                viewModel.uiState.value.skills[0]
                    .enabled,
            )

            advanceUntilIdle()
            // Verify it remains enabled
            assertTrue(
                viewModel.uiState.value.skills[0]
                    .enabled,
            )
            assertNull(viewModel.uiState.value.toastMessage)
        }

    @Test
    fun testSkillsToggle_failure() =
        runTest {
            val skill = Skill("Skill 1", "Description 1", "Category 1", false)
            coEvery { mockApiService.getSkills() } returns Response.success(listOf(skill))
            coEvery { mockApiService.toggleSkill(ToggleSkillRequest("Skill 1", true)) } returns createErrorResponse(500)

            val viewModel = SkillsViewModel(mockApp).onTestIo()
            viewModel.loadSkills()
            advanceUntilIdle()

            assertFalse(
                viewModel.uiState.value.skills[0]
                    .enabled,
            )

            viewModel.toggleSkill(viewModel.uiState.value.skills[0])
            // Verify optimistic update
            assertTrue(
                viewModel.uiState.value.skills[0]
                    .enabled,
            )

            advanceUntilIdle()
            // Verify reverted state and toast error message
            assertFalse(
                viewModel.uiState.value.skills[0]
                    .enabled,
            )
            assertNotNull(viewModel.uiState.value.toastMessage)
            assertEquals(
                UiText.res(R.string.skills_msg_toggle_failed, mapHttpError(500).toUiText()),
                viewModel.uiState.value.toastMessage,
            )
        }

    @Test
    fun testSkillsLoad_failure() =
        runTest {
            coEvery { mockApiService.getSkills() } returns createErrorResponse(500)

            val viewModel = SkillsViewModel(mockApp).onTestIo()
            viewModel.loadSkills()
            advanceUntilIdle()

            assertFalse(viewModel.uiState.value.isLoading)
            assertNotNull(viewModel.uiState.value.errorMessage)
            assertEquals(
                UiText.res(R.string.skills_msg_load_failed, mapHttpError(500).toUiText()),
                viewModel.uiState.value.errorMessage,
            )
        }

    @Test
    fun testSkillsRefresh() =
        runTest {
            val skillA = Skill("Skill A", null, null, false)
            val skillB = Skill("Skill B", null, null, true)

            coEvery { mockApiService.getSkills() } returnsMany
                listOf(
                    Response.success(listOf(skillA)),
                    Response.success(listOf(skillB)),
                )

            val viewModel = SkillsViewModel(mockApp).onTestIo()
            viewModel.loadSkills()
            advanceUntilIdle()
            assertEquals(
                "Skill A",
                viewModel.uiState.value.skills[0]
                    .name,
            )

            viewModel.loadSkills()
            advanceUntilIdle()
            assertEquals(
                "Skill B",
                viewModel.uiState.value.skills[0]
                    .name,
            )
        }

    // ── Skills Hub: Search ────────────────────────────────────────────────

    @Test
    fun testSkillsHub_search_success() =
        runTest {
            val hubSkill = HubSkill("Test Skill", "A test hub skill", "hub", "General")
            coEvery { mockApiService.searchSkillsHub(any()) } returns
                Response.success(SkillHubSearchResponse(results = listOf(hubSkill)))

            val viewModel = SkillsViewModel(mockApp).onTestIo()
            viewModel.searchHub("test")

            advanceUntilIdle()
            assertFalse(viewModel.uiState.value.isHubSearching)
            assertEquals(1, viewModel.uiState.value.hubResults.size)
            assertEquals(
                "Test Skill",
                viewModel.uiState.value.hubResults[0]
                    .name,
            )
            assertEquals(
                "hub",
                viewModel.uiState.value.hubResults[0]
                    .source,
            )
        }

    @Test
    fun testSkillsHub_search_empty() =
        runTest {
            coEvery { mockApiService.searchSkillsHub(any()) } returns
                Response.success(SkillHubSearchResponse(results = emptyList()))

            val viewModel = SkillsViewModel(mockApp).onTestIo()
            viewModel.searchHub("nonexistent")

            advanceUntilIdle()
            assertFalse(viewModel.uiState.value.isHubSearching)
            assertTrue(
                viewModel.uiState.value.hubResults
                    .isEmpty(),
            )
            assertNull(viewModel.uiState.value.hubSearchError)
        }

    @Test
    fun testSkillsHub_search_error() =
        runTest {
            coEvery { mockApiService.searchSkillsHub(any()) } returns
                createErrorResponse(500)

            val viewModel = SkillsViewModel(mockApp).onTestIo()
            viewModel.searchHub("test")

            advanceUntilIdle()
            assertFalse(viewModel.uiState.value.isHubSearching)
            assertNotNull(viewModel.uiState.value.hubSearchError)
            assertEquals(
                UiText.res(R.string.skills_msg_search_failed, mapHttpError(500).toUiText()),
                viewModel.uiState.value.hubSearchError,
            )
        }

    @Test
    fun testSkillsHub_search_emptyQuery() =
        runTest {
            val viewModel = SkillsViewModel(mockApp).onTestIo()
            viewModel.searchHub("")

            // Empty query should clear immediately without API call
            assertTrue(
                viewModel.uiState.value.hubResults
                    .isEmpty(),
            )
            assertFalse(viewModel.uiState.value.isHubSearching)
            assertNull(viewModel.uiState.value.hubSearchError)
        }

    // ── Skills Hub: Install / Uninstall ────────────────────────────────────

    @Test
    fun testSkillsHub_install_success() =
        runTest {
            val installed = Skill("New Skill", "Just installed", "General", false)
            coEvery { mockApiService.installHubSkill(any()) } returns
                Response.success(ActionResponse(ok = true, name = "skills-install"))
            coEvery { mockApiService.getActionStatus("skills-install") } returns
                Response.success(ActionStatusResponse(running = false, exit_code = 0))
            coEvery { mockApiService.getSkills() } returns
                Response.success(listOf(installed))

            val viewModel = SkillsViewModel(mockApp).onTestIo()
            viewModel.installSkill(HubSkill("new-skill"))

            advanceUntilIdle()
            assertFalse(viewModel.uiState.value.isInstalling)
            assertNull(viewModel.uiState.value.installingSkillId)
            assertNotNull(viewModel.uiState.value.toastMessage)
            assertEquals(
                UiText.res(R.string.skills_msg_installed, "new-skill"),
                viewModel.uiState.value.toastMessage,
            )
            // Refresh was called
            assertFalse(viewModel.uiState.value.isLoading)
            assertEquals(1, viewModel.uiState.value.skills.size)
        }

    @Test
    fun testSkillsHub_install_error() =
        runTest {
            coEvery { mockApiService.installHubSkill(any()) } returns
                createErrorResponse(500)

            val viewModel = SkillsViewModel(mockApp).onTestIo()
            viewModel.installSkill(HubSkill("failing-skill"))

            advanceUntilIdle()
            assertFalse(viewModel.uiState.value.isInstalling)
            assertNull(viewModel.uiState.value.installingSkillId)
            assertNotNull(viewModel.uiState.value.toastMessage)
            assertEquals(
                UiText.failure(R.string.skills_msg_install_failed, "failing-skill", mapHttpError(500).toUiText()),
                viewModel.uiState.value.toastMessage,
            )
        }

    @Test
    fun testSkillsHub_uninstall_success() =
        runTest {
            coEvery { mockApiService.uninstallHubSkill(any()) } returns
                Response.success(ActionResponse(ok = true, name = "skills-uninstall"))
            coEvery { mockApiService.getActionStatus("skills-uninstall") } returns
                Response.success(ActionStatusResponse(running = false, exit_code = 0))
            coEvery { mockApiService.getSkills() } returns
                Response.success(emptyList())

            val viewModel = SkillsViewModel(mockApp).onTestIo()
            viewModel.uninstallSkill("hub-skill")

            advanceUntilIdle()
            assertFalse(viewModel.uiState.value.isUninstalling)
            assertNull(viewModel.uiState.value.uninstallingSkillName)
            assertNotNull(viewModel.uiState.value.toastMessage)
            assertEquals(
                UiText.res(R.string.skills_msg_uninstalled, "hub-skill"),
                viewModel.uiState.value.toastMessage,
            )
            // Refresh was called — skills list is now empty
            assertEquals(0, viewModel.uiState.value.skills.size)
        }

    @Test
    fun testSkillsHub_uninstall_error() =
        runTest {
            coEvery { mockApiService.uninstallHubSkill(any()) } returns
                createErrorResponse(500)

            val viewModel = SkillsViewModel(mockApp).onTestIo()
            viewModel.uninstallSkill("failing-skill")

            advanceUntilIdle()
            assertFalse(viewModel.uiState.value.isUninstalling)
            assertNull(viewModel.uiState.value.uninstallingSkillName)
            assertNotNull(viewModel.uiState.value.toastMessage)
            assertEquals(
                UiText.failure(R.string.skills_msg_uninstall_failed, "failing-skill", mapHttpError(500).toUiText()),
                viewModel.uiState.value.toastMessage,
            )
        }

    // ── Skills Preview ────────────────────────────────────────────────────

    // Cron Jobs Screen:
    @Test
    fun testCronJobsListing_success() =
        runTest {
            val job = CronJob("id1", "Job 1", JsonPrimitive("*/5 * * * *"), "active", "success", "2026-06-15T15:10:00Z")
            coEvery { mockApiService.getCronJobs() } returns Response.success(listOf(job))

            val viewModel = CronJobsViewModel().onTestIo()
            viewModel.loadCronJobs()
            assertTrue(viewModel.uiState.value.isLoading)

            advanceUntilIdle()

            assertFalse(viewModel.uiState.value.isLoading)
            assertEquals(1, viewModel.uiState.value.jobs.size)
            assertEquals(
                "id1",
                viewModel.uiState.value.jobs[0]
                    .id,
            )
            assertEquals(
                "Job 1",
                viewModel.uiState.value.jobs[0]
                    .name,
            )
            assertEquals(
                "active",
                viewModel.uiState.value.jobs[0]
                    .state,
            )
            assertEquals(
                "success",
                viewModel.uiState.value.jobs[0]
                    .last_run_status,
            )
            assertEquals(
                "2026-06-15T15:10:00Z",
                viewModel.uiState.value.jobs[0]
                    .next_run,
            )
        }

    @Test
    fun testCronJobPause_success() =
        runTest {
            val job = CronJob("id1", "Job 1", JsonPrimitive("*/5 * * * *"), "active", null, null)
            coEvery { mockApiService.getCronJobs() } returns Response.success(listOf(job))
            coEvery { mockApiService.pauseCronJob("id1") } returns Response.success(Unit)

            val viewModel = CronJobsViewModel().onTestIo()
            viewModel.loadCronJobs()
            advanceUntilIdle()

            viewModel.pauseCronJob("id1")
            // Verify optimistic update
            assertEquals(
                "paused",
                viewModel.uiState.value.jobs[0]
                    .state,
            )

            advanceUntilIdle()
            assertEquals(
                "paused",
                viewModel.uiState.value.jobs[0]
                    .state,
            )
        }

    @Test
    fun testCronJobResume_success() =
        runTest {
            val job = CronJob("id1", "Job 1", JsonPrimitive("*/5 * * * *"), "paused", null, null)
            coEvery { mockApiService.getCronJobs() } returns Response.success(listOf(job))
            coEvery { mockApiService.resumeCronJob("id1") } returns Response.success(Unit)

            val viewModel = CronJobsViewModel().onTestIo()
            viewModel.loadCronJobs()
            advanceUntilIdle()

            viewModel.resumeCronJob("id1")
            // Verify optimistic update
            assertEquals(
                "scheduled",
                viewModel.uiState.value.jobs[0]
                    .state,
            )

            advanceUntilIdle()
            assertEquals(
                "scheduled",
                viewModel.uiState.value.jobs[0]
                    .state,
            )
        }

    @Test
    fun testCronJobTrigger_success() =
        runTest {
            coEvery { mockApiService.triggerCronJob("id1") } returns Response.success(Unit)

            val viewModel = CronJobsViewModel().onTestIo()
            viewModel.triggerCronJob("id1")
            advanceUntilIdle()

            assertEquals(UiText.res(R.string.cron_msg_triggered), viewModel.uiState.value.toastMessage)
        }

    @Test
    fun testCronJobDelete_success() =
        runTest {
            val job = CronJob("id1", "Job 1", null, null, null, null)
            coEvery { mockApiService.getCronJobs() } returns Response.success(listOf(job))
            coEvery { mockApiService.deleteCronJob("id1") } returns Response.success(Unit)

            val viewModel = CronJobsViewModel().onTestIo()
            viewModel.loadCronJobs()
            advanceUntilIdle()

            assertEquals(1, viewModel.uiState.value.jobs.size)

            viewModel.deleteCronJob("id1")
            // Verify optimistic update (immediate removal)
            assertTrue(
                viewModel.uiState.value.jobs
                    .isEmpty(),
            )

            advanceUntilIdle()
            assertTrue(
                viewModel.uiState.value.jobs
                    .isEmpty(),
            )
        }

    @Test
    fun testCronJobsLoad_failure() =
        runTest {
            coEvery { mockApiService.getCronJobs() } returns createErrorResponse(500)

            val viewModel = CronJobsViewModel().onTestIo()
            viewModel.loadCronJobs()
            advanceUntilIdle()

            assertFalse(viewModel.uiState.value.isLoading)
            assertNotNull(viewModel.uiState.value.errorMessage)
            assertEquals(
                UiText.res(R.string.cron_msg_load_failed, mapHttpError(500).toUiText()),
                viewModel.uiState.value.errorMessage,
            )
        }

    // Sessions History Screen:
    @Test
    fun testSessionsListing_success() =
        runTest {
            val session = SessionInfo("session-123", "Session 1", "2026-06-15T15:10:00Z", 5, "active")
            coEvery {
                mockApiService.getSessions(any(), any(), any(), null, "cron")
            } returns Response.success(SessionListResponse(listOf(session)))

            val viewModel = SessionsViewModel().tracked()
            viewModel.loadSessions()
            assertTrue(viewModel.uiState.value.isLoading)

            advanceUntilIdle()

            assertFalse(viewModel.uiState.value.isLoading)
            assertEquals(1, viewModel.uiState.value.sessions.size)
            assertEquals(
                "session-123",
                viewModel.uiState.value.sessions[0]
                    .id,
            )
            assertEquals(
                "Session 1",
                viewModel.uiState.value.sessions[0]
                    .title,
            )
            assertEquals(
                5,
                viewModel.uiState.value.sessions[0]
                    .message_count,
            )
            assertEquals(
                "active",
                viewModel.uiState.value.sessions[0]
                    .status,
            )
        }

    @Test
    fun testSessionsLoad_failure() =
        runTest {
            coEvery { mockApiService.getSessions(any(), any(), any(), null, "cron") } returns createErrorResponse(500)

            val viewModel = SessionsViewModel().tracked()
            viewModel.loadSessions()
            advanceUntilIdle()

            assertFalse(viewModel.uiState.value.isLoading)
            assertNotNull(viewModel.uiState.value.errorMessage)
            assertEquals(
                UiText.res(R.string.sessions_msg_load_failed, mapHttpError(500).toUiText()),
                viewModel.uiState.value.errorMessage,
            )
        }

    @Test
    fun testCronJobsRefresh() =
        runTest {
            val jobA = CronJob("idA", "Job A", null, null, null, null)
            val jobB = CronJob("idB", "Job B", null, null, null, null)
            coEvery { mockApiService.getCronJobs() } returnsMany
                listOf(
                    Response.success(listOf(jobA)),
                    Response.success(listOf(jobB)),
                )

            val viewModel = CronJobsViewModel().onTestIo()
            viewModel.loadCronJobs()
            advanceUntilIdle()
            assertEquals(
                "Job A",
                viewModel.uiState.value.jobs[0]
                    .name,
            )

            viewModel.loadCronJobs()
            advanceUntilIdle()
            assertEquals(
                "Job B",
                viewModel.uiState.value.jobs[0]
                    .name,
            )
        }

    // Navigation Drawer:
    @Test
    fun testNavigationDrawerTransitions() {
        val backStack = NavBackStack<NavKey>(ChatScreen)
        NavigationController.backStack = backStack

        assertEquals(ChatScreen, backStack.lastOrNull())

        NavigationController.navigateTo(SkillsScreen)
        assertEquals(SkillsScreen, backStack.lastOrNull())
        assertEquals(2, backStack.size)
        assertEquals(ChatScreen, backStack[0])

        NavigationController.navigateTo(CronJobsScreen)
        assertEquals(CronJobsScreen, backStack.lastOrNull())
        assertEquals(2, backStack.size)
        assertEquals(ChatScreen, backStack[0])

        // Drawer screen navigation always roots on ChatScreen
        NavigationController.navigateTo(ProfilesScreen)
        assertEquals(ProfilesScreen, backStack.lastOrNull())
        assertEquals(2, backStack.size)
        assertEquals(ChatScreen, backStack[0])
    }

    // ── Tier 2: Boundary & Corner Cases (>=5 per feature) ────────────────

    // Skills Screen boundary cases:
    @Test
    fun testSkillsLoad_httpError_400() =
        runTest {
            coEvery { mockApiService.getSkills() } returns createErrorResponse(400)
            val viewModel = SkillsViewModel(mockApp).onTestIo()
            viewModel.loadSkills()
            advanceUntilIdle()
            assertEquals(
                UiText.res(R.string.skills_msg_load_failed, mapHttpError(400).toUiText()),
                viewModel.uiState.value.errorMessage,
            )
        }

    @Test
    fun testSkillsLoad_httpError_404() =
        runTest {
            coEvery { mockApiService.getSkills() } returns createErrorResponse(404)
            val viewModel = SkillsViewModel(mockApp).onTestIo()
            viewModel.loadSkills()
            advanceUntilIdle()
            assertEquals(
                UiText.res(R.string.skills_msg_load_failed, mapHttpError(404).toUiText()),
                viewModel.uiState.value.errorMessage,
            )
        }

    @Test
    fun testSkillsLoad_httpError_500() =
        runTest {
            coEvery { mockApiService.getSkills() } returns createErrorResponse(500)
            val viewModel = SkillsViewModel(mockApp).onTestIo()
            viewModel.loadSkills()
            advanceUntilIdle()
            assertEquals(
                UiText.res(R.string.skills_msg_load_failed, mapHttpError(500).toUiText()),
                viewModel.uiState.value.errorMessage,
            )
        }

    @Test
    fun testSkillsLoad_networkTimeout() =
        runTest {
            coEvery { mockApiService.getSkills() } throws IOException("Timeout")
            val viewModel = SkillsViewModel(mockApp).onTestIo()
            viewModel.loadSkills()
            advanceUntilIdle()
            assertConnectionFailure(R.string.skills_msg_load_failed, viewModel.uiState.value.errorMessage, "Timeout")
        }

    @Test
    fun testSkillsLoad_emptyResponse() =
        runTest {
            coEvery { mockApiService.getSkills() } returns Response.success(emptyList())
            val viewModel = SkillsViewModel(mockApp).onTestIo()
            viewModel.loadSkills()
            advanceUntilIdle()
            assertFalse(viewModel.uiState.value.isLoading)
            assertTrue(
                viewModel.uiState.value.skills
                    .isEmpty(),
            )
            assertNull(viewModel.uiState.value.errorMessage)
        }

    @Test
    fun testSkillsToggle_httpError_500() =
        runTest {
            val skill = Skill("Skill 1", null, null, false)
            coEvery { mockApiService.getSkills() } returns Response.success(listOf(skill))
            coEvery { mockApiService.toggleSkill(any()) } returns createErrorResponse(500)

            val viewModel = SkillsViewModel(mockApp).onTestIo()
            viewModel.loadSkills()
            advanceUntilIdle()

            viewModel.toggleSkill(viewModel.uiState.value.skills[0])
            advanceUntilIdle()

            assertFalse(
                viewModel.uiState.value.skills[0]
                    .enabled,
            )
            assertEquals(
                UiText.res(R.string.skills_msg_toggle_failed, mapHttpError(500).toUiText()),
                viewModel.uiState.value.toastMessage,
            )
        }

    // Cron Jobs Screen boundary cases:
    @Test
    fun testCronJobsLoad_httpError_500() =
        runTest {
            coEvery { mockApiService.getCronJobs() } returns createErrorResponse(500)
            val viewModel = CronJobsViewModel().onTestIo()
            viewModel.loadCronJobs()
            advanceUntilIdle()
            assertEquals(
                UiText.res(R.string.cron_msg_load_failed, mapHttpError(500).toUiText()),
                viewModel.uiState.value.errorMessage,
            )
        }

    @Test
    fun testCronJobPause_httpError_500() =
        runTest {
            val job = CronJob("id1", "Job 1", null, "active", null, null)
            coEvery { mockApiService.getCronJobs() } returns Response.success(listOf(job))
            coEvery { mockApiService.pauseCronJob("id1") } returns createErrorResponse(500)

            val viewModel = CronJobsViewModel().onTestIo()
            viewModel.loadCronJobs()
            advanceUntilIdle()

            viewModel.pauseCronJob("id1")
            advanceUntilIdle()

            assertEquals(
                "active",
                viewModel.uiState.value.jobs[0]
                    .state,
            )
            assertEquals(
                UiText.failure(R.string.cron_msg_pause_failed, mapHttpError(500).toUiText()),
                viewModel.uiState.value.toastMessage,
            )
        }

    @Test
    fun testCronJobTrigger_httpError_500() =
        runTest {
            coEvery { mockApiService.triggerCronJob("id1") } returns createErrorResponse(500)

            val viewModel = CronJobsViewModel().onTestIo()
            viewModel.triggerCronJob("id1")
            advanceUntilIdle()

            assertEquals(
                UiText.failure(R.string.cron_msg_trigger_failed, mapHttpError(500).toUiText()),
                viewModel.uiState.value.toastMessage,
            )
        }

    @Test
    fun testCronJobDelete_httpError_500() =
        runTest {
            val job = CronJob("id1", "Job 1", null, null, null, null)
            coEvery { mockApiService.getCronJobs() } returns Response.success(listOf(job))
            coEvery { mockApiService.deleteCronJob("id1") } returns createErrorResponse(500)

            val viewModel = CronJobsViewModel().onTestIo()
            viewModel.loadCronJobs()
            advanceUntilIdle()

            viewModel.deleteCronJob("id1")
            advanceUntilIdle()

            assertEquals(1, viewModel.uiState.value.jobs.size)
            assertEquals(
                UiText.failure(R.string.cron_msg_delete_failed, mapHttpError(500).toUiText()),
                viewModel.uiState.value.toastMessage,
            )
        }

    @Test
    fun testCronJobsLoad_networkTimeout() =
        runTest {
            coEvery { mockApiService.getCronJobs() } throws IOException("Timeout")
            val viewModel = CronJobsViewModel().onTestIo()
            viewModel.loadCronJobs()
            advanceUntilIdle()
            assertConnectionFailure(R.string.cron_msg_load_failed, viewModel.uiState.value.errorMessage, "Timeout")
        }

    @Test
    fun testCronJobsLoad_emptyResponse() =
        runTest {
            coEvery { mockApiService.getCronJobs() } returns Response.success(emptyList())
            val viewModel = CronJobsViewModel().onTestIo()
            viewModel.loadCronJobs()
            advanceUntilIdle()
            assertFalse(viewModel.uiState.value.isLoading)
            assertTrue(
                viewModel.uiState.value.jobs
                    .isEmpty(),
            )
            assertNull(viewModel.uiState.value.errorMessage)
        }

    // ── Tier 3: Cross-Feature Combinations ────────────────────────────────

    @Test
    fun testDrawerTransitionDuringAction() =
        runTest {
            val skill = Skill("Skill 1", null, null, false)
            coEvery { mockApiService.getSkills() } returns Response.success(listOf(skill))
            coEvery { mockApiService.toggleSkill(any()) } returns Response.success(Unit)

            val viewModel = SkillsViewModel(mockApp).onTestIo()
            viewModel.loadSkills()
            advanceUntilIdle()

            // Set up drawer/backstack
            val backStack = NavBackStack<NavKey>(SkillsScreen)
            NavigationController.backStack = backStack

            viewModel.toggleSkill(viewModel.uiState.value.skills[0])

            // Transition during action
            NavigationController.navigateTo(CronJobsScreen)

            assertEquals(CronJobsScreen, NavigationController.backStack?.lastOrNull())

            // Complete the action
            advanceUntilIdle()

            // Verify the state is correct and didn't crash
            assertTrue(
                viewModel.uiState.value.skills[0]
                    .enabled,
            )
        }

    // ── Tier 4: Real-World Scenarios ─────────────────────────────────────

    @Test
    fun testFullUserSessionFlow() =
        runTest {
            // Step 1: User navigates to SkillsScreen (login itself is covered by the AuthLogin tests)
            val backStack = NavBackStack<NavKey>(ChatScreen)
            NavigationController.backStack = backStack
            NavigationController.navigateTo(SkillsScreen)
            assertEquals(SkillsScreen, NavigationController.backStack?.lastOrNull())

            // Step 2: User toggles a skill, but API fails
            val skill = Skill("Skill X", "Desc X", "Cat X", false)
            coEvery { mockApiService.getSkills() } returns Response.success(listOf(skill))
            coEvery { mockApiService.toggleSkill(any()) } returns createErrorResponse(500)

            val skillsViewModel = SkillsViewModel(mockApp).onTestIo()
            skillsViewModel.loadSkills()
            advanceUntilIdle()

            assertEquals(1, skillsViewModel.uiState.value.skills.size)
            assertFalse(
                skillsViewModel.uiState.value.skills[0]
                    .enabled,
            )

            skillsViewModel.toggleSkill(skill)
            // Verify optimistic update
            assertTrue(
                skillsViewModel.uiState.value.skills[0]
                    .enabled,
            )

            advanceUntilIdle()
            // Verify state reverts and toast is shown
            assertFalse(
                skillsViewModel.uiState.value.skills[0]
                    .enabled,
            )
            assertEquals(
                UiText.res(R.string.skills_msg_toggle_failed, mapHttpError(500).toUiText()),
                skillsViewModel.uiState.value.toastMessage,
            )

            // Step 3: User navigates to CronJobsScreen
            NavigationController.navigateTo(CronJobsScreen)
            assertEquals(CronJobsScreen, NavigationController.backStack?.lastOrNull())

            // Step 4: User triggers a cron job
            coEvery { mockApiService.triggerCronJob("job-1") } returns Response.success(Unit)
            val cronViewModel = CronJobsViewModel().onTestIo()
            cronViewModel.triggerCronJob("job-1")
            advanceUntilIdle()

            assertEquals(UiText.res(R.string.cron_msg_triggered), cronViewModel.uiState.value.toastMessage)
        }

    @Test
    fun testLogsListing_success() =
        runTest {
            coEvery { mockApiService.getLogs(file = "agent", lines = 100, level = "ALL", component = "all") } returns
                Response.success(LogResponse(listOf("Log line 1", "Log line 2")))

            val viewModel = LogsViewModel()
            viewModel.loadLogs()
            assertTrue(viewModel.uiState.value.isLoading)

            advanceUntilIdle()

            assertFalse(viewModel.uiState.value.isLoading)
            assertEquals(2, viewModel.uiState.value.logs.size)
            assertEquals("Log line 1", viewModel.uiState.value.logs[0])
            assertEquals("Log line 2", viewModel.uiState.value.logs[1])
        }

    @Test
    fun testPluginsManagement_success() =
        runTest {
            val plugin = PluginInfo("plugin-1", "Desc", "1.0", null, "disabled")
            coEvery { mockApiService.getPlugins() } returns Response.success(PluginsHubResponse(listOf(plugin)))
            coEvery { mockApiService.enablePlugin("plugin-1") } returns Response.success(Unit)

            val viewModel = PluginsViewModel(ioDispatcher = testDispatcher)
            viewModel.loadPlugins()
            advanceUntilIdle()

            assertEquals(1, viewModel.uiState.value.plugins.size)
            assertFalse(
                viewModel.uiState.value.plugins[0]
                    .enabled,
            )

            viewModel.togglePlugin(viewModel.uiState.value.plugins[0])
            // Optimistic toggle check
            assertTrue(
                viewModel.uiState.value.plugins[0]
                    .enabled,
            )

            advanceUntilIdle()
            assertTrue(
                viewModel.uiState.value.plugins[0]
                    .enabled,
            )
        }

    @Test
    fun testChannelsConfiguration_success() =
        runTest {
            val platform =
                MessagingPlatform(
                    id = "telegram",
                    name = "Telegram",
                    enabled = false,
                    configured = false,
                    envVars = emptyList(),
                )
            coEvery { mockApiService.getMessagingPlatforms() } returns
                Response.success(
                    MessagingPlatformResponse(
                        envPath = "/tmp/.env",
                        gatewayStartCommand = "hermes gateway start",
                        platforms = listOf(platform),
                    ),
                )
            coEvery { mockApiService.configurePlatform("telegram", any()) } returns
                Response.success(MessagingPlatformUpdateResponse(ok = true))

            val viewModel = ChannelsViewModel().tracked()
            viewModel.loadPlatforms()
            advanceUntilIdle()

            assertEquals(1, viewModel.uiState.value.platforms.size)

            viewModel.configurePlatform("telegram", mapOf("bot_token" to "xyz"))
            advanceUntilIdle()

            assertEquals(
                UiText.res(R.string.channels_msg_configured_restart, "telegram"),
                viewModel.uiState.value.toastMessage,
            )
        }

    @Test
    fun testKeysManagement_success() =
        runTest {
            coEvery { mockApiService.getEnvVars() } returns
                Response.success(mapOf("KEY1" to EnvVarConfig(true, "value1", "desc", null, null, false)))
            coEvery { mockApiService.updateEnvVar(any()) } returns Response.success(Unit)

            val viewModel = KeysViewModel().onTestIo()
            viewModel.loadKeys()
            advanceUntilIdle()

            val allVars =
                viewModel.uiState.value.categories
                    .flatMap { it.vars.entries }
                    .associate { it.key to it.value }
            assertEquals("value1", allVars["KEY1"]?.redactedValue)

            viewModel.updateKey("KEY1", "newValue")
            advanceUntilIdle()

            assertEquals(UiText.res(R.string.keys_msg_updated), viewModel.uiState.value.toastMessage)
        }

    @Test
    fun testSystemDiagnostics_success() =
        runTest(testDispatcher) {
            val stats =
                SystemStatsResponse(
                    cpu_percent = 50.0,
                    memory = MemoryStats(total = 8192, used = 4096, percent = 60.0),
                )
            val doctor = DoctorResponse(true, 24856, "doctor")
            coEvery { mockApiService.getSystemStats() } returns Response.success(stats)
            coEvery { mockApiService.runDoctor() } returns Response.success(doctor)
            coEvery { mockApiService.getStatus() } returns
                Response.success(StatusResponse("1.0", true, 0, false, null))
            coEvery { mockApiService.getPortal() } returns
                Response.success(PortalResponse(logged_in = false))
            coEvery { mockApiService.getCurator() } returns Response.success(CuratorResponse())
            coEvery { mockApiService.getMemory() } returns Response.success(MemoryResponse())
            coEvery { mockApiService.getCredentialPool() } returns
                Response.success(CredentialPoolResponse())
            coEvery { mockApiService.getCheckpoints() } returns
                Response.success(CheckpointsResponse())
            coEvery { mockApiService.getHooks() } returns Response.success(HookResponse())
            coEvery { mockApiService.checkHermesUpdate(false) } returns
                Response.success(UpdateCheckResponse())
            coEvery { mockApiService.triggerBackup(BackupTriggerRequest()) } returns Response.success(ActionResponse())

            val viewModel = SystemViewModel(mockApp, ioDispatcher = testDispatcher)
            viewModel.loadAll()
            advanceUntilIdle()

            assertEquals(
                50.0,
                viewModel.uiState.value.stats
                    ?.cpu_percent,
            )

            viewModel.triggerBackup()
            advanceUntilIdle()

            assertEquals(UiText.res(R.string.system_msg_backup_triggered), viewModel.uiState.value.toastMessage)
        }

    @Test
    fun testKanbanBoardAndTasks_success() =
        runTest {
            val board = KanbanBoard("board-1", "Backlog", null)
            val task = KanbanTask("task-1", "Do laundry", null, "todo", null)
            coEvery { mockApiService.getBoards(any()) } returns
                Response.success(KanbanBoardsResponse(listOf(board), "board-1"))
            coEvery { mockApiService.getBoard("board-1", any(), any()) } returns
                Response.success(KanbanBoardResponse(listOf(KanbanColumn("todo", listOf(task))), null, null))

            val viewModel =
                KanbanViewModel(
                    repository =
                        KanbanRepositoryImpl(
                            ioDispatcher = testDispatcher,
                            nudger =
                                object : KanbanDispatcherNudger {
                                    override fun scheduleNudge(board: String?) = Unit
                                },
                        ),
                    eventsClientProvider = { mockk<KanbanEventsClient>(relaxed = true) },
                ).tracked().also { it.ioDispatcher = testDispatcher }
            viewModel.loadBoards()
            advanceUntilIdle()

            assertEquals(
                "board-1",
                viewModel.uiState.value.selectedBoard
                    ?.id,
            )
            assertEquals(1, viewModel.uiState.value.tasks.size)
            assertEquals(
                "todo",
                viewModel.uiState.value.tasks[0]
                    .status,
            )

            // Desktop-style transition: todo -> ready is a direct write the
            // backend accepts; the VM PATCHes the target status.
            coEvery {
                mockApiService.updateTask(
                    eq("task-1"),
                    eq("board-1"),
                    any(),
                )
            } returns
                Response.success(
                    io.wutz.apollo.data.model
                        .UpdateTaskResponse(task = task.copy(status = "ready")),
                )
            coEvery { mockApiService.getBoard("board-1", any(), any()) } returns
                Response.success(
                    KanbanBoardResponse(
                        listOf(
                            KanbanColumn("todo", emptyList()),
                            KanbanColumn("ready", listOf(task.copy(status = "ready"))),
                        ),
                        null,
                        null,
                    ),
                )
            viewModel.moveTask(viewModel.uiState.value.tasks[0], KanbanTaskAction.READY)
            advanceUntilIdle()
            assertEquals(
                "ready",
                viewModel.uiState.value.tasks[0]
                    .status,
            )

            // Create path: returns CreateTaskResponse
            coEvery { mockApiService.createTask(any(), any()) } returns
                Response.success(
                    io.wutz.apollo.data.model.CreateTaskResponse(
                        task = KanbanTask("task-2", "Fresh task", status = "todo"),
                    ),
                )
            viewModel.createTask("Fresh task", null, "todo")
            advanceUntilIdle()
            assertEquals(UiText.res(R.string.kanban_msg_task_created), viewModel.uiState.value.toastMessage)
        }

    @Test
    fun testModelOptionsSelection_success() =
        runTest {
            val provider = ModelProvider("ollama", "Ollama", false, true, listOf("llama3"), 1, null, true, null, null)
            val profile = ProfileInfo("default", null, true, "llama3", "ollama", null, null, null, null)

            coEvery { mockApiService.getModelOptions(any(), any()) } returns
                Response.success(ModelOptionsResponse(listOf(provider)))
            coEvery { mockApiService.getActiveProfile() } returns
                Response.success(ActiveProfileResponse("default", null))
            coEvery { mockApiService.getProfiles() } returns Response.success(ProfilesResponse(listOf(profile)))
            coEvery { mockApiService.updateProfileModel("default", any()) } returns Response.success(Unit)
            coEvery { mockApiService.getAuxiliaryModels() } returns
                Response.success(
                    AuxiliaryModelsResponse(
                        tasks = emptyList(),
                        main = MainModelAssignment("openai", "gpt-4"),
                    ),
                )
            coEvery { mockApiService.getMoaModels() } returns
                Response.success<MoaConfigResponse>(
                    MoaConfigResponse(
                        presets = emptyMap(),
                        default_preset = "",
                        reference_models = emptyList(),
                        aggregator = MoaModelSlot("openai", "gpt-4"),
                        reference_temperature = 0.7,
                        aggregator_temperature = 0.7,
                        max_tokens = 4096,
                    ),
                )

            // Issue #1164: keep the real WS singleton off this test's mocked IO dispatcher.
            val viewModel =
                ModelViewModel(
                    ModelCatalogStore(repository = ModelOptionsRepository(connected = { false })),
                    ioDispatcher = testDispatcher,
                )
            viewModel.loadAll()
            advanceUntilIdle()

            assertEquals(1, viewModel.uiState.value.providers.size)
            assertEquals(
                "default",
                viewModel.uiState.value.activeProfile
                    ?.name,
            )
            assertEquals(
                "llama3",
                viewModel.uiState.value.activeProfile
                    ?.model,
            )

            viewModel.selectModel("ollama", "llama3")
            advanceUntilIdle()

            coVerify { mockApiService.updateProfileModel("default", any()) }
            assertEquals(
                UiText.res(R.string.model_msg_profile_model_set, "llama3"),
                viewModel.uiState.value.toastMessage,
            )
        }

    @Test
    fun testModelOptions_refreshFlagPropagation() =
        runTest {
            val provider = ModelProvider("ollama", "Ollama", false, true, listOf("llama3"), 1, null, true, null, null)
            val profile = ProfileInfo("default", null, true, "llama3", "ollama", null, null, null, null)

            coEvery { mockApiService.getModelOptions(any(), any()) } returns
                Response.success(ModelOptionsResponse(listOf(provider)))
            coEvery { mockApiService.getActiveProfile() } returns
                Response.success(ActiveProfileResponse("default", null))
            coEvery { mockApiService.getProfiles() } returns Response.success(ProfilesResponse(listOf(profile)))
            coEvery { mockApiService.getAuxiliaryModels() } returns
                Response.success(
                    AuxiliaryModelsResponse(
                        tasks = emptyList(),
                        main = MainModelAssignment("openai", "gpt-4"),
                    ),
                )
            coEvery { mockApiService.getMoaModels() } returns
                Response.success<MoaConfigResponse>(
                    MoaConfigResponse(
                        presets = emptyMap(),
                        default_preset = "",
                        reference_models = emptyList(),
                        aggregator = MoaModelSlot("openai", "gpt-4"),
                        max_tokens = 4096,
                    ),
                )

            val capturedRefresh = mutableListOf<Boolean>()
            coEvery { mockApiService.getModelOptions(any(), any()) } answers {
                capturedRefresh.add(firstArg())
                Response.success(ModelOptionsResponse(listOf(provider)))
            }

            // Default loadAll() must call getModelOptions with refresh = false
            // Issue #1164: keep the real WS singleton off this test's mocked IO dispatcher.
            val viewModel =
                ModelViewModel(
                    ModelCatalogStore(repository = ModelOptionsRepository(connected = { false })),
                    ioDispatcher = testDispatcher,
                )
            viewModel.loadAll()
            advanceUntilIdle()

            // Pull-to-refresh path must call getModelOptions with refresh = true
            viewModel.loadAll(refresh = true)
            advanceUntilIdle()

            assertEquals(listOf(false, true), capturedRefresh)
        }
}
