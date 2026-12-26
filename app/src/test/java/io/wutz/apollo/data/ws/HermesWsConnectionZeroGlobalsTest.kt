package io.wutz.apollo.data.ws

import io.mockk.mockk
import io.wutz.apollo.data.session.ActiveSessionHolder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections

/**
 * Issue #32 stage 2: proves a [HermesWsConnection] can run end-to-end with zero static `Log`
 * mocks and zero global singletons (`NetworkMonitor`, `OkHttpProvider`, `AuthManager`,
 * `ActiveSessionHolder`, `ChangeEventHub`).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class HermesWsConnectionZeroGlobalsTest {
    private class CapturingLogger : WsLogger {
        val entries: MutableList<String> = Collections.synchronizedList(mutableListOf())

        override fun d(message: String) {
            entries += "D:$message"
        }

        override fun i(message: String) {
            entries += "I:$message"
        }

        override fun w(message: String) {
            entries += "W:$message"
        }

        override fun w(
            message: String,
            cause: Throwable,
        ) {
            entries += "W:$message:${cause.javaClass.simpleName}"
        }

        override fun e(
            message: String,
            cause: Throwable?,
        ) {
            entries += "E:$message"
        }
    }

    private class FakeWebSocket(
        private val listener: WebSocketListener,
        private val onSend: (String, FakeWebSocket) -> Boolean = { _, _ -> true },
    ) : WebSocket {
        val sentFrames = mutableListOf<String>()
        var cancelled = false
        var closed = false

        fun open() = listener.onOpen(this, mockk<Response>(relaxed = true))

        fun emitMessage(text: String) = listener.onMessage(this, text)

        override fun request(): Request = Request.Builder().url("ws://127.0.0.1/api/ws").build()

        override fun queueSize(): Long = 0L

        override fun send(text: String): Boolean {
            sentFrames += text
            return onSend(text, this)
        }

        override fun send(bytes: okio.ByteString): Boolean = true

        override fun close(
            code: Int,
            reason: String?,
        ): Boolean {
            closed = true
            return true
        }

        override fun cancel() {
            cancelled = true
        }
    }

    private fun buildConnection(
        scope: CoroutineScope,
        auth: FakeWsAuthSource = FakeWsAuthSource("ws://127.0.0.1/api/ws").apply { autoReconnect = true },
        network: FakeWsNetworkSource = FakeWsNetworkSource(),
        sessionState: FakeWsSessionState = FakeWsSessionState(),
        onChangeEvent: (WsEvent.ChangeEvent) -> Unit = {},
        decorateParams: (String, Map<String, Any>) -> Map<String, Any> = { _, params -> params },
        logger: CapturingLogger = CapturingLogger(),
        sockets: MutableList<FakeWebSocket> = mutableListOf(),
        onSend: (String, FakeWebSocket) -> Boolean = { _, _ -> true },
    ): HermesWsConnection {
        val factory =
            WebSocket.Factory { _, listener ->
                FakeWebSocket(listener, onSend).also { sockets += it }
            }
        return HermesWsConnection(
            scope = scope,
            nowMs = { 0L },
            json = Json { ignoreUnknownKeys = true },
            auth = auth,
            network = network,
            webSocketFactory = factory,
            sessionState = sessionState,
            onChangeEvent = onChangeEvent,
            decorateParams = decorateParams,
            logger = logger,
        )
    }

    private fun newChildScope(testScope: TestScope) =
        CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScope.testScheduler))

    @Test
    fun `connects through injected factory and logs without Android Log`() =
        runTest {
            val connScope = newChildScope(this)
            val logger = CapturingLogger()
            val sockets = mutableListOf<FakeWebSocket>()
            val conn = buildConnection(connScope, logger = logger, sockets = sockets)
            try {
                conn.connect()
                conn.transport.awaitOpenSocketForTest()
                assertEquals(1, sockets.size)
                sockets.single().open()
                assertTrue(conn.isConnected)
                assertTrue(logger.entries.any { it.contains("WebSocket opened") })
            } finally {
                conn.disconnect(clearPendingMessages = true)
                connScope.cancel()
            }
        }

    @Test
    fun `forwards change events only to injected callback and decorates params locally`() =
        runTest {
            val connScope = newChildScope(this)
            val localChanges = mutableListOf<WsEvent.ChangeEvent>()
            val globalChanges = mutableListOf<WsEvent.ChangeEvent>()
            val globalCollector =
                backgroundScope.launch { ChangeEventHub.events.collect { globalChanges += it } }
            val sockets = mutableListOf<FakeWebSocket>()
            val conn =
                buildConnection(
                    connScope,
                    onChangeEvent = { localChanges += it },
                    decorateParams = { method, params ->
                        if (method == WsMethods.SESSION_LIST) params + ("profile" to "isolated") else params
                    },
                    sockets = sockets,
                )
            try {
                runCurrent()
                conn.connect()
                conn.transport.awaitOpenSocketForTest()
                val ws = sockets.single()
                ws.open()

                ws.emitMessage(
                    """{"jsonrpc":"2.0","method":"event","params":{"type":"sessions.changed",""" +
                        """"payload":{"action":"updated"}}}""",
                )
                runCurrent()
                assertEquals(1, localChanges.size)
                assertTrue(globalChanges.isEmpty())

                conn.send(WsMethods.SESSION_LIST, emptyMap())
                val listFrame =
                    ws.sentFrames
                        .map { Json.parseToJsonElement(it).jsonObject }
                        .first { it["method"]?.jsonPrimitive?.content == WsMethods.SESSION_LIST }
                assertEquals(
                    "isolated",
                    listFrame["params"]
                        ?.jsonObject
                        ?.get("profile")
                        ?.jsonPrimitive
                        ?.content,
                )
            } finally {
                globalCollector.cancel()
                conn.disconnect(clearPendingMessages = true)
                connScope.cancel()
            }
        }

    @Test
    fun `reacts only to injected network source transitions`() =
        runTest {
            val connScope = newChildScope(this)
            val network = FakeWsNetworkSource(isConnected = true)
            val sockets = mutableListOf<FakeWebSocket>()
            val conn = buildConnection(connScope, network = network, sockets = sockets)
            try {
                conn.connect()
                runCurrent()
                conn.transport.awaitOpenSocketForTest()
                sockets.single().open()
                assertTrue(conn.isConnected)

                network.isConnected = false
                network.networkChanges.tryEmit(false)
                runCurrent()
                assertEquals(ConnectionStatus.NO_NETWORK, conn.connectionStatus.value)
                assertFalse(conn.isConnected)

                network.isConnected = true
                network.networkChanges.tryEmit(true)
                runCurrent()
                conn.transport.awaitOpenSocketForTest()
                assertEquals(2, sockets.size)
                assertEquals(ConnectionStatus.RECONNECTING, conn.connectionStatus.value)
            } finally {
                conn.disconnect(clearPendingMessages = true)
                connScope.cancel()
            }
        }

    @Test
    fun `uses injected sessionState for dropped turns and clear without touching ActiveSessionHolder`() =
        runTest {
            ActiveSessionHolder.forgetAll()
            ActiveSessionHolder.set("global-rt", "global-stored")
            val connScope = newChildScope(this)
            val sessionState = FakeWsSessionState().apply { setActive("rt-1", "stored-1") }
            val sockets = mutableListOf<FakeWebSocket>()
            var activeListCallId: String? = null
            lateinit var conn: HermesWsConnection
            conn =
                buildConnection(
                    connScope,
                    sessionState = sessionState,
                    sockets = sockets,
                    onSend = { frame, _ ->
                        val obj = Json.parseToJsonElement(frame).jsonObject
                        if (obj["method"]?.jsonPrimitive?.content == WsMethods.SESSION_ACTIVE_LIST) {
                            activeListCallId = obj["id"]?.jsonPrimitive?.content
                            conn.rpcChannel.resolvePending(
                                activeListCallId!!,
                                mapOf("sessions" to emptyList<Map<String, String>>()),
                                null,
                            )
                        }
                        true
                    },
                )
            try {
                conn.connect()
                conn.transport.awaitOpenSocketForTest()
                sockets.single().open()

                val dropped = mutableListOf<List<DroppedPendingTurn>>()
                val job = backgroundScope.launch { conn.pendingTurnsDropped.collect { dropped += it } }
                runCurrent()

                conn.transport.onRpcResult(conn.transport.sendMessage("stored-1", "hello"))
                conn.transport.observeEvent(WsEvent.GatewayError("failed", sessionId = "rt-1"))
                advanceTimeBy(20_000)
                runCurrent()
                job.cancel()

                assertEquals(listOf(listOf(DroppedPendingTurn("rt-1", "stored-1"))), dropped)
                assertEquals("global-rt", ActiveSessionHolder.activeSessionId.value)
                assertEquals("global-stored", ActiveSessionHolder.knownStoredSessionId("global-rt"))
                assertNull(ActiveSessionHolder.knownStoredSessionId("rt-1"))

                conn.disconnect(clearPendingMessages = true)
                assertEquals(1, sessionState.forgetAlls)
                assertEquals("global-rt", ActiveSessionHolder.activeSessionId.value)
            } finally {
                ActiveSessionHolder.forgetAll()
                conn.disconnect(clearPendingMessages = true)
                connScope.cancel()
            }
        }

    @Test
    fun `network change resets reconnect backoff back to initial delay`() =
        runTest {
            val connScope = newChildScope(this)
            val sockets = mutableListOf<FakeWebSocket>()
            val conn = buildConnection(connScope, sockets = sockets)
            try {
                val policyField =
                    HermesWsConnection::class.java
                        .getDeclaredField("reconnectPolicy")
                        .apply { isAccessible = true }
                val policy = policyField.get(conn) as ReconnectPolicy
                repeat(10) { policy.advance() }
                assertEquals(300_000L, policy.currentBackoff)

                conn.transport.reconnectForNetworkChange(networkAvailable = true, openReplacement = {})
                assertEquals(1_000L, policy.currentBackoff)
            } finally {
                conn.disconnect(clearPendingMessages = true)
                connScope.cancel()
            }
        }
}
