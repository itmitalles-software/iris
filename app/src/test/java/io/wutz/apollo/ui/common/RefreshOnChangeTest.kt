package io.wutz.apollo.ui.common

import androidx.lifecycle.ViewModel
import io.wutz.apollo.data.remote.NetworkResult
import io.wutz.apollo.data.ws.ChangeEventHub
import io.wutz.apollo.data.ws.ChangeEvents
import io.wutz.apollo.data.ws.WsEvent
import io.wutz.apollo.testutil.MainDispatcherRule
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/**
 * Regression guard for issue #784: `refreshOnChange` must react to hub events
 * WITHOUT touching the HermesWsClient singleton — constructing a ViewModel
 * that wires it must be safe in a plain unit-test JVM (no mockkObject of
 * HermesWsClient, no static mocks). This used to poison the whole suite with
 * ExceptionInInitializerError at MockKStub.kt:106.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RefreshOnChangeTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()
    private val testDispatcher = mainDispatcherRule.dispatcher

    private class TestViewModel : ViewModel() {
        val state = MutableStateFlow("initial")
        var job: kotlinx.coroutines.Job? = null

        init {
            job =
                refreshOnChange(
                    eventType = ChangeEvents.CRON,
                    apiCall = { NetworkResult.Success("refreshed") },
                    onSuccess = { state.value = it },
                )
        }

        fun cleanup() {
            job?.cancel()
        }
    }

    @Test
    fun testRefreshOnChange_updatesOnMatchingEvent() =
        runTest(testDispatcher) {
            val viewModel = TestViewModel()
            try {
                // Let the init coroutine run so the collector actually subscribes
                // before the event fires (replay=0 — events before subscription
                // are dropped, matching production where VMs subscribe at
                // construction and events arrive afterwards).
                advanceUntilIdle()
                ChangeEventHub.emit(WsEvent.ChangeEvent(ChangeEvents.CRON))
                advanceUntilIdle()
                assertEquals("refreshed", viewModel.state.value)
            } finally {
                viewModel.cleanup()
            }
        }

    @Test
    fun testRefreshOnChange_ignoresOtherEventTypes() =
        runTest(testDispatcher) {
            val viewModel = TestViewModel()
            try {
                advanceUntilIdle()
                ChangeEventHub.emit(WsEvent.ChangeEvent(ChangeEvents.SESSIONS))
                advanceUntilIdle()
                assertEquals("initial", viewModel.state.value)
            } finally {
                viewModel.cleanup()
            }
        }
}
