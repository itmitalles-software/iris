package io.wutz.apollo.notification

import android.app.Notification
import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.RemoteInput
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.slot
import io.mockk.unmockkAll
import io.mockk.verify
import io.wutz.apollo.data.local.ChatMessageDao
import io.wutz.apollo.data.local.ChatMessageEntity
import io.wutz.apollo.data.local.HermesDatabase
import io.wutz.apollo.data.session.ActiveSessionHolder
import io.wutz.apollo.data.ws.HermesWsClient
import io.wutz.apollo.data.ws.HermesWsConnection
import io.wutz.apollo.data.ws.WsMethods
import io.wutz.apollo.data.ws.contract.PromptSubmitParams
import io.wutz.apollo.data.ws.contract.PromptSubmitResult
import io.wutz.apollo.data.ws.contract.RpcMethod
import io.wutz.apollo.data.ws.contract.RpcMethods
import io.wutz.apollo.data.ws.contract.SessionResumeParams
import io.wutz.apollo.data.ws.contract.SessionResumeResult
import kotlinx.coroutines.CompletableDeferred
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit

/**
 * Unit tests for [NotificationReplyReceiver] — the BroadcastReceiver that
 * handles inline reply actions on chat notifications.
 *
 * Issue #291 (Critical Test Coverage): Verifies the full flow —
 *   (a) WS message is confirmed via [HermesWsClient.request]
 *   (b) Reply is persisted to Room via [ChatMessageDao.upsert]
 *   (c) A "Replied" confirmation notification is posted
 *   (d) Invalid/missing input is handled gracefully (no crash)
 *   (e) Room failures are logged and the pending result is still finished
 *
 * Uses [HermesDatabase.setForTest] for deterministic Room mocking and
 * [spyk] for [BroadcastReceiver.goAsync] interception.
 *
 * NOTE: This does NOT use coVerify for suspend functions (incompatible with
 * MockK 1.13.12). Instead, call counting via coEvery + answers is used.
 */
class NotificationReplyReceiverTest {
    private lateinit var mockContext: Context
    private lateinit var mockIntent: Intent
    private lateinit var mockNotificationManager: NotificationManager
    private lateinit var mockPendingResult: BroadcastReceiver.PendingResult
    private lateinit var mockDb: HermesDatabase
    private lateinit var mockDao: ChatMessageDao
    private lateinit var receiver: NotificationReplyReceiver
    private lateinit var mockWs: HermesWsConnection
    private lateinit var mockNotification: Notification
    private lateinit var failedNotification: Notification
    private val failedReplies = mutableListOf<Pair<String?, String?>>()
    private lateinit var uncertainNotification: Notification
    private val uncertainReplies = mutableListOf<Pair<String, String>>()

    // Released once per finished broadcast; settle() waits for it instead of sleeping a fixed time.
    private val finishedReplies = Semaphore(0)

    // Call counters for suspend function tracking
    private var upsertCallCount = 0
    private var deviceLocked = false
    private var appLockEnforced = false
    private var unlockRequiredCount = 0

