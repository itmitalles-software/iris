package io.wutz.apollo.ui.skills

import android.app.Application
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkAll
import io.wutz.apollo.R
import io.wutz.apollo.data.local.AuthManager
import io.wutz.apollo.data.local.DataScope
import io.wutz.apollo.data.model.ActionResponse
import io.wutz.apollo.data.model.ActionStatusResponse
import io.wutz.apollo.data.model.HubSkill
import io.wutz.apollo.data.model.SaveSkillContentRequest
import io.wutz.apollo.data.model.SkillContentResponse
import io.wutz.apollo.data.model.SkillHubInstallRequest
import io.wutz.apollo.data.model.SkillHubSource
import io.wutz.apollo.data.model.SkillHubSourcesResponse
import io.wutz.apollo.data.model.SkillHubUninstallRequest
import io.wutz.apollo.data.model.SkillScanFinding
import io.wutz.apollo.data.model.SkillScanResponse
import io.wutz.apollo.data.remote.ApiClient
import io.wutz.apollo.data.remote.HermesApiService
import io.wutz.apollo.testutil.MainDispatcherRule
import io.wutz.apollo.ui.common.UiText
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import retrofit2.Response

@OptIn(ExperimentalCoroutinesApi::class)
class SkillsViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()
    private val testDispatcher = mainDispatcherRule.dispatcher
    private val mockApi = mockk<HermesApiService>(relaxed = true)
    private val app = mockk<Application>(relaxed = true)

    private fun createViewModel(): SkillsViewModel = SkillsViewModel(app).also { it.ioDispatcher = testDispatcher }

    private fun settle() {
        testDispatcher.scheduler.advanceUntilIdle()
    }

    private val sourcesResponse =
        SkillHubSourcesResponse(
            sources =
                listOf(
                    SkillHubSource(id = "hermes-index", label = "Hermes Index", available = true),
                    SkillHubSource(id = "github", label = "GitHub", rateLimited = true),
                ),
            indexAvailable = true,
            featured =
                listOf(
                    HubSkill(
                        name = "web-research",
                        description = "Find and verify current web facts",
                        source = "hermes-index",
                        identifier = "hermes-index:web-research",
                    ),
                ),
        )

    private val scanResponse =
        SkillScanResponse(
            identifier = "hermes-index:web-research",
            name = "web-research",
            source = "hermes-index",
            trustLevel = "trusted",
            verdict = "safe",
            summary = "No issues found",
            policy = "allow",
            policyReason = "No dangerous patterns detected.",
            findings =
                listOf(
                    SkillScanFinding(
                        severity = "low",
                        category = "network",
                        file = "scripts/fetch.py",
                        line = 12,
                        description = "Uses urllib without a timeout.",
                    ),
                ),
            severityCounts = mapOf("low" to 1),
        )

    @Before
    fun setUp() {
        mockkObject(ApiClient)
        every { ApiClient.hermesApi } returns mockApi
    }

    @After
    fun tearDown() {
        unmockkAll()
    }

    @Test
    fun `loadHubSources stores sources and featured skills`() {
        coEvery { mockApi.getSkillHubSources() } returns Response.success(sourcesResponse)
        val vm = createViewModel()
        vm.loadHubSources()
        settle()

        assertEquals(sourcesResponse.sources, vm.uiState.value.hubSources)
        assertEquals(sourcesResponse.featured, vm.uiState.value.hubFeatured)
        assertEquals(false, vm.uiState.value.isHubSourcesLoading)
        assertNull(vm.uiState.value.hubSourcesError)
    }

    @Test
    fun `loadHubSources surfaces an error`() {
        coEvery { mockApi.getSkillHubSources() } returns
            Response.error(
                404,
                """{"detail":"Hub sources unavailable"}""".toResponseBody("application/json".toMediaTypeOrNull()),
            )
        val vm = createViewModel()
        vm.loadHubSources()
        settle()

        assertEquals(
            UiText.res(R.string.skills_msg_hub_sources_failed, UiText.raw("Hub sources unavailable")),
            vm.uiState.value.hubSourcesError,
        )
        assertEquals(false, vm.uiState.value.isHubSourcesLoading)
    }

    @Test
    fun `setViewMode HUB triggers sources load when landing is empty`() {
        coEvery { mockApi.getSkillHubSources() } returns Response.success(sourcesResponse)
        val vm = createViewModel()
        vm.setViewMode(SkillsViewMode.HUB)
        settle()

        coVerify { mockApi.getSkillHubSources() }
        assertEquals(sourcesResponse.featured, vm.uiState.value.hubFeatured)
    }

    @Test
    fun `scanHubSkill stores the scan result for the identifier`() {
        coEvery { mockApi.scanHubSkill(identifier = "hermes-index:web-research") } returns
            Response.success(scanResponse)
        val vm = createViewModel()
        vm.scanHubSkill("hermes-index:web-research")
        settle()

        assertEquals("hermes-index:web-research", vm.uiState.value.hubScanIdentifier)
        assertEquals(scanResponse, vm.uiState.value.hubScanResult)
        assertEquals(false, vm.uiState.value.isHubScanning)
        assertNull(vm.uiState.value.hubScanError)
    }

    @Test
    fun `scanHubSkill surfaces an error`() {
        coEvery { mockApi.scanHubSkill(identifier = "broken:skill") } returns
            Response.error(
                404,
                """{"detail":"Skill not found"}""".toResponseBody("application/json".toMediaTypeOrNull()),
            )
        val vm = createViewModel()
        vm.scanHubSkill("broken:skill")
        settle()

        assertEquals("broken:skill", vm.uiState.value.hubScanIdentifier)
        assertNull(vm.uiState.value.hubScanResult)
        assertEquals(false, vm.uiState.value.isHubScanning)
        assertEquals(UiText.raw("Skill not found"), vm.uiState.value.hubScanError)
    }

    @Test
    fun `scanHubSkill ignores blank identifiers`() {
        val vm = createViewModel()
        vm.scanHubSkill(" ")
        settle()

        assertNull(vm.uiState.value.hubScanIdentifier)
        coVerify(exactly = 0) { mockApi.scanHubSkill(any()) }
    }

    @Test
    fun `clearHubScan resets scan state`() {
        coEvery { mockApi.scanHubSkill(identifier = "hermes-index:web-research") } returns
            Response.success(scanResponse)
        val vm = createViewModel()
        vm.scanHubSkill("hermes-index:web-research")
        settle()
        vm.clearHubScan()

        assertNull(vm.uiState.value.hubScanIdentifier)
        assertNull(vm.uiState.value.hubScanResult)
        assertNull(vm.uiState.value.hubScanError)
        assertEquals(false, vm.uiState.value.isHubScanning)
    }

    // ── Skill editor content (review U17) ──

    @Test
    fun `late content of a previously edited skill never fills another skill's editor`() {
        val gateA = CompletableDeferred<Unit>()
        coEvery { mockApi.getSkillContent("alpha") } coAnswers {
            gateA.await()
            Response.success(SkillContentResponse(name = "alpha", content = "alpha content"))
        }
        coEvery { mockApi.getSkillContent("beta") } returns
            Response.success(SkillContentResponse(name = "beta", content = "beta content"))
        coEvery { mockApi.saveSkillContent(any()) } returns Response.success(Unit)
        val vm = createViewModel()

        vm.loadSkillContent("alpha")
        settle()
        vm.clearEditor()
        vm.loadSkillContent("beta")
        settle()
        gateA.complete(Unit)
        settle()

        assertEquals("beta", vm.uiState.value.editingSkillName)
        assertEquals("beta content", vm.uiState.value.skillContent)

        vm.saveSkillContent("beta", "beta edited")
        settle()
        coVerify(
            exactly = 1,
        ) { mockApi.saveSkillContent(SaveSkillContentRequest(name = "beta", content = "beta edited")) }
    }

    @Test
    fun `late content failure does not close another skill's editor`() {
        val gateA = CompletableDeferred<Unit>()
        coEvery { mockApi.getSkillContent("alpha") } coAnswers {
            gateA.await()
            Response.error(500, "{}".toResponseBody("application/json".toMediaTypeOrNull()))
        }
        val gateB = CompletableDeferred<Unit>()
        coEvery { mockApi.getSkillContent("beta") } coAnswers {
            gateB.await()
            Response.success(SkillContentResponse(name = "beta", content = "beta content"))
        }
        val vm = createViewModel()

        vm.loadSkillContent("alpha")
        settle()
        vm.loadSkillContent("beta")
        settle()
        gateA.complete(Unit)
        settle()

        assertEquals("beta", vm.uiState.value.editingSkillName)
        assertNull(vm.uiState.value.toastMessage)

        gateB.complete(Unit)
        settle()
        assertEquals("beta content", vm.uiState.value.skillContent)
    }

    @Test
    fun `content arriving after the editor was closed does not reopen it`() {
        val gate = CompletableDeferred<Unit>()
        coEvery { mockApi.getSkillContent("alpha") } coAnswers {
            gate.await()
            Response.success(SkillContentResponse(name = "alpha", content = "alpha content"))
        }
        val vm = createViewModel()

        vm.loadSkillContent("alpha")
        settle()
        vm.clearEditor()
        gate.complete(Unit)
        settle()

        assertNull(vm.uiState.value.editingSkillName)
        assertNull(vm.uiState.value.skillContent)
    }

    // ── Hub scan and preview belong to the opened skill ──

    @Test
    fun `a late scan verdict of the previous skill is ignored`() {
        val gate = CompletableDeferred<Unit>()
        coEvery { mockApi.scanHubSkill("a/tool") } coAnswers {
            withContext(NonCancellable) { gate.await() }
            Response.success(scanResponse.copy(identifier = "a/tool", verdict = "safe"))
        }
        coEvery { mockApi.scanHubSkill("b/tool") } returns
            Response.success(scanResponse.copy(identifier = "b/tool", verdict = "dangerous"))
        val vm = createViewModel()

        vm.scanHubSkill("a/tool")
        settle()
        vm.scanHubSkill("b/tool")
        settle()
        gate.complete(Unit)
        settle()

        assertEquals("b/tool", vm.uiState.value.hubScanIdentifier)
        assertEquals(
            "dangerous",
            vm.uiState.value.hubScanResult
                ?.verdict,
        )
    }

    @Test
    fun `a scan verdict after closing the scan is ignored`() {
        val gate = CompletableDeferred<Unit>()
        coEvery { mockApi.scanHubSkill("a/tool") } coAnswers {
            withContext(NonCancellable) { gate.await() }
            Response.success(scanResponse)
        }
        val vm = createViewModel()

        vm.scanHubSkill("a/tool")
        settle()
        vm.clearHubScan()
        gate.complete(Unit)
        settle()

        assertNull(vm.uiState.value.hubScanResult)
    }

    @Test
    fun `a late preview of the previous skill is ignored`() {
        val gate = CompletableDeferred<Unit>()
        coEvery { mockApi.previewHubSkill("a/tool") } coAnswers {
            withContext(NonCancellable) { gate.await() }
            Response.success(SkillContentResponse(name = "tool", content = "text of a"))
        }
        coEvery { mockApi.previewHubSkill("b/tool") } returns
            Response.success(SkillContentResponse(name = "tool", content = "text of b"))
        val vm = createViewModel()

        vm.previewHubSkill("a/tool")
        settle()
        vm.previewHubSkill("b/tool")
        settle()
        gate.complete(Unit)
        settle()

        assertEquals("b/tool", vm.uiState.value.hubPreviewIdentifier)
        assertEquals("text of b", vm.uiState.value.hubPreviewContent)
    }

    // ── Hub install: identifier in, result of the background action out ──

    private val hubTool = HubSkill(name = "tool", identifier = "b/tool")

    private fun stubInstall(vararg states: Response<ActionStatusResponse>) {
        coEvery { mockApi.installHubSkill(any()) } returns
            Response.success(ActionResponse(ok = true, name = "skills-install"))
        coEvery { mockApi.getActionStatus("skills-install") } returnsMany states.toList()
    }

    private fun running() = Response.success(ActionStatusResponse(running = true))

    private fun exited(
        code: Int?,
        vararg lines: String,
    ) = Response.success(ActionStatusResponse(running = false, exit_code = code, lines = lines.toList()))

    @Test
    fun `an install sends the identifier and reports success only after the action ended`() {
        stubInstall(running(), exited(0, "Installed: tool"))
        val vm = createViewModel()

        vm.installSkill(hubTool)
        testDispatcher.scheduler.advanceTimeBy(2_000)
        testDispatcher.scheduler.runCurrent()

        assertEquals("b/tool", vm.uiState.value.installingSkillId)
        assertNull(vm.uiState.value.toastMessage)

        settle()

        coVerify(exactly = 1) { mockApi.installHubSkill(SkillHubInstallRequest(identifier = "b/tool")) }
        assertNull(vm.uiState.value.installingSkillId)
        assertEquals(UiText.res(R.string.skills_msg_installed, "tool"), vm.uiState.value.toastMessage)
        coVerify(exactly = 1) { mockApi.getSkills() }
    }

    @Test
    fun `a blocked install is reported as failed with the server's last line`() {
        stubInstall(exited(1, "Scanning tool", "Installation blocked: dangerous verdict", ""))
        val vm = createViewModel()

        vm.installSkill(hubTool)
        settle()

        assertEquals(
            UiText.failure(
                R.string.skills_msg_install_failed,
                "tool",
                UiText.raw("Installation blocked: dangerous verdict"),
            ),
            vm.uiState.value.toastMessage,
        )
        coVerify(exactly = 0) { mockApi.getSkills() }
    }

    @Test
    fun `an unreadable install result only claims the start`() {
        stubInstall(Response.error(404, "{}".toResponseBody("application/json".toMediaTypeOrNull())))
        val vm = createViewModel()

        vm.installSkill(hubTool)
        settle()

        assertEquals(UiText.res(R.string.skills_msg_install_started, "tool"), vm.uiState.value.toastMessage)
        assertEquals(false, vm.uiState.value.isInstalling)
    }

    @Test
    fun `a hub skill without identifier is installed by name`() {
        assertEquals("b/tool", hubTool.installId)
        assertEquals("tool", HubSkill(name = "tool", identifier = " ").installId)
        assertEquals("tool", HubSkill(name = "tool").installId)
    }

    // ── Hub uninstall: wait for background action completion ──

    private fun stubUninstall(vararg states: Response<ActionStatusResponse>) {
        coEvery { mockApi.uninstallHubSkill(any()) } returns
            Response.success(ActionResponse(ok = true, name = "skills-uninstall"))
        coEvery { mockApi.getActionStatus("skills-uninstall") } returnsMany states.toList()
    }

    @Test
    fun `uninstall keeps spinner while action is running and reports success only after exit 0`() {
        stubUninstall(running(), exited(0, "Uninstalled: tool"))
        val vm = createViewModel()

        vm.uninstallSkill("tool")
        testDispatcher.scheduler.advanceTimeBy(2_000)
        testDispatcher.scheduler.runCurrent()

        assertEquals(true, vm.uiState.value.isUninstalling)
        assertEquals("tool", vm.uiState.value.uninstallingSkillName)
        assertNull(vm.uiState.value.toastMessage)
        coVerify(exactly = 0) { mockApi.getSkills() }

        settle()

        coVerify(exactly = 1) { mockApi.uninstallHubSkill(SkillHubUninstallRequest(name = "tool")) }
        assertEquals(false, vm.uiState.value.isUninstalling)
        assertNull(vm.uiState.value.uninstallingSkillName)
        assertEquals(UiText.res(R.string.skills_msg_uninstalled, "tool"), vm.uiState.value.toastMessage)
        coVerify(exactly = 1) { mockApi.getSkills() }
    }

    @Test
    fun `failed uninstall reports the server's last output line and does not reload skills`() {
        stubUninstall(exited(1, "Removing tool", "Uninstall failed: permission denied", ""))
        val vm = createViewModel()

        vm.uninstallSkill("tool")
        settle()

        assertEquals(
            UiText.failure(
                R.string.skills_msg_uninstall_failed,
                "tool",
                UiText.raw("Uninstall failed: permission denied"),
            ),
            vm.uiState.value.toastMessage,
        )
        assertEquals(false, vm.uiState.value.isUninstalling)
        coVerify(exactly = 0) { mockApi.getSkills() }
    }

    @Test
    fun `unreadable uninstall action status falls back to uninstall started`() {
        stubUninstall(Response.error(404, "{}".toResponseBody("application/json".toMediaTypeOrNull())))
        val vm = createViewModel()

        vm.uninstallSkill("tool")
        settle()

        assertEquals(UiText.res(R.string.skills_msg_uninstall_started, "tool"), vm.uiState.value.toastMessage)
        assertEquals(false, vm.uiState.value.isUninstalling)
    }

    @Test
    fun `switching scope while uninstall is polling suppresses stale toast and reload`() {
        val scopeA = DataScope("conn-a", "https://a.example.test", "default", 0L)
        val scopeB = DataScope("conn-b", "https://b.example.test", "default", 0L)
        var currentScope = scopeA
        mockkObject(AuthManager)
        every { AuthManager.currentDataScope() } answers { currentScope }
        coEvery { mockApi.uninstallHubSkill(any()) } returns
            Response.success(ActionResponse(ok = true, name = "skills-uninstall"))
        coEvery { mockApi.getActionStatus("skills-uninstall") } coAnswers {
            currentScope = scopeB
            exited(0, "Uninstalled: tool")
        }
        val vm = createViewModel()

        vm.uninstallSkill("tool")
        settle()

        assertEquals(false, vm.uiState.value.isUninstalling)
        assertNull(vm.uiState.value.uninstallingSkillName)
        assertNull(vm.uiState.value.toastMessage)
        coVerify(exactly = 0) { mockApi.getSkills() }
    }
}
