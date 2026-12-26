package io.wutz.apollo.ui.analytics

import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkAll
import io.wutz.apollo.data.local.AnalyticsCacheStore
import io.wutz.apollo.data.local.DataScope
import io.wutz.apollo.data.model.AnalyticsResponse
import io.wutz.apollo.data.model.AnalyticsTotals
import io.wutz.apollo.data.model.ModelsAnalyticsResponse
import io.wutz.apollo.data.remote.ApiClient
import io.wutz.apollo.data.remote.HermesApiService
import io.wutz.apollo.testutil.MainDispatcherRule
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import retrofit2.Response

/** Usage and costs belong to one server/profile and one day window; they are never shown or stored under another. */
@OptIn(ExperimentalCoroutinesApi::class)
class AnalyticsViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()
    private val dispatcher = mainDispatcherRule.dispatcher
    private val api = mockk<HermesApiService>()
    private val store = mockk<AnalyticsCacheStore>(relaxed = true)
    private val serverA = DataScope(connectionProfileId = "a", baseUrl = "http://a:9119", activeProfileId = "default")
    private val serverB = DataScope(connectionProfileId = "b", baseUrl = "http://b:9119", activeProfileId = "default")
    private var scope = serverA

    private fun usage(
        days: Int,
        cost: Double,
    ) = AnalyticsResponse(period_days = days, totals = AnalyticsTotals(total_estimated_cost = cost))

    @Before
    fun setUp() {
        mockkObject(ApiClient)
        every { ApiClient.hermesApi } returns api
        every { store.currentScope() } answers { scope }
        coEvery { store.load(any(), any(), any()) } returns null
        stubUsage(cost = 1.0)
        coEvery { api.getModelsAnalytics(any(), any()) } answers {
            Response.success(ModelsAnalyticsResponse(period_days = firstArg()))
        }
    }

    @After
    fun tearDown() {
        unmockkAll()
    }

    private fun stubUsage(cost: Double) {
        coEvery { api.getAnalytics(any(), any()) } answers { Response.success(usage(firstArg(), cost)) }
    }

    private fun failUsage() {
        coEvery { api.getAnalytics(any(), any()) } answers { Response.error(403, "".toResponseBody()) }
    }

    private fun settle() = dispatcher.scheduler.advanceUntilIdle()

    private fun shown(): AnalyticsViewModel =
        AnalyticsViewModel(mockk(relaxed = true), store).also {
            it.loadForCurrentScope()
            settle()
        }

    @Test
    fun `showing the screen again for the same server does not reload`() {
        val vm = shown()

        vm.loadForCurrentScope()
        settle()

        assertEquals(usage(30, 1.0), vm.uiState.value.usage)
        coVerify(exactly = 1) { api.getAnalytics(30, any()) }
    }

    @Test
    fun `a server switch drops the old costs at once and loads the new ones`() {
        val vm = shown()

        scope = serverB
        stubUsage(cost = 2.0)
        vm.loadForCurrentScope()

        assertNull(vm.uiState.value.usage)
        assertNull(vm.uiState.value.models)
        settle()
        assertEquals(usage(30, 2.0), vm.uiState.value.usage)
    }

    @Test
    fun `a failed usage call neither shows nor stores the previous server's usage`() {
        val vm = shown()

        scope = serverB
        failUsage()
        vm.loadForCurrentScope()
        settle()

        assertNull(vm.uiState.value.usage)
        assertNotNull(vm.uiState.value.errorMessage)
        coVerify(exactly = 0) { store.save(any(), any(), any(), any(), serverB) }
    }

    @Test
    fun `a failed usage call neither shows nor stores another day window's usage`() {
        coEvery { api.getAnalytics(7, any()) } answers { Response.error(403, "".toResponseBody()) }
        val vm = shown()

        vm.setDays(7)
        settle()

        assertNull(vm.uiState.value.usage)
        assertEquals(
            7,
            vm.uiState.value.models
                ?.period_days,
        )
        coVerify(exactly = 0) { store.save(7, any(), any(), any(), any()) }
    }

    @Test
    fun `a failed refresh keeps the usage of the same window`() {
        val vm = shown()

        failUsage()
        vm.load()
        settle()

        assertEquals(usage(30, 1.0), vm.uiState.value.usage)
        coVerify(exactly = 1) { store.save(30, any(), any(), any(), any()) }
    }

    @Test
    fun `a response arriving after a server switch is dropped`() {
        val slow = CompletableDeferred<Unit>()
        coEvery { api.getAnalytics(any(), any()) } coAnswers {
            slow.await()
            Response.success(usage(firstArg(), 1.0))
        }
        val vm = shown()

        // The switch happens on another screen, so nothing cancels the running load.
        scope = serverB
        slow.complete(Unit)
        settle()

        assertNull(vm.uiState.value.usage)
        coVerify(exactly = 0) { store.save(any(), any(), any(), any(), any()) }

        scope = serverA
        vm.loadForCurrentScope()
        settle()
        assertEquals(usage(30, 1.0), vm.uiState.value.usage)
    }
}
