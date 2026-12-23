package io.wutz.apollo.data.ws

import android.util.Log
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import io.mockk.verify
import io.wutz.apollo.data.config.CleartextPolicy
import io.wutz.apollo.data.config.ServerEndpoint
import io.wutz.apollo.data.local.AuthManager
import io.wutz.apollo.data.remote.CookieManager
import io.wutz.apollo.data.remote.DashboardSessionTokenRefresher
import io.wutz.apollo.data.remote.NetworkMonitor
import io.wutz.apollo.data.remote.OkHttpProvider
import io.wutz.apollo.data.remote.buildFakePersistentCookieJar
import io.wutz.apollo.data.session.ActiveSessionHolder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onSubscription
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.IOException
import java.util.Collections
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

class HermesWsClientTest {
    private lateinit var ws: TestWsConnection
    private val client: HermesWsConnection get() = ws.client

    private lateinit var mockWebServer: MockWebServer

    @Before
    fun setUp() {
        prepareWsClientForTest()
        mockkStatic(Log::class)
        every { Log.d(any<String>(), any<String>()) } returns 0
        every { Log.i(any<String>(), any<String>()) } returns 0
        every { Log.w(any<String>(), any<String>()) } returns 0
        every { Log.w(any<String>(), any<String>(), any<Throwable>()) } returns 0
        every { Log.e(any<String>(), any<String>(), any()) } returns 0

        mockWebServer = MockWebServer()
        mockWebServer.start()

        mockkObject(AuthManager)
        every { AuthManager.wsUrl() } returns mockWebServer.url("/").toString().replace("http://", "ws://")
        every { AuthManager.isAutoReconnect() } returns false
        every { AuthManager.getSessionCookie() } returns null
        // Non-gated by default (token mode) so the gated ticket path is exercised
        // only by the explicit gated-mode test below.
        every { AuthManager.serverStore } returns
            mockk<io.wutz.apollo.data.config.ServerStore>().also {
                every { it.getLatestState() } returns
                    io.wutz.apollo.data.config
                        .ServerStoreState()
            }

        // Issue #470: clients are built through OkHttpProvider, which now
        // resolves the shared CookieManager.cookieJar. Inject a fake jar so
        // the WS stack can build its OkHttp clients without app context.
        CookieManager.setJarForTest(buildFakePersistentCookieJar())

        mockkObject(DashboardSessionTokenRefresher)
        coEvery { DashboardSessionTokenRefresher.refreshAsync() } returns null
        every { DashboardSessionTokenRefresher.refresh() } returns null

        // Reset state
        ws = TestWsConnection()

        client.disconnect(clearPendingMessages = true) // Ensure it starts clean
        client.releaseExternalActivityConnectionLease()
        client.releaseBackgroundConnectionLease()
        client.setAppForeground(true)
        client.transport.acceptQueuedMessagesForTest.set(true)
    }

    @After
    fun tearDown() {
        try {
            client.releaseExternalActivityConnectionLease()
            client.releaseBackgroundConnectionLease()
            ws.close()
        } finally {
            try {
                mockWebServer.shutdown()
            } finally {
                unmockkAll()
            }
        }
    }

    @Test
    fun testConnectAndSend() {
        var serverWebSocket: WebSocket? = null
        val serverLatch = CountDownLatch(1)
        val messageLatch = CountDownLatch(1)
        var receivedMessage: String? = null

        mockWebServer.enqueue(
            MockResponse().withClosingWebSocketUpgrade(
                object : WebSocketListener() {
                    override fun onOpen(
                        webSocket: WebSocket,
                        response: okhttp3.Response,
                    ) {
                        serverWebSocket = webSocket
                        serverLatch.countDown()
                    }

                    override fun onMessage(
                        webSocket: WebSocket,
                        text: String,
                    ) {
                        receivedMessage = text
                        messageLatch.countDown()
                    }
                },
            ),
        )

        client.connect()
        runBlocking { withTimeout(5000) { client.connectionStatus.first { it == ConnectionStatus.CONNECTED } } }
        assertTrue("Server failed to accept connection", serverLatch.await(5, TimeUnit.SECONDS))
        assertTrue(client.isConnected)
        assertEquals(ConnectionStatus.CONNECTED, client.connectionStatus.value)

        // Send a message
        val id = client.send("test_method", mapOf("param" to "value"))

        // Verify message received by server
        assertTrue("Message not received", messageLatch.await(5, TimeUnit.SECONDS))
        assertNotNull(receivedMessage)
        val msg = receivedMessage ?: ""
        assertTrue(msg.contains("test_method"))
        assertTrue(msg.contains("value"))
        assertTrue(msg.contains(id))
    }

    @Test
    fun gatewayReadyAdvertisesServerRequestCapability() {
        val capabilityLatch = CountDownLatch(1)
        var capabilityFrame: String? = null

        mockWebServer.enqueue(
            MockResponse().withClosingWebSocketUpgrade(
                object : WebSocketListener() {
                    override fun onOpen(
                        webSocket: WebSocket,
                        response: okhttp3.Response,
                    ) {
                        webSocket.send(
                            """{"jsonrpc":"2.0","method":"event","params":{"type":"gateway.ready","payload":{}}}""",
                        )
                    }

                    override fun onMessage(
                        webSocket: WebSocket,
                        text: String,
                    ) {
                        val frame = Json.parseToJsonElement(text).jsonObject
                        if (frame["method"]?.jsonPrimitive?.content == WsMethods.CLIENT_CAPABILITIES) {
                            capabilityFrame = text
                            capabilityLatch.countDown()
                        }
                    }
                },
            ),
        )

        client.connect()

        assertTrue("Capability advertisement not sent", capabilityLatch.await(5, TimeUnit.SECONDS))
        val frame = Json.parseToJsonElement(capabilityFrame ?: "{}").jsonObject
        assertEquals(WsMethods.CLIENT_CAPABILITIES, frame["method"]?.jsonPrimitive?.content)
        assertTrue(
            frame["params"]
                ?.jsonObject
                ?.get("server_requests")
                ?.jsonPrimitive
                ?.content == "true",
        )
    }

    @Test
    fun gatewayReadyCapabilityResponsesAreNotPublished() =
        runBlocking {
            val capabilityLatch = CountDownLatch(1)
            val capabilitySuccessLatch = CountDownLatch(1)
            val ordinaryErrorLatch = CountDownLatch(1)
            var serverWebSocket: WebSocket? = null
            var ordinaryRequestId: String? = null
            val capabilityResponseCount = AtomicInteger(0)

            mockWebServer.enqueue(
                MockResponse().withClosingWebSocketUpgrade(
                    object : WebSocketListener() {
                        override fun onOpen(
                            webSocket: WebSocket,
                            response: okhttp3.Response,
                        ) {
                            serverWebSocket = webSocket
                            webSocket.send(
                                """{"jsonrpc":"2.0","method":"event","params":{"type":"gateway.ready","payload":{}}}""",
                            )
                        }

                        override fun onMessage(
                            webSocket: WebSocket,
                            text: String,
                        ) {
                            val frame = Json.parseToJsonElement(text).jsonObject
                            val method = frame["method"]?.jsonPrimitive?.content
                            val id = frame["id"]?.jsonPrimitive?.content ?: return
                            when (method) {
                                WsMethods.CLIENT_CAPABILITIES -> {
                                    if (capabilityResponseCount.getAndIncrement() == 0) {
                                        webSocket.send(
                                            """{"jsonrpc":"2.0","id":"$id","error":{"code":-32601,"message":"unknown method: client.capabilities"}}""",
                                        )
                                        capabilityLatch.countDown()
                                    } else {
                                        webSocket.send(
                                            """{"jsonrpc":"2.0","id":"$id","result":{"server_requests":["clarify"]}}""",
                                        )
                                        capabilitySuccessLatch.countDown()
                                    }
                                }

                                "ordinary_method" -> {
                                    ordinaryRequestId = id
                                    webSocket.send(
                                        """{"jsonrpc":"2.0","id":"$id","error":{"code":4000,"message":"ordinary test failure"}}""",
                                    )
                                    ordinaryErrorLatch.countDown()
                                }
                            }
                        }
                    },
                ),
            )

            val firstRpcResponse =
                async(start = CoroutineStart.UNDISPATCHED) {
                    withTimeout(5_000) {
                        client.events.first { it is WsEvent.RpcError || it is WsEvent.RpcResult }
                    }
                }

            client.connect()

            assertTrue("Capability request not rejected", capabilityLatch.await(5, TimeUnit.SECONDS))
            assertTrue(
                "Second gateway.ready was not sent",
                serverWebSocket?.send(
                    """{"jsonrpc":"2.0","method":"event","params":{"type":"gateway.ready","payload":{}}}""",
                ) == true,
            )
            assertTrue("Capability success was not received", capabilitySuccessLatch.await(5, TimeUnit.SECONDS))
            val sentOrdinaryRequestId = client.send("ordinary_method")
            assertTrue("Ordinary request not rejected", ordinaryErrorLatch.await(5, TimeUnit.SECONDS))

            val publishedEvent = firstRpcResponse.await()
            assertTrue("Capability response leaked into the event stream", publishedEvent is WsEvent.RpcError)
            val publishedError = publishedEvent as WsEvent.RpcError
            assertEquals(sentOrdinaryRequestId, publishedError.id)
            assertEquals(ordinaryRequestId, publishedError.id)
            assertEquals(4000, publishedError.error.code)
            assertEquals("ordinary test failure", publishedError.error.message)
        }

