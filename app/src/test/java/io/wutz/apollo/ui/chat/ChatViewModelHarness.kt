package io.wutz.apollo.ui.chat

import android.app.Application
import android.util.Log
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.mockkStatic
import io.mockk.spyk
import io.mockk.unmockkAll
import io.wutz.apollo.data.local.AuthManager
import io.wutz.apollo.data.local.DataScope
import io.wutz.apollo.data.local.HermesDatabase
import io.wutz.apollo.data.model.BusySendMode
import io.wutz.apollo.data.remote.ApiClient
import io.wutz.apollo.data.remote.HermesApiService
import io.wutz.apollo.data.session.ActiveSessionHolder
import io.wutz.apollo.data.session.ProfileSwitchCoordinator
import io.wutz.apollo.data.ws.ConnectionStatus
import io.wutz.apollo.data.ws.FakeWsAuthSource
import io.wutz.apollo.data.ws.FakeWsNetworkSource
import io.wutz.apollo.data.ws.FakeWsSessionState
import io.wutz.apollo.data.ws.HermesWsConnection
import io.wutz.apollo.data.ws.NoOpWsLogger
import io.wutz.apollo.data.ws.WsEvent
import io.wutz.apollo.data.ws.WsMethods
import io.wutz.apollo.data.ws.contract.ProcessStopResult
import io.wutz.apollo.data.ws.contract.RpcMethods
import io.wutz.apollo.testutil.MainDispatcherRule
import io.wutz.apollo.ui.chat.fakes.FakeChatPersistenceRepository
import io.wutz.apollo.ui.chat.fakes.FakeSlashUsageStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import okhttp3.WebSocket
import org.junit.rules.TestRule
import org.junit.runner.Description
import org.junit.runners.model.Statement
import java.io.File