    @Before
    fun setUp() {
        upsertCallCount = 0
        deviceLocked = false
        appLockEnforced = false
        unlockRequiredCount = 0
        failedReplies.clear()
        uncertainReplies.clear()
        ActiveSessionHolder.clear()
        ReplyNotificationTracker.resetForTest()

        // Mock Android framework statics (same pattern as HermesWsClientTest)
        mockkStatic(android.util.Log::class)
        every { android.util.Log.d(any<String>(), any<String>()) } returns 0
        every { android.util.Log.i(any<String>(), any<String>()) } returns 0
        every { android.util.Log.e(any<String>(), any<String>(), any()) } returns 0
        every { android.util.Log.w(any<String>(), any<String>()) } returns 0

        // Mock RemoteInput static method
        mockkStatic(RemoteInput::class)

        // Mock Context
        mockContext = mockk(relaxed = true)
        mockNotificationManager = mockk(relaxed = true)
        every { mockContext.getSystemService(Context.NOTIFICATION_SERVICE) } returns mockNotificationManager

        // Mock Intent
        mockIntent = mockk(relaxed = true)

        // Mock Room DB via its test injection point
        mockDao = mockk(relaxed = true)
        coEvery { mockDao.upsert(any<ChatMessageEntity>()) } answers {
            upsertCallCount++
            Unit
        }
        coEvery { mockDao.sessionExists(any<String>()) } returns true
        mockDb = mockk(relaxed = true)
        every { mockDb.chatMessageDao() } returns mockDao
        HermesDatabase.setForTest(mockDb)

        // Mock PendingResult
        mockPendingResult = mockk(relaxed = true)
        every { mockPendingResult.finish() } answers { finishedReplies.release() }

        // Mock Notification
        mockNotification = mockk(relaxed = true)
        failedNotification = mockk(relaxed = true)
        uncertainNotification = mockk(relaxed = true)

        // Inject mocked HermesWsConnection instead of mocking HermesWsClient singleton.
        // Forward typed call() to request() so every existing request()-level stub & verify works unchanged.
        mockWs = mockk(relaxed = true)
        every { mockWs.request(any(), any(), any(), any()) } answers {
            val method = arg<String>(0)
            val params = arg<Map<String, Any>>(1)
            val result =
                if (method == WsMethods.SESSION_RESUME) {
                    mapOf("session_id" to "runtime-${params.str("session_id")}")
                } else {
                    mapOf("accepted" to true)
                }
            CompletableDeferred<Any?>(result)
        }
        coEvery { mockWs.call<Any, Any>(any(), any(), any(), any()) } coAnswers {
            val method = arg<RpcMethod<Any, Any>>(0)
            val params = arg<Any>(1)
            val timeoutMs = arg<Long>(2)
            val encoded =
                when (params) {
                    is SessionResumeParams -> {
                        buildMap<String, Any> {
                            put("session_id", JsonPrimitive(params.sessionId))
                            params.source?.let { put("source", JsonPrimitive(it)) }
                            params.omitMessages?.let { put("omit_messages", JsonPrimitive(it)) }
                            params.profile?.let { put("profile", JsonPrimitive(it)) }
                        }
                    }

                    is PromptSubmitParams -> {
                        mapOf(
                            "session_id" to JsonPrimitive(params.sessionId),
                            "text" to JsonPrimitive(params.text),
                        )
                    }

                    else -> {
                        emptyMap()
                    }
                }
            val raw = mockWs.request(method.name, encoded, timeoutMs).await()
            when (method) {
                RpcMethods.SESSION_RESUME -> SessionResumeResult((raw as? Map<*, *>)?.get("session_id") as? String)
                RpcMethods.PROMPT_SUBMIT -> PromptSubmitResult((raw as? Map<*, *>)?.get("status") as? String)
                else -> error("Unexpected RPC method: ${method.name}")
            }
        }
        NotificationReplyReceiver.wsClient = mockWs

        // Create receiver with overridden goAsyncCompat() and buildReplyNotification()
        // — BroadcastReceiver.goAsync() is final (Java) and cannot be mocked via spyk,
        // and NotificationCompat.Builder.build() calls framework methods that throw
        // "not mocked" in unit tests.
        receiver =
            object : NotificationReplyReceiver() {
                override fun goAsyncCompat(): BroadcastReceiver.PendingResult = mockPendingResult

                override fun isDeviceLocked(context: Context): Boolean = deviceLocked

                override fun isAppLockEnforced(): Boolean = appLockEnforced

                override fun buildUnlockRequiredNotification(
                    context: Context,
                    sessionId: String?,
                ): Notification {
                    unlockRequiredCount++
                    return failedNotification
                }

                override fun buildReplyNotification(context: Context): Notification = mockNotification

                override fun buildReplyFailedNotification(
                    context: Context,
                    replyText: String?,
                    sessionId: String?,
                ): Notification {
                    failedReplies += replyText to sessionId
                    return failedNotification
                }

                override fun buildReplyUncertainNotification(
                    context: Context,
                    replyText: String,
                    sessionId: String,
                ): Notification {
                    uncertainReplies += replyText to sessionId
                    return uncertainNotification
                }
            }
    }

    @After
    fun tearDown() {
        ActiveSessionHolder.clear()
        ReplyNotificationTracker.resetForTest()
        NotificationReplyReceiver.wsClient = HermesWsClient
        HermesDatabase.setForTest(null)
        unmockkAll()
    }

    // ── Happy path: valid reply ────────────────────────────────────────────

    @Test
    fun `valid reply sends message via WebSocket`() {
        givenValidReply("session-abc", "Hello")

        receiver.onReceive(mockContext, mockIntent)
        settle()

        verify {
            mockWs.request(
                WsMethods.PROMPT_SUBMIT,
                match { it.str("session_id") == "runtime-session-abc" && it.str("text") == "Hello" },
                any(),
            )
        }
    }

