package io.wutz.apollo.data.ws

import androidx.annotation.VisibleForTesting
import io.wutz.apollo.BuildConfig
import io.wutz.apollo.data.model.ActiveSessionsResponse
import io.wutz.apollo.data.remote.WsTicketResult
import io.wutz.apollo.data.remote.await
import io.wutz.apollo.data.ws.contract.PromptSubmitParams
import io.wutz.apollo.data.ws.contract.RpcMethods
import io.wutz.apollo.data.ws.contract.SessionActiveListParams
import io.wutz.apollo.data.ws.contract.SessionCorrectionParams
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.decodeFromJsonElement
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.utf8Size
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/** A minted side-socket credential, or a failure flagged [retryable] when it is transient. */
internal data class WsCredentialResult(
    val credential: String?,
    val retryable: Boolean,
)

/** A pending turn dropped because it ended without delivering `message.complete`. */
internal data class DroppedPendingTurn(
    val runtimeSessionId: String,
    val storedSessionId: String?,
)

/**
 * Socket lifecycle, authentication, outbound queueing, and network transport management.
 *
 * Extracted from [HermesWsClient] (issue #1376); one per [HermesWsConnection].
 */
internal class WsTransport(
    private val scope: CoroutineScope,
    private val auth: WsAuthSource,
    private val json: Json,
    private val outboundLock: Any,
    private val reconnectPolicy: ReconnectPolicy,
    private val connectionHealth: ConnectionHealth,
    private val replayTracker: ReplayTracker,
    private val rpcChannel: RpcChannel,
    private val onRawMessage: (String) -> Unit,
    private val onRequestAccepted: (JsonRpcRequest) -> Unit = {},
    private val network: WsNetworkSource = NetworkMonitorWsNetworkSource,
    private val webSocketFactory: WebSocket.Factory = defaultWebSocketFactory(),
    private val sessionState: WsSessionState = ActiveSessionHolderWsSessionState,
    private val logger: WsLogger = AndroidWsLogger(),
) {
    companion object {
        private const val MAX_OUTBOUND_MESSAGE_BYTES = 16 * 1024 * 1024
        private const val OUTBOUND_DRAIN_TIMEOUT_MS = 60_000L
        private const val HTTP_UNAUTHORIZED = 401

        /** Grace before a turn that may have ended unnoticed is checked against the gateway. */
        private const val TURN_CHECK_DELAY_MS = 10_000L

        /** How often turns that keep the app waiting in the background are checked again. */
        private const val TURN_RECHECK_DELAY_MS = 5 * 60_000L
        private const val TURN_CHECK_TIMEOUT_MS = 15_000L

        /** `session.active_list` states in which a turn is still running or about to start. */
        private val BUSY_SESSION_STATES = setOf("working", "waiting", "starting")
    }

    /** One reply the user waits for. A new prompt in the same session gets a new instance. */
    private class PendingTurn(
        @Volatile var started: Boolean,
    )

    private val connectionGeneration = AtomicInteger(0)
    private val connected = AtomicBoolean(false)
    private val intentionalClose = AtomicBoolean(false)
    private val acceptQueuedMessages = AtomicBoolean(true)
    private val appInForeground = AtomicBoolean(true)
    private val externalActivityConnectionLease = AtomicBoolean(false)
    private val backgroundConnectionLease = AtomicBoolean(false)
    private val messageQueue = ConcurrentLinkedQueue<String>()
    private val queuedMessagesById = ConcurrentHashMap<String, String>()

    @Volatile
    private var webSocket: WebSocket? = null

    @Volatile
    private var closingSocket: WebSocket? = null

    @Volatile
    private var reconnectJob: Job? = null

    @Volatile
    private var outboundDrainJob: Job? = null

    /** In-flight handshakes from [openSocket]; [disconnect] cancels them. */
    private val openSocketJobs: MutableSet<Job> = ConcurrentHashMap.newKeySet()

    private val networkCollectorStarted = AtomicBoolean(false)

    private val _connectionStatus = MutableStateFlow(ConnectionStatus.DISCONNECTED)
    val connectionStatus: StateFlow<ConnectionStatus> = _connectionStatus.asStateFlow()

    /** Turns that still owe a reply, by runtime session id; "" for a gateway that does not tag its events. */
    private val pendingTurns = ConcurrentHashMap<String, PendingTurn>()

    /** Session of every `prompt.submit` that is not answered yet, by request id. */
    private val pendingPromptSubmits = ConcurrentHashMap<String, String>()

    @Volatile
    private var turnCheckJob: Job? = null

    /** True while any session still owes a reply. */
    val pendingReply: Boolean get() = pendingTurns.isNotEmpty()

    private val _pendingTurnsDropped = MutableSharedFlow<List<DroppedPendingTurn>>(extraBufferCapacity = 8)

    /** Fires when pending turns turned out to be over although their completion never arrived. */
    val pendingTurnsDropped: SharedFlow<List<DroppedPendingTurn>> = _pendingTurnsDropped.asSharedFlow()

    val isConnected: Boolean get() = connected.get()

    val isAppInForeground: Boolean get() = appInForeground.get()

    fun setAppForeground(foreground: Boolean) {
        appInForeground.set(foreground)
        if (!foreground) {
            disconnectIfIdleInBackground()
            if (isConnected) connectionHealth.onConnectionModeChanged()
            if (pendingReply) checkPendingTurnsLater()
            return
        }
        if (isConnected) connectionHealth.onConnectionModeChanged()
        connectionHealth.probeLivenessOnWake()
    }

    fun acquireExternalActivityConnectionLease() {
        externalActivityConnectionLease.set(true)
    }

    fun releaseExternalActivityConnectionLease() {
        externalActivityConnectionLease.set(false)
        disconnectIfIdleInBackground()
    }

    fun acquireBackgroundConnectionLease() {
        backgroundConnectionLease.set(true)
    }

    fun releaseBackgroundConnectionLease() {
        backgroundConnectionLease.set(false)
        disconnectIfIdleInBackground()
    }

    internal fun hasBackgroundConnectionLease(): Boolean = backgroundConnectionLease.get()

    fun disconnectIfIdleInBackground() {
        synchronized(outboundLock) {
            if (!appInForeground.get() &&
                !externalActivityConnectionLease.get() &&
                !backgroundConnectionLease.get() &&
                !pendingReply &&
                !rpcChannel.hasPendingCalls() &&
                messageQueue.isEmpty()
            ) {
                disconnect()
            }
        }
    }

    fun connect() {
        if (networkCollectorStarted.compareAndSet(false, true)) {
            scope.launch {
                network.networkChanges.collect { networkAvailable ->
                    reconnectForNetworkChange(networkAvailable)
                }
            }
            scope.launch {
                network.transportChanges.collect {
                    connectionHealth.probeLivenessOnTransportChange(
                        onFailureAction = { cancelSocket() },
                    )
                }
            }
        }
        var socketToCancel: WebSocket? = null
        val shouldOpen =
            synchronized(outboundLock) {
                acceptQueuedMessages.set(true)
                if (_connectionStatus.value == ConnectionStatus.AUTH_EXPIRED) {
                    connectionGeneration.incrementAndGet()
                    reconnectJob?.cancel()
                    reconnectJob = null
                    outboundDrainJob?.cancel()
                    outboundDrainJob = null
                    socketToCancel = webSocket
                    webSocket = null
                    closingSocket = null
                    connected.set(false)
                    connectionHealth.stop()
                }
                if (connected.get()) {
                    logger.d("Already connected — skipping")
                    return@synchronized false
                }
                if (_connectionStatus.value == ConnectionStatus.CONNECTING ||
                    _connectionStatus.value == ConnectionStatus.RECONNECTING
                ) {
                    logger.d("Connection already in flight (${_connectionStatus.value}) — skipping")
                    return@synchronized false
                }
                // An explicit connect follows successful authentication and is
                // therefore allowed to leave the terminal AUTH_EXPIRED state.
                intentionalClose.set(false)
                _connectionStatus.value = ConnectionStatus.CONNECTING
                reconnectPolicy.reset()
                true
            }
        if (socketToCancel != null) {
            rpcChannel.rejectAllPending()
            socketToCancel.cancel()
        }
        if (shouldOpen) openSocket()
    }

    fun reconnectForNetworkChange(
        networkAvailable: Boolean = network.isConnected,
        openReplacement: () -> Unit = ::openSocket,
    ) {
        val socketToCancel: WebSocket?
        val shouldOpen: Boolean
        synchronized(outboundLock) {
            if (intentionalClose.get() || _connectionStatus.value == ConnectionStatus.AUTH_EXPIRED) {
                return
            }
            logger.d("Default network changed — reconnecting WebSocket")
            reconnectPolicy.reset()
            reconnectJob?.cancel()
            reconnectJob = null
            outboundDrainJob?.cancel()
            outboundDrainJob = null
            connectionGeneration.incrementAndGet()
            socketToCancel = webSocket
            webSocket = null
            closingSocket = null
            connected.set(false)
            connectionHealth.stop()
            shouldOpen = networkAvailable && auth.isAutoReconnect()
            _connectionStatus.value =
                when {
                    !networkAvailable -> ConnectionStatus.NO_NETWORK
                    shouldOpen -> ConnectionStatus.RECONNECTING
                    else -> ConnectionStatus.DISCONNECTED
                }
            rpcChannel.rejectAllPending()
        }
        socketToCancel?.cancel()
        if (shouldOpen) openReplacement()
    }

    suspend fun refreshWsTicketIfNeeded(generation: Int): Boolean {
        val isGated =
            try {
                auth.isTicketGated()
            } catch (_: IllegalStateException) {
                // serverStore not initialized yet (transient early call); treat
                // as loopback so a stale-token refresh still runs. Log so a real
                // misconfiguration isn't silently swallowed.
                logger.w("serverStore uninitialized during WS handshake; assuming non-gated")
                false
            }
        if (!isGated) {
            // The loopback dashboard token is regenerated on every server
            // restart. Refresh it before each WebSocket handshake so automatic
            // reconnect does not get stuck in AUTH_EXPIRED with a stale token.
            val token =
                try {
                    auth.refreshDashboardToken()
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
            synchronized(outboundLock) {
                if (isCurrentGeneration(generation) && token != null) {
                    runCatching { auth.setToken(token) }
                }
            }
            return true
        }

        val ticketResult = requestWsTicket()
        if (!ticketResult.ticket.isNullOrBlank()) {
            synchronized(outboundLock) {
                if (!isCurrentGeneration(generation)) return false
                auth.setToken(ticketResult.ticket)
            }
            if (BuildConfig.DEBUG) logger.d("WS ticket refreshed")
            return true
        }
        val status =
            when {
                ticketResult.isTransient -> ConnectionStatus.RECONNECTING
                ticketResult.httpCode == 401 || ticketResult.httpCode == 403 -> ConnectionStatus.AUTH_EXPIRED
                else -> ConnectionStatus.DISCONNECTED
            }
        return handleWsTicketRefreshFailure(status, generation)
    }

    suspend fun mintWsTicket(): String? = mintWsCredential().credential

    /**
     * Fresh credential for a side socket, plus whether a failure is worth retrying:
     * network errors, timeouts, 408/429 and 5xx are transient; a rejected session
     * (401/403) or a missing token is not.
     */
    suspend fun mintWsCredential(): WsCredentialResult {
        val isGated =
            try {
                auth.isTicketGated()
            } catch (_: IllegalStateException) {
                false
            }
        if (!isGated) {
            auth.refreshDashboardToken()
            return WsCredentialResult(auth.getToken(), retryable = false)
        }
        val result = requestWsTicket()
        return WsCredentialResult(result.ticket, retryable = result.isTransient)
    }

    private data class TicketRequestResult(
        val ticket: String?,
        val httpCode: Int?,
        val exception: Boolean = false,
    ) {
        /** A network failure or a status that says "try again later". */
        val isTransient: Boolean
            get() = exception || httpCode == 408 || httpCode == 429 || (httpCode != null && httpCode >= 500)
    }

    private suspend fun requestWsTicket(): TicketRequestResult {
        try {
            return when (val result = auth.mintTicket()) {
                is WsTicketResult.Success -> {
                    TicketRequestResult(result.ticket, null)
                }

                is WsTicketResult.HttpError -> {
                    logger.w("WS ticket mint failed: HTTP ${result.code}")
                    TicketRequestResult(null, result.code)
                }

                WsTicketResult.InvalidTicket -> {
                    logger.w("WS ticket mint failed: unparseable ticket response")
                    TicketRequestResult(null, null)
                }

                is WsTicketResult.ConnectionFailed -> {
                    logger.w("WS ticket mint failed: ${result.cause.javaClass.simpleName}", result.cause)
                    TicketRequestResult(null, null, exception = true)
                }
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            // Include the stack: the exception class alone (e.g.
            // NetworkOnMainThreadException) can't show WHICH caller on what
            // thread tripped the mint (main-scope kanban events connect vs
            // the WS reconnect path).
            logger.w("WS ticket mint failed: ${e.javaClass.simpleName}", e)
            return TicketRequestResult(null, null, exception = true)
        }
    }

    private fun handleWsTicketRefreshFailure(
        status: ConnectionStatus,
        generation: Int,
    ): Boolean {
        synchronized(outboundLock) {
            if (!isCurrentGeneration(generation)) return false
            _connectionStatus.value = status
            if (status == ConnectionStatus.RECONNECTING) scheduleReconnect()
        }
        return false
    }

    fun disconnect(clearPendingMessages: Boolean = false) {
        if (clearPendingMessages) sessionState.forgetAll() else sessionState.clear()
        synchronized(outboundLock) {
            intentionalClose.set(true)
            acceptQueuedMessages.set(!clearPendingMessages)
            connectionGeneration.incrementAndGet()
            reconnectJob?.cancel()
            reconnectJob = null
            outboundDrainJob?.cancel()
            outboundDrainJob = null
            openSocketJobs.forEach { it.cancel() }
            connectionHealth.cancelForegroundProbe()
            connectionHealth.stop()
            webSocket?.close(1000, "Client closed")
            webSocket = null
            closingSocket = null
            rpcChannel.clearCapabilityRequests()
            if (clearPendingMessages) {
                backgroundConnectionLease.set(false)
                messageQueue.clear()
                queuedMessagesById.clear()
                pendingPromptSubmits.clear()
                pendingTurns.clear()
                replayTracker.clear()
                rpcChannel.rejectAllPending(HermesWsClient.HermesRpcException("Disconnected"))
            }
            connected.set(false)
            _connectionStatus.value = ConnectionStatus.DISCONNECTED
        }
    }

    fun cancelSocket() {
        synchronized(outboundLock) {
            if (connected.get()) webSocket?.cancel()
        }
    }

    fun sendDirectFrame(frameJson: String): Boolean =
        synchronized(outboundLock) {
            val ws = webSocket
            if (ws == null || !connected.get()) false else ws.send(frameJson)
        }

    fun send(
        request: JsonRpcRequest,
        onSent: ((String) -> Unit)? = null,
        queueIfDisconnected: Boolean = true,
    ): String {
        val id = request.id
        val method = request.method
        val json = rpcChannel.encodeRequest(request)
        if (BuildConfig.DEBUG) {
            logger.d(formatSafeOutgoingFrameLog(id, method, request.params.keys, json.length, queued = false))
        }
        var reconnect = false
        var accepted = false
        synchronized(outboundLock) {
            val ws = webSocket
            if (ws != null && connected.get()) {
                // Never replay send(true): the server may have executed it even if its response is lost.
                if (ws.send(json)) {
                    accepted = true
                    onSent?.invoke(id)
                } else {
                    if (webSocket !== ws || !acceptQueuedMessages.get()) return@synchronized
                    if (queueIfDisconnected && isRetryableMessage(json)) {
                        accepted = true
                        onSent?.invoke(id)
                        logger.w("WS rejected outgoing message — queuing for reconnect")
                        queueMessage(id, json)
                        recoverRejectedSocket(ws)
                    } else {
                        logger.w("WS rejected oversized outgoing message — not retrying")
                    }
                }
            } else if (acceptQueuedMessages.get() && queueIfDisconnected) {
                if (isRetryableMessage(json)) {
                    accepted = true
                    onSent?.invoke(id)
                    logger.d("WS disconnected — queuing message")
                    queueMessage(id, json)
                    reconnect = true
                } else {
                    logger.w("WS disconnected with oversized outgoing message — not queueing")
                }
            }
            if (accepted && method == WsMethods.PROMPT_SUBMIT) {
                val key = turnKey((request.params["session_id"] as? JsonPrimitive)?.contentOrNull)
                pendingPromptSubmits[id] = key
                pendingTurns[key] = PendingTurn(started = pendingTurns[key]?.started == true)
            }
        }
        if (accepted) onRequestAccepted(request)
        if (reconnect) connect()
        return id
    }

    /** Returns whether [id] was still waiting here, that is, it never went out to the server. */
    fun removeQueuedMessage(id: String): Boolean =
        synchronized(outboundLock) {
            queuedMessagesById.remove(id)?.also(messageQueue::remove) != null
        }

    fun onRpcResult(id: String) {
        synchronized(outboundLock) {
            pendingPromptSubmits.remove(id)
        }
    }

    fun onRpcError(id: String) {
        synchronized(outboundLock) {
            val key = pendingPromptSubmits.remove(id) ?: return
            // A rejected follow-up does not end the turn that is already running.
            if (pendingTurns[key]?.started == false && !pendingPromptSubmits.containsValue(key)) {
                pendingTurns.remove(key)
                disconnectIfIdleInBackground()
            }
        }
    }

    /** Pending turns are kept by runtime id; a prompt addressed to the stored id counts for its runtime. */
    private fun turnKey(sessionId: String?): String =
        sessionId?.let { sessionState.resolveRuntimeSessionId(it) ?: it }.orEmpty()

    fun observeEvent(event: WsEvent) {
        when (event) {
            is WsEvent.MessageStart -> {
                onTurnActivity(event.sessionId)
            }

            is WsEvent.MessageToken -> {
                onTurnActivity(event.sessionId)
            }

            is WsEvent.ThinkingDelta -> {
                onTurnActivity(event.sessionId)
            }

            is WsEvent.ReasoningDelta -> {
                onTurnActivity(event.sessionId)
            }

            is WsEvent.ToolStart -> {
                onTurnActivity(event.sessionId)
            }

            is WsEvent.MessageComplete -> {
                onTurnEnded(event.sessionId)
            }

            is WsEvent.TranscriptResyncRequired -> {
                event.completion?.let { onTurnEnded(it.sessionId) }
            }

            is WsEvent.SessionReclaimed -> {
                if (!event.sessionId.isNullOrBlank()) onTurnEnded(event.sessionId)
            }

            // Refused before it started: such a turn may end without a completion.
            is WsEvent.GatewayError -> {
                if (pendingTurns[turnKey(event.sessionId)]?.started == false) checkPendingTurnsLater()
            }

            is WsEvent.SessionInfo -> {
                if (event.data?.get("running") == false && pendingTurns.containsKey(turnKey(event.sessionId))) {
                    checkPendingTurnsLater()
                }
            }

            else -> {}
        }
    }

    private fun onTurnActivity(sessionId: String?) {
        val key = turnKey(sessionId)
        if (pendingTurns[key]?.started == true) return
        synchronized(outboundLock) {
            pendingTurns.getOrPut(key) { PendingTurn(started = true) }.started = true
        }
    }

    /** Settles only the turn of [sessionId]; a completion without an id cannot be told apart and settles all. */
    private fun onTurnEnded(sessionId: String?) {
        synchronized(outboundLock) {
            if (sessionId.isNullOrBlank()) pendingTurns.clear() else pendingTurns.remove(turnKey(sessionId))
            disconnectIfIdleInBackground()
        }
    }

    /**
     * Asks the gateway which sessions are still busy and drops the pending turns of all others. A turn can
     * end without its completion reaching us (gateway restart, lost prompt, uncovered replay gap); it must
     * not keep the socket and the "waiting for replies" service alive forever.
     */
    private fun checkPendingTurnsLater(delayMs: Long = TURN_CHECK_DELAY_MS) {
        synchronized(outboundLock) {
            turnCheckJob?.cancel()
            turnCheckJob =
                scope.launch {
                    delay(delayMs)
                    dropEndedTurns()
                    if (pendingReply && isConnected && !appInForeground.get()) {
                        checkPendingTurnsLater(TURN_RECHECK_DELAY_MS)
                    }
                }
        }
    }

    private suspend fun dropEndedTurns() {
        val candidates = pendingTurns.toMap()
        // Without a connection the next one checks again; the request must not open one itself.
        if (candidates.isEmpty() || !isConnected) return
        val sessions =
            try {
                val result =
                    rpcChannel.call(
                        RpcMethods.SESSION_ACTIVE_LIST,
                        SessionActiveListParams(),
                        timeoutMs = TURN_CHECK_TIMEOUT_MS,
                        suppressErrorEvent = true,
                    )
                json.decodeFromJsonElement<ActiveSessionsResponse>(result).sessions
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logger.w("Could not check pending turns: ${e.javaClass.simpleName}")
                return
            }
        val busy = sessions.filter { it.status?.trim()?.lowercase() in BUSY_SESSION_STATES }.map { it.id?.trim() }
        val storedByRuntime =
            sessions
                .mapNotNull { session ->
                    val id = session.id?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
                    val stored = session.sessionKey?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
                    id to stored
                }.toMap()
        val dropped: List<DroppedPendingTurn>
        synchronized(outboundLock) {
            val ended =
                candidates.filter { (key, turn) ->
                    key !in busy && !pendingPromptSubmits.containsValue(key) && pendingTurns.remove(key, turn)
                }
            if (ended.isEmpty()) return
            dropped =
                ended.keys.map { key ->
                    val nonBlankKey = key.takeIf { it.isNotBlank() }
                    DroppedPendingTurn(
                        runtimeSessionId = key,
                        storedSessionId =
                            storedByRuntime[key]
                                ?: nonBlankKey?.let(sessionState::knownStoredSessionId)
                                ?: sessionState.resolveStoredSessionId(nonBlankKey),
                    )
                }
            disconnectIfIdleInBackground()
        }
        _pendingTurnsDropped.tryEmit(dropped)
    }

    private fun isRetryableMessage(json: String): Boolean {
        if (json.length > MAX_OUTBOUND_MESSAGE_BYTES) return false
        if (json.length <= MAX_OUTBOUND_MESSAGE_BYTES / 4) return true
        return json.utf8Size() <= MAX_OUTBOUND_MESSAGE_BYTES.toLong()
    }

    private fun queueMessage(
        id: String,
        json: String,
    ) {
        if (queuedMessagesById.putIfAbsent(id, json) == null) messageQueue.add(json)
    }

    private fun markQueuedMessageSent(json: String) {
        queuedMessagesById.entries.removeIf { it.value == json }
    }

    private fun recoverRejectedSocket(ws: WebSocket) {
        connected.set(false)
        if (closingSocket === ws) return
        _connectionStatus.value = ConnectionStatus.RECONNECTING
        if (ws.queueSize() == 0L) {
            ws.cancel()
            scheduleReconnect()
            return
        }
        if (intentionalClose.get()) return
        outboundDrainJob?.cancel()
        outboundDrainJob =
            scope.launch {
                delay(OUTBOUND_DRAIN_TIMEOUT_MS)
                synchronized(outboundLock) {
                    if (!connected.get() && !intentionalClose.get() && webSocket === ws) {
                        ws.cancel()
                        outboundDrainJob = null
                        scheduleReconnect()
                    }
                }
            }
    }

    fun sendMessage(
        sessionId: String,
        text: String,
        onSent: ((String) -> Unit)? = null,
        queued: Boolean = false,
    ): String =
        send(
            rpcChannel.createRequest(
                method = RpcMethods.PROMPT_SUBMIT.name,
                params =
                    PromptSubmitParams(
                        sessionId = sessionId,
                        text = text,
                        queued = queued.takeIf { it },
                    ).let { rpcChannel.encodeParams(RpcMethods.PROMPT_SUBMIT, it) },
            ),
            onSent = onSent,
        )

    fun sendRedirect(
        sessionId: String,
        text: String,
        onSent: ((String) -> Unit)? = null,
    ): String =
        send(
            rpcChannel.createRequest(
                method = RpcMethods.SESSION_REDIRECT.name,
                params =
                    SessionCorrectionParams(
                        sessionId = sessionId,
                        text = text,
                    ).let { rpcChannel.encodeParams(RpcMethods.SESSION_REDIRECT, it) },
            ),
            onSent = onSent,
        )

    internal fun openSocket() {
        val generation =
            synchronized(outboundLock) {
                if (intentionalClose.get()) return
                connectionGeneration.incrementAndGet()
            }
        val job =
            scope.launch(Dispatchers.IO) {
                if (!isCurrentGeneration(generation)) return@launch
                if (!refreshWsTicketIfNeeded(generation)) {
                    logger.w("Aborting openSocket: WS ticket refresh failed")
                    return@launch
                }
                if (!isCurrentGeneration(generation)) return@launch
                val url = auth.wsUrl()
                val safeUrl =
                    io.wutz.apollo.data.config.ServerEndpoint
                        .redactWebSocketUrlForLog(url)
                if (BuildConfig.DEBUG) logger.d("Connecting to $safeUrl")

                val request = Request.Builder().url(url).build()
                val newSocket = webSocketFactory.newWebSocket(request, WsListenerImpl(generation))
                synchronized(outboundLock) {
                    if (connectionGeneration.get() == generation && !intentionalClose.get()) {
                        webSocket = newSocket
                    } else {
                        newSocket.cancel()
                    }
                }
            }
        openSocketJobs.add(job)
        job.invokeOnCompletion { openSocketJobs.remove(job) }
    }

    @VisibleForTesting
    internal suspend fun awaitOpenSocketForTest() {
        // Iterate the concurrent set directly: toList() can throw NoSuchElementException when a job
        // completes (and removes itself) between its size check and the read.
        for (job in openSocketJobs) job.join()
    }

    private fun isCurrentGeneration(generation: Int): Boolean =
        connectionGeneration.get() == generation && !intentionalClose.get()

    private fun scheduleReconnect() {
        synchronized(outboundLock) {
            if (intentionalClose.get() ||
                _connectionStatus.value == ConnectionStatus.AUTH_EXPIRED ||
                reconnectJob?.isActive == true
            ) {
                return
            }
            if (!auth.isAutoReconnect()) {
                if (BuildConfig.DEBUG) logger.d("Auto-reconnect disabled")
                _connectionStatus.value = ConnectionStatus.DISCONNECTED
                return
            }
            if (!network.isConnected) {
                logger.d("No network available — delaying reconnect scheduling")
                _connectionStatus.value = ConnectionStatus.NO_NETWORK
                return
            }
            val reconnectDelay = reconnectPolicy.nextDelayMs()
            reconnectPolicy.advance()
            if (BuildConfig.DEBUG) logger.d("Reconnecting in ${reconnectDelay}ms …")

            reconnectJob =
                scope.launch {
                    delay(reconnectDelay)
                    val owner = currentCoroutineContext()[Job]
                    val shouldOpen =
                        synchronized(outboundLock) {
                            if (reconnectJob !== owner) {
                                false
                            } else {
                                reconnectJob = null
                                !intentionalClose.get() &&
                                    !connected.get() &&
                                    _connectionStatus.value != ConnectionStatus.AUTH_EXPIRED
                            }
                        }
                    if (shouldOpen) openSocket()
                }
        }
    }

    private fun isTerminalAuthClose(
        code: Int,
        reason: String,
    ): Boolean =
        code == 4401 || code == 4403 ||
            reason.contains("unauthorized", ignoreCase = true) ||
            reason.startsWith("auth:", ignoreCase = true)

    private inner class WsListenerImpl(
        private val generation: Int,
    ) : WebSocketListener() {
        private fun isCurrent(): Boolean = isCurrentGeneration(generation)

        override fun onOpen(
            webSocket: WebSocket,
            response: Response,
        ) {
            synchronized(outboundLock) {
                if (!isCurrent()) {
                    webSocket.close(1000, "Superseded")
                    return
                }
                this@WsTransport.webSocket = webSocket
                closingSocket = null
                outboundDrainJob?.cancel()
                outboundDrainJob = null
                logger.i("WebSocket opened")
                connected.set(true)
                _connectionStatus.value = ConnectionStatus.CONNECTED
                reconnectPolicy.reset()
                connectionHealth.start()
                // Prompts sent on the old socket are never answered on this one.
                pendingPromptSubmits.keys.retainAll(queuedMessagesById.keys.toSet())
                if (pendingTurns.isNotEmpty()) checkPendingTurnsLater()

                while (true) {
                    val msg = messageQueue.peek() ?: break
                    if (!isRetryableMessage(msg)) {
                        logger.w("Dropping oversized queued message")
                        messageQueue.poll()
                        markQueuedMessageSent(msg)
                        continue
                    }
                    if (BuildConfig.DEBUG) logger.d(formatSafeQueuedFrameLog(msg))
                    if (!webSocket.send(msg)) {
                        recoverRejectedSocket(webSocket)
                        break
                    }
                    messageQueue.poll()
                    markQueuedMessageSent(msg)
                }
                replayTracker.triggerReplay()
            }
            disconnectIfIdleInBackground()
        }

        override fun onMessage(
            webSocket: WebSocket,
            text: String,
        ) {
            if (!isCurrent() || this@WsTransport.webSocket !== webSocket) return
            if (BuildConfig.DEBUG) logger.d(formatSafeIncomingFrameLog(text))
            connectionHealth.onInboundFrame()
            onRawMessage(text)
        }

        override fun onClosing(
            webSocket: WebSocket,
            code: Int,
            reason: String,
        ) {
            synchronized(outboundLock) {
                if (!isCurrent()) {
                    webSocket.close(code, reason)
                    return
                }
                closingSocket = webSocket
                // Do NOT log [reason] — it may carry server-side context.
                logger.d("WebSocket closing: $code")
                if (isTerminalAuthClose(code, reason)) {
                    _connectionStatus.value = ConnectionStatus.AUTH_EXPIRED
                }
                webSocket.close(code, reason)
            }
        }

        override fun onClosed(
            webSocket: WebSocket,
            code: Int,
            reason: String,
        ) {
            synchronized(outboundLock) {
                if (!isCurrent()) return
                connectionGeneration.incrementAndGet()
                closingSocket = null
                outboundDrainJob?.cancel()
                outboundDrainJob = null
                if (this@WsTransport.webSocket === webSocket) this@WsTransport.webSocket = null
                // Do NOT log [reason] — it may carry server-side context. The
                // reason is still inspected internally to detect auth failures.
                logger.i("WebSocket closed: $code")
                connected.set(false)
                sessionState.clear()
                connectionHealth.stop()
                rpcChannel.clearCapabilityRequests()
                if (isTerminalAuthClose(code, reason)) {
                    _connectionStatus.value = ConnectionStatus.AUTH_EXPIRED
                    rpcChannel.rejectAllPending(HermesWsClient.HermesRpcException("Authentication expired"))
                } else if (_connectionStatus.value != ConnectionStatus.AUTH_EXPIRED) {
                    _connectionStatus.value = ConnectionStatus.RECONNECTING
                    rpcChannel.rejectPendingExcept(queuedMessagesById.keys.toSet())
                    scheduleReconnect()
                }
            }
        }

        override fun onFailure(
            webSocket: WebSocket,
            t: Throwable,
            response: Response?,
        ) {
            synchronized(outboundLock) {
                if (!isCurrent()) return
                connectionGeneration.incrementAndGet()
                closingSocket = null
                outboundDrainJob?.cancel()
                outboundDrainJob = null
                if (this@WsTransport.webSocket === webSocket) this@WsTransport.webSocket = null
                // Log the exception class only — [Throwable.message] can leak URLs
                // or headers.
                logger.e("WebSocket failure: ${t.javaClass.simpleName}", t)
                connected.set(false)
                sessionState.clear()
                connectionHealth.stop()
                rpcChannel.clearCapabilityRequests()
                // A rejected handshake carries its HTTP response. Never match digits in the
                // exception message: it holds hosts, IPs and ports (e.g. 10.0.4.401, :4401).
                // Auth close codes (4401/4403) arrive through onClosing/onClosed.
                if (response?.code == HTTP_UNAUTHORIZED) {
                    _connectionStatus.value = ConnectionStatus.AUTH_EXPIRED
                    rpcChannel.rejectAllPending(HermesWsClient.HermesRpcException("Authentication expired"))
                } else if (_connectionStatus.value != ConnectionStatus.AUTH_EXPIRED) {
                    _connectionStatus.value = ConnectionStatus.RECONNECTING
                    rpcChannel.rejectPendingExcept(queuedMessagesById.keys.toSet())
                    scheduleReconnect()
                }
            }
        }
    }

    // ── Test seams (issue #1376 extraction support) ──────────────────────

    @VisibleForTesting
    internal val connectedForTest: AtomicBoolean
        get() = connected

    @VisibleForTesting
    internal val intentionalCloseForTest: AtomicBoolean
        get() = intentionalClose

    @VisibleForTesting
    internal val connectionGenerationForTest: AtomicInteger
        get() = connectionGeneration

    @VisibleForTesting
    internal val messageQueueForTest: ConcurrentLinkedQueue<String>
        get() = messageQueue

    @VisibleForTesting
    internal val outboundLockForTest: Any
        get() = outboundLock

    @VisibleForTesting
    internal val acceptQueuedMessagesForTest: AtomicBoolean
        get() = acceptQueuedMessages

    @VisibleForTesting
    internal var webSocketForTest: WebSocket?
        get() = webSocket
        set(value) {
            webSocket = value
        }

    @VisibleForTesting
    internal var currentBackoffForTest: Long
        get() = synchronized(outboundLock) { reconnectPolicy.currentBackoff }
        set(value) {
            synchronized(outboundLock) {
                reconnectPolicy.currentBackoff = value
            }
        }

    @VisibleForTesting
    internal var reconnectJobForTest: Job?
        get() = reconnectJob
        set(value) {
            reconnectJob = value
        }

    @VisibleForTesting
    internal var outboundDrainJobForTest: Job?
        get() = outboundDrainJob
        set(value) {
            outboundDrainJob = value
        }

    @VisibleForTesting
    internal fun setReconnectBackoffForTest(initialMillis: Long) {
        synchronized(outboundLock) {
            reconnectPolicy.setBackoffForTest(initialMillis)
        }
    }

    @VisibleForTesting
    internal fun scheduleReconnectForTest() {
        scheduleReconnect()
    }

    @VisibleForTesting
    internal fun createListenerForTest(generation: Int): WebSocketListener = WsListenerImpl(generation)

    @VisibleForTesting
    internal fun setConnectionStatusForTest(status: ConnectionStatus) {
        _connectionStatus.value = status
    }

    @VisibleForTesting
    internal fun formatSafeOutgoingFrameLog(
        id: String,
        method: String,
        paramsKeys: Collection<String>?,
        byteLength: Int,
        queued: Boolean = false,
    ): String {
        val prefix = if (queued) "→ (queued)" else "→"
        val keys = paramsKeys?.joinToString(",", prefix = "[", postfix = "]") ?: "[]"
        return "$prefix id=$id method=$method paramsKeys=$keys bytes=$byteLength"
    }

    @VisibleForTesting
    internal fun formatSafeQueuedFrameLog(msg: String): String =
        try {
            val req = json.decodeFromString<JsonRpcRequest>(msg)
            formatSafeOutgoingFrameLog(req.id, req.method, req.params.keys, msg.length, queued = true)
        } catch (_: Throwable) {
            "→ (queued) frame bytes=${msg.length}"
        }

    @VisibleForTesting
    internal fun formatSafeIncomingFrameLog(text: String): String =
        try {
            val element = json.parseToJsonElement(text)
            if (element is JsonObject) {
                val id = (element["id"] as? JsonPrimitive)?.content
                val method = (element["method"] as? JsonPrimitive)?.content
                val hasResult = element.containsKey("result")
                val resultKeys =
                    (element["result"] as? JsonObject)?.keys?.joinToString(
                        ",",
                        prefix = "[",
                        postfix = "]",
                    )
                val errorObj = element["error"] as? JsonObject
                val errorCode = (errorObj?.get("code") as? JsonPrimitive)?.content
                val sb = StringBuilder("← ")
                if (id != null) sb.append("id=").append(id).append(" ")
                if (method != null) sb.append("method=").append(method).append(" ")
                if (hasResult) sb.append("result=").append(resultKeys ?: "present").append(" ")
                if (errorCode != null) sb.append("errorCode=").append(errorCode).append(" ")
                sb.append("bytes=").append(text.length).toString()
            } else {
                "← non-object frame bytes=${text.length}"
            }
        } catch (_: Throwable) {
            "← frame bytes=${text.length}"
        }
}
