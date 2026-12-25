package io.wutz.apollo.data.ws

import android.util.Log
import androidx.annotation.VisibleForTesting
import io.wutz.apollo.data.remote.OkHttpProvider
import io.wutz.apollo.data.session.ActiveSessionHolder
import io.wutz.apollo.data.ws.contract.ClientCapabilitiesParams
import io.wutz.apollo.data.ws.contract.RpcMethod
import io.wutz.apollo.data.ws.contract.RpcMethods
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * One WebSocket connection to the Hermes Dashboard JSON-RPC 2.0 interface.
 * Coordinates transport, RPC correlation, replay tracking, and connection health.
 *
 * The app uses exactly one instance, [HermesWsClient]. Tests build isolated instances on their own
 * [scope] so no timer, socket or collector outlives the test (issue #32).
 *
 * @param scope owns every coroutine of this connection (collectors, heartbeat, reconnect, replay).
 * @param nowMs monotonic clock for the heartbeat and liveness checks.
 * @param json codec for frames and typed params.
 * @param auth endpoint and credentials.
 */
open class HermesWsConnection internal constructor(
    private val scope: CoroutineScope = CoroutineScope(Dispatchers.IO + SupervisorJob()),
    nowMs: () -> Long = { System.nanoTime() / 1_000_000L },
    json: Json = OkHttpProvider.json,
    auth: WsAuthSource = AuthManagerWsAuthSource(),
) {
    private companion object {
        const val TAG = "HermesWsClient"
    }

    private val outboundLock = Any()
    private val reconnectPolicy = ReconnectPolicy()

    private val parsedEvents =
        MutableSharedFlow<WsEvent>(
            extraBufferCapacity = 2048,
            onBufferOverflow = BufferOverflow.DROP_OLDEST,
        )

    val events: SharedFlow<WsEvent> = parsedEvents.asSharedFlow()

    private val _answeredPrompts = MutableSharedFlow<String>(extraBufferCapacity = 64)

    /** Request ids of approvals, questions and other prompts that were just answered from this device. */
    val answeredPrompts: SharedFlow<String> = _answeredPrompts.asSharedFlow()

    // The components are internal so tests in this module can inspect an isolated instance;
    // production code goes through the API below.
    @VisibleForTesting(otherwise = VisibleForTesting.PRIVATE)
    internal val connectionHealth =
        ConnectionHealth(
            scope = scope,
            isConnected = { transport.isConnected },
            pingRequest = { timeoutMs ->
                request(WsMethods.GATEWAY_PING, emptyMap(), timeoutMs = timeoutMs).await()
                Unit
            },
            cancelSocket = { transport.cancelSocket() },
            pendingReply = { transport.pendingReply },
            nowMs = nowMs,
            log = { Log.w(TAG, it) },
            debugLog = { Log.d(TAG, it) },
        )

    @VisibleForTesting(otherwise = VisibleForTesting.PRIVATE)
    internal val replayTracker =
        ReplayTracker(
            scope = scope,
            fetchEventsSince = {
                call(RpcMethods.SESSION_EVENTS_SINCE, it, timeoutMs = 10_000L)
            },
            emitEvent = { parsedEvents.tryEmit(it) },
            resolveStoredSessionId = ::resolveStoredSessionId,
            onReplayFailure = { sid, e -> Log.w(TAG, "Replay failed for session $sid: ${e.message}") },
            activeSessionId = { ActiveSessionHolder.lastActiveSessionId },
        )

    @VisibleForTesting(otherwise = VisibleForTesting.PRIVATE)
    internal val rpcChannel: RpcChannel =
        RpcChannel(
            scope = scope,
            json = json,
            sendRequest = { request, onSent -> transport.send(request, onSent = onSent, queueIfDisconnected = true) },
            sendFrame = { frameJson -> transport.sendDirectFrame(frameJson) },
            removeQueuedMessage = { transport.removeQueuedMessage(it) },
            onIdleCheck = { transport.disconnectIfIdleInBackground() },
            logRejected = { method, id -> Log.w(TAG, "Rejecting pending request on disconnect: $method (id=$id)") },
            outboundLock = outboundLock,
            onResult = { id -> transport.onRpcResult(id) },
            onError = { id -> transport.onRpcError(id) },
            resolveStoredSessionId = ::resolveStoredSessionId,
            logParseFailure = { e -> Log.e(TAG, "Failed to parse message: ${e.javaClass.simpleName}") },
            decorateParams = { method, params -> WsProfileParams.decorate(method, params) },
        )

    @VisibleForTesting(otherwise = VisibleForTesting.PRIVATE)
    internal val transport: WsTransport =
        WsTransport(
            scope = scope,
            auth = auth,
            json = json,
            outboundLock = outboundLock,
            reconnectPolicy = reconnectPolicy,
            connectionHealth = connectionHealth,
            replayTracker = replayTracker,
            rpcChannel = rpcChannel,
            onRawMessage = { rawFrame ->
                rpcChannel.handleIncomingFrame(rawFrame, replayTracker) { event -> parsedEvents.tryEmit(event) }
            },
            onRequestAccepted = { request ->
                if (request.method.endsWith(".respond")) {
                    // Old gateways do not name the request; then it is the only one of its session.
                    val id = request.params["request_id"] ?: request.params["session_id"]
                    (id as? JsonPrimitive)?.contentOrNull?.let(_answeredPrompts::tryEmit)
                }
            },
        )

    val connectionStatus: StateFlow<ConnectionStatus> = transport.connectionStatus

    /** The stored id also for chats that are not on screen: several can be waiting for a reply. */
    private fun resolveStoredSessionId(sessionId: String?): String? =
        sessionId?.let(ActiveSessionHolder::knownStoredSessionId)
            ?: ActiveSessionHolder.resolveStoredSessionId(sessionId)

    val pendingReply: Boolean get() = transport.pendingReply

    /** See [WsTransport.pendingTurnsDropped]. */
    internal val pendingTurnsDropped: SharedFlow<List<DroppedPendingTurn>> = transport.pendingTurnsDropped

    var lastPongTimestamp: Long by connectionHealth::lastPongTimestamp
        private set

    val isHealthy: Boolean get() = connectionHealth.isHealthy
    val lastLatencyMs: StateFlow<Long?> = connectionHealth.lastLatencyMs

    suspend fun ping(timeoutMs: Long = ConnectionHealth.LIVENESS_PROBE_TIMEOUT_MS): Long =
        connectionHealth.ping(timeoutMs)

    private val _credentialWarning = MutableStateFlow<String?>(null)
    val credentialWarning: StateFlow<String?> = _credentialWarning.asStateFlow()

    fun clearCredentialWarning() {
        _credentialWarning.value = null
    }

    init {
        scope.launch {
            parsedEvents.collect { transport.observeEvent(it) }
        }
        scope.launch {
            events.collect { event ->
                val data: Map<String, Any?>? =
                    when (event) {
                        is WsEvent.GatewayReady -> event.data
                        is WsEvent.SessionInfo -> event.data
                        else -> null
                    }
                val warning = data?.get("credential_warning") as? String
                if (!warning.isNullOrBlank()) _credentialWarning.value = warning
            }
        }
        scope.launch {
            events.filterIsInstance<WsEvent.ChangeEvent>().collect { ChangeEventHub.emit(it) }
        }
        scope.launch {
            events.collect { event ->
                if (event is WsEvent.GatewayReady) {
                    runCatching {
                        send(
                            RpcMethods.CLIENT_CAPABILITIES.name,
                            rpcChannel.encodeParams(
                                RpcMethods.CLIENT_CAPABILITIES,
                                ClientCapabilitiesParams(serverRequests = true),
                            ),
                            onSent = { id -> rpcChannel.registerCapabilityRequest(id) },
                            queueIfDisconnected = false,
                        )
                    }
                    val epoch = event.data?.get("replay_epoch") as? String
                    replayTracker.updateEpoch(epoch)
                }
            }
        }
    }

    val isConnected: Boolean get() = transport.isConnected

    val isAppInForeground: Boolean get() = transport.isAppInForeground

    fun setAppForeground(foreground: Boolean) = transport.setAppForeground(foreground)

    fun acquireExternalActivityConnectionLease() = transport.acquireExternalActivityConnectionLease()

    fun releaseExternalActivityConnectionLease() = transport.releaseExternalActivityConnectionLease()

    fun acquireBackgroundConnectionLease() = transport.acquireBackgroundConnectionLease()

    fun releaseBackgroundConnectionLease() = transport.releaseBackgroundConnectionLease()

    private fun openSocket() = transport.openSocket()

    fun connect() = transport.connect()

    fun reconnectForNetworkChange(
        networkAvailable: Boolean = io.wutz.apollo.data.remote.NetworkMonitor.isConnected.value,
        openReplacement: () -> Unit = ::openSocket,
    ) = transport.reconnectForNetworkChange(networkAvailable, openReplacement)

    internal suspend fun refreshWsTicketIfNeeded(generation: Int): Boolean =
        transport.refreshWsTicketIfNeeded(generation)

    internal suspend fun mintWsTicket(): String? = transport.mintWsTicket()

    internal suspend fun mintWsCredential(): WsCredentialResult = transport.mintWsCredential()

    fun disconnect(clearPendingMessages: Boolean = false) = transport.disconnect(clearPendingMessages)

    internal fun request(
        method: String,
        params: Map<String, Any> = emptyMap(),
        timeoutMs: Long = HermesWsClient.REQUEST_TIMEOUT_MS,
        suppressErrorEvent: Boolean = false,
    ): CompletableDeferred<Any?> = rpcChannel.request(method, params, timeoutMs, suppressErrorEvent)

    fun <P, R> requestTyped(
        method: RpcMethod<P, R>,
        params: P,
        timeoutMs: Long = HermesWsClient.REQUEST_TIMEOUT_MS,
        suppressErrorEvent: Boolean = false,
    ): CompletableDeferred<Any?> =
        request(method.name, rpcChannel.encodeParams(method, params), timeoutMs, suppressErrorEvent)

    suspend fun <P, R> call(
        method: RpcMethod<P, R>,
        params: P,
        timeoutMs: Long = HermesWsClient.REQUEST_TIMEOUT_MS,
        suppressErrorEvent: Boolean = false,
    ): R = rpcChannel.awaitResult(method, requestTyped(method, params, timeoutMs, suppressErrorEvent))

    fun rejectAllPending(
        error: HermesWsClient.HermesRpcException =
            HermesWsClient.HermesRpcException("Connection lost — request cancelled"),
    ) = rpcChannel.rejectAllPending(error)

    fun respondToServerRequest(
        id: String,
        result: JsonElement,
    ): Boolean = rpcChannel.respondToServerRequest(id, result).also { if (it) _answeredPrompts.tryEmit(id) }

    fun respondToServerRequestError(
        id: String,
        code: Int,
        message: String,
    ): Boolean = rpcChannel.respondToServerRequestError(id, code, message)

    internal fun send(
        method: String,
        params: Map<String, Any> = emptyMap(),
        onSent: ((String) -> Unit)? = null,
    ): String = send(method, params, onSent, queueIfDisconnected = true)

    fun <P, R> send(
        method: RpcMethod<P, R>,
        params: P,
        onSent: ((String) -> Unit)? = null,
    ): String = send(method.name, rpcChannel.encodeParams(method, params), onSent)

    private fun send(
        method: String,
        params: Map<String, Any>,
        onSent: ((String) -> Unit)?,
        queueIfDisconnected: Boolean,
    ): String =
        transport.send(
            rpcChannel.createRequest(method, params),
            onSent = onSent,
            queueIfDisconnected = queueIfDisconnected,
        )

    fun sendMessage(
        sessionId: String,
        text: String,
        onSent: ((String) -> Unit)? = null,
        queued: Boolean = false,
    ): String = transport.sendMessage(sessionId, text, onSent, queued)

    fun sendRedirect(
        sessionId: String,
        text: String,
        onSent: ((String) -> Unit)? = null,
    ): String = transport.sendRedirect(sessionId, text, onSent)
}