    @Test
    fun `reply while device is locked is refused without submitting prompt`() {
        deviceLocked = true
        givenValidReply("session-abc", "Secret command")

        receiver.onReceive(mockContext, mockIntent)

        assertEquals(1, unlockRequiredCount)
        verify(exactly = 0) { mockWs.request(any(), any(), any(), any()) }
    }

    @Test
    fun `reply while AppLock is enforced is refused without submitting prompt`() {
        appLockEnforced = true
        givenValidReply("session-abc", "Secret command")

        receiver.onReceive(mockContext, mockIntent)

        assertEquals(1, unlockRequiredCount)
        verify(exactly = 0) { mockWs.request(any(), any(), any(), any()) }
    }

    @Test
    fun `valid reply persists message to Room`() {
        val entitySlot = slot<ChatMessageEntity>()
        coEvery { mockDao.upsert(capture(entitySlot)) } answers {
            upsertCallCount++
            Unit
        }

        givenValidReply("session-abc", "Hello")
        receiver.onReceive(mockContext, mockIntent)
        settle()

        assertEquals("upsert should have been called", 1, upsertCallCount)
        assertEquals("session-abc", entitySlot.captured.sessionId)
        assertEquals("Hello", entitySlot.captured.content)
        assertEquals("USER", entitySlot.captured.role)
        assertNotNull("entity must have a UUID id", entitySlot.captured.id)
        assertTrue("id should be a non-empty UUID", entitySlot.captured.id.isNotBlank())
        assertTrue("timestamp should be positive", entitySlot.captured.timestamp > 0)
    }

    @Test
    fun `valid reply posts replied notification`() {
        givenValidReply("session-abc", "Hello")

        receiver.onReceive(mockContext, mockIntent)
        settle()

        verify {
            mockNotificationManager.notify(
                ReplyNotificationTracker.replyTag("session-abc"),
                ChatNotificationService.PENDING_NOTIFICATION_ID,
                any(),
            )
        }
    }

    @Test
    fun `valid reply clears active reply notification target`() {
        ReplyNotificationTracker.onReplyNotificationPosted(
            scopeId = "prof-1",
            sessionId = "session-abc",
            completionId = "comp-1",
            textSnippet = "old reply",
            generation = 1L,
        )
        assertNotNull(ReplyNotificationTracker.getActiveTarget())

        givenValidReply("session-abc", "Hello")
        receiver.onReceive(mockContext, mockIntent)
        settle()

        assertNull(ReplyNotificationTracker.getActiveTarget())
    }

    @Test
    fun `valid reply finishes pending result after Room save`() {
        givenValidReply("session-abc", "Hello")

        receiver.onReceive(mockContext, mockIntent)
        settle()

        verify { mockPendingResult.finish() }
    }

    // ── Boundary / invalid input ──────────────────────────────────────────

    @Test
    fun `reply with empty text does nothing`() {
        givenValidReply("session-abc", "   ")

        receiver.onReceive(mockContext, mockIntent)

        verify(inverse = true) { mockWs.sendMessage(any(), any()) }
        assertFalse("upsert should NOT be called for empty reply", upsertCallCount > 0)
    }

    @Test
    fun `reply with null text does nothing`() {
        givenEmptyRemoteInput("session-abc")

        receiver.onReceive(mockContext, mockIntent)

        verify(inverse = true) { mockWs.sendMessage(any(), any()) }
        assertFalse("upsert should NOT be called for null reply", upsertCallCount > 0)
    }

    @Test
    fun `reply with null sessionId does nothing`() {
        givenValidReply(null, "Hello")

        receiver.onReceive(mockContext, mockIntent)

        verify(inverse = true) { mockWs.sendMessage(any(), any()) }
        assertFalse("upsert should NOT be called for null sessionId", upsertCallCount > 0)
    }

    @Test
    fun `reply with empty sessionId does nothing`() {
        givenValidReply("", "Hello")

        receiver.onReceive(mockContext, mockIntent)

        verify(inverse = true) { mockWs.sendMessage(any(), any()) }
        assertFalse("upsert should NOT be called for empty sessionId", upsertCallCount > 0)
    }

    @Test
    fun `reply with blank sessionId does nothing`() {
        givenValidReply("   ", "Hello")

        receiver.onReceive(mockContext, mockIntent)

        verify(inverse = true) { mockWs.sendMessage(any(), any()) }
        assertFalse("upsert should NOT be called for blank sessionId", upsertCallCount > 0)
    }

