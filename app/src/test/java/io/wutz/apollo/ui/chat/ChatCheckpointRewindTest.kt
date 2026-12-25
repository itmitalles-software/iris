package io.wutz.apollo.ui.chat

import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.wutz.apollo.data.model.PaginationInfo
import io.wutz.apollo.data.model.SessionMessage
import io.wutz.apollo.data.model.SessionMessagesResponse
import io.wutz.apollo.data.remote.ApiClient
import io.wutz.apollo.data.remote.HermesApiService
import io.wutz.apollo.data.ws.ConnectionStatus
import io.wutz.apollo.data.ws.WsEvent
import io.wutz.apollo.data.ws.WsMethods
import io.wutz.apollo.ui.chat.fakes.FakeSlashUsageStore
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/** After a full checkpoint restore the gateway rewound its transcript; the chat must show what the server holds. */
@OptIn(ExperimentalCoroutinesApi::class)
class ChatCheckpointRewindTest {
    @get:Rule
    val harness = ChatViewModelHarness()
    private var sessionCreateRequestId: String? = null

    @Before
    fun setUp() {
        every { harness.wsClient.send(any(), any(), any()) } answers {
            harness.reqCount++
            val id = "req-id-${harness.reqCount}"
            if (arg<String>(0) == WsMethods.SESSION_CREATE) sessionCreateRequestId = id
            arg<((String) -> Unit)?>(2)?.invoke(id)
            id
        }
    }

    private suspend fun TestScope.createViewModelWithSession(storageId: String = "stored-1"): ChatViewModel {
        val vm =
            ChatViewModel(
                harness.app,
                startCleanup = false,
                repo = harness.fakeRepo,
                slashUsageStore = FakeSlashUsageStore(),
                searchDispatcher = harness.testDispatcher,
                ioDispatcher = harness.testDispatcher,
                historyDispatcher = harness.testDispatcher,
                sendStore = ChatSendStore(),
                timing = ChatTimingConfig.TEST,
                wsClient = harness.wsClient,
            )
        advanceUntilIdle()
        harness.mockConnectionStatus.value = ConnectionStatus.CONNECTED
        harness.mockEventsFlow.emit(WsEvent.GatewayReady(null))
        advanceUntilIdle()
        val createRequestId = requireNotNull(sessionCreateRequestId) { "session.create was not sent" }
        harness.mockEventsFlow.emit(
            WsEvent.RpcResult(createRequestId, mapOf("session_id" to "runtime-1", "stored_session_id" to storageId)),
        )
        advanceUntilIdle()
        return vm
    }

    private fun page(vararg rows: Pair<String, String>) =
        retrofit2.Response.success(
            SessionMessagesResponse(
                messages =
                    rows.mapIndexed { index, (role, text) ->
                        SessionMessage(id = index + 1, role = role, content = JsonPrimitive(text))
                    },
                pagination = PaginationInfo(order = "latest"),
            ),
        )

    @Test
    fun `reloading after a rewind drops the removed turn and says how much went`() =
        runTest {
            val vm = createViewModelWithSession()
            val api = mockk<HermesApiService>(relaxed = true)
            every { ApiClient.hermesApi } returns api
            coEvery { api.getSessionMessages("stored-1", any(), any(), any(), any()) } returns
                page(
                    "user" to "refactor greet",
                    "assistant" to "done",
                    "user" to "now add bye",
                    "assistant" to "added bye",
                )
            vm.reloadAfterCheckpointRewind(removed = 0) // loads the full history first
            advanceUntilIdle()
            assertTrue(
                vm.uiState.value.messages
                    .any { it.content == "added bye" },
            )

            coEvery { api.getSessionMessages("stored-1", any(), any(), any(), any()) } returns
                page("user" to "refactor greet", "assistant" to "done")
            vm.reloadAfterCheckpointRewind(removed = 2)
            advanceUntilIdle()

            val contents =
                vm.uiState.value.messages
                    .map { it.content }
            val rewound = contents.any { it == "now add bye" || it == "added bye" }
            assertFalse("the rewound turn must be gone: $contents", rewound)
            assertTrue(contents.containsAll(listOf("refactor greet", "done")))
            assertTrue("a note says that messages were removed: $contents", contents.last().contains("2"))
            assertFalse(harness.fakeRepo.loadMessages("stored-1").any { it.content == "added bye" })
        }

    @Test
    fun `a rewind that removed nothing reloads without a note`() =
        runTest {
            val vm = createViewModelWithSession()
            val api = mockk<HermesApiService>(relaxed = true)
            every { ApiClient.hermesApi } returns api
            coEvery { api.getSessionMessages("stored-1", any(), any(), any(), any()) } returns
                page("user" to "hello", "assistant" to "hi")
            vm.reloadAfterCheckpointRewind(removed = 0)
            advanceUntilIdle()

            assertEquals(
                listOf("hello", "hi"),
                vm.uiState.value.messages
                    .map { it.content },
            )
        }
}