    @Test
    fun testOpenRequestsReplayUsesTheLiveServerRequestDispatcher() =
        runBlocking {
            mockWebServer.enqueue(
                MockResponse().withClosingWebSocketUpgrade(
                    object : WebSocketListener() {
                        override fun onOpen(
                            webSocket: WebSocket,
                            response: okhttp3.Response,
                        ) {
                            webSocket.send(
                                """{"jsonrpc":"2.0","id":"42","result":{"open_requests":[{"id":"srq-secret",""" +
                                    """"method":"secret","params":{"session_id":"session-1","env_var":"API_KEY",""" +
                                    """"prompt":"Enter API key"}}]}}""",
                            )
                        }
                    },
                ),
            )

            // UNDISPATCHED: subscribe to the no-replay events flow before connect() can deliver the frame.
            val received =
                async(start = CoroutineStart.UNDISPATCHED) {
                    withTimeout(5_000) {
                        client.events.first {
                            it is WsEvent.ServerRequest && it.id == "srq-secret"
                        }
                    }
                }
            client.connect()
            val event = received.await() as WsEvent.ServerRequest

            assertEquals("secret", event.method)
            assertEquals("session-1", event.params["session_id"])
            assertEquals("API_KEY", event.params["env_var"])
        }

    @Test
    fun testRespondToServerRequest_preservesIdAndOmitsMethod() {
        val socket = mockk<WebSocket>()
        every { socket.send(any<String>()) } returns true
        every { socket.close(any(), any()) } returns true
        client.transport.webSocketForTest = socket
        client.transport.connectedForTest.set(true)

        val sent =
            client.respondToServerRequest(
                "srq-abc123",
                buildJsonObject { put("value", "hello") },
            )

        assertTrue(sent)
        verify {
            socket.send(
                match<String> { raw ->
                    val frame = Json.parseToJsonElement(raw).jsonObject
                    frame["jsonrpc"]?.jsonPrimitive?.content == "2.0" &&
                        frame["id"]?.jsonPrimitive?.content == "srq-abc123" &&
                        frame["result"]
                            ?.jsonObject
                            ?.get("value")
                            ?.jsonPrimitive
                            ?.content == "hello" &&
                        !frame.containsKey("method")
                },
            )
        }
    }

    @Test
    fun testRespondToServerRequestError_preservesIdAndErrorShape() {
        val socket = mockk<WebSocket>()
        every { socket.send(any<String>()) } returns true
        every { socket.close(any(), any()) } returns true
        client.transport.webSocketForTest = socket
        client.transport.connectedForTest.set(true)

        assertTrue(client.respondToServerRequestError("srq-abc123", -32601, "unsupported"))
        verify {
            socket.send(
                match<String> { raw ->
                    val frame = Json.parseToJsonElement(raw).jsonObject
                    frame["id"]?.jsonPrimitive?.content == "srq-abc123" &&
                        frame["error"]
                            ?.jsonObject
                            ?.get("code")
                            ?.jsonPrimitive
                            ?.content == "-32601" &&
                        frame["error"]
                            ?.jsonObject
                            ?.get("message")
                            ?.jsonPrimitive
                            ?.content == "unsupported" &&
                        !frame.containsKey("method")
                },
            )
        }
    }

    @Test
    fun testFailedSocketSendQueuesMessageForReconnect() {
        val staleSocket = mockk<WebSocket>(relaxed = true)
        every { staleSocket.send(any<String>()) } returns false

        client.transport.webSocketForTest = staleSocket
        client.transport.connectedForTest.set(true)
        client.transport.intentionalCloseForTest.set(false)
        client.transport.setConnectionStatusForTest(ConnectionStatus.CONNECTED)

        client.send(WsMethods.PROMPT_SUBMIT, mapOf("session_id" to "s1", "text" to "hello"))

        val queue = client.transport.messageQueueForTest
        assertFalse(client.isConnected)
        assertEquals(ConnectionStatus.DISCONNECTED, client.connectionStatus.value)
        assertEquals(1, queue.size)
    }

    @Test
    fun testSendRegistersRequestIdWhileOutboundLockHeld() {
        val outboundLock = client.transport.outboundLockForTest
        var callbackHeldLock = false

        client.send("test.method", onSent = { callbackHeldLock = Thread.holdsLock(outboundLock) })

        assertTrue(callbackHeldLock)
    }

    @Test
    fun testNetworkChangeInvalidatesOldSocketAndOpensReplacementImmediately() {
        every { AuthManager.isAutoReconnect() } returns true
        client.transport.intentionalCloseForTest.set(false)
        client.transport.connectedForTest.set(true)
        val socket = mockk<WebSocket>(relaxed = true)
        every { socket.send(any<String>()) } returns true
        client.transport.webSocketForTest = socket
        val oldGeneration = client.transport.connectionGenerationForTest.get()
        val staleListener = client.transport.createListenerForTest(oldGeneration)
        var replacementOpens = 0
        val deferred = client.request(WsMethods.PROCESS_LIST, mapOf("session_id" to "s1"))

        client.reconnectForNetworkChange { replacementOpens++ }
        staleListener.onClosing(socket, 4401, "expired")
        staleListener.onFailure(socket, IOException("old network lost"), null)

        verify(exactly = 1) { socket.cancel() }
        assertEquals(1, replacementOpens)
        assertEquals(oldGeneration + 1, client.transport.connectionGenerationForTest.get())
        assertFalse(client.isConnected)
        assertEquals(ConnectionStatus.RECONNECTING, client.connectionStatus.value)
        assertEquals(null, client.transport.webSocketForTest)
        assertTrue(deferred.isCompleted)
    }

    @Test
    fun testNetworkLossPreservesAuthExpiredStatus() =
        runBlocking {
            every { AuthManager.isAutoReconnect() } returns true
            client.transport.intentionalCloseForTest.set(false)
            client.transport.setConnectionStatusForTest(ConnectionStatus.AUTH_EXPIRED)
            val socket = mockk<WebSocket>(relaxed = true)
            client.transport.webSocketForTest = socket

            client.reconnectForNetworkChange(false)
            client.reconnectForNetworkChange(true)

            assertEquals(ConnectionStatus.AUTH_EXPIRED, client.connectionStatus.value)
            verify(exactly = 0) { socket.cancel() }
        }

    @Test
    fun testBreakBeforeMakeDoesNotReplayAcceptedRequest() {
        every { AuthManager.isAutoReconnect() } returns true
        client.transport.intentionalCloseForTest.set(false)
        client.transport.connectedForTest.set(true)
        val oldSocket = mockk<WebSocket>(relaxed = true)
        every { oldSocket.send(any<String>()) } returns true
        client.transport.webSocketForTest = oldSocket
        client.send(WsMethods.SUBSCRIPTION_CHANGE, mapOf("cancel" to true))
        val queue = client.transport.messageQueueForTest
        assertTrue(queue.isEmpty())

        client.reconnectForNetworkChange(false)
        assertTrue(queue.isEmpty())

        var replacementOpens = 0
        client.reconnectForNetworkChange(true) { replacementOpens++ }
        val replacementSocket = mockk<WebSocket>(relaxed = true)
        every { replacementSocket.send(any<String>()) } returns true
        val replacementListener =
            client.transport.createListenerForTest(
                client.transport.connectionGenerationForTest.get(),
            )
        replacementListener.onOpen(replacementSocket, mockk(relaxed = true))

        assertEquals(1, replacementOpens)
        assertTrue(queue.isEmpty())
        verify(exactly = 1) { oldSocket.cancel() }
        verify(exactly = 0) { replacementSocket.send(any<String>()) }
    }

    @Test
    fun testNetworkChangePreservesAuthExpiredSocket() {
        every { AuthManager.isAutoReconnect() } returns true
        client.transport.intentionalCloseForTest.set(false)
        client.transport.setConnectionStatusForTest(ConnectionStatus.AUTH_EXPIRED)
        val socket = mockk<WebSocket>(relaxed = true)
        client.transport.webSocketForTest = socket

        client.reconnectForNetworkChange()

        assertEquals(ConnectionStatus.AUTH_EXPIRED, client.connectionStatus.value)
        verify(exactly = 0) { socket.cancel() }
    }

    @Test
    fun testReconnectSchedulingIsIdempotentWhilePending() {
        mockkObject(NetworkMonitor)
        every { AuthManager.isAutoReconnect() } returns true
        every { NetworkMonitor.isConnected } returns MutableStateFlow(true)

        client.transport.intentionalCloseForTest.set(false)
        client.transport.currentBackoffForTest = 1_000L

        client.transport.scheduleReconnectForTest()
        client.transport.scheduleReconnectForTest()

        assertEquals(2_000L, client.transport.currentBackoffForTest)
    }

    @Test
    fun testCompletedReconnectDoesNotClearReplacementJob() {
        mockkObject(NetworkMonitor)
        every { AuthManager.isAutoReconnect() } returns true
        every { NetworkMonitor.isConnected } returns MutableStateFlow(true)

        client.transport.intentionalCloseForTest.set(false)
        client.transport.connectedForTest.set(false)
        client.transport.currentBackoffForTest = 0L

        val replacementJob = mockk<Job>(relaxed = true)

        val lock = client.transport.outboundLockForTest

        val scheduledJob =
            synchronized(lock) {
                client.transport.scheduleReconnectForTest()
                client.transport.reconnectJobForTest.also { client.transport.reconnectJobForTest = replacementJob }
            }

        // Wait for the superseded job itself instead of a fixed sleep.
        runBlocking { withTimeout(5_000) { requireNotNull(scheduledJob).join() } }
        assertSame(replacementJob, client.transport.reconnectJobForTest)
    }

