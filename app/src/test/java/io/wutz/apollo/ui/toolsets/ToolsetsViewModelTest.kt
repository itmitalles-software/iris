package io.wutz.apollo.ui.toolsets

import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkAll
import io.wutz.apollo.R
import io.wutz.apollo.data.local.AuthManager
import io.wutz.apollo.data.local.DataScope
import io.wutz.apollo.data.model.Toolset
import io.wutz.apollo.data.model.ToolsetToggleRequest
import io.wutz.apollo.data.remote.ApiClient
import io.wutz.apollo.data.remote.HermesApiService
import io.wutz.apollo.testutil.MainDispatcherRule
import io.wutz.apollo.ui.common.UiText
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import retrofit2.Response

@OptIn(ExperimentalCoroutinesApi::class)
class ToolsetsViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val api = mockk<HermesApiService>()
    private val scopeA = DataScope("a", "https://a.example", "default")
    private val scopeB = DataScope("b", "https://b.example", "default")
    private var currentScope = scopeA

    private val web = Toolset(name = "web", label = "Web", enabled = false)
    private val fs = Toolset(name = "fs", label = "Files", enabled = true)

    @Before
    fun setUp() {
        currentScope = scopeA
        mockkObject(ApiClient)
        every { ApiClient.hermesApi } returns api
        mockkObject(AuthManager)
        every { AuthManager.currentDataScope() } answers { currentScope }
    }

    @After
    fun tearDown() {
        unmockkAll()
    }

    private fun newVm() = ToolsetsViewModel(ioDispatcher = mainDispatcherRule.dispatcher)

    @Test
    fun `loadToolsets populates state uses SWR cache supports forceRefresh and reports errors`() =
        runTest {
            coEvery { api.getToolsets() } returns Response.success(listOf(web, fs))
            val vm = newVm()

            vm.loadToolsets()
            advanceUntilIdle()
            assertFalse(vm.uiState.value.isLoading)
            assertEquals(listOf(web, fs), vm.uiState.value.toolsets)
            coVerify(exactly = 1) { api.getToolsets() }

            // Revisit serves cached list immediately without loading spinner, then SWR revalidates.
            vm.loadToolsets(forceRefresh = false)
            assertFalse(vm.uiState.value.isLoading)
            assertEquals(listOf(web, fs), vm.uiState.value.toolsets)
            advanceUntilIdle()
            coVerify(exactly = 2) { api.getToolsets() }

            coEvery { api.getToolsets() } returns Response.error(500, "err".toResponseBody())
            vm.loadToolsets(forceRefresh = true)
            advanceUntilIdle()
            assertFalse(vm.uiState.value.isLoading)
            assertEquals(
                R.string.toolsets_msg_load_failed,
                (vm.uiState.value.errorMessage as? UiText.Resource)?.id,
            )
        }

    @Test
    fun `toggleToolset optimistically flips updates cache on success and reverts on failure`() =
        runTest {
            coEvery { api.getToolsets() } returns Response.success(listOf(web, fs))
            val toggleDeferred = CompletableDeferred<Response<Unit>>()
            coEvery { api.toggleToolset("web", ToolsetToggleRequest(true)) } coAnswers { toggleDeferred.await() }
            val vm = newVm()
            vm.loadToolsets()
            advanceUntilIdle()

            // Optimistic update before response arrives.
            vm.toggleToolset(web)
            assertTrue(
                vm.uiState.value.toolsets
                    .first { it.name == "web" }
                    .enabled,
            )

            toggleDeferred.complete(Response.success(Unit))
            advanceUntilIdle()
            assertTrue(
                vm.uiState.value.toolsets
                    .first { it.name == "web" }
                    .enabled,
            )

            // Revisit serves updated cached state immediately before SWR revalidates.
            coEvery { api.getToolsets() } returns Response.success(listOf(web.copy(enabled = true), fs))
            vm.loadToolsets(forceRefresh = false)
            assertTrue(
                vm.uiState.value.toolsets
                    .first { it.name == "web" }
                    .enabled,
            )
            advanceUntilIdle()
            assertTrue(
                vm.uiState.value.toolsets
                    .first { it.name == "web" }
                    .enabled,
            )
            coVerify(exactly = 2) { api.getToolsets() }

            // Failure reverts and shows toast.
            coEvery { api.toggleToolset("web", ToolsetToggleRequest(false)) } returns
                Response.error(500, "fail".toResponseBody())
            val toggledWeb =
                vm.uiState.value.toolsets
                    .first { it.name == "web" }
            vm.toggleToolset(toggledWeb)
            advanceUntilIdle()

            assertTrue(
                vm.uiState.value.toolsets
                    .first { it.name == "web" }
                    .enabled,
            )
            assertEquals(
                R.string.toolsets_msg_toggle_failed,
                (vm.uiState.value.toastMessage as? UiText.Resource)?.id,
            )
            vm.clearToast()
            assertNull(vm.uiState.value.toastMessage)
        }

    @Test
    fun `toggleToolset drops stale response after scope switch and clearScopeOwnedState resets`() =
        runTest {
            coEvery { api.getToolsets() } returns Response.success(listOf(web))
            val deferred = CompletableDeferred<Response<Unit>>()
            coEvery { api.toggleToolset("web", ToolsetToggleRequest(true)) } coAnswers { deferred.await() }
            val vm = newVm()
            vm.loadToolsets()
            advanceUntilIdle()

            vm.toggleToolset(web)
            currentScope = scopeB
            vm.clearScopeOwnedState()
            assertTrue(
                vm.uiState.value.toolsets
                    .isEmpty(),
            )
            assertNull(vm.uiState.value.errorMessage)

            deferred.complete(Response.error(500, "late".toResponseBody()))
            advanceUntilIdle()
            assertNull(vm.uiState.value.toastMessage)
            assertTrue(
                vm.uiState.value.toolsets
                    .isEmpty(),
            )
            assertNotNull(currentScope)
        }
}
