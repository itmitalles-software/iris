package io.wutz.apollo.notification

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import androidx.annotation.VisibleForTesting
import androidx.core.app.NotificationCompat
import io.wutz.apollo.R
import io.wutz.apollo.data.local.AuthManager
import java.util.concurrent.atomic.AtomicLong

data class ReplyNotificationTarget(
    val scopeId: String,
    val sessionId: String,
    val completionId: String,
    val generation: Long,
    val textSnippet: String = "",
    val timestamp: Long = System.currentTimeMillis(),
    /**
     * Durable REST `messages.id` of the row this reply produced. Resolved by
     * [TurnCorrelationTracker] from the boundary armed before the prompt was
     * submitted — never taken from the completion event, text, or a clock. Null
     * means the turn could not be correlated, and then hydration must not touch
     * this notification at all (fail closed).
     */
    val serverMessageId: Int? = null,
) {
    fun matches(
        candidateScopeId: String?,
        candidateSessionId: String?,
        candidateCompletionId: String?,
    ): Boolean {
        if (scopeId.isNotBlank() && scopeId != candidateScopeId) {
            return false
        }
        if (candidateSessionId.isNullOrBlank() || sessionId != candidateSessionId) {
            return false
        }
        if (candidateCompletionId.isNullOrBlank() || completionId.isBlank()) {
            return false
        }
        return candidateCompletionId == completionId
    }
}

internal data class ActiveReplyInfo(
    val id: Int,
    val kind: String?,
    val scopeId: String?,
    val sessionId: String?,
    val completionId: String?,
    val textSnippet: String?,
    val generation: Long,
    val timestamp: Long,
    val serverMessageId: Int? = null,
    val tag: String? = null,
)

internal data class GroupSummaryState(
    val childCount: Int,
    val hasSummary: Boolean,
)

/**
 * Owns the notifications that share [ChatNotificationService.PENDING_NOTIFICATION_ID]. Their tag keeps them
 * apart: one slot per session for its latest reply and the notices about answering it ([replyTag]), and one
 * per approval or question ([requestTag]). Both tags are derived from ids only, so they still match after a
 * process restart.
 */
object ReplyNotificationTracker {
    const val EXTRA_NOTIF_KIND = "hermes_notif_kind"
    const val EXTRA_SCOPE_ID = "hermes_scope_id"
    const val EXTRA_SESSION_ID = "hermes_session_id"
    const val EXTRA_COMPLETION_ID = "hermes_completion_id"
    const val EXTRA_TEXT_SNIPPET = "hermes_text_snippet"
    const val EXTRA_GENERATION = "hermes_generation"
    const val EXTRA_SERVER_MESSAGE_ID = "hermes_server_message_id"

    const val KIND_REPLY = "reply"
    const val KIND_ACTION = "action"
    const val KIND_REPLIED = "replied"

    /** Marks a prompt notification whose tap does not know its chat yet, see [completeRequestNotification]. */
    const val EXTRA_CHAT_UNKNOWN = "hermes_chat_unknown"

    /** Session-complete alerts: one fixed id, tagged with the stored session id. */
    private const val SESSION_COMPLETE_NOTIFICATION_ID = 10_000

    private val generationCounter = AtomicLong(0L)

    /** The posted (or about to be posted) reply of each session, by stored session id. */
    private val targets = HashMap<String, ReplyNotificationTarget>()

    /** Highest generation of each session that was dismissed or replaced; it must not come back. */
    private val tombstones = HashMap<String, Long>()

    /** Sessions whose session-complete alert was withdrawn already; forgotten when a new one is posted. */
    private val withdrawnSessionAlerts = HashSet<String>()

    private val defaultActiveNotificationProvider: (Context) -> List<ActiveReplyInfo> = { context ->
        runCatching {
            val manager =
                context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            manager
                ?.activeNotifications
                ?.filter { it.id == ChatNotificationService.PENDING_NOTIFICATION_ID }
                ?.map { sbn ->
                    val extras = sbn.notification?.extras
                    ActiveReplyInfo(
                        id = sbn.id,
                        kind = extras?.getString(EXTRA_NOTIF_KIND),
                        scopeId = extras?.getString(EXTRA_SCOPE_ID),
                        sessionId = extras?.getString(EXTRA_SESSION_ID),
                        completionId = extras?.getString(EXTRA_COMPLETION_ID),
                        textSnippet = extras?.getString(EXTRA_TEXT_SNIPPET),
                        generation = extras?.getLong(EXTRA_GENERATION, 0L) ?: 0L,
                        timestamp = sbn.postTime,
                        serverMessageId = extras?.getInt(EXTRA_SERVER_MESSAGE_ID, -1)?.takeIf { it >= 0 },
                        tag = sbn.tag,
                    )
                }
        }.getOrNull().orEmpty()
    }

