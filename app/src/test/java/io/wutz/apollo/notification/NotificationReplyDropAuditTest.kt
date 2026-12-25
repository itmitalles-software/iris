package io.wutz.apollo.notification

import android.app.Notification
import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.util.Log
import androidx.core.app.RemoteInput
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import io.wutz.apollo.data.local.AuthManager
import io.wutz.apollo.data.local.ChatMessageDao
import io.wutz.apollo.data.local.HermesDatabase
import io.wutz.apollo.data.remote.ApiClient
import io.wutz.apollo.data.remote.HermesApiService
import io.wutz.apollo.data.remote.WsTicketResult
import io.wutz.apollo.data.session.ActiveSessionHolder
import io.wutz.apollo.data.ws.HermesWsClient
import io.wutz.apollo.data.ws.TestWsConnection
import io.wutz.apollo.data.ws.WsAuthSource
import io.wutz.apollo.data.ws.WsMethods
import io.wutz.apollo.data.ws.prepareWsClientForTest
import kotlinx.coroutines.CompletableDeferred
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit

/**
 * Audit tests proving inline notification replies cannot be sent twice when the WebSocket drops
 * before acknowledgement or times out while queued offline (part of #193).
 */
class NotificationReplyDropAuditTest {
    private lateinit var ws: TestWsConnection
    private lateinit var mockContext: Context
    private lateinit var mockIntent: Intent
    private lateinit var mockNotificationManager: NotificationManager
    private lateinit var mockPendingResult: BroadcastReceiver.PendingResult
    private lateinit var mockDao: ChatMessageDao
    private lateinit var receiver: NotificationReplyReceiver
    private val finished = Semaphore(0)
    private val failedReplies = CopyOnWriteArrayList<Pair<String?, String?>>()
    private val uncertainReplies = CopyOnWriteArrayList<Pair<String, String>>()
    private val sentFrames = CopyOnWriteArrayList<String>()

    @Before
    fun setUp() {
        prepareWsClientForTest()
        mockkStatic(Log::class)
        every { Log.d(any<String>(), any<String>()) } returns 0
        every { Log.i(any<String>(), any<String>()) } returns 0
        every { Log.w(any<String>(), any<String>()) } returns 0
        every { Log.e(any<String>(), any<String>(), any()) } returns 0
        mockkStatic(RemoteInput::class)

        failedReplies.clear()
        uncertainReplies.clear()
        sentFrames.clear()
        ActiveSessionHolder.clear()
        ActiveSessionHolder.set("rt-1", "session-1")
        ReplyNotificationTracker.resetForTest()

        ws =
            TestWsConnection(
                auth =
                    object : WsAuthSource {
                        override fun wsUrl(): String = "ws://127.0.0.1:1/api/ws"

                        override fun isAutoReconnect(): Boolean = false

                        override fun isTicketGated(): Boolean = false

                        override fun getToken(): String? = "demo-token"

                        override fun setToken(token: String) = Unit

                        override suspend fun refreshDashboardToken(): String? = null

                        override suspend fun mintTicket(): WsTicketResult = WsTicketResult.InvalidTicket
                    },
            )

        mockContext = mockk(relaxed = true)
        mockNotificationManager = mockk(relaxed = true)
        every { mockContext.getSystemService(Context.NOTIFICATION_SERVICE) } returns mockNotificationManager
        mockIntent = mockk(relaxed = true)
        val inputBundle = mockk<Bundle>(relaxed = true)
        every { inputBundle.getCharSequence(NotificationReplyReceiver.KEY_TEXT_REPLY) } returns "Hello once"
        every { RemoteInput.getResultsFromIntent(mockIntent) } returns inputBundle
        every { mockIntent.getStringExtra(NotificationReplyReceiver.EXTRA_SESSION_ID) } returns "session-1"

        mockkObject(AuthManager)
        every { AuthManager.currentDataScope() } returns null
        every { AuthManager.activeProfileId } returns kotlinx.coroutines.flow.MutableStateFlow(null)
        every { AuthManager.isKeepConnectedInBackground() } returns false
        every { AuthManager.isNotifySessionCompletions() } returns false
        mockkObject(ApiClient)
        val mockApi = mockk<HermesApiService>(relaxed = true)
        every { ApiClient.hermesApi } returns mockApi
        coEvery { mockApi.getSessionMessages(any(), any(), any(), any(), any()) } returns
            retrofit2.Response.error(404, okhttp3.ResponseBody.Companion.create(null, ""))

        mockDao = mockk(relaxed = true)
        coEvery { mockDao.sessionExists("session-1") } returns true
        val db = mockk<HermesDatabase>(relaxed = true)
        every { db.chatMessageDao() } returns mockDao
        HermesDatabase.setForTest(db)

        mockPendingResult = mockk(relaxed = true)
        every { mockPendingResult.finish() } answers { finished.release() }

        val fakeNotification = mockk<Notification>(relaxed = true)
        mockkObject(HermesWsClient)
        every { HermesWsClient.request(any(), any(), any(), any()) } answers {
            val method = arg<String>(0)
            val params = arg<Map<String, Any>>(1)
            val timeoutMs = arg<Long>(2)
            val suppress = arg<Boolean>(3)
            if (method == WsMethods.PROMPT_SUBMIT) {
                ws.client.request(method, params, timeoutMs, suppress)
            } else {
                CompletableDeferred<Any?>(mapOf("session_id" to "rt-1"))
            }
        }

        receiver =
            object : NotificationReplyReceiver() {
                override fun goAsyncCompat(): BroadcastReceiver.PendingResult = mockPendingResult

                override fun isDeviceLocked(context: Context): Boolean = false

                override fun isAppLockEnforced(): Boolean = false

                override fun buildReplyNotification(context: Context): Notification = fakeNotification

                override fun buildReplyFailedNotification(
                    context: Context,
                    replyText: String?,
                    sessionId: String?,
                ): Notification {
                    failedReplies += replyText to sessionId
                    return fakeNotification
                }

                override fun buildReplyUncertainNotification(
                    context: Context,
                    replyText: String,
                    sessionId: String,
                ): Notification {
                    uncertainReplies += replyText to sessionId
                    return fakeNotification
                }
            }
    }

