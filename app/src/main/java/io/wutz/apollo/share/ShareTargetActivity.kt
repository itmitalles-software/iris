package io.wutz.apollo.share

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.core.content.IntentCompat
import androidx.core.content.pm.ShortcutManagerCompat
import io.wutz.apollo.MainActivity

/**
 * Share-sheet entry point. The system launches share targets inside the
 * sender's task, which would create a second [MainActivity] next to the one
 * already running. This invisible trampoline forwards the share into Iris's
 * own task instead and re-grants read access to the shared URIs, which
 * otherwise end with this activity.
 *
 * Only standard share extras are copied so untrusted senders cannot inject
 * arbitrary extras consumed by other [MainActivity] handlers.
 */
class ShareTargetActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        forwardShareWithFallback(
            source = intent,
            buildForward = { buildForwardedShareIntent(this, it) },
            start = ::startActivity,
        )
        finish()
    }

    internal companion object {
        internal fun forwardShareWithFallback(
            source: Intent,
            buildForward: (Intent) -> Intent,
            start: (Intent) -> Unit,
        ) {
            if (source.action != Intent.ACTION_SEND && source.action != Intent.ACTION_SEND_MULTIPLE) return
            val forward = buildForward(source)
            try {
                start(forward)
            } catch (_: SecurityException) {
                // The sender shared a URI without granting it to us; we cannot re-grant it.
                // Forward the text alone: MainActivity drops the unreadable stream and tells the user.
                start(
                    forward.apply {
                        clipData = null
                        removeExtra(Intent.EXTRA_STREAM)
                        flags = flags and Intent.FLAG_GRANT_READ_URI_PERMISSION.inv()
                    },
                )
            }
        }

        fun buildForwardedShareIntent(
            source: Intent,
            targetClass: Class<*> = MainActivity::class.java,
            packageName: String? = null,
        ): Intent =
            Intent().apply {
                packageName?.let { setClassName(it, targetClass.name) }
                action = source.action
                type = source.type
                copyWhitelistedShareExtras(source, this)
                clipData = source.clipData
                addFlags(
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or
                        Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP,
                )
            }

        private fun buildForwardedShareIntent(
            activity: Activity,
            source: Intent,
        ): Intent =
            Intent(activity, MainActivity::class.java).apply {
                action = source.action
                type = source.type
                copyWhitelistedShareExtras(source, this)
                clipData = source.clipData
                addFlags(
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or
                        Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP,
                )
            }

        internal fun copyWhitelistedShareExtras(
            source: Intent,
            target: Intent,
        ) {
            source.getCharSequenceExtra(Intent.EXTRA_TEXT)?.let { target.putExtra(Intent.EXTRA_TEXT, it) }
            source.getStringExtra(Intent.EXTRA_SUBJECT)?.let { target.putExtra(Intent.EXTRA_SUBJECT, it) }
            source.getStringExtra(Intent.EXTRA_TITLE)?.let { target.putExtra(Intent.EXTRA_TITLE, it) }
            source.getStringExtra(ShortcutManagerCompat.EXTRA_SHORTCUT_ID)?.let {
                target.putExtra(ShortcutManagerCompat.EXTRA_SHORTCUT_ID, it)
            }
            when (source.action) {
                Intent.ACTION_SEND -> {
                    IntentCompat
                        .getParcelableExtra(source, Intent.EXTRA_STREAM, Uri::class.java)
                        ?.let { target.putExtra(Intent.EXTRA_STREAM, it) }
                }

                Intent.ACTION_SEND_MULTIPLE -> {
                    IntentCompat
                        .getParcelableArrayListExtra(source, Intent.EXTRA_STREAM, Uri::class.java)
                        ?.let { target.putParcelableArrayListExtra(Intent.EXTRA_STREAM, it) }
                }
            }
        }
    }
}