    private val defaultGroupSummaryStateProvider: (Context) -> GroupSummaryState = { context ->
        runCatching {
            val active =
                notificationManager(context)?.activeNotifications.orEmpty().filter { sbn ->
                    sbn.id != ChatNotificationService.NOTIFICATION_ID &&
                        sbn.notification?.group == ChatNotificationService.CHAT_NOTIFICATION_GROUP
                }
            GroupSummaryState(
                childCount = active.count { it.id != ChatNotificationService.GROUP_SUMMARY_NOTIFICATION_ID },
                hasSummary = active.any { it.id == ChatNotificationService.GROUP_SUMMARY_NOTIFICATION_ID },
            )
        }.getOrDefault(GroupSummaryState(childCount = 0, hasSummary = false))
    }

    private val defaultGroupSummaryBuilder: (Context, Int) -> Notification = { context, count ->
        val summaryText = context.resources.getQuantityString(R.plurals.notif_group_summary, count, count)
        NotificationCompat
            .Builder(context, ChatNotificationService.CHAT_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(context.getString(R.string.notif_title))
            .setContentText(summaryText)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setGroup(ChatNotificationService.CHAT_NOTIFICATION_GROUP)
            .setGroupSummary(true)
            .setGroupAlertBehavior(NotificationCompat.GROUP_ALERT_CHILDREN)
            // Keep child notifications unread/present when the collapsed group summary is tapped.
            .setAutoCancel(false)
            .setContentIntent(ChatNotificationService.buildGroupSummaryContentIntent(context))
            .build()
    }

    internal var activeNotificationProvider: (Context) -> List<ActiveReplyInfo> = defaultActiveNotificationProvider
    internal var activeGroupSummaryStateProvider: (Context) -> GroupSummaryState = defaultGroupSummaryStateProvider
    internal var groupSummaryBuilder: (Context, Int) -> Notification = defaultGroupSummaryBuilder

    /** Tag of the slot holding [sessionId]'s latest reply, or the notice that replaced it. */
    fun replyTag(sessionId: String?): String = "reply:${sessionId.orEmpty()}"

    /** Tag of the notification announcing the approval or question [requestId]. */
    fun requestTag(requestId: String?): String = "request:${requestId.orEmpty()}"

    @Synchronized
    fun nextGeneration(): Long {
        val floor = maxOf(generationCounter.get(), tombstones.values.maxOrNull() ?: 0L)
        return generationCounter.updateAndGet { maxOf(it, floor) + 1 }
    }

    @Synchronized
    fun registerPendingReply(
        scopeId: String,
        sessionId: String,
        completionId: String,
        textSnippet: String,
        timestamp: Long = System.currentTimeMillis(),
        serverMessageId: Int? = null,
    ): Long {
        val generation = nextGeneration()
        targets[sessionId] =
            ReplyNotificationTarget(
                scopeId = scopeId,
                sessionId = sessionId,
                completionId = completionId,
                generation = generation,
                textSnippet = textSnippet,
                timestamp = timestamp,
                serverMessageId = serverMessageId,
            )
        return generation
    }

    /** Posts the reply registered as [generation]; false when it was dismissed or replaced meanwhile. */
    @Synchronized
    fun postReplyNotification(
        context: Context,
        notification: Notification,
        generation: Long,
    ): Boolean {
        val target = targets.values.firstOrNull { it.generation == generation } ?: return false
        return notify(context, replyTag(target.sessionId), notification)
    }

    /** Posts a notice (reply not sent, unlock first, failed turn) in place of [sessionId]'s reply. */
    @Synchronized
    fun postActionNotification(
        context: Context,
        notification: Notification,
        sessionId: String?,
    ): Boolean {
        onNonReplyNotificationPosted(sessionId)
        return notify(context, replyTag(sessionId), notification)
    }

    @Synchronized
    fun postRepliedNotification(
        context: Context,
        notification: Notification,
        sessionId: String,
    ): Boolean {
        onNonReplyNotificationPosted(sessionId)
        return notify(context, replyTag(sessionId), notification)
    }

    /** Posts the notification of an approval or question; replies and other requests stay as they are. */
    @Synchronized
    fun postRequestNotification(
        context: Context,
        notification: Notification,
        requestId: String?,
    ): Boolean = notify(context, requestTag(requestId), notification)

    /**
     * Replaces the notification of [requestId] with one whose tap knows the chat. Does nothing when it was
     * dismissed, answered or changed since: only a post still marked [EXTRA_CHAT_UNKNOWN] is replaced.
     */
    @Synchronized
    fun completeRequestNotification(
        context: Context,
        notification: Notification,
        requestId: String?,
    ): Boolean {
        val manager = notificationManager(context) ?: return false
        val isWaiting =
            runCatching { manager.activeNotifications }.getOrNull().orEmpty().any {
                it.id == ChatNotificationService.PENDING_NOTIFICATION_ID &&
                    it.tag == requestTag(requestId) &&
                    it.notification.extras.getBoolean(EXTRA_CHAT_UNKNOWN)
            }
        return isWaiting && notify(context, requestTag(requestId), notification)
    }

    /** Withdraws the notification of an approval or question that was answered or cancelled. */
    @Synchronized
    fun cancelRequestNotification(
        context: Context,
        requestId: String,
    ) {
        val manager = notificationManager(context) ?: return
        manager.cancel(requestTag(requestId), ChatNotificationService.PENDING_NOTIFICATION_ID)
        syncGroupSummary(context, manager)
    }

    /** Posts the alert that [sessionId] finished; it disappears once that chat is read. */
    @Synchronized
    fun postSessionCompleteNotification(
        context: Context,
        notification: Notification,
        sessionId: String,
    ) {
        withdrawnSessionAlerts.remove(sessionId)
        val manager = notificationManager(context) ?: return
        manager.notify(sessionId, SESSION_COMPLETE_NOTIFICATION_ID, notification)
        syncGroupSummary(context, manager)
    }

    @Synchronized
    fun onReplyNotificationPosted(
        scopeId: String,
        sessionId: String,
        completionId: String,
        textSnippet: String,
        generation: Long,
        timestamp: Long = System.currentTimeMillis(),
        serverMessageId: Int? = null,
    ) {
        if (isTombstoned(sessionId, generation)) return
        generationCounter.updateAndGet { maxOf(it, generation) }
        targets[sessionId] =
            ReplyNotificationTarget(
                scopeId = scopeId,
                sessionId = sessionId,
                completionId = completionId,
                generation = generation,
                textSnippet = textSnippet,
                timestamp = timestamp,
                serverMessageId = serverMessageId,
            )
    }

    @Synchronized
    fun onNonReplyNotificationPosted(sessionId: String?) {
        if (sessionId.isNullOrBlank()) return
        tombstone(sessionId, nextGeneration())
        targets.remove(sessionId)
    }

    /**
     * The reply notification of [sessionId]. Without a session: the one of the chat opened last, else the
     * newest of all.
     */
    @Synchronized
    fun getActiveTarget(
        context: Context? = null,
        sessionId: String? = null,
    ): ReplyNotificationTarget? {
        if (sessionId != null) return resolveTarget(context, sessionId)
        val lastOpened = runCatching { AuthManager.getLastOpenedSessionId() }.getOrNull()
        lastOpened?.let { resolveTarget(context, it) }?.let { return it }
        if (targets.isEmpty() && context != null) {
            activeNotificationProvider(context).mapNotNull { it.sessionId }.forEach { resolveTarget(context, it) }
        }
        return targets.values.maxByOrNull { it.generation }
    }

    @Synchronized
    fun onMessageVisible(
        context: Context,
        scopeId: String?,
        sessionId: String?,
        completionId: String?,
    ): Boolean {
        if (sessionId.isNullOrBlank()) return false
        if (withdrawnSessionAlerts.add(sessionId)) {
            val manager = notificationManager(context)
            manager?.cancel(sessionId, SESSION_COMPLETE_NOTIFICATION_ID)
            if (manager != null) syncGroupSummary(context, manager)
        }
        val target = resolveTarget(context, sessionId) ?: return false
        if (target.matches(scopeId, sessionId, completionId)) {
            return cancelReplyNotification(context, sessionId, target.generation)
        }
        return false
    }

    @Synchronized
    fun cancelReplyNotification(
        context: Context,
        sessionId: String,
        expectedGeneration: Long,
    ): Boolean {
        val target = resolveTarget(context, sessionId)
        if (target != null && target.generation > expectedGeneration) {
            return false
        }
        val manager = notificationManager(context) ?: return false

        val activeInfo = findPosted(context, sessionId)
        if (activeInfo != null) {
            if (activeInfo.kind != KIND_REPLY || isTombstoned(sessionId, activeInfo.generation)) {
                targets.remove(sessionId)
                return false
            }
            if (activeInfo.generation > expectedGeneration) {
                return false
            }
        }

        tombstone(sessionId, expectedGeneration)
        val tag = if (activeInfo != null) activeInfo.tag else replyTag(sessionId)
        manager.cancel(tag, ChatNotificationService.PENDING_NOTIFICATION_ID)
        targets.remove(sessionId)
        syncGroupSummary(context, manager)
        return true
    }

    /** What the shade shows in [sessionId]'s reply slot; versions up to 0.3.0 posted replies without a tag. */
    private fun findPosted(
        context: Context,
        sessionId: String,
    ): ActiveReplyInfo? {
        val posted = activeNotificationProvider(context)
        return posted.firstOrNull { it.tag == replyTag(sessionId) }
            ?: posted.firstOrNull { it.tag == null && it.kind == KIND_REPLY && it.sessionId == sessionId }
    }

    private fun resolveTarget(
        context: Context?,
        sessionId: String,
    ): ReplyNotificationTarget? {
        targets[sessionId]?.let { return it }
        if (context == null || sessionId.isBlank()) return null

        val activeInfo = findPosted(context, sessionId) ?: return null
        if (activeInfo.kind != KIND_REPLY) return null
        generationCounter.updateAndGet { maxOf(it, activeInfo.generation) }
        if (isTombstoned(sessionId, activeInfo.generation)) return null

        return ReplyNotificationTarget(
            scopeId = activeInfo.scopeId.orEmpty(),
            sessionId = sessionId,
            completionId = activeInfo.completionId.orEmpty(),
            generation = activeInfo.generation,
            textSnippet = activeInfo.textSnippet.orEmpty(),
            timestamp = activeInfo.timestamp,
            serverMessageId = activeInfo.serverMessageId,
        ).also { targets[sessionId] = it }
    }

    private fun isTombstoned(
        sessionId: String,
        generation: Long,
    ): Boolean = generation <= (tombstones[sessionId] ?: 0L)

    private fun tombstone(
        sessionId: String,
        generation: Long,
    ) {
        tombstones[sessionId] = maxOf(tombstones[sessionId] ?: 0L, generation)
    }

    private fun notificationManager(context: Context): NotificationManager? =
        context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager

    private fun notify(
        context: Context,
        tag: String,
        notification: Notification,
    ): Boolean {
        val manager = notificationManager(context) ?: return false
        manager.notify(tag, ChatNotificationService.PENDING_NOTIFICATION_ID, notification)
        syncGroupSummary(context, manager)
        return true
    }

    private fun syncGroupSummary(
        context: Context,
        manager: NotificationManager,
    ) {
        val state = activeGroupSummaryStateProvider(context)
        if (state.childCount >= 2) {
            manager.notify(
                ChatNotificationService.GROUP_SUMMARY_NOTIFICATION_ID,
                groupSummaryBuilder(context, state.childCount),
            )
        } else if (state.hasSummary) {
            manager.cancel(ChatNotificationService.GROUP_SUMMARY_NOTIFICATION_ID)
        }
    }

    @VisibleForTesting
    @Synchronized
    fun resetForTest() {
        targets.clear()
        tombstones.clear()
        withdrawnSessionAlerts.clear()
        generationCounter.set(0L)
        activeNotificationProvider = defaultActiveNotificationProvider
        activeGroupSummaryStateProvider = defaultGroupSummaryStateProvider
        groupSummaryBuilder = defaultGroupSummaryBuilder
    }

    @VisibleForTesting
    @Synchronized
    fun setTargetForTest(target: ReplyNotificationTarget?) {
        targets.clear()
        if (target != null) targets[target.sessionId] = target
    }
}
