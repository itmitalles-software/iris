package io.wutz.apollo.ui.chat

import io.mockk.every
import io.mockk.verify
import io.wutz.apollo.data.ws.ConnectionStatus
import io.wutz.apollo.data.ws.HermesWsClient
import io.wutz.apollo.data.ws.WsEvent
import io.wutz.apollo.data.ws.WsMethods
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ChatViewModelBackgroundRefreshTest {
    @get:Rule
    val harness = ChatViewModelHarness()

    @Test
    fun `background completion and session updates defer WS refreshes until foreground resume`() =
        runTest {
            var foreground = true
            every { HermesWsClient.isAppInForeground } answers { foreground }
            val (vm, sessionId) = harness.createViewModelWithSession(this)
            harness.sentRequestMethods.clear()
            // ViewModel init calls connect() once before the app moves to the background.
            verify(exactly = 1) { HermesWsClient.connect() }

            foreground = false
            harness.mockEventsFlow.emit(WsEvent.SessionUpdated(null))
            harness.mockEventsFlow.emit(
                WsEvent.MessageComplete(
                    text = "Done in background",
                    sessionId = sessionId,
                    completionId = "comp-bg-1",
                ),
            )
            advanceUntilIdle()

            assertFalse(harness.sentRequestMethods.any { it.first == WsMethods.SESSION_LIST })
            assertFalse(harness.sentRequestMethods.any { it.first == WsMethods.SESSION_CONTEXT_BREAKDOWN })
            assertFalse(harness.sentRequestMethods.any { it.first == WsMethods.SESSION_USAGE })
            verify(exactly = 1) { HermesWsClient.connect() }

            foreground = true
            vm.onForegroundResume()
            advanceUntilIdle()

            assertTrue(harness.sentRequestMethods.any { it.first == WsMethods.SESSION_LIST })
            assertTrue(
                harness.sentRequestMethods.any {
                    it.first == WsMethods.SESSION_CONTEXT_BREAKDOWN || it.first == WsMethods.SESSION_USAGE
                },
            )
        }

    @Test
    fun `background gateway ready without pending reply defers resume and reconnects on foreground`() =
        runTest {
            var foreground = true
            every { HermesWsClient.isAppInForeground } answers { foreground }
            every { HermesWsClient.pendingReply } returns false
            val (vm, _) = harness.createViewModelWithSession(this)
            harness.sentRequestMethods.clear()

            foreground = false
            harness.mockConnectionStatus.value = ConnectionStatus.CONNECTED
            harness.mockEventsFlow.emit(WsEvent.GatewayReady(null))
            advanceUntilIdle()

            assertFalse(harness.sentRequestMethods.any { it.first == WsMethods.SESSION_LIST })
            assertFalse(harness.sentRequestMethods.any { it.first == WsMethods.COMMANDS_CATALOG })
            assertFalse(harness.sentRequestMethods.any { it.first == WsMethods.SESSION_RESUME })

            harness.mockConnectionStatus.value = ConnectionStatus.DISCONNECTED
            foreground = true
            vm.onForegroundResume()
            advanceUntilIdle()

            verify(atLeast = 1) { HermesWsClient.connect() }
        }

    @Test
    fun `foreground completion refreshes sessions and context usage immediately`() =
        runTest {
            every { HermesWsClient.isAppInForeground } returns true
            val (_, sessionId) = harness.createViewModelWithSession(this)
            harness.sentRequestMethods.clear()

            harness.mockEventsFlow.emit(
                WsEvent.MessageComplete(
                    text = "Done in foreground",
                    sessionId = sessionId,
                    completionId = "comp-fg-1",
                ),
            )
            advanceUntilIdle()

            assertTrue(harness.sentRequestMethods.any { it.first == WsMethods.SESSION_LIST })
            assertTrue(
                harness.sentRequestMethods.any {
                    it.first == WsMethods.SESSION_CONTEXT_BREAKDOWN || it.first == WsMethods.SESSION_USAGE
                },
            )
        }
}