    @Test
    fun `null remote input does nothing`() {
        every { RemoteInput.getResultsFromIntent(mockIntent) } returns null
        every { mockIntent.getStringExtra(NotificationReplyReceiver.EXTRA_SESSION_ID) } returns "session-abc"

        receiver.onReceive(mockContext, mockIntent)

        verify(inverse = true) { mockWs.sendMessage(any(), any()) }
        assertFalse("upsert should NOT be called for null remote input", upsertCallCount > 0)
    }

    @Test
    fun `reply with unknown sessionId does nothing`() {
        givenValidReply("unknown-session", "Hello")

        // Mock sessionExists to return false
        coEvery { mockDao.sessionExists("unknown-session") } returns false

        receiver.onReceive(mockContext, mockIntent)
        settle()

        // HermesWsClient should not be called
        verify(inverse = true) { mockWs.sendMessage(any(), any()) }
        // DB upsert should not be called
        assertFalse("upsert should NOT be called for unknown sessionId", upsertCallCount > 0)
        // Pending result should still be finished
        verify { mockPendingResult.finish() }
        // Warning should be logged
        verify { android.util.Log.w("NotificationReply", "Ignoring reply for unknown session: unknown-session") }
    }

    @Test
    fun `Room failure logs error and finishes pending result`() {
        givenValidReply("session-abc", "Hello")

        // Make upsert throw
        coEvery { mockDao.upsert(any<ChatMessageEntity>()) } throws RuntimeException("DB full")

        receiver.onReceive(mockContext, mockIntent)
        settle()

        // Error should be logged
        verify { android.util.Log.e("NotificationReply", any<String>(), any()) }

        // Pending result must still finish even on Room failure
        verify { mockPendingResult.finish() }
    }

    @Test
    fun `reply after reconnect resumes stored id and never sends stale runtime id`() {
        ActiveSessionHolder.set("stale-runtime", "session-abc")
        ActiveSessionHolder.clear()
        givenValidReply("session-abc", "Hello")

        receiver.onReceive(mockContext, mockIntent)
        settle()

        verify {
            mockWs.request(
                WsMethods.SESSION_RESUME,
                match {
                    it.str("session_id") == "session-abc" &&
                        it["omit_messages"] == JsonPrimitive(true) &&
                        // #1450: source must match session.create, or the gateway resolves the
                        // resumed runtime from its host env and stages a bogus surface switch.
                        it["source"] == JsonPrimitive("desktop")
                },
                any(),
            )
            mockWs.request(
                WsMethods.PROMPT_SUBMIT,
                match { it.str("session_id") == "runtime-session-abc" },
                any(),
            )
        }
        verify(inverse = true) {
            mockWs.request(
                WsMethods.PROMPT_SUBMIT,
                match { it.str("session_id") == "stale-runtime" },
                any(),
            )
        }
    }

    @Test
    fun `reply is persisted and confirmed only after send succeeds`() {
        val sendResult = CompletableDeferred<Any?>()
        every { mockWs.request(WsMethods.PROMPT_SUBMIT, any(), any()) } returns sendResult
        givenValidReply("session-abc", "Hello")

        receiver.onReceive(mockContext, mockIntent)
        verify(timeout = 5_000) { mockWs.request(WsMethods.PROMPT_SUBMIT, any(), any()) }

        assertEquals(0, upsertCallCount)
        verify(inverse = true) { mockNotificationManager.notify(any(), any(), any()) }

        sendResult.complete(mapOf("accepted" to true))
        settle()

        assertEquals(1, upsertCallCount)
        verify { mockNotificationManager.notify(any(), ChatNotificationService.PENDING_NOTIFICATION_ID, any()) }
    }

    @Test
    fun `failed send is neither persisted nor confirmed`() {
        every { mockWs.request(WsMethods.PROMPT_SUBMIT, any(), any()) } returns
            CompletableDeferred<Any?>().apply { completeExceptionally(IllegalStateException("rejected")) }
        givenValidReply("session-abc", "Hello")

        receiver.onReceive(mockContext, mockIntent)
        settle()

        assertEquals(0, upsertCallCount)
        verify(inverse = true) { mockNotificationManager.notify(any(), any(), mockNotification) }
        verify { mockPendingResult.finish() }
    }

    // ── Failure feedback: the inline-reply spinner must always be replaced ──

