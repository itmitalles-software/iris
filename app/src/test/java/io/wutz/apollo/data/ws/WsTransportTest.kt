package io.wutz.apollo.data.ws

import android.util.Log
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import io.mockk.verify
import io.wutz.apollo.data.remote.NetworkMonitor
import io.wutz.apollo.data.session.ActiveSessionHolder
import io.wutz.apollo.data.ws.contract.SessionEventsSinceResult
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Response
import okhttp3.WebSocket
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class WsTransportTest {
    private val testJson =
        Json {
            ignoreUnknownKeys = true
            encodeDefaults = false
        }

    private class Fixture(
        val scope: CoroutineScope,
        json: Json,
        nowMs: () -> Long = {
            if (scope is TestScope) {
                scope.testScheduler.currentTime
            } else {
                System.nanoTime() / 1_000_000L
            }
        },
    ) {
        val outboundLock = Any()
        val rawMessages = mutableListOf<String>()
        val replayEmittedEvents = mutableListOf<WsEvent>()
        val reconnectPolicy = ReconnectPolicy()
        val auth = FakeWsAuthSource()

        val rpcSentFrames = mutableListOf<String>()
        val rpcRemovedQueueIds = mutableListOf<String>()
        var rpcIdleChecks = 0

        var transportRef: WsTransport? = null

        val connectionHealth =
            ConnectionHealth(
                scope = scope,
                isConnected = { transportRef?.isConnected ?: false },
                pingRequest = { /* ping fake unit */ },
                cancelSocket = { transportRef?.cancelSocket() },
                pendingReply = { transportRef?.pendingReply ?: false },
                nowMs = nowMs,
            )

        val replayTracker =
            ReplayTracker(
                scope = scope,
                fetchEventsSince = { SessionEventsSinceResult() },
                emitEvent = { replayEmittedEvents.add(it) },
            )

        val rpcChannel =
            RpcChannel(
                scope = scope,
                json = json,
                sendRequest = { request, onSent ->
                    transportRef?.send(request, onSent) ?: request.id
                },
                sendFrame = { frame ->
                    rpcSentFrames.add(frame)
                    transportRef?.sendDirectFrame(frame) ?: false
                },
                removeQueuedMessage = { id ->
                    rpcRemovedQueueIds.add(id)
                    transportRef?.removeQueuedMessage(id) == true
                },
                onIdleCheck = {
                    rpcIdleChecks++
                    transportRef?.disconnectIfIdleInBackground()
                },
                outboundLock = outboundLock,
                onResult = { id -> transportRef?.onRpcResult(id) },
                onError = { id -> transportRef?.onRpcError(id) },
            )

        val transport =
            WsTransport(
                scope = scope,
                auth = auth,
                json = json,
                outboundLock = outboundLock,
                reconnectPolicy = reconnectPolicy,
                connectionHealth = connectionHealth,
                replayTracker = replayTracker,
                rpcChannel = rpcChannel,
                onRawMessage = { rawMessages.add(it) },
            ).also { transportRef = it }

        val socket = mockk<WebSocket>(relaxed = true)
        val busySessions = mutableSetOf<String>()
        val activeSessionKeys = mutableMapOf<String, String>()

        /** Installs an open socket whose gateway answers `session.active_list` with [busySessions]. */
        fun connected(busySessions: Set<String> = emptySet()): Fixture {
            this.busySessions += busySessions
            every { socket.send(any<String>()) } answers {
                val frame = Json.parseToJsonElement(firstArg<String>()).jsonObject
                if (frame["method"]?.jsonPrimitive?.content == WsMethods.SESSION_ACTIVE_LIST) {
                    val sessions =
                        this@Fixture.busySessions.map { id ->
                            buildMap<String, String> {
                                put("id", id)
                                put("status", "working")
                                activeSessionKeys[id]?.let { put("session_key", it) }
                            }
                        } +
                            activeSessionKeys
                                .filterKeys { it !in this@Fixture.busySessions }
                                .map { (id, stored) ->
                                    mapOf("id" to id, "session_key" to stored, "status" to "idle")
                                }
                    val id = frame.getValue("id").jsonPrimitive.content
                    rpcChannel.resolvePending(id, mapOf("sessions" to sessions), null)
                }
                true
            }
            transport.connectedForTest.set(true)
            transport.webSocketForTest = socket
            transport.setConnectionStatusForTest(ConnectionStatus.CONNECTED)
            return this
        }
    }

    @Before
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.d(any<String>(), any<String>()) } returns 0
        every { Log.i(any<String>(), any<String>()) } returns 0
        every { Log.w(any<String>(), any<String>()) } returns 0
        every { Log.w(any<String>(), any<String>(), any<Throwable>()) } returns 0
        every { Log.e(any<String>(), any<String>(), any()) } returns 0

        ActiveSessionHolder.clear()

        mockkObject(NetworkMonitor)
        every { NetworkMonitor.isConnected } returns MutableStateFlow(true)
    }

    @After
    fun tearDown() {
        ActiveSessionHolder.forgetAll()
        unmockkAll()
    }

    @Test
    fun sendAcceptCallbackRunsUnderOutboundLockAfterSocketAccept() =
        runTest {
            val fixture = Fixture(this, testJson)
            val socket = mockk<WebSocket>(relaxed = true)
            every { socket.send(any<String>()) } returns true

            fixture.transport.connectedForTest.set(true)
            fixture.transport.webSocketForTest = socket

            var callbackRan = false
            var callbackThreadHoldsLock = false
            val request = JsonRpcRequest(id = "req-1", method = "session.list")

            val id =
                fixture.transport.send(
                    request = request,
                    onSent = {
                        callbackRan = true
                        callbackThreadHoldsLock = Thread.holdsLock(fixture.outboundLock)
                    },
                )

            assertEquals("req-1", id)
            assertTrue(callbackRan)
            assertTrue(callbackThreadHoldsLock)
            verify(exactly = 1) { socket.send(any<String>()) }
            assertTrue(fixture.transport.messageQueueForTest.isEmpty())
        }

    @Test
    fun rejectedRetryableSendEnqueuesAndCancelDoesNotAutoRedialWhenAutoReconnectDisabled() =
        runTest {
            val fixture = Fixture(this, testJson)
            val socket = mockk<WebSocket>(relaxed = true)
            every { socket.send(any<String>()) } returns false
            every { socket.queueSize() } returns 0L

            fixture.transport.connectedForTest.set(true)
            fixture.transport.intentionalCloseForTest.set(false)
            fixture.transport.connectionGenerationForTest.set(1)
            fixture.transport.webSocketForTest = socket

            var onSentCalled = false
            var callbackThreadHoldsLock = false
            val request = JsonRpcRequest(id = "req-queued", method = "prompt.submit")

            fixture.transport.send(
                request = request,
                onSent = {
                    onSentCalled = true
                    callbackThreadHoldsLock = Thread.holdsLock(fixture.outboundLock)
                },
                queueIfDisconnected = true,
            )

            // When socket rejects, request is pushed back into retryable queue
            val queue = fixture.transport.messageQueueForTest
            assertEquals(1, queue.size)
            assertTrue(queue.peek()?.contains("req-queued") == true)
            assertTrue(onSentCalled)
            assertTrue(callbackThreadHoldsLock)
            assertFalse(fixture.transport.isConnected)
            assertEquals(ConnectionStatus.DISCONNECTED, fixture.transport.connectionStatus.value)
            assertNull(fixture.transport.reconnectJobForTest)
            verify(exactly = 1) { socket.cancel() }
        }

    @Test
    fun staleOnMessageIgnoredWhileCurrentGenerationFrameUpdatesHealthAndRawCallback() =
        runTest {
            val fixture =
                Fixture(
                    scope = this,
                    json = testJson,
                    nowMs = { testScheduler.currentTime },
                )
            val currentSocket = mockk<WebSocket>(relaxed = true)
            val staleSocket = mockk<WebSocket>(relaxed = true)

            fixture.transport.connectedForTest.set(true)
            fixture.transport.connectionGenerationForTest.set(2)
            fixture.transport.webSocketForTest = currentSocket

            val initialTimestamp = fixture.connectionHealth.lastPongTimestamp
            assertEquals(0L, initialTimestamp)

            val staleListener = fixture.transport.createListenerForTest(1)
            val currentListener = fixture.transport.createListenerForTest(2)

            advanceTimeBy(1_000L)
            // Message from stale listener/generation should be discarded
            staleListener.onMessage(staleSocket, "{\"jsonrpc\":\"2.0\",\"id\":\"old\"}")
            staleListener.onMessage(currentSocket, "{\"jsonrpc\":\"2.0\",\"id\":\"old-mismatched-gen\"}")
            assertTrue(fixture.rawMessages.isEmpty())
            assertEquals(0L, fixture.connectionHealth.lastPongTimestamp)

            advanceTimeBy(1_000L)
            // Message from current generation but mismatched socket should be discarded
            currentListener.onMessage(staleSocket, "{\"jsonrpc\":\"2.0\",\"id\":\"wrong-socket\"}")
            assertTrue(fixture.rawMessages.isEmpty())
            assertEquals(0L, fixture.connectionHealth.lastPongTimestamp)

            advanceTimeBy(1_000L)
            val expectedTimestamp = testScheduler.currentTime
            // Matching generation and matching active socket passes through and updates health
            currentListener.onMessage(currentSocket, "{\"jsonrpc\":\"2.0\",\"id\":\"valid\"}")
            assertEquals(listOf("{\"jsonrpc\":\"2.0\",\"id\":\"valid\"}"), fixture.rawMessages)
            assertEquals(expectedTimestamp, fixture.connectionHealth.lastPongTimestamp)
        }

    @Test
    fun staleOnOpenClosesSupersededWithoutChangingOwnershipOrFlushingQueue() =
        runTest {
            val fixture = Fixture(this, testJson)
            val staleSocket = mockk<WebSocket>(relaxed = true)
            val currentSocket = mockk<WebSocket>(relaxed = true)
            val response = mockk<Response>(relaxed = true)

            fixture.transport.intentionalCloseForTest.set(false)
            fixture.transport.connectionGenerationForTest.set(2)
            fixture.transport.webSocketForTest = currentSocket
            fixture.transport.messageQueueForTest.add("{\"jsonrpc\":\"2.0\",\"id\":\"queued-1\"}")

            val staleListener = fixture.transport.createListenerForTest(1)
            staleListener.onOpen(staleSocket, response)

            // Stale onOpen must close the stale socket with 1000 ("Superseded")
            verify(exactly = 1) { staleSocket.close(1000, "Superseded") }
            // Must not change active socket or flush the queue on stale socket
            verify(exactly = 0) { staleSocket.send(any<String>()) }
            assertEquals(currentSocket, fixture.transport.webSocketForTest)
            assertEquals(1, fixture.transport.messageQueueForTest.size)
        }

    @Test
    fun authClosingCodeSetsTerminalAuthExpiredAndDoesNotAutoRedial() =
        runTest {
            val fixture = Fixture(this, testJson)
            val socket = mockk<WebSocket>(relaxed = true)
            every { socket.send(any<String>()) } returns true

            fixture.transport.connectedForTest.set(true)
            fixture.transport.intentionalCloseForTest.set(false)
            fixture.transport.connectionGenerationForTest.set(1)
            fixture.transport.webSocketForTest = socket

            // Register a pending RPC call to verify it is NOT newly rejected
            val pendingDeferred = fixture.rpcChannel.request("custom.in_flight", emptyMap())
            assertFalse(pendingDeferred.isCompleted)

            val listener = fixture.transport.createListenerForTest(1)
            listener.onClosing(socket, 4401, "unauthorized")

            assertEquals(ConnectionStatus.AUTH_EXPIRED, fixture.transport.connectionStatus.value)
            assertTrue(fixture.transport.isConnected)
            assertNull(fixture.transport.reconnectJobForTest)
            assertFalse(pendingDeferred.isCompleted)

            listener.onClosed(socket, 4401, "unauthorized")

            assertFalse(fixture.transport.isConnected)
            assertEquals(ConnectionStatus.AUTH_EXPIRED, fixture.transport.connectionStatus.value)
            assertNull(fixture.transport.reconnectJobForTest)
            assertTrue(pendingDeferred.isCompleted)
            assertTrue(pendingDeferred.isCancelled || runCatching { pendingDeferred.getCompleted() }.isFailure)
        }

    @Test
    fun disconnectPreservesPendingCallsWhileClearFlagControlsQueueAndLeaseCleanup() =
        runTest {
            val fixture = Fixture(this, testJson)
            val socket = mockk<WebSocket>(relaxed = true)
            every { socket.send(any<String>()) } returns true

            fixture.transport.connectedForTest.set(true)
            fixture.transport.intentionalCloseForTest.set(false)
            fixture.transport.webSocketForTest = socket

            // Register actual pending RPC call over socket accepting send
            val pendingDeferred = fixture.rpcChannel.request("custom.in_flight", emptyMap())
            assertFalse(pendingDeferred.isCompleted)

            // Populate retryable message queue
            fixture.transport.messageQueueForTest.add("{\"jsonrpc\":\"2.0\",\"id\":\"call-1\"}")

            // Ordinary disconnect preserves queued messages and does NOT reject pending calls
            fixture.transport.disconnect(clearPendingMessages = false)
            assertEquals(1, fixture.transport.messageQueueForTest.size)
            assertFalse(fixture.transport.isConnected)
            assertFalse(pendingDeferred.isCompleted)

            // Disconnect with clearPendingMessages = true clears queue, resets leases, and rejects pending calls (N3)
            fixture.transport.acquireBackgroundConnectionLease()
            assertTrue(fixture.transport.hasBackgroundConnectionLease())

            fixture.transport.disconnect(clearPendingMessages = true)
            assertTrue(fixture.transport.messageQueueForTest.isEmpty())
            assertFalse(fixture.transport.hasBackgroundConnectionLease())
            assertTrue(pendingDeferred.isCompleted)
            assertTrue(runCatching { pendingDeferred.getCompleted() }.isFailure)
        }

    @Test
    fun reconnectForNetworkChangeRejectsPendingCallsAndExecutesReplacementCallbackOnce() =
        runTest {
            val fixture = Fixture(this, testJson)
            fixture.auth.autoReconnect = true
            val socket = mockk<WebSocket>(relaxed = true)
            every { socket.send(any<String>()) } returns true

            fixture.transport.connectedForTest.set(true)
            fixture.transport.intentionalCloseForTest.set(false)
            fixture.transport.connectionGenerationForTest.set(1)
            fixture.transport.webSocketForTest = socket

            // Register non-empty pending RPC while socket accepts send
            val pendingDeferred = fixture.rpcChannel.request("custom.network_call", emptyMap())
            assertFalse(pendingDeferred.isCompleted)

            var replacementOpens = 0
            fixture.transport.reconnectForNetworkChange(
                networkAvailable = true,
                openReplacement = { replacementOpens++ },
            )

            // Outgoing socket canceled once
            verify(exactly = 1) { socket.cancel() }
            assertEquals(1, replacementOpens)
            assertEquals(2, fixture.transport.connectionGenerationForTest.get())
            assertFalse(fixture.transport.isConnected)
            assertEquals(ConnectionStatus.RECONNECTING, fixture.transport.connectionStatus.value)
            assertNull(fixture.transport.webSocketForTest)

            // Network replacement uses the default connection-lost exception, not a timeout.
            assertTrue(pendingDeferred.isCompleted)
            try {
                pendingDeferred.await()
                fail("Expected HermesRpcException")
            } catch (exception: HermesWsClient.HermesRpcException) {
                assertEquals(0, exception.code)
                assertEquals("Connection lost — request cancelled", exception.message)
            }
        }

    @Test
    fun combinedLeasesSurviveIdleBackgroundUntilBothReleased() =
        runTest {
            val fixture = Fixture(this, testJson)
            val socket = mockk<WebSocket>(relaxed = true)

            fixture.transport.connectedForTest.set(true)
            fixture.transport.webSocketForTest = socket
            fixture.transport.setConnectionStatusForTest(ConnectionStatus.CONNECTED)

            fixture.transport.acquireExternalActivityConnectionLease()
            fixture.transport.acquireBackgroundConnectionLease()
            assertTrue(fixture.transport.hasBackgroundConnectionLease())

            // Backgrounding app with both leases active keeps connection alive
            fixture.transport.setAppForeground(false)
            assertTrue(fixture.transport.isConnected)

            // Releasing external lease keeps connection alive due to background lease
            fixture.transport.releaseExternalActivityConnectionLease()
            assertTrue(fixture.transport.isConnected)

            // Releasing background lease releases all leases and disconnects idle background socket
            fixture.transport.releaseBackgroundConnectionLease()
            assertFalse(fixture.transport.isConnected)
            assertEquals(ConnectionStatus.DISCONNECTED, fixture.transport.connectionStatus.value)
        }

    @Test
    fun observeEventMarksPendingReplyStartAndCompleteRespectingIdlePolicy() =
        runTest {
            val fixture = Fixture(this, testJson)
            val socket = mockk<WebSocket>(relaxed = true)

            fixture.transport.connectedForTest.set(true)
            fixture.transport.webSocketForTest = socket
            fixture.transport.setConnectionStatusForTest(ConnectionStatus.CONNECTED)

            // When a message start event arrives BEFORE setAppForeground(false)
            val startEvent = WsEvent.MessageStart(sessionId = "s1")
            fixture.transport.observeEvent(startEvent)
            assertTrue(fixture.transport.pendingReply)

            // Setting app foreground to false while pending reply is true stays connected
            fixture.transport.setAppForeground(false)
            assertTrue(fixture.transport.isConnected)

            // Idle disconnect check while pending reply is true keeps socket connected
            fixture.transport.disconnectIfIdleInBackground()
            assertTrue(fixture.transport.isConnected)

            // Message complete event clears pending reply and immediately idle disconnects
            val completeEvent = WsEvent.MessageComplete(text = "done", sessionId = "s1")
            fixture.transport.observeEvent(completeEvent)
            assertFalse(fixture.transport.pendingReply)
            assertFalse(fixture.transport.isConnected)
            assertEquals(ConnectionStatus.DISCONNECTED, fixture.transport.connectionStatus.value)
        }

    @Test
    fun sendDirectFrameBypassesQueueAndReturnsFalseWhenDisconnected() =
        runTest {
            val fixture = Fixture(this, testJson)
            val socket = mockk<WebSocket>(relaxed = true)
            every { socket.send("{\"jsonrpc\":\"2.0\",\"method\":\"connected_frame\"}") } returns true
            every { socket.send("{\"jsonrpc\":\"2.0\",\"method\":\"send_fails\"}") } returns false

            fixture.transport.connectedForTest.set(true)
            fixture.transport.webSocketForTest = socket

            // 1. Connected with socket accepting send -> returns true, no queue
            val connectedResult =
                fixture.transport.sendDirectFrame(
                    "{\"jsonrpc\":\"2.0\",\"method\":\"connected_frame\"}",
                )
            assertTrue(connectedResult)
            assertTrue(fixture.transport.messageQueueForTest.isEmpty())

            // 2. Connected with socket rejecting send -> returns false, no queue
            val sendFailsResult = fixture.transport.sendDirectFrame("{\"jsonrpc\":\"2.0\",\"method\":\"send_fails\"}")
            assertFalse(sendFailsResult)
            assertTrue(fixture.transport.messageQueueForTest.isEmpty())

            // 3. Disconnected -> returns false, no queue
            fixture.transport.connectedForTest.set(false)
            fixture.transport.webSocketForTest = null

            val disconnectedResult = fixture.transport.sendDirectFrame("{\"jsonrpc\":\"2.0\",\"method\":\"direct\"}")
            assertFalse(disconnectedResult)
            assertTrue(fixture.transport.messageQueueForTest.isEmpty())
        }

    @Test
    fun requestAfterDisconnectWithClearedQueueFailsInsteadOfHanging() =
        runTest {
            val fixture = Fixture(this, testJson)
            fixture.transport.disconnect(clearPendingMessages = true)
            assertFalse(fixture.transport.acceptQueuedMessagesForTest.get())

            val deferred = fixture.rpcChannel.request("session.list", emptyMap())

            assertTrue(deferred.isCompleted)
            assertFalse(fixture.rpcChannel.hasPendingCalls())
            try {
                deferred.await()
                fail("Expected HermesRpcException for an unsent request")
            } catch (e: HermesWsClient.HermesRpcException) {
                assertEquals("Request not sent: session.list", e.message)
            }
        }

    @Test
    fun handshakeFailureWithAuthDigitsInTheMessageIsNotTreatedAsAuthExpiry() =
        runTest {
            val fixture = Fixture(this, testJson)
            fixture.auth.autoReconnect = true
            val socket = mockk<WebSocket>(relaxed = true)
            fixture.transport.connectedForTest.set(true)
            fixture.transport.intentionalCloseForTest.set(false)
            fixture.transport.connectionGenerationForTest.set(1)
            fixture.transport.webSocketForTest = socket

            val listener = fixture.transport.createListenerForTest(1)
            listener.onFailure(socket, java.net.ConnectException("Failed to connect to /192.168.1.5:14401"), null)

            assertEquals(ConnectionStatus.RECONNECTING, fixture.transport.connectionStatus.value)
            fixture.transport.reconnectJobForTest?.cancel()
        }

    @Test
    fun handshakeRejectedWithHttp401IsAuthExpiry() =
        runTest {
            val fixture = Fixture(this, testJson)
            val socket = mockk<WebSocket>(relaxed = true)
            fixture.transport.connectedForTest.set(true)
            fixture.transport.intentionalCloseForTest.set(false)
            fixture.transport.connectionGenerationForTest.set(1)
            fixture.transport.webSocketForTest = socket
            val response = mockk<Response>(relaxed = true)
            every { response.code } returns 401

            val listener = fixture.transport.createListenerForTest(1)
            listener.onFailure(socket, java.net.ProtocolException("Expected HTTP 101 response"), response)

            assertEquals(ConnectionStatus.AUTH_EXPIRED, fixture.transport.connectionStatus.value)
            assertNull(fixture.transport.reconnectJobForTest)
        }

    @Test
    fun completionOfOneSessionKeepsTheSocketForTheOthers() =
        runTest {
            val fixture = Fixture(this, testJson).connected()
            fixture.transport.sendMessage("s1", "first")
            fixture.transport.sendMessage("s2", "second")
            fixture.transport.setAppForeground(false)

            fixture.transport.observeEvent(WsEvent.MessageComplete(text = "done", sessionId = "s1"))
            assertTrue(fixture.transport.pendingReply)
            assertTrue(fixture.transport.isConnected)

            fixture.transport.observeEvent(WsEvent.MessageComplete(text = "done", sessionId = "s2"))
            assertFalse(fixture.transport.pendingReply)
            assertFalse(fixture.transport.isConnected)
        }

    @Test
    fun rejectedPromptSettlesOnlyItsOwnSession() =
        runTest {
            val fixture = Fixture(this, testJson).connected()
            val rejected = fixture.transport.sendMessage("s1", "first")
            fixture.transport.sendMessage("s2", "second")
            fixture.transport.setAppForeground(false)

            fixture.transport.onRpcError(rejected)
            assertTrue(fixture.transport.isConnected)

            // A rejected follow-up does not end the turn that is already running.
            fixture.transport.observeEvent(WsEvent.MessageStart(sessionId = "s2"))
            fixture.transport.onRpcError(fixture.transport.sendMessage("s2", "too early"))
            assertTrue(fixture.transport.pendingReply)

            fixture.transport.observeEvent(WsEvent.MessageComplete(text = "done", sessionId = "s2"))
            assertFalse(fixture.transport.isConnected)
        }

    @Test
    fun completionWithoutSessionIdSettlesEveryTurn() =
        runTest {
            val fixture = Fixture(this, testJson).connected()
            fixture.transport.sendMessage("s1", "first")
            fixture.transport.observeEvent(WsEvent.MessageToken(token = "a", sessionId = null))

            fixture.transport.observeEvent(WsEvent.MessageComplete(text = "done", sessionId = null))
            assertFalse(fixture.transport.pendingReply)
        }

    @Test
    fun completionFromATruncatedReplaySettlesItsTurn() =
        runTest {
            val fixture = Fixture(this, testJson).connected()
            fixture.transport.sendMessage("s1", "first")
            fixture.transport.observeEvent(WsEvent.TranscriptResyncRequired("s1"))
            assertTrue(fixture.transport.pendingReply)

            val completion = WsEvent.MessageComplete(text = "done", sessionId = "s1")
            fixture.transport.observeEvent(WsEvent.TranscriptResyncRequired("s1", completion))
            assertFalse(fixture.transport.pendingReply)
        }

    @Test
    fun turnThatEndedWithoutCompletionIsDroppedAfterAskingTheGateway() =
        runTest {
            val fixture = Fixture(this, testJson).connected(busySessions = setOf("s2"))
            fixture.activeSessionKeys["s1"] = "stored-s1"
            val dropped = mutableListOf<List<DroppedPendingTurn>>()
            backgroundScope.launch { fixture.transport.pendingTurnsDropped.collect { dropped += it } }
            runCurrent()
            for (sid in listOf("s1", "s2")) {
                fixture.transport.onRpcResult(fixture.transport.sendMessage(sid, "hello"))
            }
            fixture.transport.setAppForeground(false)

            // The gateway refused s1 before it started; s2 works on a long tool call without any event.
            fixture.transport.observeEvent(WsEvent.GatewayError("agent failed", sessionId = "s1"))
            advanceTimeBy(20_000)
            assertEquals(1, dropped.size)
            assertEquals(listOf(DroppedPendingTurn("s1", "stored-s1")), dropped.single())
            assertTrue("s2 is still busy", fixture.transport.pendingReply)
            assertTrue(fixture.transport.isConnected)

            // Its completion gets lost as well: the periodic check settles it using ActiveSessionHolder fallback.
            ActiveSessionHolder.set("s2", "stored-s2")
            ActiveSessionHolder.clear()
            fixture.busySessions.clear()
            advanceTimeBy(6 * 60_000)
            assertEquals(2, dropped.size)
            assertEquals(listOf(DroppedPendingTurn("s2", "stored-s2")), dropped.last())
            assertFalse(fixture.transport.pendingReply)
            assertFalse(fixture.transport.isConnected)
        }

    @Test
    fun reconnectDropsTurnsTheGatewayNoLongerRuns() =
        runTest {
            val fixture = Fixture(this, testJson).connected()
            // Never answered: the prompt was lost together with the old socket.
            fixture.transport.sendMessage("s1", "hello")

            fixture.transport.createListenerForTest(fixture.transport.connectionGenerationForTest.get()).onOpen(
                fixture.socket,
                mockk(relaxed = true),
            )
            assertTrue(fixture.transport.pendingReply)
            advanceTimeBy(20_000)
            assertFalse(fixture.transport.pendingReply)
            fixture.transport.disconnect(clearPendingMessages = true)
        }

    @Test
    fun disconnectClearingMessagesForgetsPendingTurns() =
        runTest {
            val fixture = Fixture(this, testJson).connected()
            fixture.transport.sendMessage("s1", "hello")

            fixture.transport.disconnect(clearPendingMessages = true)
            assertFalse(fixture.transport.pendingReply)
        }
}
