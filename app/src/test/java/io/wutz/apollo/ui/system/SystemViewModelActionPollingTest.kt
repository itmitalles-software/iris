package io.wutz.apollo.ui.system

import android.app.Application
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkAll
import io.wutz.apollo.R
import io.wutz.apollo.data.model.ActionResponse
import io.wutz.apollo.data.model.ActionStatusResponse
import io.wutz.apollo.data.remote.ApiClient
import io.wutz.apollo.data.remote.HermesApiService
import io.wutz.apollo.testutil.MainDispatcherRule
import io.wutz.apollo.ui.common.UiText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import retrofit2.Response
import java.util.concurrent.atomic.AtomicInteger

/**
 * The System screen's action log polling must not run forever when the
 * status endpoint keeps failing (the activity-scoped ViewModel outlives the screen).
 *
 * Every dispatcher of the ViewModel (main, migration, IO) is the same virtual one, so the
 * test advances virtual time in bounded steps. No coroutine can outlive the test on a real
 * thread and fail the next `runTest` after `Dispatchers.resetMain()` (#60).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SystemViewModelActionPollingTest {
    private val scheduler = TestCoroutineScheduler()

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule(StandardTestDispatcher(scheduler))
    private val dispatcher = mainDispatcherRule.dispatcher
    private val mockApp = mockk<Application>(relaxed = true)
    private val mockApi = mockk<HermesApiService>(relaxed = true)

    @Before
    fun setUp() {
        mockkObject(ApiClient)
        every { ApiClient.hermesApi } returns mockApi
        coEvery { mockApi.runSecurityAudit() } returns Response.success(ActionResponse(name = "security-audit"))
    }

    @After
    fun tearDown() {
        unmockkAll()
    }

    private fun newViewModel() = SystemViewModel(mockApp, migrationDispatcher = dispatcher, ioDispatcher = dispatcher)

    /** Advances virtual time one poll interval at a time until [condition] holds (bounded). */
    private fun driveUntil(condition: () -> Boolean) {
        repeat(MAX_DRIVE_STEPS) {
            scheduler.runCurrent()
            if (condition()) return
            scheduler.advanceTimeBy(SystemViewModel.ACTION_POLL_INTERVAL_MS)
        }
        check(condition()) { "condition not reached" }
    }

    /** Advances well past several poll intervals so a loop that should have stopped would show. */
    private fun settle() {
        scheduler.advanceTimeBy(SystemViewModel.ACTION_POLL_INTERVAL_MS * SETTLE_INTERVALS)
        scheduler.runCurrent()
    }

    @Test
    fun `polling stops after repeated status failures and reports it`() {
        val calls = AtomicInteger()
        coEvery { mockApi.getActionStatus("security-audit", any()) } answers {
            calls.incrementAndGet()
            Response.error(404, "not found".toResponseBody())
        }
        val vm = newViewModel()

        vm.runSecurityAudit()
        driveUntil {
            ((vm.uiState.value.toastMessage as? UiText.Failure)?.text as? UiText.Resource)?.id ==
                R.string.system_msg_action_status_lost
        }
        settle()

        assertEquals(SystemViewModel.MAX_ACTION_POLL_FAILURES, calls.get())
    }

    @Test
    fun `a successful poll resets the failure count`() {
        val calls = AtomicInteger()
        coEvery { mockApi.getActionStatus("security-audit", any()) } answers {
            val n = calls.incrementAndGet()
            when {
                n == 4 -> Response.success(ActionStatusResponse(name = "security-audit", running = true))
                n < 9 -> Response.error(404, "not found".toResponseBody())
                else -> Response.success(ActionStatusResponse(name = "security-audit", running = false))
            }
        }
        val vm = newViewModel()

        vm.runSecurityAudit()
        driveUntil { isFinished(vm) }
        settle()

        // Three failures, one success, then four failures stay below the cap until the action ends.
        assertEquals(9, calls.get())
        assertTrue(isFinished(vm))
    }

    private fun isFinished(vm: SystemViewModel): Boolean {
        val log = vm.uiState.value.actionLog ?: return false
        return log.running == false
    }

    private companion object {
        const val MAX_DRIVE_STEPS = 200
        const val SETTLE_INTERVALS = 20L
    }
}
