package io.wutz.apollo.notification

import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.app.RemoteInput
import io.wutz.apollo.R
import io.wutz.apollo.applock.AppLock
import io.wutz.apollo.data.local.AuthManager
import io.wutz.apollo.data.session.ActiveSessionHolder
import io.wutz.apollo.data.ws.HermesWsClient
import io.wutz.apollo.data.ws.HermesWsConnection
import io.wutz.apollo.data.ws.contract.DESKTOP_SESSION_SOURCE
import io.wutz.apollo.data.ws.contract.PromptSubmitParams
import io.wutz.apollo.data.ws.contract.RpcMethods
import io.wutz.apollo.data.ws.contract.SessionResumeParams
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.SerializationException
import java.util.concurrent.TimeUnit

open class NotificationReplyReceiver : BroadcastReceiver() {
    companion object {
        internal var wsClient: HermesWsConnection = HermesWsClient

        const val KEY_TEXT_REPLY = "key_text_reply"
        const val EXTRA_SESSION_ID = "extra_session_id"
        private const val REPLY_TIMEOUT_MS = 5_000L

        /** Deadline for preparing and submitting one notification reply. */
        private const val PERSISTENCE_TIMEOUT_MS = 5_000L

        /** The acknowledgement gets at least this long, even when the preparation used up the deadline. */
        private const val MIN_SUBMIT_TIMEOUT_MS = 2_000L

        /** Local copy and confirmation of a sent reply; all steps together stay below the 10s broadcast limit. */
        private const val STORE_TIMEOUT_MS = 2_000L

        /**
         * Turn-boundary read budget inside the reply deadline. Deliberately tight:
         * the probe sits on the reply path, so a slow or unreachable gateway must
         * cost the user's reply only a sliver of its 5s deadline.
         */
        private const val BOUNDARY_TIMEOUT_MS = 250L
    }

    // Reusable scope for async reply processing — avoids creating a new
    // unmanaged CoroutineScope per broadcast fire. (PERF-15)
    private val replyScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /**
     * Test-friendly wrapper for [BroadcastReceiver.goAsync] which is `final`
     * (Java) and cannot be mocked or overridden directly. Tests override this
     * via anonymous subclass to inject a fake [PendingResult].
     */
    internal open fun goAsyncCompat(): BroadcastReceiver.PendingResult = goAsync()

    /** Overridable so tests can prove the timeout path without waiting 5s. */
    internal open val persistenceTimeoutMs: Long get() = PERSISTENCE_TIMEOUT_MS

