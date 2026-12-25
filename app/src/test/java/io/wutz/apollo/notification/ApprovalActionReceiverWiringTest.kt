package io.wutz.apollo.notification

import android.app.KeyguardManager
import android.app.Notification
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.util.Log
import androidx.core.app.NotificationCompat
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkConstructor
import io.mockk.mockkObject
import io.mockk.mockkStatic
import io.mockk.spyk
import io.mockk.unmockkAll
import io.mockk.verify
import io.wutz.apollo.R
import io.wutz.apollo.applock.AppLock
import io.wutz.apollo.data.ws.HermesWsClient
import io.wutz.apollo.data.ws.HermesWsConnection
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class ApprovalActionReceiverWiringTest {
    @Before
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.i(any<String>(), any<String>()) } returns 0
        every { Log.w(any<String>(), any<String>()) } returns 0
        AppLock.resetForTest()
        ReplyNotificationTracker.resetForTest()
    }

    @After
    fun tearDown() {
        ApprovalActionReceiver.wsClient = HermesWsClient
        AppLock.resetForTest()
        ReplyNotificationTracker.resetForTest()
        unmockkAll()
    }

    @Test
    fun `approvalActions returns empty list for unanswerable targets`() {
        val context = mockk<Context>(relaxed = true)
        val unanswerable = ApprovalNotificationTarget(serverRequestId = null, requestId = "r1", sessionId = null)

        assertTrue(ApprovalActionReceiver.approvalActions(context, unanswerable).isEmpty())
    }

    @Test
    fun `approvalActions builds approve and deny actions requiring authentication`() {
        val context = mockk<Context>(relaxed = true)
        every { context.packageName } returns "io.wutz.apollo"
        every { context.getString(R.string.notif_action_approve_once) } returns "Approve once"
        every { context.getString(R.string.notif_action_deny) } returns "Deny"

        mockkConstructor(Intent::class)
        every { anyConstructed<Intent>().setAction(any()) } answers { self as Intent }
        every { anyConstructed<Intent>().setPackage(any()) } answers { self as Intent }
        every { anyConstructed<Intent>().putExtra(any<String>(), any<String>()) } answers { self as Intent }

        mockkConstructor(Bundle::class)
        every { anyConstructed<Bundle>().putAll(any<Bundle>()) } returns Unit

        mockkStatic(PendingIntent::class)
        val pendingIntent = mockk<PendingIntent>(relaxed = true)
        every { PendingIntent.getBroadcast(context, any(), any(), any()) } returns pendingIntent

        val target = ApprovalNotificationTarget(serverRequestId = "srv-1", requestId = "req-1", sessionId = "s-1")
        val actions = ApprovalActionReceiver.approvalActions(context, target)

        assertEquals(2, actions.size)
        assertEquals("Approve once", actions[0].title)
        assertEquals("Deny", actions[1].title)
        assertTrue(actions.all { it.isAuthenticationRequired })
        verify(exactly = 2) { PendingIntent.getBroadcast(context, any(), any(), any()) }
    }

    @Test
    fun `onReceive ignores wrong action or missing choice without calling goAsync`() {
        val receiver = spyk(ApprovalActionReceiver())
        val context = mockk<Context>(relaxed = true)
        val wrongAction = mockk<Intent>()
        every { wrongAction.action } returns "io.wutz.apollo.OTHER"
        val missingChoice = mockk<Intent>()
        every { missingChoice.action } returns ApprovalActionReceiver.ACTION_ANSWER_APPROVAL
        every { missingChoice.getStringExtra(ApprovalActionReceiver.EXTRA_CHOICE) } returns null

        receiver.onReceive(context, wrongAction)
        receiver.onReceive(context, missingChoice)

        verify(exactly = 0) { receiver.goAsync() }
    }

    @Test
    fun `onReceive answers connected server request publishes cardId cancels notification and finishes`() {
        val context = mockk<Context>(relaxed = true)
        val keyguard = mockk<KeyguardManager>()
        every { context.applicationContext } returns context
        every { context.getSystemService(KeyguardManager::class.java) } returns keyguard
        every { keyguard.isDeviceLocked } returns false

        mockkObject(AppLock)
        every { AppLock.isEnforced() } returns false

        val mockWs = mockk<HermesWsConnection>()
        every { mockWs.isConnected } returns true
        every { mockWs.respondToServerRequest("srv-42", any()) } returns true
        ApprovalActionReceiver.wsClient = mockWs

        mockkObject(ReplyNotificationTracker)
        every { ReplyNotificationTracker.cancelRequestNotification(any(), any()) } returns Unit

        val answeredIds = mutableListOf<String>()
        val collectJob =
            kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined).launch {
                answeredIds += NotificationApprovalAnswers.answered.first { it == "srv-42" }
            }

        val finished = CountDownLatch(1)
        val pendingResult = mockk<BroadcastReceiver.PendingResult>()
        every { pendingResult.finish() } answers { finished.countDown() }

        val receiver = spyk(ApprovalActionReceiver())
        every { receiver.goAsync() } returns pendingResult

        val intent = mockk<Intent>()
        every { intent.action } returns ApprovalActionReceiver.ACTION_ANSWER_APPROVAL
        every { intent.getStringExtra(ApprovalActionReceiver.EXTRA_CHOICE) } returns ApprovalChoice.ONCE
        every { intent.getStringExtra(EXTRA_SERVER_REQUEST_ID) } returns "srv-42"
        every { intent.getStringExtra(ApprovalActionReceiver.EXTRA_REQUEST_ID) } returns "req-42"
        every { intent.getStringExtra(ApprovalActionReceiver.EXTRA_SESSION_ID) } returns "s-42"

        try {
            receiver.onReceive(context, intent)
            assertTrue("goAsync pending result must finish", finished.await(5, TimeUnit.SECONDS))
            runBlocking { collectJob.join() }

            assertEquals(listOf("srv-42"), answeredIds)
            verify(exactly = 1) { mockWs.respondToServerRequest("srv-42", any()) }
            verify(exactly = 1) { ReplyNotificationTracker.cancelRequestNotification(context, "srv-42") }
        } finally {
            collectJob.cancel()
        }
    }

    @Test
    fun `onReceive posts open-app outcome notification when disconnected and finishes`() {
        val context = mockk<Context>(relaxed = true)
        val keyguard = mockk<KeyguardManager>()
        every { context.applicationContext } returns context
        every { context.packageName } returns "io.wutz.apollo"
        every { context.getSystemService(KeyguardManager::class.java) } returns keyguard
        every { keyguard.isDeviceLocked } returns false
        every { context.getString(R.string.notif_approval_open_app) } returns "Open Iris"
        every { context.getString(R.string.notif_title) } returns "Iris"

        mockkObject(AppLock)
        every { AppLock.isEnforced() } returns false

        val mockWs = mockk<HermesWsConnection>()
        every { mockWs.isConnected } returns false
        ApprovalActionReceiver.wsClient = mockWs

        mockkObject(ReplyNotificationTracker)
        every { ReplyNotificationTracker.postRequestNotification(any(), any(), any()) } returns true

        mockkObject(ChatNotificationService.Companion)
        val contentIntent = mockk<PendingIntent>(relaxed = true)
        every { ChatNotificationService.buildContentIntent(any(), any(), any()) } returns contentIntent

        mockkConstructor(Bundle::class)
        every { anyConstructed<Bundle>().putString(any(), any()) } returns Unit
        every { anyConstructed<Bundle>().putAll(any<Bundle>()) } returns Unit

        mockkConstructor(NotificationCompat.Builder::class)
        val builtNotification = mockk<Notification>(relaxed = true)
        every { anyConstructed<NotificationCompat.Builder>().setSmallIcon(any<Int>()) } answers {
            self as NotificationCompat.Builder
        }
        every { anyConstructed<NotificationCompat.Builder>().setContentTitle(any()) } answers {
            self as NotificationCompat.Builder
        }
        every { anyConstructed<NotificationCompat.Builder>().setContentText(any()) } answers {
            self as NotificationCompat.Builder
        }
        every { anyConstructed<NotificationCompat.Builder>().setStyle(any()) } answers {
            self as NotificationCompat.Builder
        }
        every { anyConstructed<NotificationCompat.Builder>().setPriority(any()) } answers {
            self as NotificationCompat.Builder
        }
        every { anyConstructed<NotificationCompat.Builder>().setVisibility(any()) } answers {
            self as NotificationCompat.Builder
        }
        every { anyConstructed<NotificationCompat.Builder>().setGroup(any()) } answers {
            self as NotificationCompat.Builder
        }
        every { anyConstructed<NotificationCompat.Builder>().setGroupAlertBehavior(any()) } answers {
            self as NotificationCompat.Builder
        }
        every { anyConstructed<NotificationCompat.Builder>().setOnlyAlertOnce(any()) } answers {
            self as NotificationCompat.Builder
        }
        every { anyConstructed<NotificationCompat.Builder>().setAutoCancel(any()) } answers {
            self as NotificationCompat.Builder
        }
        every { anyConstructed<NotificationCompat.Builder>().setContentIntent(any()) } answers {
            self as NotificationCompat.Builder
        }
        every { anyConstructed<NotificationCompat.Builder>().addExtras(any()) } answers {
            self as NotificationCompat.Builder
        }
        every { anyConstructed<NotificationCompat.Builder>().build() } returns builtNotification

        val finished = CountDownLatch(1)
        val pendingResult = mockk<BroadcastReceiver.PendingResult>()
        every { pendingResult.finish() } answers { finished.countDown() }

        val receiver = spyk(ApprovalActionReceiver())
        every { receiver.goAsync() } returns pendingResult

        val intent = mockk<Intent>()
        every { intent.action } returns ApprovalActionReceiver.ACTION_ANSWER_APPROVAL
        every { intent.getStringExtra(ApprovalActionReceiver.EXTRA_CHOICE) } returns ApprovalChoice.DENY
        every { intent.getStringExtra(EXTRA_SERVER_REQUEST_ID) } returns "srv-9"
        every { intent.getStringExtra(ApprovalActionReceiver.EXTRA_REQUEST_ID) } returns null
        every { intent.getStringExtra(ApprovalActionReceiver.EXTRA_SESSION_ID) } returns null

        receiver.onReceive(context, intent)

        assertTrue("goAsync pending result must finish", finished.await(5, TimeUnit.SECONDS))
        verify(exactly = 1) {
            ReplyNotificationTracker.postRequestNotification(context, builtNotification, "srv-9")
        }
    }
}
