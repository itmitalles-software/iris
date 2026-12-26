package io.wutz.apollo.data.ws

import android.util.Log
import io.mockk.every
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import io.wutz.apollo.data.remote.CookieManager
import io.wutz.apollo.data.remote.buildFakePersistentCookieJar
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Issue #32: two [HermesWsConnection] instances in one JVM share no status, events, collectors or
 * credentials. Both use a [FakeWsAuthSource], so nothing here reads `AuthManager`.
 */
class HermesWsConnectionIsolationTest {
    private lateinit var serverA: MockWebServer
    private lateinit var serverB: MockWebServer
    private lateinit var authA: FakeWsAuthSource
    private lateinit var authB: FakeWsAuthSource
    private lateinit var a: TestWsConnection
    private lateinit var b: TestWsConnection

    @Before
    fun setUp() {
        prepareWsClientForTest()
        mockkStatic(Log::class)
        every { Log.d(any<String>(), any<String>()) } returns 0
        every { Log.i(any<String>(), any<String>()) } returns 0
        every { Log.w(any<String>(), any<String>()) } returns 0
        every { Log.w(any<String>(), any<String>(), any<Throwable>()) } returns 0
        every { Log.e(any<String>(), any<String>(), any()) } returns 0
        CookieManager.setJarForTest(buildFakePersistentCookieJar())

        serverA = MockWebServer().apply { start() }
        serverB = MockWebServer().apply { start() }
        authA = FakeWsAuthSource(wsUrlOf(serverA))
        authB = FakeWsAuthSource(wsUrlOf(serverB))
        a = TestWsConnection(authA)
        b = TestWsConnection(authB)
    }

    @After
    fun tearDown() {
        try {
            a.close()
            b.close()
        } finally {
            runCatching { serverA.shutdown() }
            runCatching { serverB.shutdown() }
            unmockkAll()
        }
    }

    private fun wsUrlOf(server: MockWebServer): String = server.url("/api/ws").toString().replace("http://", "ws://")

    @Test
    fun connectingOneInstanceLeavesTheOtherDisconnected() {
        serverA.enqueue(MockResponse().withClosingWebSocketUpgrade(object : WebSocketListener() {}))

        a.client.connect()
        runBlocking { withTimeout(5_000) { a.client.connectionStatus.first { it == ConnectionStatus.CONNECTED } } }

        assertTrue(a.client.isConnected)
        assertEquals(ConnectionStatus.DISCONNECTED, b.client.connectionStatus.value)
        assertEquals(false, b.client.isConnected)
        assertEquals(0, serverB.requestCount)
    }

    @Test
    fun eventsAndInitCollectorsArePerInstance() {
        val capabilityFramesA = Collections.synchronizedList(mutableListOf<String>())
        val capabilitySent = CountDownLatch(1)
        serverA.enqueue(
            MockResponse().withClosingWebSocketUpgrade(
                object : WebSocketListener() {
                    override fun onOpen(
                        webSocket: WebSocket,
                        response: Response,
                    ) {
                        webSocket.send(
                            """{"jsonrpc":"2.0","method":"event","params":{"type":"gateway.ready",""" +
                                """"payload":{"credential_warning":"rotate soon"}}}""",
                        )
                    }

                    override fun onMessage(
                        webSocket: WebSocket,
                        text: String,
                    ) {
                        val method =
                            Json
                                .parseToJsonElement(text)
                                .jsonObject["method"]
                                ?.jsonPrimitive
                                ?.content
                        if (method == WsMethods.CLIENT_CAPABILITIES) {
                            capabilityFramesA.add(text)
                            capabilitySent.countDown()
                        }
                    }
                },
            ),
        )
        serverB.enqueue(MockResponse().withClosingWebSocketUpgrade(object : WebSocketListener() {}))

        runBlocking {
            val readyOnA =
                async(start = CoroutineStart.UNDISPATCHED) {
                    withTimeout(5_000) { a.client.events.first { it is WsEvent.GatewayReady } }
                }
            b.client.connect()
            withTimeout(5_000) { b.client.connectionStatus.first { it == ConnectionStatus.CONNECTED } }
            a.client.connect()
            readyOnA.await()
        }

        // The init collector of A answered gateway.ready with client.capabilities and took the warning.
        assertTrue(capabilitySent.await(5, TimeUnit.SECONDS))
        assertEquals(1, capabilityFramesA.size)
        runBlocking { withTimeout(5_000) { a.client.credentialWarning.first { it != null } } }
        assertEquals("rotate soon", a.client.credentialWarning.value)

        // B saw neither the event nor its side effects.
        assertNull(b.client.credentialWarning.value)
        assertEquals(ConnectionStatus.CONNECTED, b.client.connectionStatus.value)
    }

    @Test
    fun tokenRefreshWritesOnlyToTheInstancesOwnAuthSource() {
        authA.dashboardToken = { "token-a" }
        authB.dashboardToken = { "token-b" }
        serverA.enqueue(MockResponse().withClosingWebSocketUpgrade(object : WebSocketListener() {}))

        a.client.connect()
        runBlocking { withTimeout(5_000) { a.client.connectionStatus.first { it == ConnectionStatus.CONNECTED } } }

        assertEquals("token-a", authA.storedToken)
        assertNull(authB.storedToken)
    }

    @Test
    fun closingOneInstanceDoesNotDisturbTheOther() {
        serverA.enqueue(MockResponse().withClosingWebSocketUpgrade(object : WebSocketListener() {}))
        serverB.enqueue(MockResponse().withClosingWebSocketUpgrade(object : WebSocketListener() {}))
        a.client.connect()
        b.client.connect()
        runBlocking {
            withTimeout(5_000) { a.client.connectionStatus.first { it == ConnectionStatus.CONNECTED } }
            withTimeout(5_000) { b.client.connectionStatus.first { it == ConnectionStatus.CONNECTED } }
        }

        a.close()

        assertEquals(ConnectionStatus.DISCONNECTED, a.client.connectionStatus.value)
        assertEquals(ConnectionStatus.CONNECTED, b.client.connectionStatus.value)
        assertTrue(b.client.isConnected)
    }
}
