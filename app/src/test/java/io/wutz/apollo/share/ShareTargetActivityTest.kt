package io.wutz.apollo.share

import android.content.ClipData
import android.content.Intent
import androidx.core.content.pm.ShortcutManagerCompat
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import io.wutz.apollo.notification.NotificationReplyReceiver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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

    @Test
    fun forwardShareWithFallback_ignoresNonShareActions() {
        val source = mockk<Intent>()
        every { source.action } returns Intent.ACTION_VIEW
        var started = 0

        ShareTargetActivity.forwardShareWithFallback(
            source = source,
            buildForward = { error("must not build") },
            start = { started++ },
        )

        assertEquals(0, started)
    }

    @Test
    fun forwardShareWithFallback_forwardsSendAndSendMultipleWithReadGrant() {
        for (action in listOf(Intent.ACTION_SEND, Intent.ACTION_SEND_MULTIPLE)) {
            val source = mockk<Intent>()
            every { source.action } returns action
            val forwarded = mockk<Intent>(relaxed = true)
            val started = mutableListOf<Intent>()

            ShareTargetActivity.forwardShareWithFallback(
                source = source,
                buildForward = { forwarded },
                start = { started += it },
            )

            assertEquals(listOf(forwarded), started)
        }
    }

    @Test
    fun forwardShareWithFallback_retriesWithoutUriGrantOnSecurityException() {
        val source = mockk<Intent>()
        every { source.action } returns Intent.ACTION_SEND
        var currentFlags =
            Intent.FLAG_GRANT_READ_URI_PERMISSION or
                Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_CLEAR_TOP
        var currentClip: ClipData? = mockk()
        val forwarded = mockk<Intent>(relaxed = true)
        every { forwarded.flags } answers { currentFlags }
        every { forwarded.setFlags(any()) } answers {
            currentFlags = firstArg()
            forwarded
        }
        every { forwarded.clipData } answers { currentClip }
        every { forwarded.clipData = any() } answers { currentClip = firstArg() }

        var attempts = 0
        ShareTargetActivity.forwardShareWithFallback(
            source = source,
            buildForward = { forwarded },
            start = {
                attempts++
                if (attempts == 1) throw SecurityException("URI not granted")
            },
        )

        assertEquals(2, attempts)
        assertNull(currentClip)
        assertEquals(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP, currentFlags)
        verify(exactly = 1) { forwarded.removeExtra(Intent.EXTRA_STREAM) }
        verify(exactly = 0) { forwarded.removeExtra(Intent.EXTRA_TEXT) }
    }
}
