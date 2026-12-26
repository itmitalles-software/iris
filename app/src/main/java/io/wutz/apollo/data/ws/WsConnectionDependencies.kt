package io.wutz.apollo.data.ws

import android.util.Log
import io.wutz.apollo.data.remote.NetworkMonitor
import io.wutz.apollo.data.remote.OkHttpProvider
import io.wutz.apollo.data.session.ActiveSessionHolder
import kotlinx.coroutines.flow.Flow
import okhttp3.WebSocket

/** Connectivity signals consumed by a [HermesWsConnection] / [WsTransport] (issue #32 stage 2). */
internal interface WsNetworkSource {
    val isConnected: Boolean
    val networkChanges: Flow<Boolean>
    val transportChanges: Flow<Unit>
}

internal object NetworkMonitorWsNetworkSource : WsNetworkSource {
    override val isConnected: Boolean get() = NetworkMonitor.isConnected.value
    override val networkChanges: Flow<Boolean> get() = NetworkMonitor.networkChanges
    override val transportChanges: Flow<Unit> get() = NetworkMonitor.transportChanges
}

/** Active-session mirror consumed by a [HermesWsConnection] / [WsTransport] (issue #32 stage 2). */
internal interface WsSessionState {
    val lastActiveSessionId: String?

    fun knownStoredSessionId(sessionId: String): String?

    fun resolveStoredSessionId(sessionId: String?): String?

    fun resolveRuntimeSessionId(sessionId: String): String?

    fun clear()

    fun forgetAll()
}

internal object ActiveSessionHolderWsSessionState : WsSessionState {
    override val lastActiveSessionId: String? get() = ActiveSessionHolder.lastActiveSessionId

    override fun knownStoredSessionId(sessionId: String): String? = ActiveSessionHolder.knownStoredSessionId(sessionId)

    override fun resolveStoredSessionId(sessionId: String?): String? =
        ActiveSessionHolder.resolveStoredSessionId(sessionId)

    override fun resolveRuntimeSessionId(sessionId: String): String? =
        ActiveSessionHolder.resolveRuntimeSessionId(sessionId)

    override fun clear() = ActiveSessionHolder.clear()

    override fun forgetAll() = ActiveSessionHolder.forgetAll()
}

/** Logging sink for a [HermesWsConnection] / [WsTransport] so JVM tests need no static `Log` mock. */
internal interface WsLogger {
    fun d(message: String)

    fun i(message: String)

    fun w(message: String)

    fun w(
        message: String,
        cause: Throwable,
    )

    fun e(
        message: String,
        cause: Throwable? = null,
    )
}

internal class AndroidWsLogger(
    private val tag: String = "HermesWsClient",
) : WsLogger {
    override fun d(message: String) {
        Log.d(tag, message)
    }

    override fun i(message: String) {
        Log.i(tag, message)
    }

    override fun w(message: String) {
        Log.w(tag, message)
    }

    override fun w(
        message: String,
        cause: Throwable,
    ) {
        Log.w(tag, message, cause)
    }

    override fun e(
        message: String,
        cause: Throwable?,
    ) {
        if (cause != null) Log.e(tag, message, cause) else Log.e(tag, message)
    }
}

internal object NoOpWsLogger : WsLogger {
    override fun d(message: String) = Unit

    override fun i(message: String) = Unit

    override fun w(message: String) = Unit

    override fun w(
        message: String,
        cause: Throwable,
    ) = Unit

    override fun e(
        message: String,
        cause: Throwable?,
    ) = Unit
}

/** Lazy factory so constructing a connection never forces [OkHttpProvider] initialization. */
internal fun defaultWebSocketFactory(): WebSocket.Factory =
    WebSocket.Factory { request, listener ->
        OkHttpProvider.websocket.newWebSocket(request, listener)
    }
