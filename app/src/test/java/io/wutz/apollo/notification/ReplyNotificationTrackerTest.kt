package io.wutz.apollo.notification

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.os.Bundle
import android.service.notification.StatusBarNotification
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import io.mockk.verify
import io.wutz.apollo.data.local.AuthManager
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class ReplyNotificationTrackerTest {
    private lateinit var mockContext: Context
    private lateinit var mockNotificationManager: NotificationManager

    @Before
    fun setUp() {
        mockContext = mockk(relaxed = true)
        mockNotificationManager = mockk(relaxed = true)
        every { mockContext.getSystemService(Context.NOTIFICATION_SERVICE) } returns mockNotificationManager
        ReplyNotificationTracker.resetForTest()
    }

    @After
    fun tearDown() {
        ReplyNotificationTracker.resetForTest()
    }

    @Test
    fun `onReplyNotificationPosted sets target correctly`() {
        val gen = ReplyNotificationTracker.nextGeneration()
        ReplyNotificationTracker.onReplyNotificationPosted(
            scopeId = "prof-1",
            sessionId = "sess-123",
            completionId = "comp-456",
            textSnippet = "Hello world reply",
            generation = gen,
        )

        val target = ReplyNotificationTracker.getActiveTarget()
        assertEquals("prof-1", target?.scopeId)
        assertEquals("sess-123", target?.sessionId)
        assertEquals("comp-456", target?.completionId)
        assertEquals("Hello world reply", target?.textSnippet)
        assertEquals(gen, target?.generation)
    }

    @Test
    fun `matches verifies scope, session and completionId`() {
        val target =
            ReplyNotificationTarget(
                scopeId = "prof-1",
                sessionId = "sess-123",
                completionId = "comp-456",
                generation = 1L,
                textSnippet = "Answer text",
            )

        assertTrue(target.matches("prof-1", "sess-123", "comp-456"))
        // Scoped target rejects blank or null scope
        assertFalse(target.matches("", "sess-123", "comp-456"))
        assertFalse(target.matches(null, "sess-123", "comp-456"))

        // Target with blank scope matches unspecified scope
        val unscopedTarget = target.copy(scopeId = "")
        assertTrue(unscopedTarget.matches("", "sess-123", "comp-456"))
        assertTrue(unscopedTarget.matches(null, "sess-123", "comp-456"))

        // Wrong session fails
        assertFalse(target.matches("prof-1", "other-sess", "comp-456"))
        // Wrong scope fails
        assertFalse(target.matches("prof-2", "sess-123", "comp-456"))
        // Wrong completionId fails
        assertFalse(target.matches("prof-1", "sess-123", "other-comp"))
    }

    @Test
    fun `matches requires exact completionId match and rejects null or blank`() {
        val target =
            ReplyNotificationTarget(
                scopeId = "prof-1",
                sessionId = "sess-123",
                completionId = "comp-456",
                generation = 1L,
                textSnippet = "Here is the full summary of the changes",
            )

        assertTrue(
            target.matches(
                candidateScopeId = "prof-1",
                candidateSessionId = "sess-123",
                candidateCompletionId = "comp-456",
            ),
        )

        assertFalse(
            "Missing candidate completionId must not match target",
            target.matches(
                candidateScopeId = "prof-1",
                candidateSessionId = "sess-123",
                candidateCompletionId = null,
            ),
        )

        assertFalse(
            "Different candidate completionId must not match target",
            target.matches(
                candidateScopeId = "prof-1",
                candidateSessionId = "sess-123",
                candidateCompletionId = "other-comp",
            ),
        )
    }

    @Test
    fun `onNonReplyNotificationPosted clears target`() {
        ReplyNotificationTracker.onReplyNotificationPosted(
            scopeId = "prof-1",
            sessionId = "sess-123",
            completionId = "comp-456",
            textSnippet = "Reply",
            generation = 1L,
        )
        assertTrue(ReplyNotificationTracker.getActiveTarget() != null)

        ReplyNotificationTracker.onNonReplyNotificationPosted("sess-123")
        assertNull(ReplyNotificationTracker.getActiveTarget())
    }

    @Test
    fun `onMessageVisible cancels notification on match and clears target`() {
        ReplyNotificationTracker.onReplyNotificationPosted(
            scopeId = "prof-1",
            sessionId = "sess-123",
            completionId = "comp-456",
            textSnippet = "Reply text",
            generation = 1L,
        )

        val cancelled =
            ReplyNotificationTracker.onMessageVisible(
                context = mockContext,
                scopeId = "prof-1",
                sessionId = "sess-123",
                completionId = "comp-456",
            )

        assertTrue(cancelled)
        verify { mockNotificationManager.cancel(any(), ChatNotificationService.PENDING_NOTIFICATION_ID) }
        assertNull(ReplyNotificationTracker.getActiveTarget())
    }

    @Test
    fun `onMessageVisible does not cancel if session does not match`() {
        ReplyNotificationTracker.onReplyNotificationPosted(
            scopeId = "prof-1",
            sessionId = "sess-123",
            completionId = "comp-456",
            textSnippet = "Reply text",
            generation = 1L,
        )

        val cancelled =
            ReplyNotificationTracker.onMessageVisible(
                context = mockContext,
                scopeId = "prof-1",
                sessionId = "different-session",
                completionId = "comp-456",
            )

        assertFalse(cancelled)
        verify(
            inverse = true,
        ) { mockNotificationManager.cancel(any(), ChatNotificationService.PENDING_NOTIFICATION_ID) }
        assertTrue(ReplyNotificationTracker.getActiveTarget() != null)
    }

    @Test
    fun `cancelReplyNotification refuses to cancel if newer generation was posted`() {
        ReplyNotificationTracker.onReplyNotificationPosted(
            scopeId = "prof-1",
            sessionId = "sess-123",
            completionId = "comp-newer",
            textSnippet = "Newer reply",
            generation = 5L,
        )

        val cancelled =
            ReplyNotificationTracker.cancelReplyNotification(
                context = mockContext,
                sessionId = "sess-123",
                expectedGeneration = 4L, // older generation
            )

        assertFalse(cancelled)
        verify(
            inverse = true,
        ) { mockNotificationManager.cancel(any(), ChatNotificationService.PENDING_NOTIFICATION_ID) }
    }

    @Test
    fun `cancelReplyNotification refuses to cancel if active notification is not a reply`() {
        ReplyNotificationTracker.setTargetForTest(null)
        ReplyNotificationTracker.activeNotificationProvider = {
            listOf(
                ActiveReplyInfo(
                    id = ChatNotificationService.PENDING_NOTIFICATION_ID,
                    kind = ReplyNotificationTracker.KIND_ACTION,
                    scopeId = "prof-1",
                    sessionId = "sess-123",
                    completionId = "comp-1",
                    textSnippet = "Approval needed",
                    generation = 1L,
                    timestamp = 1000L,
                    tag = ReplyNotificationTracker.replyTag("sess-123"),
                ),
            )
        }

        val cancelled =
            ReplyNotificationTracker.cancelReplyNotification(
                context = mockContext,
                sessionId = "sess-123",
                expectedGeneration = 1L,
            )

        assertFalse(cancelled)
        verify(
            inverse = true,
        ) { mockNotificationManager.cancel(any(), ChatNotificationService.PENDING_NOTIFICATION_ID) }
    }

    @Test
    fun `cold start recovery restores target from active notification extras`() {
        ReplyNotificationTracker.setTargetForTest(null)
        ReplyNotificationTracker.activeNotificationProvider = {
            listOf(
                ActiveReplyInfo(
                    id = ChatNotificationService.PENDING_NOTIFICATION_ID,
                    kind = ReplyNotificationTracker.KIND_REPLY,
                    scopeId = "prof-recovered",
                    sessionId = "sess-recovered",
                    completionId = "comp-recovered",
                    textSnippet = "recovered snippet",
                    generation = 3L,
                    timestamp = 1000L,
                    tag = ReplyNotificationTracker.replyTag("sess-recovered"),
                ),
            )
        }

        val cancelled =
            ReplyNotificationTracker.onMessageVisible(
                context = mockContext,
                scopeId = "prof-recovered",
                sessionId = "sess-recovered",
                completionId = "comp-recovered",
            )

        assertTrue(cancelled)
        verify { mockNotificationManager.cancel(any(), ChatNotificationService.PENDING_NOTIFICATION_ID) }
    }

    private fun posted(
        tag: String,
        extras: Bundle = mockk(relaxed = true),
    ): StatusBarNotification {
        val notification = Notification()
        notification.extras = extras
        return mockk {
            every { id } returns ChatNotificationService.PENDING_NOTIFICATION_ID
            every { this@mockk.tag } returns tag
            every { this@mockk.notification } returns notification
        }
    }

    @Test
    fun `replies of two chats and a prompt keep their own notifications`() {
        val first = ReplyNotificationTracker.registerPendingReply("p", "sess-1", "comp-1", "One")
        val second = ReplyNotificationTracker.registerPendingReply("p", "sess-2", "comp-2", "Two")
        val notification = mockk<Notification>()
        assertTrue(ReplyNotificationTracker.postRequestNotification(mockContext, notification, "approval-1"))
        assertTrue(ReplyNotificationTracker.postReplyNotification(mockContext, notification, first))
        assertTrue(ReplyNotificationTracker.postReplyNotification(mockContext, notification, second))
        ReplyNotificationTracker.postRepliedNotification(mockContext, notification, "sess-2")

        val id = ChatNotificationService.PENDING_NOTIFICATION_ID
        verify(exactly = 1) { mockNotificationManager.notify("request:approval-1", id, notification) }
        verify(exactly = 1) { mockNotificationManager.notify("reply:sess-1", id, notification) }
        // The "replied" notice takes the place of the reply it answers, nothing else.
        verify(exactly = 2) { mockNotificationManager.notify("reply:sess-2", id, notification) }
        assertNull(ReplyNotificationTracker.getActiveTarget(sessionId = "sess-2"))

        assertTrue(ReplyNotificationTracker.onMessageVisible(mockContext, "p", "sess-1", "comp-1"))
        verify(exactly = 1) { mockNotificationManager.cancel("reply:sess-1", id) }
        verify(exactly = 0) { mockNotificationManager.cancel("request:approval-1", any()) }
    }

    @Test
    fun `untagged reply of an older version is still dismissed when read`() {
        ReplyNotificationTracker.activeNotificationProvider = {
            listOf(
                ActiveReplyInfo(
                    id = ChatNotificationService.PENDING_NOTIFICATION_ID,
                    kind = ReplyNotificationTracker.KIND_REPLY,
                    scopeId = "p",
                    sessionId = "sess-1",
                    completionId = "comp-1",
                    textSnippet = "One",
                    generation = 3L,
                    timestamp = 1L,
                ),
            )
        }

        assertTrue(ReplyNotificationTracker.onMessageVisible(mockContext, "p", "sess-1", "comp-1"))
        verify { mockNotificationManager.cancel(null, ChatNotificationService.PENDING_NOTIFICATION_ID) }
    }

    @Test
    fun `target of the last opened chat wins over a newer reply elsewhere`() {
        mockkObject(AuthManager)
        try {
            every { AuthManager.getLastOpenedSessionId() } returns "sess-1"
            ReplyNotificationTracker.registerPendingReply("p", "sess-1", "comp-1", "One")
            ReplyNotificationTracker.registerPendingReply("p", "sess-2", "comp-2", "Two")
            assertEquals("comp-1", ReplyNotificationTracker.getActiveTarget(mockContext)?.completionId)

            every { AuthManager.getLastOpenedSessionId() } returns "sess-3"
            assertEquals("comp-2", ReplyNotificationTracker.getActiveTarget(mockContext)?.completionId)
        } finally {
            unmockkObject(AuthManager)
        }
    }

    @Test
    fun `answered prompt leaves the shade by its request id alone`() {
        ReplyNotificationTracker.cancelRequestNotification(mockContext, "approval-1")

        verify(exactly = 1) {
            mockNotificationManager.cancel("request:approval-1", ChatNotificationService.PENDING_NOTIFICATION_ID)
        }
    }

    @Test
    fun `chat is added to a prompt only while its first notification is showing`() {
        val completed = mockk<Notification>()
        val waiting = mockk<Bundle> { every { getBoolean(ReplyNotificationTracker.EXTRA_CHAT_UNKNOWN) } returns true }
        val outcome = mockk<Bundle> { every { getBoolean(ReplyNotificationTracker.EXTRA_CHAT_UNKNOWN) } returns false }

        // Answered or swiped away, then replaced by the outcome notice: both must stay as they are.
        every { mockNotificationManager.activeNotifications } returns arrayOf(posted("request:other", waiting))
        assertFalse(ReplyNotificationTracker.completeRequestNotification(mockContext, completed, "approval-1"))
        every { mockNotificationManager.activeNotifications } returns arrayOf(posted("request:approval-1", outcome))
        assertFalse(ReplyNotificationTracker.completeRequestNotification(mockContext, completed, "approval-1"))
        verify(exactly = 0) { mockNotificationManager.notify(any(), any(), completed) }

        every { mockNotificationManager.activeNotifications } returns arrayOf(posted("request:approval-1", waiting))
        assertTrue(ReplyNotificationTracker.completeRequestNotification(mockContext, completed, "approval-1"))
        verify(exactly = 1) { mockNotificationManager.notify("request:approval-1", any(), completed) }
    }

    @Test
    fun `reading a chat withdraws its session-complete alert once per alert`() {
        val alert = mockk<Notification>()
        ReplyNotificationTracker.postSessionCompleteNotification(mockContext, alert, "sess-1")
        verify { mockNotificationManager.notify("sess-1", 10_000, alert) }

        repeat(3) { ReplyNotificationTracker.onMessageVisible(mockContext, "p", "sess-1", null) }
        verify(exactly = 1) { mockNotificationManager.cancel("sess-1", 10_000) }

        ReplyNotificationTracker.postSessionCompleteNotification(mockContext, alert, "sess-1")
        ReplyNotificationTracker.onMessageVisible(mockContext, "p", "sess-1", null)
        verify(exactly = 2) { mockNotificationManager.cancel("sess-1", 10_000) }
    }

    @Test
    fun `group summary is omitted for a single active chat notification`() {
        val alert = mockk<Notification>()
        val summary = mockk<Notification>()
        ReplyNotificationTracker.activeGroupSummaryStateProvider = {
            GroupSummaryState(childCount = 1, hasSummary = false)
        }
        ReplyNotificationTracker.groupSummaryBuilder = { _, _ -> summary }

        ReplyNotificationTracker.postRequestNotification(mockContext, alert, "req-1")

        verify(exactly = 0) {
            mockNotificationManager.notify(ChatNotificationService.GROUP_SUMMARY_NOTIFICATION_ID, any())
        }
        verify(exactly = 0) {
            mockNotificationManager.cancel(ChatNotificationService.GROUP_SUMMARY_NOTIFICATION_ID)
        }
    }

    @Test
    fun `group summary is posted for two or more chat notifications and cleared when down to one`() {
        val alert = mockk<Notification>()
        val summary = mockk<Notification>()
        var observedCount: Int? = null
        var state = GroupSummaryState(childCount = 2, hasSummary = false)
        ReplyNotificationTracker.activeGroupSummaryStateProvider = { state }
        ReplyNotificationTracker.groupSummaryBuilder = { _, count ->
            observedCount = count
            summary
        }

        ReplyNotificationTracker.postRequestNotification(mockContext, alert, "req-1")

        assertEquals(2, observedCount)
        verify(exactly = 1) {
            mockNotificationManager.notify(ChatNotificationService.GROUP_SUMMARY_NOTIFICATION_ID, summary)
        }

        state = GroupSummaryState(childCount = 1, hasSummary = true)
        ReplyNotificationTracker.cancelRequestNotification(mockContext, "req-1")

        verify(exactly = 1) {
            mockNotificationManager.cancel(ChatNotificationService.GROUP_SUMMARY_NOTIFICATION_ID)
        }
    }

    @Test
    fun `group summary state counts only non-foreground non-summary notifications in the chat group`() {
        val childOne =
            mockk<StatusBarNotification> {
                every { id } returns ChatNotificationService.PENDING_NOTIFICATION_ID
                every { notification } returns
                    mockk { every { group } returns ChatNotificationService.CHAT_NOTIFICATION_GROUP }
            }
        val childTwo =
            mockk<StatusBarNotification> {
                every { id } returns 10_000
                every { notification } returns
                    mockk { every { group } returns ChatNotificationService.CHAT_NOTIFICATION_GROUP }
            }
        val fgService =
            mockk<StatusBarNotification> {
                every { id } returns ChatNotificationService.NOTIFICATION_ID
                every { notification } returns
                    mockk { every { group } returns ChatNotificationService.CHAT_NOTIFICATION_GROUP }
            }
        val existingSummary =
            mockk<StatusBarNotification> {
                every { id } returns ChatNotificationService.GROUP_SUMMARY_NOTIFICATION_ID
                every { notification } returns
                    mockk { every { group } returns ChatNotificationService.CHAT_NOTIFICATION_GROUP }
            }
        val otherGroup =
            mockk<StatusBarNotification> {
                every { id } returns 99
                every { notification } returns mockk { every { group } returns "other.group" }
            }
        every { mockNotificationManager.activeNotifications } returns
            arrayOf(childOne, childTwo, fgService, existingSummary, otherGroup)

        val computed = ReplyNotificationTracker.activeGroupSummaryStateProvider(mockContext)

        assertEquals(GroupSummaryState(childCount = 2, hasSummary = true), computed)
    }
}
