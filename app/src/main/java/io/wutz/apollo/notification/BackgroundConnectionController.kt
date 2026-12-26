package io.wutz.apollo.notification

import android.util.Log
import io.wutz.apollo.data.local.AuthManager
import io.wutz.apollo.data.remote.NetworkMonitor
import io.wutz.apollo.data.ws.HermesWsClient
import io.wutz.apollo.data.ws.HermesWsConnection

/**
 * Coordinates background connection leases and foreground service lifecycle
 * based on [BackgroundConnectionPolicy].
 */
class BackgroundConnectionController(
    private val wsClient: HermesWsConnection = HermesWsClient,
    private val snapshotProvider: (isDeparting: Boolean) -> BackgroundConnectionSnapshot = { isDeparting ->
        defaultSnapshot(isDeparting, wsClient)
    },
    private val acquireLease: () -> Unit = { wsClient.acquireBackgroundConnectionLease() },
    private val releaseLease: () -> Unit = { wsClient.releaseBackgroundConnectionLease() },
    private val requestServiceStart: (() -> Unit) -> Unit = { startAction ->
        ChatNotificationService.lifecycle.start(startAction)
    },
    private val requestServiceStop: () -> Unit = { ChatNotificationService.lifecycle.stop() },
    private val requestServiceComplete: (Long) -> Unit = { generation ->
        ChatNotificationService.lifecycle.complete(generation)
    },
    private val onNotificationStateChanged: (BackgroundNotificationState) -> Unit = { state ->
        ChatNotificationService.updateForegroundNotification(state)
    },
) {
    companion object {
        private const val TAG = "BgConnectionController"

        val default: BackgroundConnectionController by lazy { BackgroundConnectionController() }

        fun defaultSnapshot(
            isDeparting: Boolean = false,
            wsClient: HermesWsConnection = HermesWsClient,
        ): BackgroundConnectionSnapshot {
            if (AuthManager.initializationState.value != AuthManager.InitializationState.Ready) {
                return BackgroundConnectionSnapshot.ineligible(
                    appInForeground = ChatNotificationService.isAppInForeground(),
                    isDeparting = isDeparting,
                )
            }

            val status = wsClient.connectionStatus.value
            val isEligible = AuthManager.isGatedMode() || !AuthManager.getToken().isNullOrBlank()

            return BackgroundConnectionSnapshot(
                appInForeground = ChatNotificationService.isAppInForeground(),
                isDeparting = isDeparting,
                keepConnectedOptIn = AuthManager.isKeepConnectedInBackground(),
                pendingReply = wsClient.pendingReply,
                isEligibleForConnection = isEligible,
                status = status,
                isAutoReconnect = AuthManager.isAutoReconnect(),
                hasActiveNetwork = NetworkMonitor.isConnected.value,
                notifyCompletionsOptIn = AuthManager.isNotifySessionCompletions(),
            )
        }
    }

    private var currentNotificationState: BackgroundNotificationState = BackgroundNotificationState.None

    fun onAppPause(startServiceAction: () -> Unit) {
        val snapshot = snapshotProvider(true)
        val decision = BackgroundConnectionPolicy.evaluate(snapshot)

        if (!decision.shouldHoldService) {
            return
        }

        if (decision.shouldHoldPersistentLease) {
            acquireLease()
        }

        try {
            requestServiceStart(startServiceAction)
        } catch (e: Exception) {
            Log.w(TAG, "Failed to start background service, rolling back lease", e)
            if (decision.shouldHoldPersistentLease) {
                releaseLease()
            }
        }
    }

    fun onAppResume() {
        releaseLease()
        requestServiceStop()
    }

    fun onReplyCompleted(generation: Long) {
        // Another session may still owe a reply; the finished one no longer counts as pending here.
        val snapshot = snapshotProvider(false)
        val decision = BackgroundConnectionPolicy.evaluate(snapshot)

        if (decision.shouldHoldService) {
            if (decision.notificationState != currentNotificationState) {
                currentNotificationState = decision.notificationState
                onNotificationStateChanged(decision.notificationState)
            }
        } else {
            requestServiceComplete(generation)
        }
    }

    /** The persistent opt-in was turned off while backgrounded (e.g. from the notification action). */
    fun onKeepConnectedDisabled() {
        val snapshot = snapshotProvider(false)
        // Other demand (e.g. "notify session completions") may still need the
        // live connection: let the policy decide instead of releasing blindly.
        if (!snapshot.appInForeground && !BackgroundConnectionPolicy.evaluate(snapshot).shouldHoldPersistentLease) {
            releaseLease()
        }
        // Force a re-post if the service stays up (pending reply) so the action button disappears.
        currentNotificationState = BackgroundNotificationState.None
        reconcileState()
    }

    fun reconcileState() {
        val snapshot = snapshotProvider(false)
        val decision = BackgroundConnectionPolicy.evaluate(snapshot)

        if (!decision.shouldHoldService && !snapshot.appInForeground) {
            releaseLease()
            requestServiceStop()
        } else if (decision.shouldHoldService) {
            if (decision.notificationState != currentNotificationState) {
                currentNotificationState = decision.notificationState
                onNotificationStateChanged(decision.notificationState)
            }
        }
    }
}
