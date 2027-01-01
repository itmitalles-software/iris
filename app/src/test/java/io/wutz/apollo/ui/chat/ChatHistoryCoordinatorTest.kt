package io.wutz.apollo.ui.chat

import android.util.Log
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import io.wutz.apollo.data.model.PaginationInfo
import io.wutz.apollo.data.model.SessionMessage
import io.wutz.apollo.data.model.SessionMessagesResponse
import io.wutz.apollo.data.remote.HermesApiService
import io.wutz.apollo.testutil.MainDispatcherRule
import io.wutz.apollo.ui.chat.fakes.FakeChatPersistenceRepository
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import retrofit2.Response

@OptIn(ExperimentalCoroutinesApi::class)
class ChatHistoryCoordinatorTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val testDispatcher get() = mainDispatcherRule.dispatcher
    private lateinit var api: HermesApiService
    private lateinit var uiState: MutableStateFlow<ChatUiState>
    private lateinit var streamingState: MutableStateFlow<StreamingState>
    private lateinit var repo: FakeChatPersistenceRepository
    private lateinit var sendStore: ChatSendStore
    private lateinit var sessionContext: ChatSessionContext
    private var serverPresenceConfirmed = false
    private var resumedGeneration = -1L

    @Before
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.d(any(), any()) } returns 0
        every { Log.i(any(), any()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0
        every { Log.e(any(), any(), any()) } returns 0

        api = mockk(relaxed = true)
        uiState = MutableStateFlow(ChatUiState(currentSessionId = "s1", isSessionReady = true))
        streamingState = MutableStateFlow(StreamingState())
        repo = FakeChatPersistenceRepository()
        sendStore = ChatSendStore()
        sessionContext = ChatSessionContext({ uiState.value.currentSessionId }, { "scope" })
        sessionContext.runtimeSessionId = "r1"
        serverPresenceConfirmed = false
        resumedGeneration = -1L
    }

    @After
    fun tearDown() {
        unmockkAll()
    }

    private fun TestScope.coordinator(): ChatHistoryCoordinator =
        ChatHistoryCoordinator(
            scope = this,
            ioDispatcher = testDispatcher,
            historyDispatcher = testDispatcher,
            uiState = uiState,
            streamingState = streamingState,
            repo = repo,
            sendStore = sendStore,
            sessionContext = sessionContext,
            sendScope = { "scope" },
            activeProfile = { "default" },
            api = { api },
            activeReplyTarget = { null },
            gatewayMediaUrl = { null },
            isCurrentSessionRequest = { sid, gen ->
                sid == uiState.value.currentSessionId &&
                    gen == sessionContext.generation
            },
            sessionHasServerPresence = { serverPresenceConfirmed },
            onServerPresenceConfirmed = { serverPresenceConfirmed = true },
            mainTurnBusy = { false },
            mainTurnEpoch = { 0L },
            lastMainCompletionAt = { 0L },
            hasAcceptedTurnAtOrBefore = { _, _ -> false },
            removePendingSend = { sendStore.remove(it) },
            markPendingSend = { id, state -> sendStore.update(id) { it.copy(state = state) } },
            publishPendingSends = {},
            drainPendingQueue = {},
            releaseUnreferencedSnapshots = {},
            finishResumeWhenHydrated = { gen -> resumedGeneration = gen },
            handleResumeFailure = { _, _, _, msg -> uiState.value = uiState.value.copy(errorMessage = msg) },
            pageSize = 2,
        )

    @Test
    fun cachedAndRestHydration_mergeWithoutDroppingCachedRows() =
        runTest(testDispatcher) {
            val gen = sessionContext.generation
            repo.persistMessage(
                ChatMessage(
                    id = "rest-s1-2",
                    role = MessageRole.USER,
                    content = "hello",
                    restId = "rest-s1-2",
                ),
                "s1",
            )
            coEvery {
                api.getSessionMessages(
                    "s1",
                    limit = 2,
                    offset = 0,
                    includeCompacted = true,
                    order = "latest",
                )
            } returns
                Response.success(
                    SessionMessagesResponse(
                        messages =
                            listOf(
                                SessionMessage(id = 2, role = "user", content = JsonPrimitive("hello")),
                                SessionMessage(id = 3, role = "assistant", content = JsonPrimitive("world")),
                            ),
                        total = 2,
                        pagination =
                            PaginationInfo(
                                limit = 2,
                                offset = 0,
                                order = "latest",
                                returned = 2,
                            ),
                    ),
                )

            val coordinator = coordinator()
            coordinator.loadCachedMessages("s1", gen).join()
            assertEquals(listOf("hello"), uiState.value.messages.map { it.content })

            coordinator.loadSessionMessages("s1", gen).join()
            assertEquals(listOf("hello", "world"), uiState.value.messages.map { it.content })
            assertTrue(serverPresenceConfirmed)
            assertEquals(gen, resumedGeneration)
            // Latest-order paging treats a full page (rows.size >= pageSize) as potentially having older rows.
            assertTrue(uiState.value.hasOlderMessages)
        }

    @Test
    fun loadOlderMessages_prependsEarlierServerPageAndClearsHasOlder() =
        runTest(testDispatcher) {
            val gen = sessionContext.generation
            coEvery {
                api.getSessionMessages(
                    "s1",
                    limit = 2,
                    offset = 0,
                    includeCompacted = true,
                    order = "latest",
                )
            } returns
                Response.success(
                    SessionMessagesResponse(
                        messages =
                            listOf(
                                SessionMessage(id = 2, role = "user", content = JsonPrimitive("msg2")),
                                SessionMessage(id = 3, role = "assistant", content = JsonPrimitive("msg3")),
                            ),
                        total = 3,
                        pagination =
                            PaginationInfo(
                                limit = 2,
                                offset = 0,
                                order = "latest",
                                returned = 2,
                            ),
                    ),
                )
            coEvery {
                api.getSessionMessages(
                    "s1",
                    limit = 2,
                    offset = 2,
                    includeCompacted = true,
                    order = "latest",
                )
            } returns
                Response.success(
                    SessionMessagesResponse(
                        messages = listOf(SessionMessage(id = 1, role = "user", content = JsonPrimitive("msg1"))),
                        total = 3,
                        pagination =
                            PaginationInfo(
                                limit = 2,
                                offset = 2,
                                order = "latest",
                                returned = 1,
                            ),
                    ),
                )

            val coordinator = coordinator()
            coordinator.loadCachedMessages("s1", gen).join()
            coordinator.loadSessionMessages("s1", gen).join()
            assertTrue(uiState.value.hasOlderMessages)

            coordinator.loadOlderMessages()
            advanceUntilIdle()

            assertEquals(listOf("msg1", "msg2", "msg3"), uiState.value.messages.map { it.content })
            assertFalse(uiState.value.hasOlderMessages)
        }

    @Test
    fun generationInvalidation_discardsStaleHydrationResponse() =
        runTest(testDispatcher) {
            val gen = sessionContext.generation
            val gate = CompletableDeferred<Response<SessionMessagesResponse>>()
            coEvery {
                api.getSessionMessages(
                    "s1",
                    limit = 2,
                    offset = 0,
                    includeCompacted = true,
                    order = "latest",
                )
            } coAnswers
                {
                    gate.await()
                }

            val coordinator = coordinator()
            coordinator.loadSessionMessages("s1", gen)
            runCurrent()

            sessionContext.invalidate()
            coordinator.resetOnSessionReset()
            uiState.value = uiState.value.copy(currentSessionId = "s2")
            gate.complete(
                Response.success(
                    SessionMessagesResponse(
                        messages = listOf(SessionMessage(id = 1, role = "assistant", content = JsonPrimitive("stale"))),
                        total = 1,
                        pagination =
                            PaginationInfo(
                                limit = 2,
                                offset = 0,
                                order = "latest",
                                returned = 1,
                            ),
                    ),
                ),
            )
            advanceUntilIdle()

            assertTrue(uiState.value.messages.isEmpty())
            assertFalse(serverPresenceConfirmed)
        }
}
