package io.wutz.apollo.ui.chat

import io.mockk.coEvery
import io.wutz.apollo.R
import io.wutz.apollo.data.model.SessionMessage
import io.wutz.apollo.data.model.SessionMessagesResponse
import io.wutz.apollo.data.remote.ApiClient
import io.wutz.apollo.data.ws.ConnectionStatus
import io.wutz.apollo.data.ws.JsonRpcError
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
    fun aNewChatStaysUnsentAfterItsSessionWasCreatedAndUntilTheFirstPrompt() =
        runTest {
            assertTrue(createViewModel().uiState.value.isUnsentNewChat)

            // The session id is already there when the screen first looks at the state (#224).
            val (viewModel, sessionId) = createViewModelWithSession()
            assertEquals(sessionId, viewModel.uiState.value.currentSessionId)
            assertTrue(viewModel.uiState.value.isUnsentNewChat)

            assertTrue(viewModel.sendMessage("First prompt"))
            advanceUntilIdle()
            assertFalse(viewModel.uiState.value.isUnsentNewChat)
        }

    @Test
    fun anExistingConversationIsNeverAnUnsentNewChat() =
        runTest {
            stubEmptySessionRests("session-456")
            val (viewModel, _) = createViewModelWithSession()
            captureSends()

            viewModel.switchSession("session-456")
            advanceUntilIdle()
            // No message is shown yet: an empty list alone does not make a chat new.
            assertEquals(
                Triple("session-456", 0, false),
                viewModel.uiState.value.run { Triple(currentSessionId, messages.size, isUnsentNewChat) },
            )

            viewModel.createNewSession()
            advanceUntilIdle()
            assertTrue(viewModel.uiState.value.isUnsentNewChat)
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
            advanceUntilIdle()

            assertEquals(1, viewModel.searchState.matchTotal)
            assertEquals(3, viewModel.uiState.value.messages.size)
            assertFalse(viewModel.searchState.isSearchingOlder)
        }

    private suspend fun TestScope.answerCreate(
        captured: List<Pair<String, String>>,
        storedId: String,
    ) {
        val create = captured.last { it.first == WsMethods.SESSION_CREATE }.second
        mockEventsFlow.emit(
            WsEvent.RpcResult(create, mapOf("session_id" to "runtime-$storedId", "stored_session_id" to storedId)),
        )
        advanceUntilIdle()
    }

    @Test
    fun unsubmittedFirstPromptOfAnUnstoredChatIsOfferedInTheNextNewChat() =
        runTest {
            stubSession456Rests(success = true)
            val store = ChatSendStore()
            val (viewModel, unstoredId) = createViewModelWithSession(sendStore = store)
            val captured = captureSends()
            assertTrue(viewModel.sendMessage("Never submitted"))
            viewModel.switchSession("session-456")
            advanceUntilIdle()

            assertTrue(store.all().none { it.sessionId == unstoredId })
            assertTrue(
                viewModel.uiState.value.pendingSends
                    .isEmpty(),
            )

            viewModel.createNewSession()
            advanceUntilIdle()
            answerCreate(captured, "next-chat")

            val offered =
                viewModel.uiState.value.pendingSends
                    .single()
            assertEquals("Never submitted", offered.text)
            assertEquals("next-chat", offered.sessionId)
            assertEquals(PendingSendState.REJECTED, offered.state)
        }

    @Test
    fun firstPromptSurvivesSwitchingChatsBeforeItsChatExists() =
        runTest {
            stubSession456Rests(success = true)
            val store = ChatSendStore()
            val viewModel = createViewModel(sendStore = store)
            advanceUntilIdle()
            mockConnectionStatus.value = ConnectionStatus.CONNECTED
            mockEventsFlow.emit(WsEvent.GatewayReady(null))
            advanceUntilIdle()
            assertTrue(viewModel.sendMessage("Too early"))

            viewModel.switchSession("session-456")
            advanceUntilIdle()

            val kept = store.all().single()
            assertEquals("Too early", kept.text)
            assertEquals(UNSENT_NEW_CHAT_ID, kept.sessionId)
            assertEquals(PendingSendState.REJECTED, kept.state)
        }

    @Test
    fun firstPromptSentRightBeforeADropIsOfferedAgainOnlyWhenTheGatewayDoesNotKnowTheChat() =
        runTest {
            val store = ChatSendStore()
            val (viewModel, firstId) = createViewModelWithSession(sendStore = store)
            val captured = captureSends()
            assertTrue(viewModel.sendMessage("Sent into the void"))
            advanceUntilIdle()
            store.all().forEach { row -> store.update(row.id) { it.copy(state = PendingSendState.UNKNOWN) } }
            captured.clear()

            reconnect()

            assertTrue(captured.none { it.first == WsMethods.SESSION_CREATE })
            assertEquals(firstId, store.all().single().sessionId)

            val resume = captured.last { it.first == WsMethods.SESSION_RESUME }.second
            mockEventsFlow.emit(WsEvent.RpcError(resume, JsonRpcError(4007, "session not found")))
            advanceUntilIdle()
            answerCreate(captured, "replacement")

            val offered =
                viewModel.uiState.value.pendingSends
                    .single()
            assertEquals("Sent into the void", offered.text)
            assertEquals("replacement", offered.sessionId)
            assertEquals(PendingSendState.REJECTED, offered.state)
        }

    @Test
    fun searchContinuesPastAServerPageThatOnlyRepeatsLoadedRows() =
        runTest {
            val (viewModel, _) = createViewModelWithSession()
            var call = 0
            coEvery { ApiClient.hermesApi.getSessionMessages("session-456", any(), any(), any(), any()) } coAnswers {
                val (offset, id, text) =
                    when (++call) {
                        1, 2 -> Triple(60, 60, "newest")
                        3 -> Triple(40, 60, "newest")
                        else -> Triple(20, 20, "the needle")
                    }
                retrofit2.Response.success(
                    SessionMessagesResponse(
                        messages = listOf(SessionMessage(id = id, role = "user", content = JsonPrimitive(text))),
                        offset = offset,
                        total = 100,
                    ),
                )
            }
            viewModel.switchSession("session-456")
            advanceUntilIdle()
            viewModel.setSearchQuery("needle")
            advanceUntilIdle()

            viewModel.searchOlderMessages()
            advanceUntilIdle()

            assertEquals(1, viewModel.searchState.matchTotal)
        }
}
