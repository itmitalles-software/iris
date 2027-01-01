package io.wutz.apollo.notification

import android.app.Notification
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Verifies the uncertain inline-reply notification on real Android (#205). */
@RunWith(AndroidJUnit4::class)
class NotificationReplyUncertainDeviceTest {
    private class TestReceiver : NotificationReplyReceiver() {
        override fun isAppLockEnforced(): Boolean = false
    }

    @Test
    fun uncertainReplyNotificationKeepsTextAndHasNoResendAction() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val notification = TestReceiver().buildReplyUncertainNotification(context, "Keep this reply", "session-1")

        val text =
            notification.extras
                .getCharSequence(Notification.EXTRA_TEXT)
                ?.toString()
                .orEmpty()
        assertTrue("Expected reply text to be preserved, got: $text", text.contains("Keep this reply"))
        assertEquals(0, notification.flags and Notification.FLAG_AUTO_CANCEL)
        assertNotNull(notification.contentIntent)
        assertTrue(notification.actions.isNullOrEmpty())
    }
}