    @Test
    fun `failed send replaces the spinner with a not-sent notification keeping the text`() {
        every { mockWs.request(WsMethods.PROMPT_SUBMIT, any(), any()) } returns
            CompletableDeferred<Any?>().apply { completeExceptionally(IllegalStateException("offline")) }
        givenValidReply("session-abc", "Hello")

        receiver.onReceive(mockContext, mockIntent)
        settle()

        verify {
            mockNotificationManager.notify(any(), ChatNotificationService.PENDING_NOTIFICATION_ID, failedNotification)
        }
        assertEquals(listOf<Pair<String?, String?>>("Hello" to "session-abc"), failedReplies)
    }

    @Test
    fun `an unanswered reply is reported as uncertain instead of not sent`() {
        every { mockWs.request(WsMethods.PROMPT_SUBMIT, any(), any()) } returns
            CompletableDeferred<Any?>().apply {
                completeExceptionally(HermesWsClient.HermesRpcException("Request timed out", deliveryUnknown = true))
            }
        givenValidReply("session-abc", "Hello")

        receiver.onReceive(mockContext, mockIntent)
        settle()

        assertEquals(listOf("Hello" to "session-abc"), uncertainReplies)
        verify {
            mockNotificationManager.notify(
                any(),
                ChatNotificationService.PENDING_NOTIFICATION_ID,
                uncertainNotification,
            )
        }
        assertTrue("a reply that may have arrived must not offer to send it again", failedReplies.isEmpty())
        assertEquals(0, upsertCallCount)
    }

    @Test
    fun `an unanswered resume means the reply was not sent`() {
        every { mockWs.request(WsMethods.SESSION_RESUME, any(), any()) } returns
            CompletableDeferred<Any?>().apply {
                completeExceptionally(HermesWsClient.HermesRpcException("Request timed out", deliveryUnknown = true))
            }
        givenValidReply("session-abc", "Hello")

        receiver.onReceive(mockContext, mockIntent)
        settle()

        assertEquals(listOf<Pair<String?, String?>>("Hello" to "session-abc"), failedReplies)
        assertTrue(uncertainReplies.isEmpty())
    }

    @Test
    fun `the reply deadline does not cancel a prompt that is on its way`() {
        val sendResult = CompletableDeferred<Any?>()
        every { mockWs.request(WsMethods.PROMPT_SUBMIT, any(), any()) } returns sendResult
        givenValidReply("session-abc", "Hello")
        val shortDeadline =
            object : NotificationReplyReceiver() {
                override fun goAsyncCompat(): BroadcastReceiver.PendingResult = mockPendingResult

                override fun isDeviceLocked(context: Context): Boolean = false

                override fun isAppLockEnforced(): Boolean = false

                override fun buildReplyNotification(context: Context): Notification = mockNotification

                override val persistenceTimeoutMs: Long = 1_000L
            }

        shortDeadline.onReceive(mockContext, mockIntent)
        verify(timeout = 5_000) { mockWs.request(WsMethods.PROMPT_SUBMIT, any(), any()) }
        assertFalse("still waiting for the answer", finishedReplies.tryAcquire(1_300, TimeUnit.MILLISECONDS))
        assertFalse(sendResult.isCancelled)

        sendResult.complete(mapOf("status" to "streaming"))
        settle()
        verify {
            mockNotificationManager.notify(
                any(),
                ChatNotificationService.PENDING_NOTIFICATION_ID,
                mockNotification,
            )
        }
    }

    @Test
    fun `blank reply replaces the spinner with a not-sent notification`() {
        givenValidReply("session-abc", "   ")

        receiver.onReceive(mockContext, mockIntent)

        verify {
            mockNotificationManager.notify(
                any(),
                ChatNotificationService.PENDING_NOTIFICATION_ID,
                failedNotification,
            )
        }
        assertEquals(listOf<Pair<String?, String?>>("   " to "session-abc"), failedReplies)
    }

    @Test
    fun `reply without session replaces the spinner with a not-sent notification`() {
        givenValidReply(null, "Hello")

        receiver.onReceive(mockContext, mockIntent)

        verify {
            mockNotificationManager.notify(
                any(),
                ChatNotificationService.PENDING_NOTIFICATION_ID,
                failedNotification,
            )
        }
        assertEquals(listOf<Pair<String?, String?>>("Hello" to null), failedReplies)
    }

