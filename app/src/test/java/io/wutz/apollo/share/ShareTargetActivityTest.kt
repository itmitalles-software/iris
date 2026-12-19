package io.wutz.apollo.share

import android.content.Intent
import androidx.core.content.pm.ShortcutManagerCompat
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import io.wutz.apollo.notification.NotificationReplyReceiver
import org.junit.Test

class ShareTargetActivityTest {
    @Test
    fun copyWhitelistedShareExtras_copiesOnlyStandardShareFields() {
        val source = mockk<Intent>(relaxed = true)
        val target = mockk<Intent>(relaxed = true)
        every { source.action } returns Intent.ACTION_SEND
        every { source.getCharSequenceExtra(Intent.EXTRA_TEXT) } returns "hello"
        every { source.getStringExtra(Intent.EXTRA_SUBJECT) } returns "subj"
        every { source.getStringExtra(Intent.EXTRA_TITLE) } returns "title"
        every { source.getStringExtra(ShortcutManagerCompat.EXTRA_SHORTCUT_ID) } returns "session:abc"
        every { source.getStringExtra(NotificationReplyReceiver.EXTRA_SESSION_ID) } returns "spoofed"

        ShareTargetActivity.copyWhitelistedShareExtras(source, target)

        verify(exactly = 1) { target.putExtra(Intent.EXTRA_TEXT, "hello" as CharSequence) }
        verify(exactly = 1) { target.putExtra(Intent.EXTRA_SUBJECT, "subj") }
        verify(exactly = 1) { target.putExtra(Intent.EXTRA_TITLE, "title") }
        verify(exactly = 1) { target.putExtra(ShortcutManagerCompat.EXTRA_SHORTCUT_ID, "session:abc") }
        verify(exactly = 0) { target.putExtra(NotificationReplyReceiver.EXTRA_SESSION_ID, any<String>()) }
        verify(exactly = 0) { target.putExtras(any<android.os.Bundle>()) }
    }
}
