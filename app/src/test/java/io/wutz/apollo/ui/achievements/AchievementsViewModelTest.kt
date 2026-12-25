package io.wutz.apollo.ui.achievements

import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkAll
import io.wutz.apollo.R
import io.wutz.apollo.data.local.AuthManager
import io.wutz.apollo.data.local.DataScope
import io.wutz.apollo.data.model.Achievement
import io.wutz.apollo.data.model.AchievementsResponse
import io.wutz.apollo.data.model.RecentUnlock
import io.wutz.apollo.data.model.ScanMeta
import io.wutz.apollo.data.model.ScanStatus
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
class AchievementsViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val api = mockk<HermesApiService>()
    private val scopeA = DataScope("a", "https://a.example", "default")
    private val scopeB = DataScope("b", "https://b.example", "default")
    private var currentScope = scopeA

    private fun response(
        items: List<Achievement> =
            listOf(
                Achievement(id = "2", name = "B", category = "zeta", unlocked = true, discovered = true),
                Achievement(id = "1", name = "A", category = "alpha", unlocked = false, discovered = true),
                Achievement(id = "3", name = "C", category = "alpha", unlocked = false, discovered = false),
            ),
        scanState: String = "idle",
        unlockedCount: Int = 1,
    ) = AchievementsResponse(
        achievements = items,
        unlockedCount = unlockedCount,
        discoveredCount = 2,
        secretCount = 1,
        totalCount = items.size,
        isStale = true,
        generatedAt = 1234L,
        scanMeta = ScanMeta(ScanStatus(state = scanState, lastError = "warn", lastDurationMs = 99L, runCount = 4)),
    )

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

    @Test
    fun `loadAchievements populates state caches hits and supports forceRefresh and errors`() =
        runTest {
            coEvery { api.getAchievements() } returns Response.success(response(scanState = "done"))
            val vm = AchievementsViewModel()

            vm.loadAchievements()
            advanceUntilIdle()

            val state = vm.uiState.value
            assertFalse(state.isLoading)
            assertEquals(3, state.achievements.size)
            assertEquals(1, state.unlockedCount)
            assertEquals(2, state.discoveredCount)
            assertEquals(1, state.secretCount)
            assertEquals(3, state.totalCount)
            assertTrue(state.isStale)
            assertEquals(1234L, state.generatedAt)
            assertEquals("done", state.scanState)
            assertEquals("warn", state.scanLastError)
            assertEquals(99L, state.scanLastDurationMs)
            assertEquals(4, state.scanRunCount)
            assertEquals(listOf("alpha", "zeta"), state.categories)
            coVerify(exactly = 1) { api.getAchievements() }

            // Revisit serves cached data immediately (no loading spinner), then revalidates via SWR.
            vm.loadAchievements(forceRefresh = false)
            assertFalse(vm.uiState.value.isLoading)
            assertEquals(3, vm.uiState.value.achievements.size)
            advanceUntilIdle()
            coVerify(exactly = 2) { api.getAchievements() }

            // Force refresh bypasses cache and surfaces error cleanly.
            coEvery { api.getAchievements() } returns Response.error(500, "err".toResponseBody())
            vm.loadAchievements(forceRefresh = true)
            advanceUntilIdle()
            assertFalse(vm.uiState.value.isLoading)
            assertEquals(
                R.string.achievements_msg_load_failed,
                (vm.uiState.value.errorMessage as? UiText.Resource)?.id,
            )
        }

    @Test
    fun `loadRecentUnlocks updates list and ignores errors silently`() =
        runTest {
            val unlock = RecentUnlock(id = "u1", name = "First", unlocked = true, discovered = true)
            coEvery { api.getRecentUnlocks() } returns Response.success(listOf(unlock))
            val vm = AchievementsViewModel()

            vm.loadRecentUnlocks()
            advanceUntilIdle()
            assertEquals(listOf(unlock), vm.uiState.value.recentUnlocks)
            assertNull(vm.uiState.value.errorMessage)

            coEvery { api.getRecentUnlocks() } returns Response.error(500, "boom".toResponseBody())
            vm.loadRecentUnlocks()
            advanceUntilIdle()
            assertNull(vm.uiState.value.errorMessage)
        }

    @Test
    fun `rescan updates cache and toast skips stale cache write and handles errors`() =
        runTest {
            val fresh = response(unlockedCount = 5)
            coEvery { api.rescanAchievements() } returns Response.success(fresh)
            val vm = AchievementsViewModel()

            vm.rescan()
            advanceUntilIdle()

            assertFalse(vm.uiState.value.isRescanning)
            assertEquals(5, vm.uiState.value.unlockedCount)
            assertEquals(
                R.string.achievements_msg_rescan_complete,
                (vm.uiState.value.toastMessage as? UiText.Resource)?.id,
            )

            // Next load serves the rescan-populated cache immediately before SWR revalidates.
            coEvery { api.getAchievements() } returns Response.success(response(unlockedCount = 5))
            vm.loadAchievements(forceRefresh = false)
            assertFalse(vm.uiState.value.isLoading)
            assertEquals(5, vm.uiState.value.unlockedCount)
            advanceUntilIdle()
            coVerify(exactly = 1) { api.getAchievements() }

            // Switching scope mid-rescan must not pollute scopeB's cache.
            val deferred = CompletableDeferred<Response<AchievementsResponse>>()
            coEvery { api.rescanAchievements() } coAnswers { deferred.await() }
            coEvery { api.getAchievements() } returns Response.success(response(unlockedCount = 9))
            vm.rescan()
            currentScope = scopeB
            deferred.complete(Response.success(response(unlockedCount = 7)))
            advanceUntilIdle()

            vm.loadAchievements(forceRefresh = false)
            advanceUntilIdle()
            assertEquals(9, vm.uiState.value.unlockedCount)

            // Failure clears isRescanning and shows failure toast.
            coEvery { api.rescanAchievements() } returns Response.error(500, "fail".toResponseBody())
            vm.rescan()
            advanceUntilIdle()
            assertFalse(vm.uiState.value.isRescanning)
            assertEquals(
                R.string.achievements_msg_rescan_failed,
                ((vm.uiState.value.toastMessage as? UiText.Failure)?.text as? UiText.Resource)?.id,
            )
        }

    @Test
    fun `resetState reloads fresh data and reports failures`() =
        runTest {
            coEvery { api.resetAchievementState() } returns Response.success(Unit)
            coEvery { api.getAchievements() } returns Response.success(response(unlockedCount = 0))
            val vm = AchievementsViewModel()

            vm.resetState()
            advanceUntilIdle()

            assertFalse(vm.uiState.value.isResetting)
            assertEquals(0, vm.uiState.value.unlockedCount)
            assertEquals(
                R.string.achievements_msg_reset_done,
                (vm.uiState.value.toastMessage as? UiText.Resource)?.id,
            )
            coVerify(exactly = 1) { api.getAchievements() }

            coEvery { api.resetAchievementState() } returns Response.error(500, "nope".toResponseBody())
            vm.resetState()
            advanceUntilIdle()
            assertFalse(vm.uiState.value.isResetting)
            assertEquals(
                R.string.achievements_msg_reset_failed,
                ((vm.uiState.value.toastMessage as? UiText.Failure)?.text as? UiText.Resource)?.id,
            )
        }

    @Test
    fun `filters clearScopeOwnedState and clearToast behave as expected`() =
        runTest {
            coEvery { api.getAchievements() } returns Response.success(response())
            val vm = AchievementsViewModel()
            vm.loadAchievements()
            advanceUntilIdle()

            vm.setActiveCategory("alpha")
            vm.setActiveState("unlocked")
            assertEquals("alpha", vm.uiState.value.activeCategory)
            assertEquals("unlocked", vm.uiState.value.activeState)
            vm.setActiveCategory("")
            vm.setActiveState("")
            assertNull(vm.uiState.value.activeCategory)
            assertNull(vm.uiState.value.activeState)

            vm.clearScopeOwnedState()
            assertTrue(
                vm.uiState.value.achievements
                    .isEmpty(),
            )
            assertEquals(0, vm.uiState.value.totalCount)
            assertTrue(
                vm.uiState.value.categories
                    .isEmpty(),
            )
            assertTrue(
                vm.uiState.value.recentUnlocks
                    .isEmpty(),
            )
            assertNull(vm.uiState.value.errorMessage)

            coEvery { api.rescanAchievements() } returns Response.error(500, "fail".toResponseBody())
            vm.rescan()
            advanceUntilIdle()
            assertNotNull(vm.uiState.value.toastMessage)
            vm.clearToast()
            assertNull(vm.uiState.value.toastMessage)
        }
}
