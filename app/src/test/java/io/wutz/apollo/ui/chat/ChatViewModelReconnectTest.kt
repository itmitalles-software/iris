package io.wutz.apollo.ui.chat

import io.mockk.coEvery
import io.wutz.apollo.R
import io.wutz.apollo.data.model.SessionMessage
import io.wutz.apollo.data.model.SessionMessagesResponse
import io.wutz.apollo.data.remote.ApiClient
import io.wutz.apollo.data.ws.ConnectionStatus
import io.wutz.apollo.data.ws.WsEvent
import io.wutz.apollo.data.ws.WsMethods
import io.wutz.apollo.ui.common.UiText
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the open chat keeps, ends or gives back when the socket drops and returns. */
@OptIn(ExperimentalCoroutinesApi::class)
class ChatViewModelReconnectTest : ChatViewModelTestBase() {
    private suspend fun TestScope.reconnect() {
        mockConnectionStatus.value = ConnectionStatus.RECONNECTING
        advanceUntilIdle()
        mockConnectionStatus.value = ConnectionStatus.CONNECTED
        mockEventsFlow.emit(WsEvent.GatewayReady(null))
        advanceUntilIdle()
    }

    private suspend fun TestScope.streamThenResume(running: Boolean): ChatViewModel {
        stubSession456Rests(success = true)
        val (viewModel, _) = createViewModelWithSession()
        val captured = captureSends()
        viewModel.switchSession("session-456")
        advanceUntilIdle()
        val firstResume = captured.last { it.first == WsMethods.SESSION_RESUME }.second
        mockEventsFlow.emit(WsEvent.RpcResult(firstResume, mapOf("session_id" to "runtime-1")))
        advanceUntilIdle()
        mockEventsFlow.emit(WsEvent.MessageStart("runtime-1"))
        mockEventsFlow.emit(WsEvent.MessageToken("Half a rep", "runtime-1"))
        advanceUntilIdle()
        assertTrue(viewModel.uiState.value.isAgentTyping)

        reconnect()
        val secondResume = captured.last { it.first == WsMethods.SESSION_RESUME }.second
        mockEventsFlow.emit(
            WsEvent.RpcResult(secondResume, mapOf("session_id" to "runtime-2", "running" to running)),
        )
        advanceUntilIdle()
        return viewModel
    }

    @Test
    fun turnFinishedWhileDisconnectedNoLongerLooksLikeTyping() =
        runTest {
            val viewModel = streamThenResume(running = false)

            assertTrue(viewModel.uiState.value.isSessionReady)
            assertFalse(viewModel.uiState.value.isAgentTyping)
            assertNull(viewModel.streamingState.value.streamingMessage)
        }

    @Test
    fun turnStillRunningAfterReconnectKeepsItsState() =
        runTest {
            val viewModel = streamThenResume(running = true)

            assertTrue(viewModel.uiState.value.isAgentTyping)
        }

    @Test
    fun attachmentsStagedInAnUnpromptedChatSurviveAReconnect() =
        runTest {
            val (viewModel, _) = createViewModelWithSession()
            viewModel.addAttachment("content://staged/photo", "photo.png", "image/png", 3)

            reconnect()

            assertEquals(
                listOf("photo.png"),
                viewModel.uiState.value.pendingAttachments
                    .map { it.name },
            )
        }

    @Test
    fun firstPromptReturnsToTheComposerWhenChatCreationIsInterrupted() =
        runTest {
            val viewModel = createViewModel()
            advanceUntilIdle()
            mockConnectionStatus.value = ConnectionStatus.CONNECTED
            mockEventsFlow.emit(WsEvent.GatewayReady(null))
            advanceUntilIdle()
            assertTrue(viewModel.sendMessage("My first question"))

            reconnect()

            assertEquals("My first question", viewModel.uiState.value.composerTextToRestore)
            assertEquals(UiText.res(R.string.chat_msg_first_prompt_unsent), viewModel.uiState.value.errorMessage)
            assertTrue(
                viewModel.uiState.value.messages
                    .isEmpty(),
            )
            assertFalse(viewModel.uiState.value.isSending)
        }

    @Test
    fun searchLoadsOlderPagesUntilItFindsAMatch() =
        runTest {
            val (viewModel, _) = createViewModelWithSession()
            var call = 0
            coEvery { ApiClient.hermesApi.getSessionMessages("session-456", any(), any(), any(), any()) } coAnswers {
                // Call 1 is the discarded order=latest probe of a server without pagination.
                val (offset, text) =
                    when (++call) {
                        1, 2 -> 60 to "newest"
                        3 -> 40 to "middle"
                        else -> 20 to "the needle"
                    }
                retrofit2.Response.success(
                    SessionMessagesResponse(
                        messages = listOf(SessionMessage(role = "user", content = JsonPrimitive(text))),
                        offset = offset,
                        total = 100,
                    ),
                )
            }
            viewModel.switchSession("session-456")
            advanceUntilIdle()
            viewModel.setSearchQuery("needle")
            advanceUntilIdle()
            assertEquals(0, viewModel.searchState.matchTotal)
            assertTrue(viewModel.uiState.value.hasOlderMessages)

            viewModel.searchOlderMessages()
            // The scan itself runs on Dispatchers.Default.
            val deadline = System.nanoTime() + 5_000_000_000L
            while (viewModel.searchState.isSearchingOlder && System.nanoTime() < deadline) {
                advanceUntilIdle()
                Thread.sleep(5)
            }

            assertEquals(1, viewModel.searchState.matchTotal)
            assertEquals(3, viewModel.uiState.value.messages.size)
            assertFalse(viewModel.searchState.isSearchingOlder)
        }
}