    @Test
    fun testOversizedRejectedMessageIsNotQueued() {
        val staleSocket = mockk<WebSocket>(relaxed = true)
        every { staleSocket.send(any<String>()) } returns false

        client.transport.webSocketForTest = staleSocket
        client.transport.connectedForTest.set(true)

        client.send(
            WsMethods.PROMPT_SUBMIT,
            mapOf("session_id" to "s1", "text" to "x".repeat(16 * 1024 * 1024 + 1)),
        )

        val queue = client.transport.messageQueueForTest
        assertTrue(queue.isEmpty())
        io.mockk.verify(exactly = 0) { staleSocket.cancel() }
    }

    @Test
    fun testDisconnectedOversizedMessageIsNotQueued() {
        client.send(
            WsMethods.PROMPT_SUBMIT,
            mapOf("session_id" to "s1", "text" to "x".repeat(16 * 1024 * 1024 + 1)),
        )

        val queue = client.transport.messageQueueForTest
        assertTrue(queue.isEmpty())
    }

    @Test
    fun testQueuePressureDoesNotCancelAcceptedFrames() {
        val pressuredSocket = mockk<WebSocket>(relaxed = true)
        every { pressuredSocket.send(any<String>()) } returns false
        every { pressuredSocket.queueSize() } returns 1024L

        client.transport.webSocketForTest = pressuredSocket
        client.transport.connectedForTest.set(true)
        client.transport.intentionalCloseForTest.set(false)

        client.send(WsMethods.PROMPT_SUBMIT, mapOf("session_id" to "s1", "text" to "hello"))

        io.mockk.verify(exactly = 0) { pressuredSocket.cancel() }
        assertNotNull(client.transport.outboundDrainJobForTest)
    }

    @Test
    fun testFailureDuringOutboundDrainSchedulesReconnect() {
        mockkObject(NetworkMonitor)
        every { AuthManager.isAutoReconnect() } returns true
        every { NetworkMonitor.isConnected } returns MutableStateFlow(true)

        val pressuredSocket = mockk<WebSocket>(relaxed = true)
        every { pressuredSocket.send(any<String>()) } returns false
        every { pressuredSocket.queueSize() } returns 1024L

        client.transport.webSocketForTest = pressuredSocket
        client.transport.connectedForTest.set(true)
        client.transport.intentionalCloseForTest.set(false)
        client.transport.connectionGenerationForTest.set(1)
        client.transport.currentBackoffForTest = 1_000L

        client.send(WsMethods.PROMPT_SUBMIT, mapOf("session_id" to "s1", "text" to "hello"))

        val listener = client.transport.createListenerForTest(1)
        listener.onFailure(pressuredSocket, IOException("connection lost"), null)

        assertEquals(2_000L, client.transport.currentBackoffForTest)
    }

    @Test
    fun testReplayPressureSchedulesRecoveryWithoutDroppingHead() {
        val pressuredSocket = mockk<WebSocket>(relaxed = true)
        every { pressuredSocket.send(any<String>()) } returnsMany listOf(true, false)
        every { pressuredSocket.queueSize() } returns 1024L

        val queue = client.transport.messageQueueForTest
        queue.add("{\"jsonrpc\":\"2.0\",\"id\":\"1\"}")
        queue.add("{\"jsonrpc\":\"2.0\",\"id\":\"2\"}")

        client.transport.intentionalCloseForTest.set(false)
        client.transport.connectionGenerationForTest.set(1)
        client.transport.webSocketForTest = pressuredSocket

        val listener = client.transport.createListenerForTest(1)
        listener.onOpen(pressuredSocket, mockk(relaxed = true))

        assertFalse(client.isConnected)
        assertEquals(1, queue.size)
        assertTrue(queue.peek()?.contains("\"2\"") == true)
        io.mockk.verify(exactly = 0) { pressuredSocket.cancel() }
        assertNotNull(client.transport.outboundDrainJobForTest)
    }

    @Test
    fun testStaleOnOpenDoesNotReplayQueue() {
        val staleSocket = mockk<WebSocket>(relaxed = true)
        val currentSocket = mockk<WebSocket>(relaxed = true)
        every { currentSocket.send(any<String>()) } returns true

        client.transport.webSocketForTest = currentSocket
        client.transport.intentionalCloseForTest.set(false)
        client.transport.connectionGenerationForTest.set(2)

        val queue = client.transport.messageQueueForTest
        queue.add("{\"jsonrpc\":\"2.0\",\"id\":\"1\"}")

        val staleListener = client.transport.createListenerForTest(1)
        val currentListener = client.transport.createListenerForTest(2)
        val response = mockk<okhttp3.Response>(relaxed = true)

        staleListener.onOpen(staleSocket, response)
        currentListener.onOpen(currentSocket, response)

        io.mockk.verify(exactly = 0) { staleSocket.send(any<String>()) }
        io.mockk.verify(exactly = 1) { currentSocket.send(any<String>()) }
        assertTrue(queue.isEmpty())
    }

    @Test
    fun testRejectedSendAfterDisconnectIsNotQueued() {
        val staleSocket = mockk<WebSocket>(relaxed = true)
        every { staleSocket.send(any<String>()) } answers {
            client.disconnect(clearPendingMessages = true)
            false
        }

        client.transport.webSocketForTest = staleSocket
        client.transport.connectedForTest.set(true)
        client.transport.intentionalCloseForTest.set(false)

        client.send(WsMethods.PROMPT_SUBMIT, mapOf("session_id" to "s1", "text" to "hello"))

        val queue = client.transport.messageQueueForTest
        assertTrue(queue.isEmpty())
        assertEquals(ConnectionStatus.DISCONNECTED, client.connectionStatus.value)
    }

    // PR #1457: queue-only tests still exercise connect(), but own every handshake job so
    // none can touch AuthManager after tearDown removes its mock. No real socket is needed.
    private fun withSuspendedHandshakes(assertions: () -> Unit) {
        val jobs = ConcurrentLinkedQueue<Job>()
        coEvery { DashboardSessionTokenRefresher.refreshAsync() } coAnswers {
            jobs.add(requireNotNull(currentCoroutineContext()[Job]))
            awaitCancellation()
        }
        try {
            assertions()
        } finally {
            ws.close()
        }
        assertTrue("Handshake jobs must finish before auth mocks are removed", jobs.all { it.isCompleted })
    }

    @Test
    fun testDisconnectPreservesQueuedMessagesUnlessExplicitlyCleared() =
        withSuspendedHandshakes {
            client.transport.intentionalCloseForTest.set(false)

            client.send(WsMethods.PROMPT_SUBMIT, mapOf("session_id" to "s1", "text" to "hello"))

            val queue = client.transport.messageQueueForTest
            assertEquals(1, queue.size)

            client.disconnect()
            assertEquals(1, queue.size)

            client.send(WsMethods.PROMPT_SUBMIT, mapOf("session_id" to "s1", "text" to "during reconnect"))
            assertEquals(2, queue.size)

            client.disconnect(clearPendingMessages = true)
            assertTrue(queue.isEmpty())

            client.send(WsMethods.PROMPT_SUBMIT, mapOf("session_id" to "s1", "text" to "after logout"))
            assertTrue(queue.isEmpty())
        }

    @Test
    fun testRejectAllPendingRemovesQueuedAwaitedRpc() =
        withSuspendedHandshakes {
            client.transport.intentionalCloseForTest.set(false)

            val deferred = client.request(WsMethods.PROCESS_LIST, mapOf("session_id" to "s1"))

            val queue = client.transport.messageQueueForTest
            assertEquals(1, queue.size)

            client.rejectAllPending()

            assertTrue(deferred.isCompleted)
            assertTrue(queue.isEmpty())
        }

    @Test
    fun testAuthClosingCodeSurvivesRejectedSendRecovery() {
        val socket = mockk<WebSocket>(relaxed = true)
        every { socket.send(any<String>()) } returns false
        every { socket.queueSize() } returns 0L

        client.transport.webSocketForTest = socket
        client.transport.connectedForTest.set(true)
        client.transport.intentionalCloseForTest.set(false)
        client.transport.connectionGenerationForTest.set(1)

        val listener = client.transport.createListenerForTest(1)

        listener.onClosing(socket, 4401, "expired")
        client.send(WsMethods.PROMPT_SUBMIT, mapOf("session_id" to "s1", "text" to "hello"))

        assertEquals(ConnectionStatus.AUTH_EXPIRED, client.connectionStatus.value)
        io.mockk.verify(exactly = 0) { socket.cancel() }
    }

    @Test
    fun testSocketFailureDoesNotOverwriteAuthExpired() {
        val socket = mockk<WebSocket>(relaxed = true)
        client.transport.intentionalCloseForTest.set(false)
        client.transport.connectionGenerationForTest.set(1)
        client.transport.setConnectionStatusForTest(ConnectionStatus.AUTH_EXPIRED)
        val listener = client.transport.createListenerForTest(1)

        listener.onFailure(socket, IOException("network changed"), null)

        assertEquals(ConnectionStatus.AUTH_EXPIRED, client.connectionStatus.value)
    }