/**
 * Shared fixture for [ChatViewModel] tests: installs the test Main dispatcher, stubs the singletons the VM reads
 * (AuthManager, HermesWsClient, ApiClient, HermesDatabase, ProfileSwitchCoordinator), routes every WebSocket send
 * through deterministic request ids (`req-id-N`, `req-msg-N`) and creates view models wired to the test scheduler
 * with [ChatTimingConfig.TEST]. Tests re-stub anything specific after the rule ran (in `@Before` or the test).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ChatViewModelHarness : TestRule {
    private val mainDispatcherRule = MainDispatcherRule()
    val testDispatcher: TestDispatcher get() = mainDispatcherRule.dispatcher
    val mockEventsFlow = MutableSharedFlow<WsEvent>(extraBufferCapacity = 64)
    val mockConnectionStatus = MutableStateFlow(ConnectionStatus.DISCONNECTED)
    val mockSwitchFlow = MutableSharedFlow<String>(extraBufferCapacity = 8)
    lateinit var app: Application
    lateinit var fakeRepo: FakeChatPersistenceRepository
    lateinit var fakeSlashUsageStore: FakeSlashUsageStore
    lateinit var attachmentCacheDir: File
    lateinit var attachmentFilesDir: File

    /** Relaxed `ApiClient.hermesApi` mock; model options are stubbed so the GatewayReady preload is safe. */
    lateinit var mockApi: HermesApiService

    /** Isolated per-test [HermesWsConnection] spy injected into every [ChatViewModel] built by this harness. */
    lateinit var wsClient: HermesWsConnection
    private lateinit var wsScope: CoroutineScope

    /** Counter used to generate unique WS request IDs. */
    var reqCount = 0

    /** Method and id of every `send()`, in order. */
    val sentRequestMethods = mutableListOf<Pair<String, String>>()

    override fun apply(
        base: Statement,
        description: Description,
    ): Statement =
        mainDispatcherRule.apply(
            object : Statement() {
                override fun evaluate() {
                    setUp()
                    try {
                        base.evaluate()
                    } finally {
                        tearDown()
                    }
                }
            },
            description,
        )

    private fun setUp() {
        reqCount = 0
        sentRequestMethods.clear()

        mockkStatic(Log::class)
        every { Log.d(any(), any()) } returns 0
        every { Log.i(any(), any()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0
        every { Log.e(any(), any(), any()) } returns 0

        mockkObject(AuthManager)
        every { AuthManager.getPinnedModels() } returns emptyList()
        wsScope = CoroutineScope(SupervisorJob() + testDispatcher)
        wsClient =
            spyk(
                HermesWsConnection(
                    scope = wsScope,
                    auth = FakeWsAuthSource(),
                    network = FakeWsNetworkSource(isConnected = true),
                    webSocketFactory = WebSocket.Factory { _, _ -> mockk(relaxed = true) },
                    sessionState = FakeWsSessionState(),
                    onChangeEvent = {},
                    decorateParams = { _, params -> params },
                    logger = NoOpWsLogger,
                ),
            )
        // Catch-all for unstubbed request() calls: skip the 120s timeout job so no timer outlives the test.
        every { wsClient.request(any(), any(), any(), any()) } answers {
            wsClient.send(arg(0), arg(1)) {}
            CompletableDeferred<Any?>(Unit)
        }
        // /stop also fires process.stop; default to "nothing to kill" so unrelated /stop tests never hit the socket.
        coEvery { wsClient.call(RpcMethods.PROCESS_STOP, any(), any(), any()) } returns
            ProcessStopResult(killed = 0)
        mockkObject(ApiClient)
        mockkObject(HermesDatabase)

        app = mockk(relaxed = true)
        EnglishTestResources.install(app)
        attachmentCacheDir =
            java.nio.file.Files
                .createTempDirectory("chat-attachments-test")
                .toFile()
        attachmentFilesDir =
            java.nio.file.Files
                .createTempDirectory("chat-send-files-test")
                .toFile()
        every { app.cacheDir } returns attachmentCacheDir
        every { app.filesDir } returns attachmentFilesDir
        fakeRepo = FakeChatPersistenceRepository()
        fakeSlashUsageStore = FakeSlashUsageStore()
        ActiveSessionHolder.set(null)

        mockConnectionStatus.value = ConnectionStatus.DISCONNECTED

        every { AuthManager.getToken() } returns "test-token"
        every { AuthManager.getBaseUrl() } returns "http://test.local/"
        every { AuthManager.getSelectedProfileId() } returns null
        // sendVoiceNote snapshots the data scope for its ownership check
        // (review, PR #1250). Default it to null: an unstubbed mockk call
        // used to throw and be swallowed by the runCatching callers, which
        // kept SwrCache keys unscoped in this class; returning a concrete
        // scope here enables cross-test cache hits and skips sends other
        // tests count. Scope-specific tests re-stub this with real scopes.
        every { AuthManager.currentDataScope() } returns null
        // ChatViewModel's model-switch delegate and the shared catalog store
        // both collect this flow; park them on a never-emitting state so a
        // later real-AuthManager emission cannot resume a stale
        // Main-dispatched collector between test classes.
        every { AuthManager.dataScopeFlow } returns MutableStateFlow<DataScope?>(null)
        // sendScope() reads the active server profile for its send-owner check. Isolate it from the
        // real singleton flow: a late write by another test class in the same fork would make the
        // owner stale and silently drop a queued prompt. Profile tests re-stub this.
        every { AuthManager.activeProfileId } returns MutableStateFlow<String?>(null)
        mockkObject(ProfileSwitchCoordinator)
        every { ProfileSwitchCoordinator.switched } returns mockSwitchFlow
        every { ProfileSwitchCoordinator.connectionSwitched } returns MutableSharedFlow<String>()
        every { AuthManager.isTypingEffectEnabled() } returns true
        every { AuthManager.getBusySendMode() } returns BusySendMode.CORRECT
        every { AuthManager.getTypingEffectDelayMs() } returns 30
        every { AuthManager.isMessageStatsEnabled() } returns false
        every { AuthManager.isUserMessageTokensEnabled() } returns true
        every { AuthManager.isAssistantMessageTokensEnabled() } returns true
        every { AuthManager.isTokensPerSecondEnabled() } returns true
        every { AuthManager.isModelProviderShown() } returns false
        every { AuthManager.isAutoReconnect() } returns false
        every { AuthManager.isRestoreLastSession() } returns false
        every { AuthManager.getLastOpenedSessionId() } returns null
        every { AuthManager.setLastOpenedSessionId(any()) } returns Unit
        every { AuthManager.clearLastOpenedSessionId() } returns Unit
        every { wsClient.events } returns mockEventsFlow
        every { wsClient.connectionStatus } returns mockConnectionStatus
        every { wsClient.isAppInForeground } returns true
        every { wsClient.isConnected } answers { mockConnectionStatus.value == ConnectionStatus.CONNECTED }
        every { wsClient.pendingReply } returns false
        every { wsClient.connect() } answers {
            mockConnectionStatus.value = ConnectionStatus.CONNECTING
        }
        every { wsClient.disconnect() } returns Unit

        // Default send stub: generates unique IDs and invokes onSent callback
        every { wsClient.send(any(), any(), any()) } answers {
            reqCount++
            val id = "req-id-$reqCount"
            sentRequestMethods += arg<String>(0) to id
            arg<((String) -> Unit)?>(2)?.invoke(id)
            id
        }
        every { wsClient.sendMessage(any(), any(), any(), any()) } answers {
            reqCount++
            val id = "req-msg-$reqCount"
            arg<((String) -> Unit)?>(2)?.invoke(id)
            id
        }
        // Typed redirects bypass send(); keep this fixture off the real transport.
        every { wsClient.sendRedirect(any(), any(), any()) } answers {
            reqCount++
            val id = "req-redirect-$reqCount"
            sentRequestMethods += WsMethods.SESSION_REDIRECT to id
            arg<((String) -> Unit)?>(2)?.invoke(id)
            id
        }
        every { wsClient.respondToServerRequest(any(), any()) } returns true
        every { wsClient.respondToServerRequestError(any(), any(), any()) } returns true

        // Stub model-options so preloadModelOptions() (fired at GatewayReady) is safe.
        mockApi = mockk(relaxed = true)
        every { ApiClient.hermesApi } returns mockApi
        coEvery {
            mockApi.getModelOptions(any(), any())
        } returns
            retrofit2.Response.success(
                io.wutz.apollo.data.model.ModelOptionsResponse(
                    providers =
                        listOf(
                            io.wutz.apollo.data.model.ModelProvider(
                                slug = "openai",
                                name = "OpenAI",
                                models = listOf("gpt-4o", "gpt-4o-mini"),
                            ),
                            io.wutz.apollo.data.model.ModelProvider(
                                slug = "anthropic",
                                name = "Anthropic",
                                models = listOf("claude-3-5-sonnet"),
                            ),
                        ),
                ),
            )
    }

    private fun tearDown() {
        if (::wsScope.isInitialized) wsScope.cancel()
        if (::attachmentCacheDir.isInitialized) attachmentCacheDir.deleteRecursively()
        if (::attachmentFilesDir.isInitialized) attachmentFilesDir.deleteRecursively()
        unmockkAll()
    }

    /** Create a ViewModel with the fake repo injected directly. */
    fun createViewModel(
        startCleanup: Boolean = false,
        historyDispatcher: CoroutineDispatcher = testDispatcher,
        sendStore: ChatSendStore = ChatSendStore(),
        repository: ChatPersistenceRepository = fakeRepo,
        timing: ChatTimingConfig = ChatTimingConfig.TEST,
        onCompressionHistoryReplaced: (() -> Unit)? = null,
        ioDispatcher: CoroutineDispatcher = testDispatcher,
    ): ChatViewModel =
        // All injected dispatchers share the test scheduler so RPC ordering is deterministic.
        ChatViewModel(
            app,
            startCleanup,
            repository,
            fakeSlashUsageStore,
            testDispatcher,
            ioDispatcher,
            historyDispatcher,
            sendStore,
            onCompressionHistoryReplacedForTest = onCompressionHistoryReplaced,
            timing = timing,
            wsClient = wsClient,
        )

    /**
     * Create ViewModel, simulate GatewayReady, feed the emitted SESSION_CREATE result,
     * and return a Pair(viewModel, sessionId).
     */
    suspend fun createViewModelWithSession(
        scope: TestScope,
        startCleanup: Boolean = false,
        historyDispatcher: CoroutineDispatcher = testDispatcher,
        sendStore: ChatSendStore = ChatSendStore(),
        repository: ChatPersistenceRepository = fakeRepo,
        timing: ChatTimingConfig = ChatTimingConfig.TEST,
    ): Pair<ChatViewModel, String> {
        val viewModel = createViewModel(startCleanup, historyDispatcher, sendStore, repository, timing)
        scope.advanceUntilIdle()

        mockConnectionStatus.value = ConnectionStatus.CONNECTED
        mockEventsFlow.emit(WsEvent.GatewayReady(null))
        scope.advanceUntilIdle()

        val createSessionReqId =
            sentRequestMethods.lastOrNull { it.first == WsMethods.SESSION_CREATE }?.second
                ?: error("createViewModelWithSession: no SESSION_CREATE request was sent")
        mockEventsFlow.emit(WsEvent.RpcResult(createSessionReqId, mapOf("session_id" to "session-123")))
        scope.advanceUntilIdle()

        // Sanity check: confirm the session was actually set
        val session = viewModel.uiState.value.currentSessionId
        checkNotNull(session) {
            "createViewModelWithSession: session was not set — " +
                "SESSION_CREATE response ($createSessionReqId) did not set currentSessionId."
        }

        return Pair(viewModel, "session-123")
    }
}
