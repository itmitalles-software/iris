package io.wutz.apollo.data.ws

import io.wutz.apollo.data.remote.WsTicketResult
import io.wutz.apollo.data.remote.mockSystemServerTrust
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.WebSocket

/*
 * Isolation helpers for tests that drive a real [HermesWsConnection].
 * Without them a class only passes when an earlier test happened to build
 * OkHttpProvider's clients, and a handshake still running after tearDown can
 * hit the next test's mocks (UncaughtExceptionsBeforeTest).
 */

/** First call in `@Before`: the socket client needs a trust manager, which the app sets up in `Application.onCreate`. */
internal fun prepareWsClientForTest() = mockSystemServerTrust()

/**
 * For the few tests that must drive the production singleton (e.g. through `HermesRpcCaller`):
 * call in `@After` right after `HermesWsClient.disconnect()` and before `unmockkAll()`.
 */
internal fun awaitSingletonWsHandshakeForTest() {
    runBlocking { withTimeout(5_000) { HermesWsClient.transport.awaitOpenSocketForTest() } }
}

/**
 * An isolated [HermesWsConnection] on its own scope (issue #32). Build it in `@Before` after the
 * mocks it reads at connect time, and call [close] in `@After` before `unmockkAll()`.
 */
internal class TestWsConnection(
    auth: WsAuthSource = AuthManagerWsAuthSource(),
    network: WsNetworkSource = NetworkMonitorWsNetworkSource,
    webSocketFactory: WebSocket.Factory = defaultWebSocketFactory(),
    sessionState: WsSessionState = ActiveSessionHolderWsSessionState,
    onChangeEvent: (WsEvent.ChangeEvent) -> Unit = ChangeEventHub::emit,
    decorateParams: (String, Map<String, Any>) -> Map<String, Any> = WsProfileParams::decorate,
    logger: WsLogger = AndroidWsLogger(),
) {
    private val job = SupervisorJob()
    val client =
        HermesWsConnection(
            scope = CoroutineScope(Dispatchers.IO + job),
            auth = auth,
            network = network,
            webSocketFactory = webSocketFactory,
            sessionState = sessionState,
            onChangeEvent = onChangeEvent,
            decorateParams = decorateParams,
            logger = logger,
        )

    /**
     * Disconnects and then cancels and joins every coroutine of the connection (handshakes,
     * collectors, heartbeat, reconnect), so nothing can touch the next test's mocks.
     */
    fun close() {
        client.disconnect(clearPendingMessages = true)
        runBlocking { withTimeout(5_000) { job.cancelAndJoin() } }
    }
}

/** A [WsAuthSource] with plain fields, for tests that should not depend on [io.wutz.apollo.data.local.AuthManager]. */
internal class FakeWsAuthSource(
    @Volatile var url: String = "ws://127.0.0.1:1/api/ws",
) : WsAuthSource {
    @Volatile var autoReconnect: Boolean = false

    @Volatile var ticketGated: Boolean = false

    @Volatile var storedToken: String? = null

    @Volatile var dashboardToken: suspend () -> String? = { null }

    @Volatile var ticket: suspend () -> WsTicketResult = { WsTicketResult.InvalidTicket }

    override fun wsUrl(): String = url

    override fun isAutoReconnect(): Boolean = autoReconnect

    override fun isTicketGated(): Boolean = ticketGated

    override fun getToken(): String? = storedToken

    override fun setToken(token: String) {
        storedToken = token
    }

    override suspend fun refreshDashboardToken(): String? = dashboardToken()

    override suspend fun mintTicket(): WsTicketResult = ticket()
}

/** Isolated [WsNetworkSource] for tests that should not touch global `NetworkMonitor`. */
internal class FakeWsNetworkSource(
    @Volatile override var isConnected: Boolean = true,
) : WsNetworkSource {
    override val networkChanges = MutableSharedFlow<Boolean>(extraBufferCapacity = 16)
    override val transportChanges = MutableSharedFlow<Unit>(extraBufferCapacity = 16)
}

/** Isolated [WsSessionState] for tests that should not touch global `ActiveSessionHolder`. */
internal class FakeWsSessionState : WsSessionState {
    @Volatile override var lastActiveSessionId: String? = null
    private val knownStored = mutableMapOf<String, String>()
    private var activeRuntime: String? = null
    private var activeStored: String? = null
    var clears: Int = 0
    var forgetAlls: Int = 0

    fun setActive(
        runtimeId: String,
        storedId: String,
    ) {
        activeRuntime = runtimeId
        activeStored = storedId
        lastActiveSessionId = runtimeId
        knownStored[runtimeId] = storedId
    }

    override fun knownStoredSessionId(sessionId: String): String? = knownStored[sessionId]

    override fun resolveStoredSessionId(sessionId: String?): String? =
        if (sessionId == activeRuntime) activeStored ?: sessionId else sessionId

    override fun resolveRuntimeSessionId(sessionId: String): String? =
        activeRuntime.takeIf { activeStored == sessionId }

    override fun clear() {
        clears++
        activeRuntime = null
        activeStored = null
    }

    override fun forgetAll() {
        forgetAlls++
        clear()
        knownStored.clear()
        lastActiveSessionId = null
    }
}

/** Isolated [HermesWsConnection] spy with fake global dependencies for unit tests that stub WS RPCs. */
internal fun testWsConnectionSpy(scope: kotlinx.coroutines.CoroutineScope): HermesWsConnection =
    io.mockk.spyk(
        HermesWsConnection(
            scope = scope,
            auth = FakeWsAuthSource(),
            network = FakeWsNetworkSource(isConnected = true),
            webSocketFactory = okhttp3.WebSocket.Factory { _, _ -> io.mockk.mockk(relaxed = true) },
            sessionState = FakeWsSessionState(),
            onChangeEvent = {},
            decorateParams = { _, params -> params },
            logger = NoOpWsLogger,
        ),
    )