    @Test
    fun testExplicitConnectRetriesAfterAuthExpired() =
        runBlocking {
            client.transport.setConnectionStatusForTest(ConnectionStatus.AUTH_EXPIRED)
            client.transport.connectedForTest.set(true)
            val oldSocket = mockk<WebSocket>(relaxed = true)
            client.transport.webSocketForTest = oldSocket
            mockWebServer.enqueue(MockResponse().withClosingWebSocketUpgrade(object : WebSocketListener() {}))

            client.connect()

            withTimeout(5_000) {
                client.connectionStatus.first { it == ConnectionStatus.CONNECTED }
            }
            verify(exactly = 1) { oldSocket.cancel() }
        }

    @Test
    fun testDisconnectThenConnectSupersedesBlockedSocketOpen() =
        runBlocking {
            every { AuthManager.baseUrl() } returns mockWebServer.url("/").toString()
            val refreshStarted = CountDownLatch(1)
            val releaseRefresh = CountDownLatch(1)
            val refreshCalls = AtomicInteger(0)
            coEvery { DashboardSessionTokenRefresher.refreshAsync() } answers {
                if (refreshCalls.getAndIncrement() == 0) {
                    refreshStarted.countDown()
                    releaseRefresh.await(5, TimeUnit.SECONDS)
                    "stale-token"
                } else {
                    null
                }
            }
            val staleConnect = thread { client.connect() }
            assertTrue(refreshStarted.await(5, TimeUnit.SECONDS))

            client.disconnect(clearPendingMessages = true)
            mockWebServer.enqueue(MockResponse().withClosingWebSocketUpgrade(object : WebSocketListener() {}))
            val disconnectedGeneration = client.transport.connectionGenerationForTest.get()
            val replacementConnect = thread { client.connect() }
            val generationDeadline = System.currentTimeMillis() + 5_000
            while (client.transport.connectionGenerationForTest.get() == disconnectedGeneration &&
                System.currentTimeMillis() < generationDeadline
            ) {
                Thread.sleep(10)
            }
            assertTrue(client.transport.connectionGenerationForTest.get() > disconnectedGeneration)
            val currentGeneration = client.transport.connectionGenerationForTest.get()

            releaseRefresh.countDown()
            staleConnect.join(5_000)
            replacementConnect.join(5_000)
            withTimeout(5_000) {
                client.connectionStatus.first { it == ConnectionStatus.CONNECTED }
            }

            assertFalse(staleConnect.isAlive)
            assertFalse(replacementConnect.isAlive)
            assertEquals(currentGeneration, client.transport.connectionGenerationForTest.get())
            assertEquals(ConnectionStatus.CONNECTED, client.connectionStatus.value)
            verify(exactly = 0) { AuthManager.setToken("stale-token") }
        }

    @Test
    fun testReceiveMessage() {
        var serverWebSocket: WebSocket? = null
        val serverLatch = CountDownLatch(1)

        mockWebServer.enqueue(
            MockResponse().withClosingWebSocketUpgrade(
                object : WebSocketListener() {
                    override fun onOpen(
                        webSocket: WebSocket,
                        response: okhttp3.Response,
                    ) {
                        serverWebSocket = webSocket
                        serverLatch.countDown()
                    }
                },
            ),
        )

        client.connect()
        runBlocking { withTimeout(5000) { client.connectionStatus.first { it == ConnectionStatus.CONNECTED } } }
        assertTrue(serverLatch.await(5, TimeUnit.SECONDS))

        // Server sends a message to client
        val jsonResponse =
            """
            {
                "jsonrpc": "2.0",
                "id": "1",
                "result": "success"
            }
            """.trimIndent()

        val receivedEvent =
            runBlocking {
                withTimeout(5000) {
                    launch { serverWebSocket?.send(jsonResponse) }
                    client.events.first { it is WsEvent.RpcResult }
                }
            }

        assertTrue(receivedEvent is WsEvent.RpcResult)
        assertEquals("1", (receivedEvent as WsEvent.RpcResult).id)
    }

    @Test
    fun testBackgroundWithoutPendingWorkDisconnects() {
        mockWebServer.enqueue(MockResponse().withClosingWebSocketUpgrade(object : WebSocketListener() {}))
        client.connect()
        runBlocking { withTimeout(5000) { client.connectionStatus.first { it == ConnectionStatus.CONNECTED } } }

        client.setAppForeground(false)

        assertFalse(client.isConnected)
        assertEquals(ConnectionStatus.DISCONNECTED, client.connectionStatus.value)
    }

    @Test
    fun testExternalActivityLeaseKeepsIdleBackgroundSocketUntilReleased() {
        mockWebServer.enqueue(MockResponse().withClosingWebSocketUpgrade(object : WebSocketListener() {}))
        client.connect()
        runBlocking { withTimeout(5000) { client.connectionStatus.first { it == ConnectionStatus.CONNECTED } } }

        client.acquireExternalActivityConnectionLease()
        client.setAppForeground(false)

        assertTrue(client.isConnected)

        client.releaseExternalActivityConnectionLease()

        assertFalse(client.isConnected)
        assertEquals(ConnectionStatus.DISCONNECTED, client.connectionStatus.value)
    }

    @Test
    fun testBackgroundConnectionLeaseKeepsIdleBackgroundSocketUntilReleased() {
        mockWebServer.enqueue(MockResponse().withClosingWebSocketUpgrade(object : WebSocketListener() {}))
        client.connect()
        runBlocking { withTimeout(5000) { client.connectionStatus.first { it == ConnectionStatus.CONNECTED } } }

        client.acquireBackgroundConnectionLease()
        client.setAppForeground(false)

        assertTrue(client.isConnected)

        client.releaseBackgroundConnectionLease()

        assertFalse(client.isConnected)
        assertEquals(ConnectionStatus.DISCONNECTED, client.connectionStatus.value)
    }

    @Test
    fun testBackgroundWithPendingReplyStaysConnected() {
        mockWebServer.enqueue(MockResponse().withClosingWebSocketUpgrade(object : WebSocketListener() {}))
        client.connect()
        runBlocking { withTimeout(5000) { client.connectionStatus.first { it == ConnectionStatus.CONNECTED } } }
        client.sendMessage("session-1", "hello")

        client.setAppForeground(false)

        assertTrue(client.isConnected)
    }

    @Test
    fun testRejectedPromptDisconnectsIdleBackgroundSocket() {
        lateinit var serverSocket: WebSocket
        val connectedLatch = CountDownLatch(1)
        mockWebServer.enqueue(
            MockResponse().withClosingWebSocketUpgrade(
                object : WebSocketListener() {
                    override fun onOpen(
                        webSocket: WebSocket,
                        response: Response,
                    ) {
                        serverSocket = webSocket
                        connectedLatch.countDown()
                    }
                },
            ),
        )
        client.connect()
        assertTrue(connectedLatch.await(5, TimeUnit.SECONDS))
        val requestId = client.sendMessage("deleted-session", "hello")
        client.setAppForeground(false)

        assertTrue(client.pendingReply)
        serverSocket.send(
            """{"jsonrpc":"2.0","id":"$requestId","error":{"code":4001,"message":"Session not found"}}""",
        )

        runBlocking {
            withTimeout(5000) {
                client.connectionStatus.first { it == ConnectionStatus.DISCONNECTED }
            }
        }
        assertFalse(client.pendingReply)
        assertFalse(client.isConnected)
    }

    @Test
    fun testBackgroundQueuedSendDisconnectsAfterFlush() {
        val messageLatch = CountDownLatch(1)
        mockWebServer.enqueue(
            MockResponse().withClosingWebSocketUpgrade(
                object : WebSocketListener() {
                    override fun onMessage(
                        webSocket: WebSocket,
                        text: String,
                    ) {
                        messageLatch.countDown()
                    }
                },
            ),
        )
        client.setAppForeground(false)

        client.send(WsMethods.SESSION_REDIRECT)

        assertTrue(messageLatch.await(5, TimeUnit.SECONDS))
        runBlocking {
            withTimeout(5000) {
                client.connectionStatus.first { it == ConnectionStatus.DISCONNECTED }
            }
        }
        assertFalse(client.isConnected)
    }

    @Test
    fun testMessageCompleteDisconnectsIdleBackgroundSocket() {
        lateinit var serverSocket: WebSocket
        val connectedLatch = CountDownLatch(1)
        mockWebServer.enqueue(
            MockResponse().withClosingWebSocketUpgrade(
                object : WebSocketListener() {
                    override fun onOpen(
                        webSocket: WebSocket,
                        response: Response,
                    ) {
                        serverSocket = webSocket
                        connectedLatch.countDown()
                    }
                },
            ),
        )
        client.connect()
        assertTrue(connectedLatch.await(5, TimeUnit.SECONDS))
        ActiveSessionHolder.set("runtime-session", "stored-session")
        client.sendMessage("runtime-session", "hello")
        client.setAppForeground(false)

        val completeEvent =
            """
            {"jsonrpc":"2.0","method":"event","params":{"type":"message.complete",
            "payload":{"text":"done","session_id":"runtime-session"}}}
            """.trimIndent()
        val receivedEvent =
            runBlocking {
                withTimeout(5000) {
                    launch { serverSocket.send(completeEvent) }
                    client.events.first { it is WsEvent.MessageComplete } as WsEvent.MessageComplete
                }
            }

        runBlocking {
            withTimeout(5000) {
                client.connectionStatus.first { it == ConnectionStatus.DISCONNECTED }
            }
        }
        assertFalse(client.isConnected)
        assertEquals("stored-session", receivedEvent.storedSessionId)
    }

