package io.wutz.apollo.notification

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.RemoteInput
import io.wutz.apollo.MainActivity
import io.wutz.apollo.R
import io.wutz.apollo.data.local.AuthManager
import io.wutz.apollo.data.model.ActiveSessionsResponse
import io.wutz.apollo.data.remote.NetworkMonitor
import io.wutz.apollo.data.session.ActiveSessionHolder
import io.wutz.apollo.data.ws.DroppedPendingTurn
import io.wutz.apollo.data.ws.HermesWsClient
import io.wutz.apollo.data.ws.WsEvent
import io.wutz.apollo.data.ws.contract.RpcMethods
import io.wutz.apollo.data.ws.contract.SessionActiveListParams
import io.wutz.apollo.ui.chat.replyFailureFromPayload
import io.wutz.apollo.util.SharedJson
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.serializer
import java.util.concurrent.atomic.AtomicBoolean

internal data class MessageCompleteNotificationPlan(
    val text: String,
    val sessionId: String?,
    val isReplyMessage: Boolean,
    val completionId: String?,
    val correlationText: String?,
    val allowInlineReply: Boolean,
)

internal data class CompletedSessionRef(
    val storedId: String,
    val title: String?,
)

private const val TAG = "ChatNotificationService"

/** Short cap so a slow `session.active_list` cannot hold a completion alert hostage. */
private const val ACTIVE_LIST_TIMEOUT_MS = 5_000L

/** Lets the app settle (for example return to the foreground) before a background event is announced. */
private const val ANNOUNCEMENT_DELAY_MS = 500L

/** Replies that arrived but are not in the notification shade yet. */
internal class PendingAnnouncements {
    private val count = MutableStateFlow(0)

    fun begin() = count.update { it + 1 }

    /** Returns true when nothing else is waiting to be announced. */
    fun end(): Boolean = count.updateAndGet { it - 1 } == 0

    /**
     * Suspends until every reply received so far is announced. The status change that follows a completion can
     * overtake it on another thread, so a short grace lets the completion be counted first.
     */
    suspend fun awaitDone() {
        delay(GRACE_MS)
        count.first { it == 0 }
    }

    private companion object {
        const val GRACE_MS = 250L
    }
}

/** What [event] means for the user: a completion saved from a truncated replay counts like a live one. */
internal fun announcedEvent(event: WsEvent): WsEvent = (event as? WsEvent.TranscriptResyncRequired)?.completion ?: event

/** Where a background `message.complete` goes. */
internal sealed interface MessageCompleteRoute {
    /** The reply flow: reply notification, then the foreground service is retired. */
    data object Reply : MessageCompleteRoute

    /** A session the phone did not submit finished; the opt-in alert fires. */
    data object ForeignSession : MessageCompleteRoute
}

/**
 * Route a completion the way the service did before the opt-in existed:
 * toggle OFF must keep the legacy behavior exactly — every completion uses
 * the reply path, even when `ActiveSessionHolder` was cleared by a background
 * reconnect (dropping the completion would both hide the reply notification
 * and strand the foreground service).
 */
internal fun messageCompleteRoute(
    holderSessionId: String?,
    toggleOn: Boolean,
    eventSessionId: String?,
): MessageCompleteRoute =
    if (!toggleOn || (!eventSessionId.isNullOrBlank() && eventSessionId == holderSessionId)) {
        MessageCompleteRoute.Reply
    } else {
        MessageCompleteRoute.ForeignSession
    }

/**
 * Map a WS event's runtime session id to the STORED session row the app can
 * open. The gateway emits `message.complete` with its ephemeral transport id
 * (`uuid4().hex[:8]`), while History/`switchSession` use the persisted
 * `session_key` — a runtime id taps into a blank chat. `session.active_list`
 * lists every live session (idle included) with both ids plus the title.
 *
 * Accepts the typed RPC result (`JsonElement`) and its pre-JSON `Map` shape,
 * mirroring `SessionLiveStatusDecoder.decodeResponse`.
 */
internal fun parseActiveSessionLookup(
    raw: Any?,
    runtimeId: String,
): CompletedSessionRef? {
    if (runtimeId.isBlank()) return null
    val element =
        when (raw) {
            is JsonObject -> {
                raw
            }

            is String -> {
                runCatching { lookupJson.parseToJsonElement(raw) }.getOrNull() ?: return null
            }

            else -> {
                return null
            }
        }
    val response =
        runCatching {
            lookupJson.decodeFromJsonElement(serializer<ActiveSessionsResponse>(), element)
        }.getOrNull() ?: return null
    for (item in response.sessions) {
        if (item.id?.trim() != runtimeId) continue
        val storedId = item.sessionKey?.trim().orEmpty()
        if (storedId.isBlank()) return null
        return CompletedSessionRef(storedId, item.title?.trim()?.takeIf { it.isNotEmpty() })
    }
    return null
}