    /**
     * Test-friendly wrapper for notification creation. Override in tests to
     * avoid [NotificationCompat.Builder.build()] calling Android framework
     * methods that throw "not mocked" in unit tests.
     */
    internal open fun buildReplyNotification(context: Context): Notification =
        NotificationCompat
            .Builder(context, ChatNotificationService.CHAT_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(context.getString(R.string.notif_title))
            .setContentText(context.getString(R.string.notif_replied))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setGroup(ChatNotificationService.CHAT_NOTIFICATION_GROUP)
            .setGroupAlertBehavior(NotificationCompat.GROUP_ALERT_CHILDREN)
            .setAutoCancel(true)
            .addExtras(
                android.os.Bundle().apply {
                    putString(ReplyNotificationTracker.EXTRA_NOTIF_KIND, ReplyNotificationTracker.KIND_REPLIED)
                },
            ).build()

    /** Fail-closed OS lock-screen check; overridable in unit tests. */
    internal open fun isDeviceLocked(context: Context): Boolean =
        context.getSystemService(KeyguardManager::class.java)?.isDeviceLocked ?: true

    /** AppLock enforcement check; overridable in unit tests. */
    internal open fun isAppLockEnforced(): Boolean = AppLock.isEnforced()

    /** Replaces the inline-reply spinner when authentication is required; never exposes reply text or actions. */
    internal open fun buildUnlockRequiredNotification(
        context: Context,
        sessionId: String?,
    ): Notification {
        val text = context.getString(R.string.notif_reply_unlock_first)
        return NotificationCompat
            .Builder(context, ChatNotificationService.CHAT_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(context.getString(R.string.notif_title))
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setGroup(ChatNotificationService.CHAT_NOTIFICATION_GROUP)
            .setGroupAlertBehavior(NotificationCompat.GROUP_ALERT_CHILDREN)
            .setAutoCancel(true)
            .setContentIntent(
                ChatNotificationService.buildContentIntent(
                    context,
                    sessionId,
                    ReplyNotificationTracker.replyTag(sessionId),
                ),
            ).addExtras(
                android.os.Bundle().apply {
                    putString(ReplyNotificationTracker.EXTRA_NOTIF_KIND, ReplyNotificationTracker.KIND_ACTION)
                },
            ).build()
    }

    private fun postUnlockRequired(
        context: Context,
        sessionId: String?,
    ) {
        try {
            ReplyNotificationTracker.postActionNotification(
                context,
                buildUnlockRequiredNotification(context, sessionId),
                sessionId,
            )
        } catch (e: Exception) {
            android.util.Log.e("NotificationReply", "Failed to post unlock-required notification", e)
        }
    }

    /**
     * Replaces the inline-reply spinner when a reply was NOT sent: shows the
     * typed text so it is not lost and offers the reply action again (the
     * previous ONE_SHOT PendingIntent is consumed). Overridable for tests.
     */
    internal open fun buildReplyFailedNotification(
        context: Context,
        replyText: String?,
        sessionId: String?,
    ): Notification {
        val appLockActive = isAppLockEnforced()
        val text =
            when {
                appLockActive -> context.getString(R.string.notif_reply_unlock_first)
                replyText.isNullOrBlank() -> context.getString(R.string.notif_reply_failed)
                else -> context.getString(R.string.notif_reply_failed_with_text, replyText)
            }
        val builder =
            NotificationCompat
                .Builder(context, ChatNotificationService.CHAT_CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(context.getString(R.string.notif_title))
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .setGroup(ChatNotificationService.CHAT_NOTIFICATION_GROUP)
                .setGroupAlertBehavior(NotificationCompat.GROUP_ALERT_CHILDREN)
                .setAutoCancel(true)
                .setContentIntent(
                    ChatNotificationService.buildContentIntent(
                        context,
                        sessionId,
                        ReplyNotificationTracker.replyTag(sessionId),
                    ),
                ).addExtras(
                    android.os.Bundle().apply {
                        putString(ReplyNotificationTracker.EXTRA_NOTIF_KIND, ReplyNotificationTracker.KIND_ACTION)
                    },
                )
        if (!appLockActive && !sessionId.isNullOrBlank()) {
            builder.addAction(ChatNotificationService.buildInlineReplyAction(context, sessionId))
        }
        return builder.build()
    }

    private fun postReplyFailed(
        context: Context,
        replyText: String?,
        sessionId: String?,
        retrySessionId: String? = sessionId,
    ) {
        try {
            ReplyNotificationTracker.postActionNotification(
                context,
                buildReplyFailedNotification(context, replyText, retrySessionId),
                sessionId,
            )
        } catch (e: Exception) {
            android.util.Log.e("NotificationReply", "Failed to post reply failure notification", e)
        }
    }

    /**
     * Replaces the inline-reply spinner when the reply went out but was never acknowledged. It keeps the typed text
     * and opens the chat, but has no reply action: sending the same text again could run it twice. Overridable for
     * tests.
     */
    internal open fun buildReplyUncertainNotification(
        context: Context,
        replyText: String,
        sessionId: String,
    ): Notification {
        val text =
            if (isAppLockEnforced()) {
                context.getString(R.string.notif_reply_uncertain)
            } else {
                context.getString(R.string.notif_reply_uncertain_with_text, replyText)
            }
        return NotificationCompat
            .Builder(context, ChatNotificationService.CHAT_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(context.getString(R.string.notif_title))
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setGroup(ChatNotificationService.CHAT_NOTIFICATION_GROUP)
            .setGroupAlertBehavior(NotificationCompat.GROUP_ALERT_CHILDREN)
            // Stays after the tap, so the text is still there when the chat turns out not to have it.
            .setAutoCancel(false)
            .setContentIntent(
                ChatNotificationService.buildContentIntent(
                    context,
                    sessionId,
                    ReplyNotificationTracker.replyTag(sessionId),
                ),
            ).addExtras(
                android.os.Bundle().apply {
                    putString(ReplyNotificationTracker.EXTRA_NOTIF_KIND, ReplyNotificationTracker.KIND_ACTION)
                },
            ).build()
    }

    private fun postReplyUncertain(
        context: Context,
        replyText: String,
        sessionId: String,
    ) {
        try {
            ReplyNotificationTracker.postActionNotification(
                context,
                buildReplyUncertainNotification(context, replyText, sessionId),
                sessionId,
            )
        } catch (e: Exception) {
            android.util.Log.e("NotificationReply", "Failed to post uncertain reply notification", e)
        }
    }

    override fun onReceive(
        context: Context,
        intent: Intent,
    ) {
        val remoteInput = RemoteInput.getResultsFromIntent(intent)
        val replyText = remoteInput?.getCharSequence(KEY_TEXT_REPLY)?.toString()
        val sessionId = intent.getStringExtra(EXTRA_SESSION_ID)

        if (replyText.isNullOrBlank() || sessionId.isNullOrBlank()) {
            // The system keeps showing the reply spinner until the notification
            // is re-posted, so even an unusable reply must replace it.
            postReplyFailed(context, replyText, sessionId)
            return
        }
        if (isDeviceLocked(context) || isAppLockEnforced()) {
            android.util.Log.w("NotificationReply", "Refusing inline reply while device or AppLock is locked")
            postUnlockRequired(context, sessionId)
            return
        }
        val pendingResult = goAsyncCompat()
        replyScope.launch {
            // Once prompt.submit succeeded the reply is on the server: a later
            // local failure must not tell the user it was not sent.
            var submitting = false
            var submitted = false
            try {
                val startedAt = System.nanoTime()
                val runtimeSessionId =
                    withTimeout(persistenceTimeoutMs) { prepareReply(context, sessionId, replyText) } ?: return@launch
                val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedAt)
                // Outside the deadline above: cancelling a prompt that is already on the wire would lose its outcome.
                submitting = true
                submitReply(
                    runtimeSessionId = runtimeSessionId,
                    replyText = replyText,
                    timeoutMs = (persistenceTimeoutMs - elapsedMs).coerceAtLeast(MIN_SUBMIT_TIMEOUT_MS),
                )
                submitted = true
                withTimeout(
                    minOf(persistenceTimeoutMs, STORE_TIMEOUT_MS),
                ) { persistReply(context, sessionId, replyText) }
            } catch (e: Exception) {
                android.util.Log.e("NotificationReply", "Failed to process reply", e)
                when {
                    submitted -> {
                        runCatching {
                            ReplyNotificationTracker.postRepliedNotification(
                                context,
                                buildReplyNotification(context),
                                sessionId,
                            )
                        }
                    }

                    submitting && e is HermesWsClient.HermesRpcException && e.deliveryUnknown -> {
                        postReplyUncertain(context, replyText, sessionId)
                        // The turn may be running, so its completion must still be able to notify.
                        runCatching { keepConnectedForReply(context) }
                    }

                    else -> {
                        postReplyFailed(context, replyText, sessionId)
                    }
                }
            } finally {
                pendingResult.finish()
            }
        }
    }

    /** Everything before the prompt goes out. Returns the runtime session, or null when the session is gone. */
    private suspend fun prepareReply(
        context: Context,
        sessionId: String,
        replyText: String,
    ): String? {
        val dao =
            io.wutz.apollo.data.local.HermesDatabase
                .get(context)
                .chatMessageDao()
        if (!dao.sessionExists(sessionId)) {
            android.util.Log.w("NotificationReply", "Ignoring reply for unknown session: $sessionId")
            // No retry action: replying to a deleted session would fail again.
            postReplyFailed(context, replyText, sessionId, retrySessionId = null)
            return null
        }

        // Mobile-originated follow-up turn: arm its durable
        // boundary BEFORE prompt.submit. Budgeted tighter
        // than the chat composer's — this receiver has its
        // own 5s deadline and a failed capture must only
        // make the reply uncorrelatable, never lose it.
        captureTurnBoundary(
            scopeId = correlationScopeId(),
            sessionId = sessionId,
            timeoutMs = BOUNDARY_TIMEOUT_MS,
        )
        return ActiveSessionHolder.resolveRuntimeSessionId(sessionId) ?: resumeSession(sessionId)
    }

    private suspend fun submitReply(
        runtimeSessionId: String,
        replyText: String,
        timeoutMs: Long,
    ) {
        try {
            wsClient.call(
                method = RpcMethods.PROMPT_SUBMIT,
                params = PromptSubmitParams(sessionId = runtimeSessionId, text = replyText),
                timeoutMs = timeoutMs,
            )
        } catch (e: SerializationException) {
            // The server accepted the prompt; only its acknowledgement has an unknown shape.
            android.util.Log.w("NotificationReply", "Unexpected prompt.submit result", e)
        }
    }

    private suspend fun persistReply(
        context: Context,
        sessionId: String,
        replyText: String,
    ) {
        val entity =
            io.wutz.apollo.data.local.ChatMessageEntity(
                id =
                    java.util.UUID
                        .randomUUID()
                        .toString(),
                sessionId = sessionId,
                role = "USER",
                content = replyText,
                timestamp = System.currentTimeMillis(),
            )
        io.wutz.apollo.data.local.HermesDatabase
            .get(context)
            .chatMessageDao()
            .upsert(entity)

        val repliedNotification = buildReplyNotification(context)
        ReplyNotificationTracker.postRepliedNotification(context, repliedNotification, sessionId)
        keepConnectedForReply(context)
    }

    /**
     * The follow-up turn is now pending — keep the foreground service alive if it retired after the previous reply
     * completed, so the next MessageComplete still notifies while backgrounded (issue #794). No-op when the app is
     * foreground.
     */
    private fun keepConnectedForReply(context: Context) {
        if (!NotificationHelper.isAppInForeground()) NotificationHelper.start(context)
    }

    private suspend fun resumeSession(storedSessionId: String): String {
        val profile = AuthManager.activeProfileId.value?.takeIf { it.isNotBlank() }
        val params =
            SessionResumeParams(
                sessionId = storedSessionId,
                source = DESKTOP_SESSION_SOURCE,
                omitMessages = true,
                profile = profile,
            )
        val result =
            wsClient.call(
                method = RpcMethods.SESSION_RESUME,
                params = params,
                timeoutMs = REPLY_TIMEOUT_MS,
            )
        val runtimeSessionId =
            result.sessionId?.takeIf { it.isNotBlank() }
                ?: error("Resume returned no runtime session id")
        ActiveSessionHolder.set(runtimeSessionId, storedSessionId)
        return runtimeSessionId
    }
}