    @Test
    fun `reply to unknown session shows not-sent without a retry target`() {
        coEvery { mockDao.sessionExists("gone") } returns false
        givenValidReply("gone", "Hello")

        receiver.onReceive(mockContext, mockIntent)
        settle()

        verify {
            mockNotificationManager.notify(any(), ChatNotificationService.PENDING_NOTIFICATION_ID, failedNotification)
        }
        assertEquals(listOf<Pair<String?, String?>>("Hello" to null), failedReplies)
    }

    @Test
    fun `local failure after a successful send still confirms the reply`() {
        coEvery { mockDao.upsert(any<ChatMessageEntity>()) } throws RuntimeException("DB full")
        givenValidReply("session-abc", "Hello")

        receiver.onReceive(mockContext, mockIntent)
        settle()

        verify {
            mockNotificationManager.notify(any(), ChatNotificationService.PENDING_NOTIFICATION_ID, mockNotification)
        }
        verify { mockPendingResult.finish() }
        assertTrue("a sent reply must not be reported as not sent", failedReplies.isEmpty())
    }

    @Test
    fun `failed resume remains retryable on the next reply`() {
        var resumeAttempts = 0
        every { mockWs.request(WsMethods.SESSION_RESUME, any(), any()) } answers {
            resumeAttempts++
            if (resumeAttempts == 1) {
                CompletableDeferred<Any?>().apply { completeExceptionally(IllegalStateException("rejected")) }
            } else {
                CompletableDeferred<Any?>(mapOf("session_id" to "runtime-session-abc"))
            }
        }
        givenValidReply("session-abc", "Hello")

        receiver.onReceive(mockContext, mockIntent)
        settle()
        receiver.onReceive(mockContext, mockIntent)
        settle()

        assertEquals(2, resumeAttempts)
        assertEquals(1, upsertCallCount)
        assertEquals("runtime-session-abc", ActiveSessionHolder.resolveRuntimeSessionId("session-abc"))
    }

    @Test
    fun `Room hang triggers timeout and finishes pending result`() {
        givenValidReply("session-abc", "Hello")

        // Make upsert hang indefinitely
        coEvery { mockDao.upsert(any<ChatMessageEntity>()) } coAnswers {
            kotlinx.coroutines.delay(10000)
        }

        // Same timeout path as production, with a short deadline instead of 5s.
        val shortTimeoutReceiver =
            object : NotificationReplyReceiver() {
                override fun goAsyncCompat(): BroadcastReceiver.PendingResult = mockPendingResult

                override fun isDeviceLocked(context: Context): Boolean = false

                override fun isAppLockEnforced(): Boolean = false

                override fun buildReplyNotification(context: Context): Notification = mockNotification

                override val persistenceTimeoutMs: Long = 50L
            }

        shortTimeoutReceiver.onReceive(mockContext, mockIntent)
        settle()

        // Timeout should be caught in catch block and logged
        verify { android.util.Log.e("NotificationReply", any<String>(), any()) }

        // Pending result must still finish after timeout
        verify { mockPendingResult.finish() }
    }

    // ── Helpers ────────────────────────────────────────────────────────────

    /** Waits until the receiver finished one more broadcast (pending result finished). */
    private fun settle() {
        assertTrue("reply processing did not finish", finishedReplies.tryAcquire(5, TimeUnit.SECONDS))
    }

    private fun givenValidReply(
        sessionId: String?,
        replyText: String,
    ) {
        val mockRemoteInputResult = mockk<android.os.Bundle>(relaxed = true)
        every {
            mockRemoteInputResult.getCharSequence(NotificationReplyReceiver.KEY_TEXT_REPLY)
        } returns replyText
        every { RemoteInput.getResultsFromIntent(mockIntent) } returns mockRemoteInputResult
        every { mockIntent.getStringExtra(NotificationReplyReceiver.EXTRA_SESSION_ID) } returns sessionId
    }

    private fun givenEmptyRemoteInput(sessionId: String?) {
        val mockRemoteInputResult = mockk<android.os.Bundle>(relaxed = true)
        every {
            mockRemoteInputResult.getCharSequence(NotificationReplyReceiver.KEY_TEXT_REPLY)
        } returns null
        every { RemoteInput.getResultsFromIntent(mockIntent) } returns mockRemoteInputResult
        every { mockIntent.getStringExtra(NotificationReplyReceiver.EXTRA_SESSION_ID) } returns sessionId
    }
}

private fun Map<String, Any>.str(key: String): String? = (this[key] as? JsonPrimitive)?.content ?: this[key] as? String