private val lookupJson = SharedJson.ignoreUnknownKeys

/**
 * Announces a prompt of [runtimeSessionId]. [post] always runs first and never waits for the gateway; only
 * when the app does not know the stored id, [complete] adds it after a successful lookup.
 */
internal suspend fun announceRequest(
    runtimeSessionId: String?,
    knownSessionId: (String) -> String?,
    lookUpSessionId: suspend (String) -> String?,
    post: (sessionId: String?, chatUnknown: Boolean) -> Unit,
    complete: (sessionId: String) -> Unit,
) {
    if (runtimeSessionId.isNullOrBlank()) return post(null, true)
    val known = knownSessionId(runtimeSessionId)
    post(known, known == null)
    if (known == null) lookUpSessionId(runtimeSessionId)?.let(complete)
}

internal fun messageCompleteNotificationPlan(
    event: WsEvent.MessageComplete,
    targetSessionId: String?,
    newMessageText: String,
    failureText: String,
): MessageCompleteNotificationPlan {
    if (replyFailureFromPayload(event.rawPayload, fallback = "") != null) {
        return MessageCompleteNotificationPlan(
            text = failureText,
            sessionId = targetSessionId,
            isReplyMessage = false,
            completionId = null,
            correlationText = null,
            allowInlineReply = false,
        )
    }

    return MessageCompleteNotificationPlan(
        text =
            event.text
                .take(100)
                .replace("\n", " ")
                .ifBlank { newMessageText },
        sessionId = targetSessionId,
        isReplyMessage = true,
        completionId = event.completionId,
        correlationText = event.text,
        allowInlineReply = true,
    )
}

/**
 * Attempts to notify about replies whose `message.complete` event was lost
 * during a long disconnect gap by confirming a persisted REST reply strictly
 * above the turn's armed boundary. Fails closed when recovery returns null or
 * throws, or when the app has returned to the foreground.
 */
internal suspend fun recoverDroppedTurnNotifications(
    dropped: List<DroppedPendingTurn>,
    isAppInForeground: () -> Boolean,
    recover: suspend (String) -> RecoveredTurnReply?,
    isAlreadyPosted: (sessionId: String, serverMessageId: Int) -> Boolean,
    newMessageText: String,
    postReply: (sessionId: String, preview: String, completionId: String, serverMessageId: Int) -> Unit,
) {
    if (isAppInForeground() || dropped.isEmpty()) return
    for (turn in dropped) {
        if (isAppInForeground()) return
        val storedSessionId = turn.storedSessionId?.takeIf { it.isNotBlank() } ?: continue
        val recovered =
            try {
                recover(storedSessionId)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            } ?: continue
        if (isAppInForeground()) return
        if (isAlreadyPosted(storedSessionId, recovered.serverMessageId)) continue
        val preview =
            recovered.text
                .take(100)
                .replace("\n", " ")
                .ifBlank { newMessageText }
        postReply(
            storedSessionId,
            preview,
            "rest-recovery:$storedSessionId:${recovered.serverMessageId}",
            recovered.serverMessageId,
        )
    }
}

/**
 * Foreground service that keeps the WebSocket connection alive while the app
 * is backgrounded and posts a notification when a new assistant reply
 * completes (MessageComplete event) while the app is not in the foreground.
 *
 * FGS type: `remoteMessaging` — indefinite listener that maintains a
 * long-lived connection to a remote server for receiving messages. This is
 * the correct type per Android 14+ policy (dataSync has a time budget and
 * is intended for finite sync operations).
 *
 * Channel importance: IMPORTANCE_MIN — the ongoing notification is a
 * persistent indicator, not an alert. PRIORITY_MIN matches.
 * The separate `hermes_chat` channel uses IMPORTANCE_HIGH for actual
 * message notifications, which is correct.
 *
 * Lifecycle:
 * - Started by [NotificationHelper.start] when the app goes to the background
 *   either while a reply is still pending (issue #794) or when persistent background
 *   connection ([io.wutz.apollo.data.local.AuthManager.isKeepConnectedInBackground])
 *   is enabled.
 * - In persistent keep-connected mode, the service stays alive across idle states
 *   and updates its ongoing notification truthfully ([BackgroundNotificationState]).
 * - In replies-only mode (default), the service retires itself once the pending reply
 *   completes in the background.
 * - Stopped by [NotificationHelper.stop] when the app returns to the foreground, or
 *   retired automatically upon auth expiry or terminal disconnection.
 *
 * The service collects [WsEvent]s from [HermesWsClient] — the same stream
 * the ChatViewModel collects — and watches for [WsEvent.MessageComplete]
 * events that indicate the agent has finished replying.
 */
