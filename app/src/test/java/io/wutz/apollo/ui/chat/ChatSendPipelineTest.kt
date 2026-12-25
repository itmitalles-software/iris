package io.wutz.apollo.ui.chat

import android.net.Uri
import android.util.Log
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import io.wutz.apollo.R
import io.wutz.apollo.data.model.Attachment
import io.wutz.apollo.data.model.AttachmentSource
import io.wutz.apollo.data.model.BusySendMode
import io.wutz.apollo.data.ws.ConnectionStatus
import io.wutz.apollo.data.ws.HermesWsConnection
import io.wutz.apollo.data.ws.WsMethods
import io.wutz.apollo.testutil.MainDispatcherRule
import io.wutz.apollo.ui.chat.fakes.FakeChatPersistenceRepository
import io.wutz.apollo.util.UiText
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream

@OptIn(ExperimentalCoroutinesApi::class)
class ChatSendPipelineTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val testDispatcher get() = mainDispatcherRule.dispatcher
    private lateinit var wsClient: HermesWsConnection
    private lateinit var connectionStatus: MutableStateFlow<ConnectionStatus>
    private lateinit var uiState: MutableStateFlow<ChatUiState>
    private lateinit var streamingState: MutableStateFlow<StreamingState>
    private lateinit var repo: FakeChatPersistenceRepository
    private lateinit var sendStore: ChatSendStore
    private lateinit var sessionContext: ChatSessionContext
    private lateinit var requestTracker: ChatRequestTracker
    private val unstoredIds = mutableSetOf<String>()
    private var mainTurnBusy = false
    private var mainTurnEpoch = 0L
    private var lastMainCompletionAt = 0L
    private var hasServerPresence = true
    private var currentScope = "http://test.local/\u001fdefault\u001fdefault"
    private var clockNanos = 1_000_000_000L
    private val recordedSends = mutableListOf<Pair<String, String>>()
    private var openStreamImpl: (Uri) -> java.io.InputStream? = { ByteArrayInputStream("hi".toByteArray()) }

    @Before
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.d(any(), any()) } returns 0
        every { Log.i(any(), any()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0
        every { Log.e(any(), any(), any()) } returns 0

        mockkStatic(Uri::class)
        every { Uri.parse(any()) } answers {
            val raw = firstArg<String>()
            mockk<Uri>(relaxed = true).also { every { it.toString() } returns raw }
        }
        every { Uri.fromFile(any()) } answers {
            val raw = "file://${firstArg<java.io.File>().absolutePath}"
            mockk<Uri>(relaxed = true).also { every { it.toString() } returns raw }
        }

        connectionStatus = MutableStateFlow(ConnectionStatus.CONNECTED)
        wsClient = mockk(relaxed = true)
        every { wsClient.connectionStatus } returns connectionStatus
        every { wsClient.sendMessage(any(), any(), any(), any()) } answers {
            val id = "msg-${recordedSends.size + 1}"
            recordedSends += "prompt.submit:${arg<Boolean>(3)}" to arg<String>(1)
            arg<((String) -> Unit)?>(2)?.invoke(id)
            id
        }
        every { wsClient.sendRedirect(any(), any(), any()) } answers {
            val id = "red-${recordedSends.size + 1}"
            recordedSends += "session.redirect" to arg<String>(1)
            arg<((String) -> Unit)?>(2)?.invoke(id)
            id
        }
        every { wsClient.send(any<String>(), any(), any()) } answers {
            val id = "req-${recordedSends.size + 1}"
            recordedSends += arg<String>(0) to id
            arg<((String) -> Unit)?>(2)?.invoke(id)
            id
        }

        uiState =
            MutableStateFlow(
                ChatUiState(
                    currentSessionId = "session-1",
                    isSessionReady = true,
                    connectionStatus = ConnectionStatus.CONNECTED,
                ),
            )
        streamingState = MutableStateFlow(StreamingState())
        repo = FakeChatPersistenceRepository()
        sendStore = ChatSendStore()
        sessionContext = ChatSessionContext({ uiState.value.currentSessionId }, { currentScope })
        sessionContext.runtimeSessionId = "runtime-1"
        requestTracker = ChatRequestTracker(sessionContext) { 0L }
        mainTurnBusy = false
        mainTurnEpoch = 0L
        lastMainCompletionAt = 0L
        hasServerPresence = true
        currentScope = "http://test.local/\u001fdefault\u001fdefault"
        clockNanos = 1_000_000_000L
        recordedSends.clear()
        unstoredIds.clear()
        openStreamImpl = { ByteArrayInputStream("hi".toByteArray()) }
    }

    @After
    fun tearDown() {
        unmockkAll()
    }

    private fun TestScope.pipeline(): ChatSendPipeline =
        ChatSendPipeline(
            scope = this,
            ioDispatcher = testDispatcher,
            uiState = uiState,
            streamingState = streamingState,
            repo = repo,
            sendStore = sendStore,
            wsClient = wsClient,
            sessionContext = sessionContext,
            requestTracker = requestTracker,
            timing = ChatTimingConfig.TEST,
            filesDir = { tempFolder.root },
            cacheDir = { tempFolder.root },
            openInputStream = { uri -> openStreamImpl(uri) },
            prepareImage = { null },
            sendScope = { currentScope },
            correlationScopeId = { "scope-1" },
            mainTurnBusy = { mainTurnBusy },
            mainTurnEpoch = { mainTurnEpoch },
            lastMainCompletionAt = { lastMainCompletionAt },
            sessionHasServerPresence = { hasServerPresence },
            unstoredSessionIds = unstoredIds,
            isCurrentSessionRequest = { sid, gen -> sid != null && requestTracker.isCurrentSessionRequest(sid, gen) },
            isStaleSessionRequest = { requestTracker.isStale(it) },
            trackSessionRequest = { id, method, gen, sid, rs, ra ->
                requestTracker.trackSession(id, method, gen, sessionId = sid, receiptScope = rs, receiptAttempt = ra)
            },
            onLastOpenedSessionId = {},
            syncCurrentSession = {},
            loadSessionMessages = { _, _ -> },
            isModelPickerCommand = { it == "/model" },
            openModelPicker = {},
            handleSlashCommand = {},
            clearAttachments = { uiState.value = uiState.value.copy(pendingAttachments = emptyList()) },
            addAssistantMessage = {},
            turnBoundaryCapture = { _, _ -> },
            nowMs = { 1000L },
            nowNanos = { clockNanos.also { clockNanos += 1_000_000_000L } },
        )

    @Test
    fun idleSend_submitsPromptAndRecordsSendingReceipt() =
        runTest(testDispatcher) {
            val pipeline = pipeline()
            assertTrue(pipeline.sendMessage("hello world"))
            advanceUntilIdle()

            assertEquals(listOf("prompt.submit:false" to "hello world"), recordedSends)
            assertEquals(PendingSendState.SENDING, sendStore.all().single().state)
        }

    @Test
    fun busyGuideSend_sendsSessionSteer() =
        runTest(testDispatcher) {
            mainTurnBusy = true
            every { wsClient.send(io.wutz.apollo.data.ws.contract.RpcMethods.SESSION_STEER, any(), any()) } answers {
                val id = "steer-1"
                recordedSends += WsMethods.SESSION_STEER to id
                arg<((String) -> Unit)?>(2)?.invoke(id)
                id
            }

            val pipeline = pipeline()
            assertTrue(pipeline.sendMessage("adjust course", modeOverride = BusySendMode.GUIDE))
            advanceUntilIdle()

            assertEquals(listOf(WsMethods.SESSION_STEER to "steer-1"), recordedSends)
        }

    @Test
    fun busyCorrectSend_sendsSessionRedirect() =
        runTest(testDispatcher) {
            mainTurnBusy = true
            val pipeline = pipeline()
            assertTrue(pipeline.sendMessage("actually do B", modeOverride = BusySendMode.CORRECT))
            advanceUntilIdle()

            assertEquals(listOf("session.redirect" to "actually do B"), recordedSends)
        }

    @Test
    fun busyInterruptSend_sendsSessionInterrupt() =
        runTest(testDispatcher) {
            mainTurnBusy = true
            every {
                wsClient.send(io.wutz.apollo.data.ws.contract.RpcMethods.SESSION_INTERRUPT, any(), any())
            } answers {
                val id = "intr-1"
                recordedSends += WsMethods.SESSION_INTERRUPT to id
                arg<((String) -> Unit)?>(2)?.invoke(id)
                id
            }

            val pipeline = pipeline()
            assertTrue(pipeline.sendMessage("stop and switch", modeOverride = BusySendMode.INTERRUPT))
            advanceUntilIdle()

            assertEquals(listOf(WsMethods.SESSION_INTERRUPT to "intr-1"), recordedSends)
        }

    @Test
    fun oversizedAttachment_rejectedWithoutSending() =
        runTest(testDispatcher) {
            val huge =
                Attachment(
                    uri = "content://doc/huge",
                    name = "huge.bin",
                    mimeType = "application/octet-stream",
                    size = 100L * 1024L * 1024L,
                    source = AttachmentSource.LOCAL,
                )
            uiState.value = uiState.value.copy(pendingAttachments = listOf(huge))

            val pipeline = pipeline()
            assertFalse(pipeline.sendMessage("see file"))
            advanceUntilIdle()

            assertTrue(recordedSends.isEmpty())
            assertEquals(UiText.res(R.string.chat_msg_attachment_too_large, "huge.bin"), uiState.value.errorMessage)
        }

    @Test
    fun unreadableAttachment_rollsBackPromptAndNeverSubmits() =
        runTest(testDispatcher) {
            val att =
                Attachment(
                    uri = "content://doc/missing",
                    name = "missing.txt",
                    mimeType = "text/plain",
                    size = 10L,
                    source = AttachmentSource.LOCAL,
                )
            openStreamImpl = { null }
            uiState.value = uiState.value.copy(pendingAttachments = listOf(att))

            val pipeline = pipeline()
            assertTrue(pipeline.sendMessage("read this"))
            advanceUntilIdle()

            assertTrue(recordedSends.isEmpty())
            assertEquals(UiText.res(R.string.chat_msg_retain_attachment_failed), uiState.value.errorMessage)
            assertEquals("read this", uiState.value.composerTextToRestore)
        }

    @Test
    fun scopeChangeDuringDispatch_retainsPromptAsRejectedInsteadOfSending() =
        runTest(testDispatcher) {
            val pipeline = pipeline()
            assertTrue(pipeline.sendMessage("stays behind"))
            // Change scope before the IO coroutine reaches the WS enqueue check.
            currentScope = "http://other.local/\u001fdefault\u001fdefault"
            advanceUntilIdle()

            assertTrue(recordedSends.isEmpty())
            val retained = sendStore.all().single()
            assertEquals(PendingSendState.REJECTED, retained.state)
            assertEquals("stays behind", retained.text)
        }
}