    @Test
    fun testDisconnect() {
        val serverLatch = CountDownLatch(1)
        val closedLatch = CountDownLatch(1)

        mockWebServer.enqueue(
            MockResponse().withClosingWebSocketUpgrade(
                object : WebSocketListener() {
                    override fun onOpen(
                        webSocket: WebSocket,
                        response: okhttp3.Response,
                    ) {
                        serverLatch.countDown()
                    }

                    override fun onClosing(
                        webSocket: WebSocket,
                        code: Int,
                        reason: String,
                    ) {
                        closedLatch.countDown()
                    }
                },
            ),
        )

        client.connect()
        runBlocking { withTimeout(5000) { client.connectionStatus.first { it == ConnectionStatus.CONNECTED } } }
        assertTrue(serverLatch.await(5, TimeUnit.SECONDS))

        client.disconnect(clearPendingMessages = true)
        assertFalse(client.isConnected)
        assertEquals(ConnectionStatus.DISCONNECTED, client.connectionStatus.value)

        // Verify server received close frame
        assertTrue(closedLatch.await(5, TimeUnit.SECONDS))
    }

    @Test
    fun testSendMessage() {
        var serverWebSocket: WebSocket? = null
        val serverLatch = CountDownLatch(1)
        val messageLatch = CountDownLatch(1)
        var receivedMessage: String? = null

        mockWebServer.enqueue(
            MockResponse().withClosingWebSocketUpgrade(
                object : WebSocketListener() {
                    override fun onOpen(
                        webSocket: WebSocket,
                        response: okhttp3.Response,
                    ) {
                        serverWebSocket = webSocket
                        serverLatch.countDown()
                    }

                    override fun onMessage(
                        webSocket: WebSocket,
                        text: String,
                    ) {
                        receivedMessage = text
                        messageLatch.countDown()
                    }
                },
            ),
        )

        client.connect()
        runBlocking { withTimeout(5000) { client.connectionStatus.first { it == ConnectionStatus.CONNECTED } } }
        assertTrue("Server failed to accept connection", serverLatch.await(5, TimeUnit.SECONDS))

        // Use the convenience method
        client.sendMessage("test_session_id", "Hello Hermes!")

        // Verify message received by server
        assertTrue("Message not received", messageLatch.await(5, TimeUnit.SECONDS))
        assertNotNull(receivedMessage)
        val msg = receivedMessage ?: ""
        assertTrue(msg.contains(WsMethods.PROMPT_SUBMIT))
        assertTrue(msg.contains("test_session_id"))
        assertTrue(msg.contains("Hello Hermes!"))
    }

    @Test
    fun testAutoReconnect() {
        every { AuthManager.isAutoReconnect() } returns true
        // Deterministic reconnect: zero backoff removes the real-time race
        // that flaked this test on loaded CI runners (1s backoff + fixed
        // 5-6s latch windows routinely overshoot under parallel load).
        client.transport.setReconnectBackoffForTest(0L)
        // The reconnect path refreshes the WS token over the network before
        // opening the socket. Stubbed in setUp() so no real HTTP call sits inside the
        // test's timing window (CI network latency was the dominant flake).

        var serverSocket1: WebSocket? = null
        var serverSocket2: WebSocket? = null

        val connect1Latch = CountDownLatch(1)
        val connect2Latch = CountDownLatch(1)

        mockWebServer.enqueue(
            MockResponse().withClosingWebSocketUpgrade(
                object : WebSocketListener() {
                    override fun onOpen(
                        webSocket: WebSocket,
                        response: okhttp3.Response,
                    ) {
                        serverSocket1 = webSocket
                        connect1Latch.countDown()
                    }
                },
            ),
        )

        mockWebServer.enqueue(
            MockResponse().withClosingWebSocketUpgrade(
                object : WebSocketListener() {
                    override fun onOpen(
                        webSocket: WebSocket,
                        response: okhttp3.Response,
                    ) {
                        serverSocket2 = webSocket
                        connect2Latch.countDown()
                    }
                },
            ),
        )

        client.connect()

        assertTrue("Failed initial connection", connect1Latch.await(15, TimeUnit.SECONDS))
        runBlocking {
            withTimeout(15_000) { client.connectionStatus.first { it == ConnectionStatus.CONNECTED } }
        }
        assertEquals(ConnectionStatus.CONNECTED, client.connectionStatus.value)

        // Force server to close socket 1 to trigger reconnect
        serverSocket1?.close(1001, "Server shutting down")

        // Wait for the reconnect to trigger. With the test backoff forced to
        // 0ms the RECONNECTING state is transient and can be emitted + consumed
        // before this collector attaches, so we don't gate on the exact
        // intermediate state — we require it to have progressed (RECONNECTING
        // or later). The definitive proof is the second socket opening below.
        val statusNow = client.connectionStatus.value
        assertTrue(
            "Expected reconnect to trigger (RECONNECTING or later), was $statusNow",
            statusNow == ConnectionStatus.RECONNECTING ||
                statusNow == ConnectionStatus.CONNECTING ||
                statusNow == ConnectionStatus.CONNECTED,
        )

        // The client should now attempt to reconnect after the (0ms) backoff.
        // Wait for the second connection to hit the server. Generous ceiling:
        // loaded CI runners routinely stretch short wall-clock windows.
        try {
            assertTrue("Failed to reconnect", connect2Latch.await(30, TimeUnit.SECONDS))
            runBlocking {
                withTimeout(15_000) { client.connectionStatus.first { it == ConnectionStatus.CONNECTED } }
            }
            assertEquals(ConnectionStatus.CONNECTED, client.connectionStatus.value)
        } finally {
            // Restore production backoff so later tests see the default, even
            // if an assertion above threw.
            client.transport.setReconnectBackoffForTest(1_000L)
        }
    }

    // ── TEST-10: WS reconnect state recovery ────────────────────────────

    @Test
    fun testBackoffResetsOnSuccessfulConnect() {
        every { AuthManager.isAutoReconnect() } returns true
        // Pin the initial backoff so this test's reset assertion is
        // deterministic regardless of what earlier tests configured.
        client.transport.setReconnectBackoffForTest(1_000L)

        val serverLatch = CountDownLatch(1)
        mockWebServer.enqueue(
            MockResponse().withClosingWebSocketUpgrade(
                object : WebSocketListener() {
                    override fun onOpen(
                        ws: WebSocket,
                        response: okhttp3.Response,
                    ) {
                        serverLatch.countDown()
                    }
                },
            ),
        )

        client.connect()
        runBlocking { withTimeout(5000) { client.connectionStatus.first { it == ConnectionStatus.CONNECTED } } }

        // After connect, backoff should be back to initial
        assertEquals(
            "Backoff should reset to initial after successful connect",
            1000L,
            client.transport.currentBackoffForTest,
        )
    }

    @Test
    fun testIntentionalClosePreventsReconnect() {
        every { AuthManager.isAutoReconnect() } returns true

        val serverLatch = CountDownLatch(1)
        mockWebServer.enqueue(
            MockResponse().withClosingWebSocketUpgrade(
                object : WebSocketListener() {
                    override fun onOpen(
                        ws: WebSocket,
                        response: okhttp3.Response,
                    ) {
                        serverLatch.countDown()
                    }
                },
            ),
        )

        client.connect()
        runBlocking { withTimeout(5000) { client.connectionStatus.first { it == ConnectionStatus.CONNECTED } } }

        // Disconnect — this sets intentionalClose = true and cancels reconnect
        client.disconnect(clearPendingMessages = true)
        var replacementOpens = 0
        client.reconnectForNetworkChange(false)
        client.reconnectForNetworkChange(true) { replacementOpens++ }

        assertFalse(client.isConnected)
        assertEquals(ConnectionStatus.DISCONNECTED, client.connectionStatus.value)
        assertEquals(0, replacementOpens)
    }

    @Test
    fun testDoubleConnect_ignoresSecondCallWhenConnected() {
        val serverLatch = CountDownLatch(1)
        mockWebServer.enqueue(
            MockResponse().withClosingWebSocketUpgrade(
                object : WebSocketListener() {
                    override fun onOpen(
                        ws: WebSocket,
                        response: okhttp3.Response,
                    ) {
                        serverLatch.countDown()
                    }
                },
            ),
        )

        client.connect()
        runBlocking { withTimeout(5000) { client.connectionStatus.first { it == ConnectionStatus.CONNECTED } } }
        assertTrue(client.isConnected)

        // Second connect call should be a no-op
        client.connect()
        assertTrue(client.isConnected)
        assertEquals(ConnectionStatus.CONNECTED, client.connectionStatus.value)
    }