class ChatNotificationService : Service() {
    companion object {
        internal const val SERVICE_CHANNEL_ID = "hermes_service"
        internal const val CHAT_CHANNEL_ID = "hermes_chat"
        internal const val NOTIFICATION_ID = 1
        internal const val PENDING_NOTIFICATION_ID = 2
        internal const val GROUP_SUMMARY_NOTIFICATION_ID = 3
        internal const val CHAT_NOTIFICATION_GROUP = "io.wutz.apollo.CHAT_ALERTS"

        /** Lets a prompt notification reach the shade before its tap is completed with the chat. */
        private const val CHAT_LOOKUP_DELAY_MS = 300L

        private val isAppInForeground = AtomicBoolean(false)
        internal val lifecycle = ForegroundServiceLifecycle()

        /**
         * Turn-row correlation used when a reply completes in the background.
         * Injectable so the resolution path can be exercised without REST.
         */
        internal var turnRowResolver: TurnRowResolver = defaultTurnRowResolver

        @Volatile
        internal var activeServiceInstance: ChatNotificationService? = null

        fun setAppForeground(foreground: Boolean) {
            isAppInForeground.set(foreground)
        }

        fun isAppInForeground(): Boolean = isAppInForeground.get()

        fun updateForegroundNotification(state: BackgroundNotificationState) {
            activeServiceInstance?.updateNotification(state)
        }

        /**
         * Opens [sessionId]'s chat. Targets MainActivity's non-exported alias so
         * MainActivity can tell this intent from a forged one (issue #832).
         * The intent is one-shot: every notification passes its own [notificationTag], or tapping one
         * would use up the intent of another one for the same chat.
         */
        internal fun buildContentIntent(
            context: Context,
            sessionId: String?,
            notificationTag: String? = sessionId,
        ): PendingIntent {
            // Explicit component set in one chain (not inside apply) so static analysis
            // sees the explicit target as well.
            val intent =
                Intent()
                    .setClassName(context, MainActivity.NOTIFICATION_ENTRY_ALIAS)
                    .setPackage(context.packageName)
                    .setAction(MainActivity.ACTION_OPEN_CHAT_FROM_NOTIFICATION)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            if (!sessionId.isNullOrBlank()) {
                intent.putExtra(NotificationReplyReceiver.EXTRA_SESSION_ID, sessionId)
            }
            return PendingIntent.getActivity(
                context,
                notificationTag?.hashCode() ?: 0,
                intent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_ONE_SHOT,
            )
        }

        /** Opens the app without targeting a specific chat or clearing unread child notifications. */
        internal fun buildGroupSummaryContentIntent(context: Context): PendingIntent {
            val intent =
                Intent(context, MainActivity::class.java)
                    .setPackage(context.packageName)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            return PendingIntent.getActivity(
                context,
                GROUP_SUMMARY_NOTIFICATION_ID,
                intent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
        }

        /** Inline "Reply" action that delivers the typed text to [NotificationReplyReceiver]. */
        internal fun buildInlineReplyAction(
            context: Context,
            sessionId: String,
        ): NotificationCompat.Action {
            val remoteInput =
                RemoteInput
                    .Builder(NotificationReplyReceiver.KEY_TEXT_REPLY)
                    .setLabel(context.getString(R.string.notif_reply_placeholder))
                    .build()

            val replyIntent =
                Intent(context, NotificationReplyReceiver::class.java).apply {
                    action = "${context.packageName}.ACTION_NOTIFICATION_REPLY"
                    component = android.content.ComponentName(context, NotificationReplyReceiver::class.java)
                    setPackage(context.packageName)
                    putExtra(NotificationReplyReceiver.EXTRA_SESSION_ID, sessionId)
                }

            val replyPendingIntent =
                PendingIntent.getBroadcast(
                    context,
                    sessionId.hashCode(),
                    replyIntent,
                    PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_ONE_SHOT,
                )

            return NotificationCompat.Action
                .Builder(
                    R.drawable.ic_notification,
                    context.getString(R.string.action_reply),
                    replyPendingIntent,
                ).addRemoteInput(remoteInput)
                // Android 12+: the lock screen cannot submit prompts; the user unlocks first.
                .setAuthenticationRequired(true)
                .build()
        }
    }

    private val serviceScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val serverRequestSightings = ServerRequestSightings()
    private val announcements = PendingAnnouncements()
    private var eventCollector: Job? = null
    private var statusCollector: Job? = null

    override fun onCreate() {
        super.onCreate()
        activeServiceInstance = this
        createNotificationChannels()
        startEventCollection()
        startStatusCollection()
    }

    private fun startEventCollection() {
        eventCollector =
            serviceScope.launch {
                HermesWsClient.events.map(::announcedEvent).collect { event ->
                    // Resume replays re-send open requests: only the first sighting may alert.
                    val firstServerRequestSighting =
                        event is WsEvent.ServerRequest && serverRequestSightings.onRequest(event.id)
                    if (event is WsEvent.ServerRequestCancelled) {
                        serverRequestSightings.onCancelled(event.id)
                        ReplyNotificationTracker.cancelRequestNotification(this@ChatNotificationService, event.id)
                    }
                    if (!isAppInForeground.get()) {
                        val generation = lifecycle.generation
                        if (event is WsEvent.MessageComplete) announcements.begin()
                        launch {
                            delay(ANNOUNCEMENT_DELAY_MS)
                            if (!isAppInForeground.get()) {
                                when (event) {
                                    is WsEvent.MessageComplete -> {
                                        when (
                                            val route =
                                                messageCompleteRoute(
                                                    holderSessionId = ActiveSessionHolder.activeSessionId.value,
                                                    toggleOn = AuthManager.isNotifySessionCompletions(),
                                                    eventSessionId = event.sessionId,
                                                )
                                        ) {
                                            MessageCompleteRoute.Reply -> {
                                                val targetSessionId =
                                                    event.storedSessionId
                                                        ?: ActiveSessionHolder.resolveStoredSessionId(event.sessionId)
                                                val plan =
                                                    messageCompleteNotificationPlan(
                                                        event = event,
                                                        targetSessionId = targetSessionId,
                                                        newMessageText = getString(R.string.notif_new_message),
                                                        failureText = getString(R.string.chat_reply_failed_title),
                                                    )
                                                showReplyNotification(
                                                    text = plan.text,
                                                    sessionId = plan.sessionId,
                                                    isReplyMessage = plan.isReplyMessage,
                                                    completionId = plan.completionId,
                                                    allowInlineReply = plan.allowInlineReply,
                                                    // The durable REST row for this turn, when the
                                                    // boundary armed before the prompt was submitted
                                                    // still lets us name it unambiguously. Null is a
                                                    // normal, safe outcome: the notification is then
                                                    // never auto-dismissed from REST hydration.
                                                    serverMessageId =
                                                        plan.correlationText?.let {
                                                            coalesceTurnRow(plan.sessionId, it)
                                                        },
                                                )
                                            }

                                            MessageCompleteRoute.ForeignSession -> {
                                                // Another session finished. Resolve its runtime
                                                // id to the STORED session row (the gateway's
                                                // transport id means nothing to History/chat);
                                                // without the stored id the tap would open a
                                                // blank chat, so skip instead. The notification
                                                // is plain — no inline reply, no reply-tracker
                                                // registration — and the service keeps listening
                                                // for the next completion (the opt-in demand
                                                // holds it).
                                                val ref = lookUpSession(event.sessionId)
                                                if (ref != null) {
                                                    // A failed turn must not read as success.
                                                    val failure =
                                                        replyFailureFromPayload(
                                                            event.rawPayload,
                                                            fallback =
                                                                getString(
                                                                    R.string.chat_msg_unknown_gateway_error,
                                                                ),
                                                        )
                                                    val snippet =
                                                        (failure?.details ?: event.text)
                                                            .take(100)
                                                            .replace("\n", " ")
                                                            .ifBlank { getString(R.string.notif_new_message) }
                                                    val body =
                                                        if (failure != null) {
                                                            getString(R.string.notif_session_failed, snippet)
                                                        } else {
                                                            getString(R.string.notif_session_complete, snippet)
                                                        }
                                                    showSessionCompleteNotification(ref, body)
                                                } else {
                                                    Log.w(
                                                        TAG,
                                                        "Session-complete notification skipped: no stored id for runtime ${event.sessionId}",
                                                    )
                                                }
                                            }
                                        }
                                    }

                                    is WsEvent.ClarifyRequest -> {
                                        showRequestNotification(
                                            text = getString(R.string.notif_clarification_needed),
                                            requestId = event.serverRequestId ?: event.clarifyId ?: event.sessionId,
                                            runtimeSessionId = event.sessionId,
                                        )
                                    }

                                    is WsEvent.SudoRequest -> {
                                        showRequestNotification(
                                            text = getString(R.string.notif_input_needed),
                                            requestId = event.serverRequestId ?: event.requestId ?: event.sessionId,
                                            runtimeSessionId = event.sessionId,
                                        )
                                    }

                                    is WsEvent.SecretRequest -> {
                                        val body =
                                            event.prompt?.takeIf { it.isNotBlank() }
                                                ?: event.envVar?.takeIf { it.isNotBlank() }
                                                ?: getString(R.string.notif_input_needed)
                                        showRequestNotification(
                                            text = body,
                                            requestId = event.serverRequestId ?: event.requestId ?: event.sessionId,
                                            runtimeSessionId = event.sessionId,
                                        )
                                    }

                                    is WsEvent.ApprovalRequest -> {
                                        val preview =
                                            event.description?.takeIf { it.isNotBlank() }
                                                ?: event.command?.takeIf { it.isNotBlank() }
                                                ?: getString(R.string.notif_input_needed)
                                        showRequestNotification(
                                            text = preview.take(100),
                                            requestId = event.requestId ?: event.sessionId,
                                            runtimeSessionId = event.sessionId,
                                            approval =
                                                ApprovalNotificationTarget(
                                                    null,
                                                    event.requestId,
                                                    event.sessionId,
                                                ),
                                        )
                                    }

                                    is WsEvent.ServerRequest -> {
                                        val text =
                                            when (val notice = serverRequestNotice(event.method, event.params)) {
                                                is ServerRequestNotice.Text -> {
                                                    notice.text
                                                }

                                                ServerRequestNotice.ClarificationNeeded -> {
                                                    getString(R.string.notif_clarification_needed)
                                                }

                                                ServerRequestNotice.InputNeeded -> {
                                                    getString(R.string.notif_input_needed)
                                                }

                                                null -> {
                                                    null
                                                }
                                            }
                                        if (text != null &&
                                            firstServerRequestSighting &&
                                            serverRequestSightings.isOpen(event.id)
                                        ) {
                                            showRequestNotification(
                                                text = text,
                                                requestId = event.id,
                                                runtimeSessionId = event.params["session_id"] as? String,
                                                serverRequestId = event.id,
                                                approval =
                                                    if (event.method == "approval") {
                                                        ApprovalNotificationTarget(
                                                            serverRequestId = event.id,
                                                            requestId = event.params["request_id"] as? String,
                                                            sessionId = event.params["session_id"] as? String,
                                                        )
                                                    } else {
                                                        null
                                                    },
                                            )
                                        }
                                    }

                                    is WsEvent.VaultUnlockRequest -> {
                                        showRequestNotification(
                                            text = getString(R.string.notif_input_needed),
                                            requestId = event.serverRequestId ?: event.requestId ?: event.sessionId,
                                            runtimeSessionId = event.sessionId,
                                        )
                                    }

                                    is WsEvent.VaultSaveLoginRequest -> {
                                        showRequestNotification(
                                            text = getString(R.string.notif_input_needed),
                                            requestId = event.serverRequestId ?: event.requestId ?: event.sessionId,
                                            runtimeSessionId = event.sessionId,
                                        )
                                    }

                                    is WsEvent.VaultCodeRequest -> {
                                        showRequestNotification(
                                            text = getString(R.string.notif_input_needed),
                                            requestId = event.serverRequestId ?: event.requestId ?: event.sessionId,
                                            runtimeSessionId = event.sessionId,
                                        )
                                    }

                                    else -> {}
                                }
                            }
                        }.invokeOnCompletion { cause ->
                            // The wait is over: retire the foreground service (issue #794), but not before
                            // every reply is posted. A delayed completion must not retire a newer turn/start.
                            if (event is WsEvent.MessageComplete &&
                                announcements.end() &&
                                cause == null &&
                                !isAppInForeground.get()
                            ) {
                                BackgroundConnectionController.default.onReplyCompleted(generation)
                            }
                        }
                    }
                }
            }
    }

    /**
     * Names the exact REST row this completion produced, using the turn
     * boundary armed before the prompt was submitted. Any failure to prove that
     * identity returns null — the notification is still posted, it just will not
     * be auto-dismissed from REST hydration.
     */
    private suspend fun coalesceTurnRow(
        sessionId: String?,
        completionText: String,
    ): Int? {
        if (sessionId.isNullOrBlank()) return null
        return try {
            correlateCompletedTurnRow(
                scopeId = correlationScopeId(),
                sessionId = sessionId,
                completionText = completionText,
                resolver = turnRowResolver,
            )
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
    }

    /** The live session behind the runtime id of an event, or null when the gateway cannot name it (in time). */
    private suspend fun lookUpSession(runtimeSessionId: String?): CompletedSessionRef? =
        try {
            parseActiveSessionLookup(
                HermesWsClient.call(
                    RpcMethods.SESSION_ACTIVE_LIST,
                    SessionActiveListParams(),
                    timeoutMs = ACTIVE_LIST_TIMEOUT_MS,
                ),
                runtimeSessionId.orEmpty(),
            )
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }

    private fun showReplyNotification(
        text: String,
        sessionId: String?,
        isReplyMessage: Boolean = false,
        completionId: String? = null,
        serverMessageId: Int? = null,
        allowInlineReply: Boolean = true,
    ) {
        val appLockActive =
            io.wutz.apollo.applock.AppLock
                .isEnforced()
        val builder =
            chatNotificationBuilder(
                text = text,
                lockedText = R.string.notif_locked_reply_text.takeIf { isReplyMessage },
                appLockActive = appLockActive,
                contentIntent =
                    buildContentIntent(this, sessionId, ReplyNotificationTracker.replyTag(sessionId)),
            )

        var replyGeneration: Long? = null
        if (isReplyMessage && !sessionId.isNullOrBlank() && !completionId.isNullOrBlank()) {
            val scopeId = correlationScopeId()
            val generation =
                ReplyNotificationTracker.registerPendingReply(
                    scopeId = scopeId,
                    sessionId = sessionId,
                    completionId = completionId,
                    textSnippet = text,
                    serverMessageId = serverMessageId,
                )
            replyGeneration = generation
            builder.addExtras(
                android.os.Bundle().apply {
                    putString(ReplyNotificationTracker.EXTRA_NOTIF_KIND, ReplyNotificationTracker.KIND_REPLY)
                    putString(ReplyNotificationTracker.EXTRA_SCOPE_ID, scopeId)
                    putString(ReplyNotificationTracker.EXTRA_SESSION_ID, sessionId)
                    putString(ReplyNotificationTracker.EXTRA_COMPLETION_ID, completionId)
                    putString(ReplyNotificationTracker.EXTRA_TEXT_SNIPPET, text)
                    putLong(ReplyNotificationTracker.EXTRA_GENERATION, generation)
                    serverMessageId?.let {
                        putInt(ReplyNotificationTracker.EXTRA_SERVER_MESSAGE_ID, it)
                    }
                },
            )
        } else {
            builder.addExtras(
                android.os.Bundle().apply {
                    putString(ReplyNotificationTracker.EXTRA_NOTIF_KIND, ReplyNotificationTracker.KIND_ACTION)
                },
            )
        }
        // Inline reply is omitted while AppLock is enforced.
        if (!appLockActive && allowInlineReply && !sessionId.isNullOrBlank()) {
            builder.addAction(buildInlineReplyAction(this, sessionId))
        }

        if (replyGeneration != null) {
            ReplyNotificationTracker.postReplyNotification(
                context = this,
                notification = builder.build(),
                generation = replyGeneration,
            )
        } else {
            ReplyNotificationTracker.postActionNotification(
                context = this,
                notification = builder.build(),
                sessionId = sessionId,
            )
        }
    }

    /**
     * Announces an approval, question or credential prompt. It is posted right away; when the app does not
     * know the chat behind [runtimeSessionId], the gateway is asked afterwards and only the tap changes.
     */
    private suspend fun showRequestNotification(
        text: String,
        requestId: String?,
        runtimeSessionId: String?,
        serverRequestId: String? = null,
        approval: ApprovalNotificationTarget? = null,
    ) {
        announceRequest(
            runtimeSessionId = runtimeSessionId,
            knownSessionId = ActiveSessionHolder::knownStoredSessionId,
            lookUpSessionId = { id ->
                delay(CHAT_LOOKUP_DELAY_MS)
                // Without a connection the lookup would open one just for this.
                if (HermesWsClient.isConnected) lookUpSession(id)?.storedId else null
            },
            post = { sessionId, chatUnknown ->
                ReplyNotificationTracker.postRequestNotification(
                    this,
                    buildRequestNotification(text, requestId, sessionId, serverRequestId, approval, chatUnknown),
                    requestId,
                )
            },
            complete = { sessionId ->
                ReplyNotificationTracker.completeRequestNotification(
                    this,
                    // Only the tap changes, so the replacement stays silent.
                    buildRequestNotification(text, requestId, sessionId, serverRequestId, approval, false)
                        .apply { flags = flags or Notification.FLAG_ONLY_ALERT_ONCE },
                    requestId,
                )
            },
        )
    }

    private fun buildRequestNotification(
        text: String,
        requestId: String?,
        sessionId: String?,
        serverRequestId: String?,
        approval: ApprovalNotificationTarget?,
        chatUnknown: Boolean,
    ): Notification {
        val appLockActive =
            io.wutz.apollo.applock.AppLock
                .isEnforced()
        val builder =
            chatNotificationBuilder(
                text = text,
                lockedText = null,
                appLockActive = appLockActive,
                contentIntent =
                    buildContentIntent(this, sessionId, ReplyNotificationTracker.requestTag(requestId)),
            ).addExtras(
                android.os.Bundle().apply {
                    putString(ReplyNotificationTracker.EXTRA_NOTIF_KIND, ReplyNotificationTracker.KIND_ACTION)
                    putBoolean(ReplyNotificationTracker.EXTRA_CHAT_UNKNOWN, chatUnknown)
                    serverRequestId?.let { putString(EXTRA_SERVER_REQUEST_ID, it) }
                    approval?.cardId?.let { putString(ApprovalActionReceiver.EXTRA_APPROVAL_CARD_ID, it) }
                },
            )
        // Approve once / Deny are omitted while AppLock is enforced.
        if (!appLockActive) {
            approval?.let { ApprovalActionReceiver.approvalActions(this, it).forEach(builder::addAction) }
        }
        return builder.build()
    }

    private fun chatNotificationBuilder(
        text: String,
        lockedText: Int?,
        appLockActive: Boolean,
        contentIntent: PendingIntent,
    ): NotificationCompat.Builder {
        val visibleText = if (appLockActive) getString(lockedText ?: R.string.notif_locked_action_text) else text
        return NotificationCompat
            .Builder(this, CHAT_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(getString(R.string.notif_title))
            .setContentText(visibleText)
            .setStyle(NotificationCompat.BigTextStyle().bigText(visibleText))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setGroup(CHAT_NOTIFICATION_GROUP)
            .setGroupAlertBehavior(NotificationCompat.GROUP_ALERT_CHILDREN)
            .setAutoCancel(true)
            .setContentIntent(contentIntent)
    }

    /** True when the gateway cancelled the server request [id] (timeout, interrupt, answered elsewhere). */
    internal fun isServerRequestWithdrawn(id: String): Boolean = serverRequestSightings.isWithdrawn(id)

    /**
     * A completion from a session the phone did not submit (cron, another
     * client). Fires only when "notify on session completion" is on, with the
     * session's STORED id (tap opens the real transcript) and its title when
     * the gateway reported one. Plain alert, auto-cancel; the notification
     * uses the tag overload — per-session tag with one shared id — so tags
     * never collide and no session's alert can clobber a live reply
     * notification or tombstone the tracker.
     */
    private fun showSessionCompleteNotification(
        ref: CompletedSessionRef,
        body: String,
    ) {
        val appLockActive =
            io.wutz.apollo.applock.AppLock
                .isEnforced()
        val visibleTitle =
            if (appLockActive) {
                getString(R.string.notif_title)
            } else {
                (
                    ref.title
                        ?: getString(R.string.notif_title)
                )
            }
        val visibleBody = if (appLockActive) getString(R.string.notif_locked_session_complete_text) else body
        val notification =
            NotificationCompat
                .Builder(this, CHAT_CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(visibleTitle)
                .setContentText(visibleBody)
                .setStyle(NotificationCompat.BigTextStyle().bigText(visibleBody))
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .setGroup(CHAT_NOTIFICATION_GROUP)
                .setGroupAlertBehavior(NotificationCompat.GROUP_ALERT_CHILDREN)
                .setAutoCancel(true)
                .setContentIntent(buildContentIntent(this, ref.storedId))
                .build()
        ReplyNotificationTracker.postSessionCompleteNotification(this, notification, ref.storedId)
    }

    private fun buildForegroundNotification(text: String): Notification {
        val openIntent =
            Intent(this, MainActivity::class.java).apply {
                setPackage(packageName)
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
        val builder =
            NotificationCompat
                .Builder(this, SERVICE_CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(getString(R.string.notif_title))
                .setContentText(text)
                .setPriority(NotificationCompat.PRIORITY_MIN)
                .setOngoing(true)
                .setContentIntent(
                    PendingIntent.getActivity(
                        this,
                        0,
                        openIntent,
                        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                    ),
                )

        if (AuthManager.isKeepConnectedInBackground()) {
            val stopIntent =
                Intent(this, StopKeepConnectedReceiver::class.java).apply {
                    action = StopKeepConnectedReceiver.ACTION_STOP_KEEP_CONNECTED
                    setPackage(packageName)
                }
            builder.addAction(
                R.drawable.ic_notification,
                getString(R.string.notif_action_turn_off),
                PendingIntent.getBroadcast(
                    this,
                    0,
                    stopIntent,
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                ),
            )
        }
        return builder.build()
    }

    private fun createNotificationChannels() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val serviceChannel =
                NotificationChannel(
                    SERVICE_CHANNEL_ID,
                    getString(R.string.notif_channel_service_name),
                    NotificationManager.IMPORTANCE_MIN,
                ).apply {
                    description = getString(R.string.notif_channel_service_desc)
                }

            val chatChannel =
                NotificationChannel(
                    CHAT_CHANNEL_ID,
                    getString(R.string.notif_channel_chat_name),
                    NotificationManager.IMPORTANCE_HIGH,
                ).apply {
                    description = getString(R.string.notif_channel_chat_desc)
                }

            val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            manager.createNotificationChannel(serviceChannel)
            manager.createNotificationChannel(chatChannel)
        }
    }

    override fun onStartCommand(
        intent: Intent?,
        flags: Int,
        startId: Int,
    ): Int {
        val initialDecision =
            BackgroundConnectionPolicy.evaluate(BackgroundConnectionController.defaultSnapshot(isDeparting = true))
        val initialText = resolveNotificationText(initialDecision.notificationState)
        lifecycle.onStart(
            owner = this,
            promote = {
                startForeground(NOTIFICATION_ID, buildForegroundNotification(initialText))
            },
            // Do not remove foreground status before Android accepts retirement:
            // a newer start may already be queued, but not delivered to us yet.
            stopLatest = { stopSelfResult(startId) },
        )
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        if (activeServiceInstance === this) {
            activeServiceInstance = null
        }
        lifecycle.onDestroyed(this)
        eventCollector?.cancel()
        statusCollector?.cancel()
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun startStatusCollection() {
        statusCollector =
            serviceScope.launch {
                launch {
                    NetworkMonitor.networkChanges.collect { reconcileAfterAnnouncements() }
                }
                launch {
                    // No completion arrived for these turns. Try to confirm a persisted reply via
                    // the armed REST boundary before retiring the service; fail closed when unconfirmable (#193).
                    HermesWsClient.pendingTurnsDropped.collect { dropped ->
                        if (!isAppInForeground.get() && dropped.isNotEmpty()) {
                            announcements.begin()
                            try {
                                val scopeId = correlationScopeId()
                                recoverDroppedTurnNotifications(
                                    dropped = dropped,
                                    isAppInForeground = { isAppInForeground.get() },
                                    recover = { sessionId ->
                                        recoverDroppedTurnReply(
                                            scopeId = scopeId,
                                            sessionId = sessionId,
                                            resolver = turnRowResolver,
                                        )
                                    },
                                    isAlreadyPosted = { sessionId, serverMessageId ->
                                        ReplyNotificationTracker
                                            .getActiveTarget(this@ChatNotificationService, sessionId)
                                            ?.serverMessageId == serverMessageId
                                    },
                                    newMessageText = getString(R.string.notif_new_message),
                                    postReply = { sessionId, preview, completionId, serverMessageId ->
                                        showReplyNotification(
                                            text = preview,
                                            sessionId = sessionId,
                                            isReplyMessage = true,
                                            completionId = completionId,
                                            serverMessageId = serverMessageId,
                                            allowInlineReply = true,
                                        )
                                    },
                                )
                            } finally {
                                announcements.end()
                            }
                        }
                        reconcileAfterAnnouncements()
                    }
                }
                launch {
                    HermesWsClient.connectionStatus.collect { reconcileAfterAnnouncements() }
                }
            }
    }

    /**
     * The transport disconnects as soon as the last reply has arrived, which is before this service has
     * announced it. Retiring the service on that status change would lose the notification.
     */
    private suspend fun reconcileAfterAnnouncements() {
        announcements.awaitDone()
        if (!isAppInForeground.get()) BackgroundConnectionController.default.reconcileState()
    }

    internal fun updateNotification(state: BackgroundNotificationState) {
        if (isAppInForeground.get()) return
        val text = resolveNotificationText(state)
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        manager.notify(NOTIFICATION_ID, buildForegroundNotification(text))
    }

    private fun resolveNotificationText(state: BackgroundNotificationState): String =
        when (state) {
            BackgroundNotificationState.WaitingForNetwork -> getString(R.string.notif_waiting_network)
            BackgroundNotificationState.Connecting -> getString(R.string.notif_connecting)
            BackgroundNotificationState.Reconnecting -> getString(R.string.notif_reconnecting)
            BackgroundNotificationState.WaitingForReplies -> getString(R.string.notif_waiting_replies)
            BackgroundNotificationState.ConnectedInBackground -> getString(R.string.notif_connected_in_background)
            BackgroundNotificationState.None -> getString(R.string.notif_waiting_replies)
        }
}

/**
 * Helper to start/stop the notification service from the UI layer.
 */
object NotificationHelper {
    fun start(context: Context) {
        val intent = Intent(context, ChatNotificationService::class.java)
        BackgroundConnectionController.default.onAppPause {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }
    }

    fun stop(context: Context) {
        BackgroundConnectionController.default.onAppResume()
    }

    fun setAppForeground(
        context: Context,
        foreground: Boolean,
    ) {
        ChatNotificationService.setAppForeground(foreground)
        HermesWsClient.setAppForeground(foreground)
        if (!foreground) {
            BackgroundConnectionController.default.reconcileState()
        }
    }

    fun isAppInForeground(): Boolean = ChatNotificationService.isAppInForeground()
}
