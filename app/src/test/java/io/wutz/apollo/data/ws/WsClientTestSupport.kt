package io.wutz.apollo.data.ws

import io.wutz.apollo.data.remote.WsTicketResult
import io.wutz.apollo.data.remote.mockSystemServerTrust
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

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
) {
    private val job = SupervisorJob()
    val client = HermesWsConnection(scope = CoroutineScope(Dispatchers.IO + job), auth = auth)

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