    @Test
    fun testStatusTransitionOnConnect() {
        // CONNECTING lasts only milliseconds against a local server, so polling for it raced the
        // handshake and failed now and then. The server holds the 101 upgrade until the test has
        // seen CONNECTING.
        val upgradeGate = CountDownLatch(1)
        mockWebServer.dispatcher =
            object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    upgradeGate.await(5, TimeUnit.SECONDS)
                    return MockResponse().withClosingWebSocketUpgrade(object : WebSocketListener() {})
                }
            }

        assertEquals(ConnectionStatus.DISCONNECTED, client.connectionStatus.value)

        client.connect()

        try {
            // After connect(), status stays CONNECTING until the server answers the upgrade
            var status: ConnectionStatus
            val deadline = System.currentTimeMillis() + 2000
            do {
                status = client.connectionStatus.value
                if (status == ConnectionStatus.CONNECTING) break
                Thread.sleep(10)
            } while (System.currentTimeMillis() < deadline)
            assertEquals(ConnectionStatus.CONNECTING, status)
        } finally {
            upgradeGate.countDown()
        }

        // Wait for actual connection
        runBlocking { withTimeout(5000) { client.connectionStatus.first { it == ConnectionStatus.CONNECTED } } }
        assertEquals(ConnectionStatus.CONNECTED, client.connectionStatus.value)
    }

    @Test
    fun testDisconnectWhileReconnecting_transitionsToDisconnected() {
        every { AuthManager.isAutoReconnect() } returns true

        val connectLatch = CountDownLatch(1)
        mockWebServer.enqueue(
            MockResponse().withClosingWebSocketUpgrade(
                object : WebSocketListener() {
                    override fun onOpen(
                        ws: WebSocket,
                        response: okhttp3.Response,
                    ) {
                        connectLatch.countDown()
                    }
                },
            ),
        )

        // Enqueue a second response for reconnect attempt
        mockWebServer.enqueue(
            MockResponse().withClosingWebSocketUpgrade(
                object : WebSocketListener() {
                    override fun onOpen(
                        ws: WebSocket,
                        response: okhttp3.Response,
                    ) {
                        // No-op — should be cancelled
                    }
                },
            ),
        )

        client.connect()
        assertTrue(connectLatch.await(5, TimeUnit.SECONDS))
        runBlocking { withTimeout(5000) { client.connectionStatus.first { it == ConnectionStatus.CONNECTED } } }

        // Disconnect (sets intentionalClose) — after this, reconnect should be prevented
        client.disconnect(clearPendingMessages = true)
        assertEquals(ConnectionStatus.DISCONNECTED, client.connectionStatus.value)
        assertFalse(client.isConnected)
    }

    // ── Issue #635: gated-mode WS ticket fetch must not be blocked by a
    // missing bare-name session cookie (HTTPS deployments prefix it with
    // __Host- / __Secure-). ────────────────────────────────────────────────

    @Test
    fun testGatedMode_attemptsTicketFetchWithoutBareCookie() {
        // Force gated mode (ws auth via ticket, not loopback token).
        every { AuthManager.serverStore } returns
            mockk<io.wutz.apollo.data.config.ServerStore>().also {
                every { it.getLatestState() } returns
                    io.wutz.apollo.data.config
                        .ServerStoreState(wsAuthParam = "ticket")
            }
        // No bare-name session cookie present (the prefixed one is server-side).
        every { AuthManager.getSessionCookie() } returns null
        // setToken is exercised by the ticket refresh; stub it (AuthManager is
        // a mocked object, so unstubbed calls throw).
        every { AuthManager.setToken(any()) } returns Unit

        // Separate server for the ticket endpoint so its queue can't interleave
        // with the WebSocket upgrade on the main mockWebServer.
        val ticketServer = MockWebServer()
        ticketServer.start()
        every { AuthManager.endpointForBuild() } returns
            ServerEndpoint.parse(
                ticketServer.url("/").toString(),
                CleartextPolicy.ALLOW_WITH_WARNING,
            )
        ticketServer.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"ticket":"refreshed-ticket"}"""),
        )

        val connectLatch = CountDownLatch(1)
        mockWebServer.enqueue(
            MockResponse().withClosingWebSocketUpgrade(
                object : WebSocketListener() {
                    override fun onOpen(
                        ws: WebSocket,
                        response: okhttp3.Response,
                    ) {
                        connectLatch.countDown()
                    }
                },
            ),
        )

        client.connect()

        // Before the fix, a null bare cookie short-circuited to AUTH_EXPIRED and
        // the ticket endpoint was NEVER called. After the fix it is attempted,
        // so the connection reaches CONNECTED.
        assertTrue(
            "Gated WS ticket fetch should be attempted even without a bare cookie",
            connectLatch.await(5, TimeUnit.SECONDS),
        )
        // The server-side onOpen latch fires a hair before the client receives
        // the 101 handshake and WsListenerImpl sets CONNECTED — await the real
        // status transition (as every other connect test does) instead of a
        // racy read that can observe CONNECTING.
        runBlocking {
            withTimeout(5000) {
                client.connectionStatus.first { it == ConnectionStatus.CONNECTED }
            }
        }
        assertEquals(ConnectionStatus.CONNECTED, client.connectionStatus.value)

        ticketServer.shutdown()
    }

    @Test
    fun testGatedMode_permanentTicketFailureStopsRetrying() {
        every { AuthManager.isAutoReconnect() } returns true
        every { AuthManager.serverStore } returns
            mockk<io.wutz.apollo.data.config.ServerStore>().also {
                every { it.getLatestState() } returns
                    io.wutz.apollo.data.config
                        .ServerStoreState(wsAuthParam = "ticket")
            }

        val ticketServer = MockWebServer()
        ticketServer.start()
        ticketServer.enqueue(MockResponse().setResponseCode(400))
        every { AuthManager.endpointForBuild() } returns
            ServerEndpoint.parse(
                ticketServer.url("/").toString(),
                CleartextPolicy.ALLOW_WITH_WARNING,
            )

        client.connect()

        runBlocking {
            withTimeout(5000) {
                client.connectionStatus.first { it == ConnectionStatus.DISCONNECTED }
            }
        }
        assertEquals(ConnectionStatus.DISCONNECTED, client.connectionStatus.value)
        ticketServer.shutdown()
    }

    @Test
    fun testGatedMode_transientTicketFailureKeepsReconnectFlow() {
        every { AuthManager.isAutoReconnect() } returns true
        every { AuthManager.serverStore } returns
            mockk<io.wutz.apollo.data.config.ServerStore>().also {
                every { it.getLatestState() } returns
                    io.wutz.apollo.data.config
                        .ServerStoreState(wsAuthParam = "ticket")
            }

        val unavailableTicketServer = MockWebServer()
        unavailableTicketServer.start()
        val unavailableEndpoint = unavailableTicketServer.url("/").toString()
        unavailableTicketServer.shutdown()
        every { AuthManager.endpointForBuild() } returns
            ServerEndpoint.parse(
                unavailableEndpoint,
                CleartextPolicy.ALLOW_WITH_WARNING,
            )

        client.connect()

        runBlocking {
            withTimeout(5000) {
                client.connectionStatus.first { it == ConnectionStatus.RECONNECTING }
            }
        }
        assertEquals(ConnectionStatus.RECONNECTING, client.connectionStatus.value)
    }

    @Test
    fun testGatedMode_parsesEscapedTicketFromRealJsonShape() {
        every { AuthManager.isAutoReconnect() } returns true
        every { AuthManager.serverStore } returns
            mockk<io.wutz.apollo.data.config.ServerStore>().also {
                every { it.getLatestState() } returns
                    io.wutz.apollo.data.config
                        .ServerStoreState(wsAuthParam = "ticket")
            }
        every { AuthManager.setToken(any()) } returns Unit

        val ticketServer = MockWebServer()
        ticketServer.start()
        // Real backend shape with an ESCAPED QUOTE inside the ticket value.
        // Built from char vals so nobody has to count backslashes again:
        //   wire body == {"ticket":"a<backslash><dquote>y","ttl_seconds":30}
        // The old regex ([^"]+) stops at the inner dquote and extracts "a<bs>",
        // which never equals the real ticket — only the JSON parser survives.
        val bs = 92.toChar() // backslash
        val dq = 34.toChar() // dquote
        val wireTicket = "a" + bs + dq + "y"

        fun jsonEscape(s: String): String = s.replace("$bs", "$bs$bs").replace("$dq", "$bs$dq")
        val wireBody = """{"ticket":"${jsonEscape(wireTicket)}","ttl_seconds":30}"""
        ticketServer.enqueue(MockResponse().setResponseCode(200).setBody(wireBody))
        every { AuthManager.endpointForBuild() } returns
            ServerEndpoint.parse(
                ticketServer.url("/").toString(),
                CleartextPolicy.ALLOW_WITH_WARNING,
            )

        client.connect()

        io.mockk.verify(timeout = 5000) { AuthManager.setToken(wireTicket) }
        ticketServer.shutdown()
    }

    @Test
    fun testStaleSocketIsCancelledByWatchdog() {
        var serverWebSocket: WebSocket? = null
        val serverLatch = CountDownLatch(1)
        mockWebServer.enqueue(
            MockResponse().withClosingWebSocketUpgrade(
                object : WebSocketListener() {
                    override fun onOpen(
                        webSocket: WebSocket,
                        response: okhttp3.Response,
                    ) {
                        serverWebSocket = webSocket
                        serverLatch.countDown()
                    }

                    override fun onMessage(
                        webSocket: WebSocket,
                        text: String,
                    ) {
                        // Any inbound frame refreshes liveness — send nothing,
                        // simulating a dead NAT'd link where only client pings flow.
                    }
                },
            ),
        )

        client.connect()
        runBlocking {
            withTimeout(5000) {
                client.connectionStatus.first { it == ConnectionStatus.CONNECTED }
            }
        }
        assertTrue(serverLatch.await(5, TimeUnit.SECONDS))
        assertTrue(client.isConnected)

        // Backdate liveness past the staleness threshold, then force one
        // synchronous watchdog pass. Deterministic — no real-time waiting.
        client.connectionHealth.forceHealthCheckForTest(staleMillis = 200_000L)

        // Cancel fires onFailure on an OkHttp thread; with auto-reconnect off
        // (setUp default) the terminal state settles at DISCONNECTED.
        runBlocking {
            withTimeout(5_000) { client.connectionStatus.first { it != ConnectionStatus.CONNECTED } }
        }
        assertFalse("Stale socket was not cancelled", client.isConnected)
        assertTrue(
            "Status stuck at CONNECTED after stale cancel",
            client.connectionStatus.value != ConnectionStatus.CONNECTED,
        )
    }

    @Test
    fun testSequenceNumberDeduplication() {
        var serverWebSocket: WebSocket? = null
        val serverLatch = CountDownLatch(1)
        mockWebServer.enqueue(
            MockResponse().withClosingWebSocketUpgrade(
                object : WebSocketListener() {
                    override fun onOpen(
                        webSocket: WebSocket,
                        response: okhttp3.Response,
                    ) {
                        serverWebSocket = webSocket
                        serverLatch.countDown()
                    }
                },
            ),
        )

        client.connect()
        runBlocking {
            withTimeout(5000) {
                client.connectionStatus.first { it == ConnectionStatus.CONNECTED }
            }
        }
        assertTrue(serverLatch.await(5, TimeUnit.SECONDS))
        val ws = serverWebSocket
        assertNotNull(ws)

        val receivedTokens = Collections.synchronizedList(mutableListOf<String>())
        val tokenALatch = CountDownLatch(1)
        val tokenBLatch = CountDownLatch(1)
        val collectorJob =
            // Subscribe before sending A: this SharedFlow does not replay missed tokens (#1163).
            kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch(
                start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED,
            ) {
                client.events.collect { event ->
                    if (event is WsEvent.MessageToken) {
                        receivedTokens.add(event.token)
                        when (event.token) {
                            "A" -> tokenALatch.countDown()
                            "B" -> tokenBLatch.countDown()
                        }
                    }
                }
            }

        // Send seq 1
        ws!!.send(
            """{"method":"event","params":{"type":"message.token","session_id":"s1","seq":1,"payload":{"text":"A"}}}""",
        )
        assertTrue(tokenALatch.await(5, TimeUnit.SECONDS))
        assertEquals(1, client.replayTracker.getSeqWatermarks()["s1"])
        assertEquals(listOf("A"), receivedTokens)

        // Send duplicate seq 1 -> should be dropped. Frames are parsed and emitted in order, so once
        // B arrives the duplicate has been handled; the final list proves it was dropped.
        ws.send(
            """{"method":"event","params":{"type":"message.token","session_id":"s1","seq":1,""" +
                """"payload":{"text":"A-dup"}}}""",
        )

        // Send seq 2 -> should be accepted
        ws.send(
            """{"method":"event","params":{"type":"message.token","session_id":"s1","seq":2,"payload":{"text":"B"}}}""",
        )
        assertTrue(tokenBLatch.await(5, TimeUnit.SECONDS))
        assertEquals(2, client.replayTracker.getSeqWatermarks()["s1"])
        assertEquals(listOf("A", "B"), receivedTokens)

        collectorJob.cancel()
    }

    @Test
    fun testEpochChangeClearsWatermarks() {
        var serverWebSocket: WebSocket? = null
        val serverLatch = CountDownLatch(1)
        mockWebServer.enqueue(
            MockResponse().withClosingWebSocketUpgrade(
                object : WebSocketListener() {
                    override fun onOpen(
                        webSocket: WebSocket,
                        response: okhttp3.Response,
                    ) {
                        serverWebSocket = webSocket
                        serverLatch.countDown()
                    }
                },
            ),
        )

        client.connect()
        runBlocking {
            withTimeout(5000) {
                client.connectionStatus.first { it == ConnectionStatus.CONNECTED }
            }
        }
        assertTrue(serverLatch.await(5, TimeUnit.SECONDS))
        val ws = serverWebSocket
        assertNotNull(ws)

        // Initial gateway.ready with epoch-1
        ws!!.send(
            """{"method":"event","params":{"type":"gateway.ready","payload":{"replay_epoch":"epoch-1"}}}""",
        )
        // The first epoch never clears, so the watermark may be set before or after epoch-1 is handled.
        client.replayTracker.setSeqWatermark("s1", 10)
        assertEquals(10, client.replayTracker.getSeqWatermarks()["s1"])

        // Second gateway.ready with new epoch-2 -> backend restarted, watermarks cleared
        ws.send(
            """{"method":"event","params":{"type":"gateway.ready","payload":{"replay_epoch":"epoch-2"}}}""",
        )
        runBlocking {
            withTimeout(5_000) {
                while (client.replayTracker.getSeqWatermarks().isNotEmpty()) delay(10)
            }
        }
        assertTrue(client.replayTracker.getSeqWatermarks().isEmpty())
    }

    @Test
    fun testReplayOnReconnectFlow() {
        var serverWebSocket: WebSocket? = null
        val serverLatch = CountDownLatch(1)
        val requestLatch = CountDownLatch(1)
        var receivedMethod: String? = null
        var receivedRequest: JsonObject? = null
        val receivedTokens = Collections.synchronizedList(mutableListOf<String>())
        val subscribedLatch = CountDownLatch(1)
        val tokenLatch = CountDownLatch(1)
        val collectorJob =
            CoroutineScope(Dispatchers.IO).launch {
                client.events
                    .onSubscription { subscribedLatch.countDown() }
                    .collect { event ->
                        if (event is WsEvent.MessageToken) {
                            receivedTokens.add(event.token)
                            tokenLatch.countDown()
                        }
                    }
            }
        assertTrue("Event collector must subscribe", subscribedLatch.await(5, TimeUnit.SECONDS))

        mockWebServer.enqueue(
            MockResponse().withClosingWebSocketUpgrade(
                object : WebSocketListener() {
                    override fun onOpen(
                        webSocket: WebSocket,
                        response: okhttp3.Response,
                    ) {
                        serverWebSocket = webSocket
                        serverLatch.countDown()
                    }

                    override fun onMessage(
                        webSocket: WebSocket,
                        text: String,
                    ) {
                        if (text.contains(WsMethods.SESSION_EVENTS_SINCE)) {
                            receivedRequest = OkHttpProvider.json.parseToJsonElement(text) as JsonObject
                            receivedMethod = WsMethods.SESSION_EVENTS_SINCE
                            // Extract ID from JSON-RPC request
                            val id = Regex(""""id":"([^"]+)"""").find(text)?.groupValues?.get(1) ?: "1"
                            webSocket.send(
                                """{"jsonrpc":"2.0","id":"$id","result":{"epoch":"ep1","events":""" +
                                    """[{"type":"message.token","session_id":"s1","seq":6,""" +
                                    """"payload":{"text":"replayed"}}]}}""",
                            )
                            requestLatch.countDown()
                        }
                    }
                },
            ),
        )

        client.replayTracker.setSeqWatermark("s1", 5)
        client.connect()
        runBlocking {
            withTimeout(5000) {
                client.connectionStatus.first { it == ConnectionStatus.CONNECTED }
            }
        }
        assertTrue(serverLatch.await(5, TimeUnit.SECONDS))
        assertTrue(requestLatch.await(5, TimeUnit.SECONDS))
        assertEquals(WsMethods.SESSION_EVENTS_SINCE, receivedMethod)
        val request = requireNotNull(receivedRequest)
        assertEquals(WsMethods.SESSION_EVENTS_SINCE, request["method"]?.jsonPrimitive?.content)
        val params = requireNotNull(request["params"] as? JsonObject)
        assertEquals("s1", params["session_id"]?.jsonPrimitive?.content)
        assertEquals("5", params["last_seen"]?.jsonPrimitive?.content)
        assertFalse(params.containsKey("since_seq"))

        assertTrue("Replayed token was not emitted", tokenLatch.await(5, TimeUnit.SECONDS))
        assertEquals(6, client.replayTracker.getSeqWatermarks()["s1"])
        assertEquals(listOf("replayed"), receivedTokens)
        collectorJob.cancel()
    }

    @Test
    fun testStreamingDedupPreservesSessionFallbackAndNumericSequenceSemantics() {
        // Issue #1163: exercise the real listener, including the early duplicate return.
        val socket = mockk<WebSocket>(relaxed = true)
        client.transport.intentionalCloseForTest.set(false)
        val listener = client.transport.createListenerForTest(client.transport.connectionGenerationForTest.get())
        // Directly install the transport listener so onMessage runs even
        // though this test never performed a real OkHttp connect.
        client.transport.webSocketForTest = socket
        mockkObject(EventParser)

        val seqValues = listOf("6", "6.9", "4294967302", "\"6\"", "null", "true", "{}", "[]")
        for ((index, seq) in seqValues.withIndex()) {
            val sid = "stream-$index"
            client.replayTracker.setSeqWatermark(sid, 5)
            val text =
                """{"method":"event","params":{"type":"message.token","session_id":false,"seq":$seq,""" +
                    """"payload":{"session_id":"$sid","text":"chunk"}}}"""
            listener.onMessage(socket, text)
            listener.onMessage(socket, text)
            val numeric = index < 3
            assertEquals(if (numeric) 6 else 5, client.replayTracker.getSeqWatermarks()[sid])
            verify(exactly = if (numeric) 1 else 2) { EventParser.parse(any(), text) }
        }
    }

    @Test
    fun testTerminalCloseCode4403SetsAuthExpired() {
        val socket = mockk<WebSocket>(relaxed = true)
        client.transport.intentionalCloseForTest.set(false)
        client.transport.connectionGenerationForTest.set(1)

        val listener = client.transport.createListenerForTest(1)

        listener.onClosing(socket, 4403, "forbidden origin")
        assertEquals(ConnectionStatus.AUTH_EXPIRED, client.connectionStatus.value)
    }

    @Test
    fun testReplayTruncatedEmitsTranscriptResyncRequired() {
        var serverWebSocket: WebSocket? = null
        val serverLatch = CountDownLatch(1)
        val requestLatch = CountDownLatch(1)
        var receivedMethod: String? = null
        val receivedEvents = Collections.synchronizedList(mutableListOf<WsEvent>())
        val subscribedLatch = CountDownLatch(1)
        val resyncLatch = CountDownLatch(1)

        val collectJob =
            CoroutineScope(Dispatchers.IO).launch {
                client.events
                    .onSubscription { subscribedLatch.countDown() }
                    .collect {
                        receivedEvents.add(it)
                        if (it is WsEvent.TranscriptResyncRequired) resyncLatch.countDown()
                    }
            }
        assertTrue("Event collector must subscribe", subscribedLatch.await(5, TimeUnit.SECONDS))

        mockWebServer.enqueue(
            MockResponse().withClosingWebSocketUpgrade(
                object : WebSocketListener() {
                    override fun onOpen(
                        webSocket: WebSocket,
                        response: okhttp3.Response,
                    ) {
                        serverWebSocket = webSocket
                        serverLatch.countDown()
                    }

                    override fun onMessage(
                        webSocket: WebSocket,
                        text: String,
                    ) {
                        if (text.contains(WsMethods.SESSION_EVENTS_SINCE)) {
                            receivedMethod = WsMethods.SESSION_EVENTS_SINCE
                            val id = Regex(""""id":"([^"]+)"""").find(text)?.groupValues?.get(1) ?: "1"
                            webSocket.send(
                                """{"jsonrpc":"2.0","id":"$id","result":""" +
                                    """{"epoch":"ep1","truncated":true,"latest_seq":100,"events":[]}}""",
                            )
                            requestLatch.countDown()
                        }
                    }
                },
            ),
        )

        client.replayTracker.setSeqWatermark("s1", 5)
        client.connect()
        runBlocking {
            withTimeout(5000) {
                client.connectionStatus.first { it == ConnectionStatus.CONNECTED }
            }
        }
        assertTrue(serverLatch.await(5, TimeUnit.SECONDS))
        assertTrue(requestLatch.await(5, TimeUnit.SECONDS))
        assertEquals(WsMethods.SESSION_EVENTS_SINCE, receivedMethod)

        assertTrue("Resync event was not emitted", resyncLatch.await(5, TimeUnit.SECONDS))
        assertEquals(100, client.replayTracker.getSeqWatermarks()["s1"])
        val resyncEvent = receivedEvents.filterIsInstance<WsEvent.TranscriptResyncRequired>().firstOrNull()
        assertNotNull(resyncEvent)
        assertEquals("s1", resyncEvent?.sessionId)
        collectJob.cancel()
    }

    @Test
    fun testPingMethodConstant() {
        assertEquals("ping", WsMethods.PING)
        assertEquals("gateway.ping", WsMethods.GATEWAY_PING)
    }

    @Test
    fun testPingMeasuresLatencyAndUpdatesTimestamp() {
        var serverWebSocket: WebSocket? = null
        val serverLatch = CountDownLatch(1)
        val pingLatch = CountDownLatch(1)
        var pingReceived = false

        mockWebServer.enqueue(
            MockResponse().withClosingWebSocketUpgrade(
                object : WebSocketListener() {
                    override fun onOpen(
                        webSocket: WebSocket,
                        response: okhttp3.Response,
                    ) {
                        serverWebSocket = webSocket
                        serverLatch.countDown()
                    }

                    override fun onMessage(
                        webSocket: WebSocket,
                        text: String,
                    ) {
                        if (text.contains(""""method":"ping"""") || text.contains(""""method":"gateway.ping"""")) {
                            pingReceived = true
                            val id = Regex(""""id":"([^"]+)"""").find(text)?.groupValues?.get(1) ?: "1"
                            webSocket.send(
                                """{"jsonrpc":"2.0","id":"$id","result":{"pong":true,"timestamp":1700000000.0}}""",
                            )
                            pingLatch.countDown()
                        }
                    }
                },
            ),
        )

        client.connect()
        runBlocking {
            withTimeout(5000) {
                client.connectionStatus.first { it == ConnectionStatus.CONNECTED }
            }
        }
        assertTrue(serverLatch.await(5, TimeUnit.SECONDS))

        val latency =
            runBlocking {
                client.ping(timeoutMs = 5000)
            }

        assertTrue(pingLatch.await(5, TimeUnit.SECONDS))
        assertTrue(pingReceived)
        assertTrue(latency >= 0)
        assertNotNull(client.lastLatencyMs.value)
        assertEquals(latency, client.lastLatencyMs.value)
        assertTrue(client.lastPongTimestamp > 0)
    }

    @Test
    fun testProbeLivenessOnTransportChangeCancelsSocketWhenPingFails() {
        client.transport.connectedForTest.set(true)

        val failureLatch = CountDownLatch(1)
        client.connectionHealth.probeLivenessOnTransportChange(
            timeoutMs = 50L,
            onFailureAction = {
                failureLatch.countDown()
            },
        )

        assertTrue("Expected failure action to be invoked on failed ping", failureLatch.await(3, TimeUnit.SECONDS))
    }

    @Test
    fun testProbeLivenessOnTransportChangeSkipsWhenDisconnected() {
        client.transport.connectedForTest.set(false)

        var failureInvoked = false
        client.connectionHealth.probeLivenessOnTransportChange(
            onFailureAction = {
                failureInvoked = true
            },
        )

        // A disconnected client returns before launching a probe, so there is nothing to wait for.
        assertFalse(failureInvoked)
    }

    @Test
    fun testProbeLivenessOnTransportChangeSucceedsWhenServerAnswers() {
        val serverLatch = CountDownLatch(1)

        mockWebServer.enqueue(
            MockResponse().withClosingWebSocketUpgrade(
                object : WebSocketListener() {
                    override fun onOpen(
                        webSocket: WebSocket,
                        response: okhttp3.Response,
                    ) {
                        serverLatch.countDown()
                    }

                    override fun onMessage(
                        webSocket: WebSocket,
                        text: String,
                    ) {
                        if (text.contains(""""method":"gateway.ping"""") || text.contains(""""method":"ping"""")) {
                            val id = Regex(""""id":"([^"]+)"""").find(text)?.groupValues?.get(1) ?: "1"
                            webSocket.send(
                                """{"jsonrpc":"2.0","id":"$id","result":{"pong":true,"timestamp":1700000000.0}}""",
                            )
                        }
                    }
                },
            ),
        )

        client.connect()
        runBlocking {
            withTimeout(5000) {
                client.connectionStatus.first { it == ConnectionStatus.CONNECTED }
            }
        }
        assertTrue(serverLatch.await(5, TimeUnit.SECONDS))

        var failureInvoked = false
        client.connectionHealth.probeLivenessOnTransportChange(
            onFailureAction = {
                failureInvoked = true
            },
        )

        // A successful probe records its latency before it returns; a failed one never does.
        runBlocking { withTimeout(5_000) { client.lastLatencyMs.first { it != null } } }
        assertFalse("Expected socket to remain connected when ping succeeds", failureInvoked)
    }

    @Test
    fun testCompletionOfAChatThatIsNoLongerOpenCarriesItsStoredId() {
        ActiveSessionHolder.set("runtime-1", "stored-1")
        ActiveSessionHolder.set("runtime-2", "stored-2")
        val socket = mockk<WebSocket>(relaxed = true)
        client.transport.intentionalCloseForTest.set(false)
        client.transport.webSocketForTest = socket
        val listener = client.transport.createListenerForTest(client.transport.connectionGenerationForTest.get())

        val event =
            runBlocking {
                withTimeout(5_000) {
                    client.events
                        .onSubscription {
                            listener.onMessage(
                                socket,
                                """{"method":"event","params":{"type":"message.complete","session_id":"runtime-1",""" +
                                    """"payload":{"text":"done"}}}""",
                            )
                        }.first { it is WsEvent.MessageComplete } as WsEvent.MessageComplete
                }
            }
        assertEquals("stored-1", event.storedSessionId)
    }

    @Test
    fun testAnsweredPromptsAreReportedForServerRequestsAndLegacyResponses() {
        val socket = mockk<WebSocket>(relaxed = true)
        every { socket.send(any<String>()) } returns true
        client.transport.webSocketForTest = socket
        client.transport.connectedForTest.set(true)

        val answered =
            runBlocking {
                withTimeout(5_000) {
                    client.answeredPrompts
                        .onSubscription {
                            client.respondToServerRequest("server-1", JsonObject(emptyMap()))
                            client.send(WsMethods.SUDO_RESPOND, mapOf("session_id" to "s1", "request_id" to "legacy-1"))
                            client.send(WsMethods.APPROVAL_RESPOND, mapOf("session_id" to "s2"))
                        }.take(3)
                        .toList()
                }
            }
        assertEquals(listOf("server-1", "legacy-1", "s2"), answered)
    }
}