    @After
    fun tearDown() {
        ws.close()
        ActiveSessionHolder.clear()
        ReplyNotificationTracker.resetForTest()
        HermesDatabase.setForTest(null)
        unmockkAll()
    }

    @Test
    fun `socket drop after prompt submit leaves queue empty and posts uncertain without retry`() {
        val sentLatch = Semaphore(0)
        val fakeSocket =
            mockk<WebSocket>(relaxed = true) {
                every { send(any<String>()) } answers {
                    val frame = firstArg<String>()
                    sentFrames += frame
                    if (frame.contains(WsMethods.PROMPT_SUBMIT)) sentLatch.release()
                    true
                }
            }
        ws.client.transport.intentionalCloseForTest
            .set(false)
        ws.client.transport.webSocketForTest = fakeSocket
        ws.client.transport.connectedForTest
            .set(true)
        val generation =
            ws.client.transport.connectionGenerationForTest
                .get()
        val listener = ws.client.transport.createListenerForTest(generation)

        receiver.onReceive(mockContext, mockIntent)

        assertTrue("prompt.submit should have been written to socket", sentLatch.tryAcquire(5, TimeUnit.SECONDS))
        // Simulate abrupt transport drop before acknowledgement.
        listener.onFailure(fakeSocket, IOException("drop"), null)

        assertTrue("receiver should finish", finished.tryAcquire(5, TimeUnit.SECONDS))
        assertEquals(1, sentFrames.count { it.contains(WsMethods.PROMPT_SUBMIT) })
        assertTrue(
            "dropped sent frame must not remain queued",
            ws.client.transport.messageQueueForTest
                .isEmpty(),
        )
        assertEquals(listOf("Hello once" to "session-1"), uncertainReplies)
        assertTrue("must not offer retry after unknown delivery", failedReplies.isEmpty())

        // Reconnecting after drop replays zero prompt.submit frames.
        val reconnectedFrames = CopyOnWriteArrayList<String>()
        val reconnectedSocket =
            mockk<WebSocket>(relaxed = true) {
                every { send(any<String>()) } answers {
                    reconnectedFrames += firstArg<String>()
                    true
                }
            }
        val nextGen =
            ws.client.transport.connectionGenerationForTest
                .incrementAndGet()
        val nextListener = ws.client.transport.createListenerForTest(nextGen)
        val okResponse =
            Response
                .Builder()
                .request(Request.Builder().url("http://127.0.0.1:1/api/ws").build())
                .protocol(Protocol.HTTP_1_1)
                .code(101)
                .message("Switching Protocols")
                .build()
        nextListener.onOpen(reconnectedSocket, okResponse)
        assertEquals(0, reconnectedFrames.count { it.contains(WsMethods.PROMPT_SUBMIT) })
    }

    @Test
    fun `timeout while queued offline drops the frame so reconnect sends zero duplicates`() {
        val rejectingSocket =
            mockk<WebSocket>(relaxed = true) {
                every { send(any<String>()) } returns false
            }
        ws.client.transport.intentionalCloseForTest
            .set(false)
        ws.client.transport.webSocketForTest = rejectingSocket
        ws.client.transport.connectedForTest
            .set(true)
        ws.client.transport.acceptQueuedMessagesForTest
            .set(true)

        val deferred =
            ws.client.request(
                method = WsMethods.PROMPT_SUBMIT,
                params = mapOf("session_id" to "rt-1", "text" to "Queued once"),
                timeoutMs = 80L,
            )

        val error =
            runCatching {
                kotlinx.coroutines.runBlocking { deferred.await() }
            }.exceptionOrNull() as? HermesWsClient.HermesRpcException
        assertTrue("expected timeout exception", error != null)
        assertTrue("never-sent timed-out frame must have deliveryUnknown = false", error?.deliveryUnknown == false)
        assertTrue(
            "timed-out queued frame must be removed from queue before reconnect",
            ws.client.transport.messageQueueForTest
                .isEmpty(),
        )

        val reconnectedFrames = CopyOnWriteArrayList<String>()
        val reconnectedSocket =
            mockk<WebSocket>(relaxed = true) {
                every { send(any<String>()) } answers {
                    reconnectedFrames += firstArg<String>()
                    true
                }
            }
        val nextGen =
            ws.client.transport.connectionGenerationForTest
                .incrementAndGet()
        val nextListener = ws.client.transport.createListenerForTest(nextGen)
        val okResponse =
            Response
                .Builder()
                .request(Request.Builder().url("http://127.0.0.1:1/api/ws").build())
                .protocol(Protocol.HTTP_1_1)
                .code(101)
                .message("Switching Protocols")
                .build()
        nextListener.onOpen(reconnectedSocket, okResponse)
        assertEquals(0, reconnectedFrames.count { it.contains(WsMethods.PROMPT_SUBMIT) })
    }
}
