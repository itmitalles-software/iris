package io.wutz.apollo.ui.logs

import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkAll
import io.wutz.apollo.data.model.LogResponse
import io.wutz.apollo.data.remote.ApiClient
import io.wutz.apollo.data.remote.HermesApiService
import io.wutz.apollo.testutil.MainDispatcherRule
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import retrofit2.Response

@OptIn(ExperimentalCoroutinesApi::class)
class LogsViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()
    private val testDispatcher = mainDispatcherRule.dispatcher
    private val mockApi = mockk<HermesApiService>(relaxed = true)

    private fun settle() {
        testDispatcher.scheduler.advanceUntilIdle()
    }

    private fun stubLogs(lines: List<String> = listOf("INFO line one", "ERROR line two")) {
        coEvery { mockApi.getLogs(any(), any(), any(), any()) } returns
            Response.success(LogResponse(lines = lines))
    }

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
    fun `loadLogs requests default desktop-mirror filters`() {
        stubLogs()
        val vm = LogsViewModel()
        vm.loadLogs()
        settle()

        coVerify {
            mockApi.getLogs(
                file = "agent",
                lines = 100,
                level = "ALL",
                component = "all",
            )
        }
        assertEquals(listOf("INFO line one", "ERROR line two"), vm.uiState.value.logs)
        assertEquals(LogsFilters(), vm.uiState.value.filters)
    }

    @Test
    fun `setFilters reloads with the new server-side filters`() {
        stubLogs()
        val vm = LogsViewModel()
        vm.loadLogs()
        settle()

        val newFilters = LogsFilters(file = "errors", level = "ERROR", component = "gateway", lines = 50)
        vm.setFilters(newFilters)
        settle()

        coVerify {
            mockApi.getLogs(
                file = "errors",
                lines = 50,
                level = "ERROR",
                component = "gateway",
            )
        }
        assertEquals(newFilters, vm.uiState.value.filters)
        assertEquals(listOf("INFO line one", "ERROR line two"), vm.uiState.value.logs)
    }

    @Test
    fun `loadLogs falls back to legacy logs field when lines is absent`() {
        coEvery { mockApi.getLogs(any(), any(), any(), any()) } returns
            Response.success(LogResponse(logs = listOf("legacy line")))
        val vm = LogsViewModel()
        vm.loadLogs()
        settle()

        assertEquals(listOf("legacy line"), vm.uiState.value.logs)
    }

    @Test
    fun `a filter change drops the load still running for the old filters`() {
        val oldLoad = CompletableDeferred<Unit>()
        coEvery { mockApi.getLogs(file = "agent", any(), any(), any()) } coAnswers {
            oldLoad.await()
            Response.success(LogResponse(lines = listOf("agent line")))
        }
        coEvery { mockApi.getLogs(file = "errors", any(), any(), any()) } returns
            Response.success(LogResponse(lines = listOf("errors line")))
        val vm = LogsViewModel()
        vm.loadLogs()
        settle()

        vm.setFilters(
            vm.uiState.value.filters
                .copy(file = "errors"),
        )
        settle()
        assertEquals(listOf("errors line"), vm.uiState.value.logs)

        oldLoad.complete(Unit)
        settle()
        assertEquals(listOf("errors line"), vm.uiState.value.logs)
    }
}
