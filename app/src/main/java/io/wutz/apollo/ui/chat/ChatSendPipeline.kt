package io.wutz.apollo.ui.chat

import android.net.Uri
import android.util.Log
import io.wutz.apollo.R
import io.wutz.apollo.data.model.Attachment
import io.wutz.apollo.data.model.BusySendMode
import io.wutz.apollo.data.ws.ConnectionStatus
import io.wutz.apollo.data.ws.HermesWsConnection
import io.wutz.apollo.data.ws.JsonRpcError
import io.wutz.apollo.data.ws.WsMethods
import io.wutz.apollo.data.ws.contract.FileAttachParams
import io.wutz.apollo.data.ws.contract.ImageAttachBytesParams
import io.wutz.apollo.data.ws.contract.RpcMethods
import io.wutz.apollo.data.ws.contract.SessionCorrectionParams
import io.wutz.apollo.data.ws.contract.SessionInterruptParams
import io.wutz.apollo.data.ws.toAny
import io.wutz.apollo.notification.captureTurnBoundary
import io.wutz.apollo.ui.chat.ChatRequestTracker.SessionRequest
import io.wutz.apollo.ui.chat.ChatSessionContext.SendOwner
import io.wutz.apollo.util.UiText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement
import java.io.File
import java.io.InputStream
import java.util.concurrent.ConcurrentHashMap

private const val TAG = "ChatViewModel"

internal data class PreparedAttachment(
    val attachment: Attachment,
    val encodedFile: File,
)

internal class QueuedAttachmentTooLargeException(
    val attachment: Attachment,
) : Exception("Attachment too large: ${attachment.name}")

internal sealed interface PrepareAttachmentResult {
    data class Success(
        val prepared: PreparedAttachment,
    ) : PrepareAttachmentResult

    data object TooLarge : PrepareAttachmentResult

    data object Unreadable : PrepareAttachmentResult
}

internal data class HardInterruptRequest(
    val messageId: String,
    val mainTurnEpoch: Long,
    val owner: SendOwner,
)

internal data class PendingSendReservation(
    val pending: PendingSend,
    val userMessage: ChatMessage,
    val wasStreaming: Boolean,
    val storageSessionId: String,
    val agentSessionId: String,
    val scope: String,
    val generation: Long,
    val mainTurnEpoch: Long,
    val originalPending: PendingSend? = null,
)

/** Issue #969: Prompt staged before session.create resolves. */
internal data class PendingPrompt(
    val text: String,
    val attachments: List<Attachment>,
    val wasStreaming: Boolean,
    val userMessage: ChatMessage,
    val createdAt: Long,
    val mainTurnEpoch: Long,
)

/**
 * Owns outgoing prompt submission, FIFO attachment reservations, durable receipt state transitions,
 * hard-interrupt promotion, and retry/ack/discard orchestration (issue #31 phase 2).
 */
internal class ChatSendPipeline(
    private val scope: CoroutineScope,
    private val ioDispatcher: CoroutineDispatcher,
    private val uiState: MutableStateFlow<ChatUiState>,
    private val streamingState: MutableStateFlow<StreamingState>,
    private val repo: ChatPersistenceRepository,
    private val sendStore: ChatSendStore,
    private val wsClient: HermesWsConnection,
    private val sessionContext: ChatSessionContext,
    private val requestTracker: ChatRequestTracker,
    private val timing: ChatTimingConfig,
    private val filesDir: () -> File,
    private val cacheDir: () -> File,
    private val openInputStream: (Uri) -> InputStream?,
    private val prepareImage: suspend (Attachment) -> PreparedUploadImage?,
    private val sendScope: () -> String,
    private val correlationScopeId: () -> String,
    private val mainTurnBusy: () -> Boolean,
    private val mainTurnEpoch: () -> Long,
    private val lastMainCompletionAt: () -> Long,
    private val sessionHasServerPresence: () -> Boolean,
    private val unstoredSessionIds: MutableSet<String>,
    private val isCurrentSessionRequest: (sessionId: String?, generation: Long) -> Boolean,
    private val isStaleSessionRequest: (SessionRequest) -> Boolean,
    private val trackSessionRequest: (
        id: String,
        method: String,
        generation: Long,
        sessionId: String?,
        receiptScope: String?,
        receiptAttempt: Int?,
    ) -> Unit,
    private val onLastOpenedSessionId: (String) -> Unit,
    private val syncCurrentSession: () -> Unit,
    private val loadSessionMessages: (sessionId: String, generation: Long) -> Unit,
    private val isModelPickerCommand: (String) -> Boolean,
    private val openModelPicker: () -> Unit,
    private val handleSlashCommand: (String) -> Unit,
    private val clearAttachments: () -> Unit,
    private val addAssistantMessage: (String) -> Unit,
    private val turnBoundaryCapture: suspend (scopeId: String, sessionId: String) -> Unit = { scopeId, sid ->
        captureTurnBoundary(scopeId = scopeId, sessionId = sid)
    },
    private val nowMs: () -> Long = System::currentTimeMillis,
    private val nowNanos: () -> Long = System::nanoTime,
) {
    private val outgoingRequestById = ConcurrentHashMap<String, String>()
    private val acceptedTurnEpochById = ConcurrentHashMap<String, Long>()
    private val hardInterruptRequestById = ConcurrentHashMap<String, HardInterruptRequest>()
    private val queuedStagingIds = ConcurrentHashMap.newKeySet<String>()
    private val pendingSendReservationLock = Any()
    private val pendingSendReservations = mutableListOf<PendingSendReservation>()
    private var pendingSendReservationJob: Job? = null
    private var queueDrainJob: Job? = null
    private var lastSubmissionKey: String? = null
    private var lastSubmissionAt = 0L
    private var lastPendingSendCreatedAt = 0L
    private var pendingInitialPrompt: PendingPrompt? = null

    private val sessionGeneration: Long get() = sessionContext.generation
    private val runtimeSessionId: String? get() = sessionContext.runtimeSessionId

    val hasPendingInitialPrompt: Boolean get() = pendingInitialPrompt != null

    fun takePendingInitialPrompt(): PendingPrompt? = pendingInitialPrompt.also { pendingInitialPrompt = null }

    fun clearPendingInitialPrompt() {
        pendingInitialPrompt = null
    }

    fun hasAcceptedTurnAtOrBefore(
        messageId: String,
        epoch: Long,
    ): Boolean = acceptedTurnEpochById[messageId]?.let { it <= epoch } == true

    fun forgetTrackedRequest(id: String) {
        outgoingRequestById.remove(id)
        hardInterruptRequestById.remove(id)
    }

    fun onDisconnect() {
        // A gateway acceptance is not a durable REST acknowledgement. Recover even
        // receipts whose RPC correlation was already removed, without resending them.
        sendStore
            .all()
            .filter { it.scope == sendScope() && it.state == PendingSendState.ACCEPTED }
            .forEach { accepted ->
                sendStore.update(accepted.id) { it.copy(requiresExactReconciliation = true) }
            }
        publishPendingSends()
        (outgoingRequestById.values + hardInterruptRequestById.values.map { it.messageId })
            .distinct()
            .forEach { messageId ->
                if (sendStore.all().any { it.id == messageId && it.state == PendingSendState.SENDING }) {
                    markPendingSend(messageId, PendingSendState.UNKNOWN)
                    removeUnconfirmedBubble(messageId)
                }
            }
    }

    fun cancelQueueDrain() {
        queueDrainJob?.cancel()
        queueDrainJob = null
    }

    fun onSessionReset() {
        cancelQueueDrain()
        pendingInitialPrompt = null
    }

    fun onSessionCreated(
        storageId: String,
        runtimeId: String,
    ) {
        sendStore
            .all()
            .filter { it.scope == sendScope() && it.sessionId == UNSENT_NEW_CHAT_ID }
            .forEach { unsent -> sendStore.update(unsent.id) { it.copy(sessionId = storageId) } }
        publishPendingSends()
        val pending = takePendingInitialPrompt()
        if (pending != null) {
            enqueuePendingSendReservation(
                PendingSendReservation(
                    pending =
                        PendingSend(
                            id = pending.userMessage.id,
                            scope = sendScope(),
                            sessionId = storageId,
                            text = pending.text,
                            attachments = pending.attachments,
                            mode = BusySendMode.CORRECT,
                            state = PendingSendState.SENDING,
                            createdAt = pending.createdAt,
                        ),
                    userMessage = pending.userMessage,
                    wasStreaming = pending.wasStreaming,
                    storageSessionId = storageId,
                    agentSessionId = runtimeId,
                    scope = sendScope(),
                    generation = sessionGeneration,
                    mainTurnEpoch = pending.mainTurnEpoch,
                ),
            )
        }
    }

    fun onSessionCreateError(errorMsg: String) {
        val pending = takePendingInitialPrompt()
        publishPendingSends()
        if (pending != null) {
            uiState.update {
                it.copy(
                    messages = it.messages.filterNot { message -> message.id == pending.userMessage.id },
                    pendingAttachments = pending.attachments + it.pendingAttachments,
                    composerTextToRestore = pending.text,
                    isAgentTyping = false,
                    errorMessage = UiText.res(R.string.chat_msg_create_session_failed, errorMsg),
                )
            }
        }
    }

    fun handleStaleRpcError(
        id: String,
        request: SessionRequest,
    ) {
        outgoingRequestById.remove(id)?.let { messageId ->
            if (ownsOutgoingReceipt(request, messageId) &&
                sendStore.all().any { it.id == messageId && it.state == PendingSendState.SENDING }
            ) {
                markPendingSend(messageId, PendingSendState.UNKNOWN)
            }
        }
        hardInterruptRequestById.remove(id)?.let { tracked ->
            val receipt = sendStore.all().firstOrNull { it.id == tracked.messageId }
            if (ownsOutgoingReceipt(request, tracked.messageId) && receipt?.state == PendingSendState.SENDING) {
                markPendingSend(tracked.messageId, PendingSendState.UNKNOWN)
            }
        }
    }

    fun handleStaleHardInterruptResult(id: String) {
        hardInterruptRequestById.remove(id)?.let { tracked ->
            val receipt = sendStore.all().firstOrNull { it.id == tracked.messageId }
            if (receipt?.state == PendingSendState.SENDING) {
                markPendingSend(tracked.messageId, PendingSendState.UNKNOWN)
            }
        }
    }

    fun handleRpcError(
        id: String,
        method: String,
        error: Any?,
    ) {
        val messageId = outgoingRequestById.remove(id)
        if (messageId != null) {
            val code = (error as? JsonRpcError)?.code
            val correction = method == WsMethods.SESSION_REDIRECT || method == WsMethods.SESSION_STEER
            if (correction && code in setOf(4001, 4009, 4010)) {
                removeUnconfirmedBubble(messageId)
                sendStore.update(messageId) { it.copy(mode = BusySendMode.QUEUE, state = PendingSendState.QUEUED) }
                publishPendingSends()
                drainPendingQueue()
            } else {
                markPendingSend(
                    messageId,
                    if (code != null && code in 4000..4999) PendingSendState.REJECTED else PendingSendState.UNKNOWN,
                )
                removeUnconfirmedBubble(messageId)
            }
        }
        hardInterruptRequestById.remove(id)?.let { tracked ->
            markPendingSend(tracked.messageId, PendingSendState.UNKNOWN)
            removeUnconfirmedBubble(tracked.messageId)
        }
    }

    fun consumeHardInterrupt(id: String): HardInterruptRequest? = hardInterruptRequestById.remove(id)

    fun dispatchHardInterruptReplacement(
        tracked: HardInterruptRequest,
        status: Any?,
        targetsCurrentTurn: Boolean,
    ) {
        val messageId = tracked.messageId
        val row = sendStore.all().firstOrNull { it.id == messageId } ?: return
        when {
            !targetsCurrentTurn && status in setOf("interrupted", "not_interrupted") -> {
                // The replacement is known unsent, but this successful interrupt
                // result belongs to an older turn. Wait behind the newer turn.
                sendStore.update(messageId) {
                    it.copy(state = PendingSendState.QUEUED, mode = BusySendMode.QUEUE)
                }
                publishPendingSends()
            }

            status == "interrupted" -> {
                val message =
                    uiState.value.messages.firstOrNull { it.id == row.id }
                        ?: ChatMessage(
                            id = row.id,
                            role = MessageRole.USER,
                            content = row.text,
                            attachments = row.attachments,
                        )
                dispatchPrompt(
                    text = row.text,
                    attachments = row.attachments,
                    wasStreaming = false,
                    storageSessionId = row.sessionId,
                    agentSessionId = tracked.owner.agentSessionId,
                    userMessage = message,
                    mode = BusySendMode.INTERRUPT,
                    queued = true,
                    owner = tracked.owner,
                    pendingReceipt = row,
                    outboundAlreadyStarted = true,
                )
            }

            status == "not_interrupted" -> {
                sendStore.update(messageId) {
                    it.copy(state = PendingSendState.QUEUED, mode = BusySendMode.QUEUE)
                }
                publishPendingSends()
                drainPendingQueue()
            }

            else -> {
                markPendingSend(messageId, PendingSendState.UNKNOWN)
                removeUnconfirmedBubble(messageId)
            }
        }
    }

    private fun isAcceptedOutgoingStatus(
        method: String,
        status: String?,
    ): Boolean =
        when (method) {
            WsMethods.SESSION_REDIRECT -> status == "redirected" || status == "queued"
            WsMethods.SESSION_STEER -> status == "queued" || status == "steered"
            WsMethods.PROMPT_SUBMIT -> status in setOf("streaming", "queued", "redirected", "steered")
            else -> false
        }

    /** A stale UI generation does not invalidate an exact ACK for its original receipt. */
    private fun ownsOutgoingReceipt(
        request: SessionRequest,
        messageId: String,
    ): Boolean =
        sendStore.all().any {
            it.id == messageId && it.scope == request.receiptScope &&
                it.sessionId == request.sessionId && it.attempts == request.receiptAttempt
        }

    fun ownsTrackedResponseReceipt(id: String): Boolean {
        val messageId = outgoingRequestById[id] ?: hardInterruptRequestById[id]?.messageId ?: return true
        val request = requestTracker.sessionRequest(id) ?: return false
        return ownsOutgoingReceipt(request, messageId)
    }

    fun hasAcceptedTrackedResponseReceipt(id: String): Boolean {
        val messageId = outgoingRequestById[id] ?: hardInterruptRequestById[id]?.messageId ?: return false
        return sendStore.all().any { it.id == messageId && it.state == PendingSendState.ACCEPTED }
    }

    fun settleStaleOutgoingResult(
        requestId: String,
        method: String,
        result: Any?,
        request: SessionRequest,
    ) {
        val messageId = outgoingRequestById.remove(requestId) ?: return
        val receipt = sendStore.all().firstOrNull { it.id == messageId } ?: return
        if (receipt.scope != request.receiptScope || receipt.sessionId != request.sessionId ||
            receipt.attempts != request.receiptAttempt
        ) {
            return
        }
        val resultMap = rpcResultMap(result)
        if (!isAcceptedOutgoingStatus(method, resultMap?.get("status") as? String)) {
            if (receipt.state == PendingSendState.SENDING) markPendingSend(messageId, PendingSendState.UNKNOWN)
            return
        }
        sendStore.update(messageId) {
            it.copy(
                state = PendingSendState.ACCEPTED,
                userRowId = positiveRowId(resultMap?.get("user_row_id")) ?: it.userRowId,
                requiresExactReconciliation = true,
            )
        }
        publishPendingSends()
        if (receipt.sessionId == uiState.value.currentSessionId) drainPendingQueue()
    }

    fun settleOutgoingResult(
        requestId: String,
        method: String,
        result: Any?,
    ) {
        val messageId = outgoingRequestById.remove(requestId) ?: return
        val resultMap = rpcResultMap(result)
        val status = resultMap?.get("status") as? String
        val accepted = isAcceptedOutgoingStatus(method, status)
        when {
            accepted -> {
                // #1427: a gateway-queued prompt belongs to a future turn, not the
                // completion currently on screen. Keep it live until that turn is verified.
                val receipt = sendStore.all().firstOrNull { it.id == messageId }
                acceptedTurnEpochById[messageId] =
                    if (status == "queued" ||
                        (!mainTurnBusy() && (receipt == null || lastMainCompletionAt() < receipt.createdAt))
                    ) {
                        mainTurnEpoch() + 1
                    } else {
                        mainTurnEpoch()
                    }
                // #1285: the submit ack names the row written for THIS input. Absent = unproven.
                positiveRowId(resultMap?.get("user_row_id"))?.let { rowId ->
                    sendStore.update(messageId) { it.copy(userRowId = rowId) }
                    uiState.update { state ->
                        state.copy(
                            messages =
                                state.messages.map {
                                    if (it.id == messageId && it.serverRowId == null) {
                                        it.copy(serverRowId = rowId)
                                    } else {
                                        it
                                    }
                                },
                        )
                    }
                }
                markPendingSend(messageId, PendingSendState.ACCEPTED)
                if (sendStore.all().any { it.id == messageId && lastMainCompletionAt() >= it.createdAt }) {
                    refreshSendReceipts()
                }
            }

            status == "rejected" && method != WsMethods.PROMPT_SUBMIT -> {
                removeUnconfirmedBubble(messageId)
                sendStore.update(messageId) { it.copy(mode = BusySendMode.QUEUE, state = PendingSendState.QUEUED) }
                publishPendingSends()
                drainPendingQueue()
            }

            status == "rejected" -> {
                markPendingSend(messageId, PendingSendState.REJECTED)
                removeUnconfirmedBubble(messageId)
            }

            else -> {
                markPendingSend(messageId, PendingSendState.UNKNOWN)
                removeUnconfirmedBubble(messageId)
            }
        }
    }

    private fun isCurrentSendContext(owner: SendOwner): Boolean = sessionContext.isCurrentSend(owner)

    private fun captureSendOwner(
        storageSessionId: String,
        agentSessionId: String,
        scope: String = sendScope(),
        generation: Long = sessionGeneration,
    ): SendOwner = sessionContext.captureSendOwner(storageSessionId, agentSessionId, scope, generation)

    /** Context invalidation and synchronous WS enqueue are serialized on Main. */
    private suspend fun <T> withCurrentSendOwner(
        owner: SendOwner,
        action: () -> T,
    ): T? =
        withContext(Dispatchers.Main.immediate) {
            if (isCurrentSendContext(owner)) action() else null
        }

    private fun restoreKnownUnsentReceipt(
        attempted: PendingSend,
        rollback: PendingSend?,
        deleteSnapshot: Boolean,
    ) {
        if (rollback != null) sendStore.put(rollback) else sendStore.remove(attempted.id)
        publishPendingSends()
        if (deleteSnapshot && rollback?.attachments.orEmpty().none { it.uri.startsWith("file:", ignoreCase = true) }) {
            scope.launch(ioDispatcher) { deleteQueuedAttachmentSnapshot(attempted.id) }
        }
    }

    /**
     * The chat, server or connection changed before anything was submitted. The composer is already
     * empty, so a brand-new prompt stays in its own chat as "not sent" (retry, edit or remove)
     * instead of vanishing. A row that existed before returns to its previous state.
     */
    private fun retainPromptAfterOwnerLoss(
        attempted: PendingSend,
        rollback: PendingSend?,
        deleteSnapshot: Boolean,
    ) {
        if (rollback != null) {
            restoreKnownUnsentReceipt(attempted, rollback, deleteSnapshot)
            return
        }
        val moved = sendStore.all().firstOrNull { it.id == attempted.id && it.sessionId != attempted.sessionId }
        when {
            moved == null -> {
                val isUnstored = attempted.sessionId in unstoredSessionIds
                sendStore.put(
                    attempted.copy(
                        state = PendingSendState.REJECTED,
                        sessionId = if (isUnstored) unsentPromptChatId() else attempted.sessionId,
                    ),
                )
            }

            // Already offered again in a newer chat; only the attachment copies made meanwhile are news.
            moved.state == PendingSendState.REJECTED -> {
                sendStore.put(
                    moved.copy(
                        attachments = attempted.attachments,
                        requiresAttachmentRecovery = attempted.requiresAttachmentRecovery,
                    ),
                )
            }
        }
        publishPendingSends()
        uiState.update { state -> state.copy(messages = state.messages.filterNot { it.id == attempted.id }) }
        scope.launch(ioDispatcher) { repo.deleteMessage(attempted.id) }
    }

    /** Where a prompt of a chat that was never stored is offered again: the open new chat, else the next one. */
    private fun unsentPromptChatId(): String =
        uiState.value.currentSessionId?.takeUnless { sessionHasServerPresence() } ?: UNSENT_NEW_CHAT_ID

    private fun unsentRows(sessionId: String): List<PendingSend> =
        sendStore.all().filter { it.scope == sendScope() && it.sessionId == sessionId }

    fun mayHaveReachedGateway(sessionId: String): Boolean =
        unsentRows(sessionId).any {
            it.state == PendingSendState.ACCEPTED ||
                it.state == PendingSendState.UNKNOWN ||
                (it.state == PendingSendState.SENDING && it.id in outgoingRequestById.values)
        }

    /**
     * Call before leaving the open chat. The gateway stores a chat only with its first prompt; until then
     * the chat is not in the history, so prompts kept under its id could never be reached again. They
     * wait for the next new chat as "not sent" instead.
     */
    fun keepPromptsOfUnstoredChat(provenGone: Boolean = false) {
        pendingInitialPrompt?.let { pending ->
            pendingInitialPrompt = null
            sendStore.put(
                PendingSend(
                    id = pending.userMessage.id,
                    scope = sendScope(),
                    sessionId = UNSENT_NEW_CHAT_ID,
                    text = pending.text,
                    attachments = pending.attachments,
                    mode = BusySendMode.CORRECT,
                    state = PendingSendState.REJECTED,
                    createdAt = pending.createdAt,
                ),
            )
        }
        val leaving = uiState.value.currentSessionId ?: return
        if (sessionHasServerPresence() || (!provenGone && mayHaveReachedGateway(leaving))) return
        unstoredSessionIds += leaving
        unsentRows(leaving).forEach { row ->
            sendStore.put(row.copy(sessionId = UNSENT_NEW_CHAT_ID, state = PendingSendState.REJECTED))
        }
    }

    /** Commit/claim and enqueue the first RPC without releasing Main ownership. */
    private suspend fun <T> commitReceiptAndEnqueue(
        owner: SendOwner,
        attempted: PendingSend,
        rollback: PendingSend?,
        deleteSnapshotOnRollback: Boolean,
        enqueue: () -> T,
    ): T? =
        withContext(Dispatchers.Main.immediate) {
            if (!isCurrentSendContext(owner)) {
                retainPromptAfterOwnerLoss(attempted, rollback, deleteSnapshotOnRollback)
                return@withContext null
            }
            sendStore.put(attempted)
            publishPendingSends()
            // Store callbacks can re-enter profile selection.
            if (!isCurrentSendContext(owner)) {
                retainPromptAfterOwnerLoss(attempted, rollback, deleteSnapshotOnRollback)
                return@withContext null
            }
            enqueue()
        }

    private fun deleteQueuedAttachmentSnapshot(messageId: String) {
        File(filesDir(), "chat-send/$messageId").deleteRecursively()
    }

    @Synchronized
    private fun nextPendingSendCreatedAt(): Long {
        lastPendingSendCreatedAt = maxOf(nowMs(), lastPendingSendCreatedAt + 1L)
        return lastPendingSendCreatedAt
    }

    private fun hasPendingSendReservation(
        scope: String,
        sessionId: String?,
    ): Boolean =
        synchronized(pendingSendReservationLock) {
            pendingSendReservations.any { it.scope == scope && it.storageSessionId == sessionId }
        }

    private fun enqueuePendingSendReservation(reservation: PendingSendReservation) {
        synchronized(pendingSendReservationLock) { pendingSendReservations += reservation }
        startPendingSendReservationDrain()
    }

    @Synchronized
    private fun startPendingSendReservationDrain() {
        if (pendingSendReservationJob?.isActive == true) return
        pendingSendReservationJob =
            scope.launch(ioDispatcher) {
                try {
                    while (true) {
                        val reservation =
                            synchronized(pendingSendReservationLock) { pendingSendReservations.firstOrNull() }
                                ?: break
                        try {
                            processPendingSendReservation(reservation)
                        } finally {
                            synchronized(pendingSendReservationLock) {
                                pendingSendReservations.removeAll { it.pending.id == reservation.pending.id }
                            }
                        }
                    }
                } finally {
                    pendingSendReservationJob = null
                    if (synchronized(pendingSendReservationLock) { pendingSendReservations.isNotEmpty() }) {
                        startPendingSendReservationDrain()
                    } else {
                        drainPendingQueue()
                    }
                }
            }
    }

    private suspend fun processPendingSendReservation(reservation: PendingSendReservation) {
        val owner =
            captureSendOwner(
                reservation.storageSessionId,
                reservation.agentSessionId,
                reservation.scope,
                reservation.generation,
            )
        try {
            var staged = stageQueuedAttachments(reservation.pending).copy(requiresAttachmentRecovery = false)
            kotlinx.coroutines.yield()
            if (withCurrentSendOwner(owner) { true } != true) {
                if (reservation.originalPending == null) retainPromptAfterOwnerLoss(staged, null, false)
                return
            }
            if (reservation.wasStreaming &&
                staged.mode == BusySendMode.INTERRUPT &&
                reservation.mainTurnEpoch != mainTurnEpoch()
            ) {
                staged = staged.copy(mode = BusySendMode.QUEUE, state = PendingSendState.QUEUED)
            }
            val stagedMessage =
                reservation.userMessage.copy(
                    attachments = staged.attachments.takeIf { it.isNotEmpty() },
                )
            if (withCurrentSendOwner(owner) {
                    uiState.update { state ->
                        val messages =
                            if (state.messages.any { it.id == stagedMessage.id }) {
                                state.messages.map { if (it.id == stagedMessage.id) stagedMessage else it }
                            } else {
                                state.messages + stagedMessage
                            }
                        state.copy(messages = messages, isSending = true)
                    }
                    true
                } != true
            ) {
                if (reservation.originalPending == null) retainPromptAfterOwnerLoss(staged, null, false)
                return
            }

            when {
                staged.state == PendingSendState.QUEUED -> {
                    val committed =
                        withContext(Dispatchers.Main.immediate) {
                            if (!isCurrentSendContext(owner)) {
                                if (reservation.originalPending == null) {
                                    retainPromptAfterOwnerLoss(staged, null, false)
                                }
                                return@withContext false
                            }
                            sendStore.put(staged)
                            publishPendingSends()
                            if (!isCurrentSendContext(owner)) {
                                retainPromptAfterOwnerLoss(
                                    staged,
                                    reservation.originalPending,
                                    deleteSnapshot = reservation.originalPending != null,
                                )
                                false
                            } else {
                                true
                            }
                        }
                    if (committed) repo.persistMessage(stagedMessage, owner.storageSessionId)
                }

                reservation.wasStreaming && staged.mode == BusySendMode.INTERRUPT -> {
                    commitReceiptAndEnqueue(
                        owner,
                        staged,
                        reservation.originalPending,
                        deleteSnapshotOnRollback = true,
                    ) {
                        wsClient.send(
                            RpcMethods.SESSION_INTERRUPT,
                            SessionInterruptParams(owner.agentSessionId),
                            onSent = { id -> trackHardInterrupt(id, staged.id, owner, reservation.mainTurnEpoch) },
                        )
                    }
                }

                else -> {
                    dispatchPrompt(
                        text = staged.text,
                        attachments = staged.attachments,
                        wasStreaming = reservation.wasStreaming,
                        storageSessionId = owner.storageSessionId,
                        agentSessionId = owner.agentSessionId,
                        userMessage = stagedMessage,
                        mode = if (reservation.wasStreaming) staged.mode else BusySendMode.CORRECT,
                        owner = owner,
                        pendingReceipt = staged,
                        rollbackReceipt = reservation.originalPending,
                        deleteSnapshotOnRollback = true,
                    ).join()
                }
            }
        } catch (e: Exception) {
            if (reservation.originalPending != null) {
                sendStore.put(reservation.originalPending)
            } else {
                sendStore.remove(reservation.pending.id)
                deleteQueuedAttachmentSnapshot(reservation.pending.id)
            }
            publishPendingSends()
            if (e is CancellationException) throw e
            if (withCurrentSendOwner(owner) { true } == true) {
                if (reservation.originalPending == null) {
                    uiState.update { state ->
                        state.copy(
                            messages = state.messages.filterNot { it.id == reservation.pending.id },
                            pendingAttachments = reservation.pending.attachments + state.pendingAttachments,
                            composerTextToRestore = reservation.pending.text,
                            errorMessage =
                                if (e is QueuedAttachmentTooLargeException) {
                                    attachmentTooLargeMessage(e.attachment)
                                } else {
                                    UiText.res(R.string.chat_msg_retain_attachment_failed)
                                },
                        )
                    }
                } else if (e is QueuedAttachmentTooLargeException) {
                    uiState.update { it.copy(errorMessage = attachmentTooLargeMessage(e.attachment)) }
                }
                publishPendingSends()
            }
        }
    }

    fun publishPendingSends() {
        val sessionId = uiState.value.currentSessionId
        val scope = sendScope()
        val current = sendStore.all().filter { it.scope == scope && it.sessionId == sessionId }
        uiState.update {
            it.copy(
                pendingSends = current,
                isSending =
                    pendingInitialPrompt != null || current.any { row -> row.state == PendingSendState.SENDING },
            )
        }
    }

    private fun trackOutgoingRequest(
        requestId: String,
        messageId: String,
        method: String,
        generation: Long,
        sessionId: String,
    ) {
        outgoingRequestById[requestId] = messageId
        val receipt = sendStore.all().firstOrNull { it.id == messageId }
        trackSessionRequest(
            requestId,
            method,
            generation,
            sessionId,
            receipt?.scope,
            receipt?.attempts,
        )
        scheduleOutgoingRequestExpiry(requestId)
    }

    private fun scheduleOutgoingRequestExpiry(requestId: String) {
        val expiryMs = timing.outgoingRequestExpiryMs ?: return
        scope.launch {
            delay(expiryMs)
            expireOutgoingRequest(requestId)
        }
    }

    fun expireOutgoingRequest(requestId: String) {
        val messageId =
            outgoingRequestById[requestId]
                ?: hardInterruptRequestById[requestId]?.messageId
                ?: return
        val request = requestTracker.sessionRequest(requestId) ?: return
        if (!ownsOutgoingReceipt(request, messageId)) return
        if (sendStore.all().any { it.id == messageId && it.state == PendingSendState.SENDING }) {
            markPendingSend(messageId, PendingSendState.UNKNOWN)
            if (!isStaleSessionRequest(request)) removeUnconfirmedBubble(messageId)
        }
    }

    private fun trackHardInterrupt(
        requestId: String,
        messageId: String,
        owner: SendOwner,
        interruptedTurnEpoch: Long,
    ) {
        hardInterruptRequestById[requestId] = HardInterruptRequest(messageId, interruptedTurnEpoch, owner)
        val receipt = sendStore.all().firstOrNull { it.id == messageId }
        trackSessionRequest(
            requestId,
            WsMethods.SESSION_INTERRUPT,
            owner.generation,
            owner.storageSessionId,
            receipt?.scope,
            receipt?.attempts,
        )
        scheduleOutgoingRequestExpiry(requestId)
    }

    fun markPendingSend(
        messageId: String,
        state: PendingSendState,
    ) {
        sendStore.update(messageId) { it.copy(state = state) }
        if (state != PendingSendState.ACCEPTED) acceptedTurnEpochById.remove(messageId)
        publishPendingSends()
        // #1427: settled/uncertain receipts remain recoverable, but cannot freeze later sends.
        if (state != PendingSendState.SENDING) drainPendingQueue()
    }

    fun removePendingSend(messageId: String) {
        acceptedTurnEpochById.remove(messageId)
        sendStore.remove(messageId)
        // #1459: the receipt is settled, but a visible bubble may still load this private file.
        // Release it only once the transcript no longer references it (see releaseUnreferencedSnapshots).
        if (!visibleBubbleReferencesSnapshot(messageId)) {
            scope.launch(ioDispatcher) { deleteQueuedAttachmentSnapshot(messageId) }
        }
        publishPendingSends()
    }

    private fun visibleBubbleReferencesSnapshot(messageId: String): Boolean =
        uiState.value.messages.any { message ->
            message.id == messageId && message.attachments.orEmpty().any { it.uri.startsWith("file:", true) }
        }

    /**
     * Delete staged snapshots that no receipt, reservation or visible bubble can still read. Called after a
     * history merge, when a confirmed gateway image may have replaced the local file source.
     */
    fun releaseUnreferencedSnapshots() {
        scope.launch(ioDispatcher) {
            // Best-effort housekeeping: never let it disturb the history merge that triggered it.
            val root = runCatching { File(filesDir(), "chat-send") }.getOrNull()
            val dirs = root?.listFiles { file -> file.isDirectory } ?: return@launch
            val receipts = sendStore.all().mapTo(mutableSetOf()) { it.id }
            dirs.forEach { dir ->
                val id = dir.name
                val reserved =
                    synchronized(pendingSendReservationLock) { pendingSendReservations.any { it.pending.id == id } }
                if (id in receipts || reserved || queuedStagingIds.contains(id)) return@forEach
                if (withContext(Dispatchers.Main.immediate) { visibleBubbleReferencesSnapshot(id) }) return@forEach
                dir.deleteRecursively()
            }
        }
    }

    /**
     * #1285: only a complete receipt proves the whole turn is durable, and only the receipt
     * already bound to that exact `user_row_id` is retired. Partial or id-less receipts leave
     * every local row to REST reconciliation; no row is ever inferred from text or position.
     */
    fun retireReceiptForPersistedTurn(turn: PersistedTurn?) {
        val userRowId = turn?.userRowId?.takeIf { turn.complete } ?: return
        val sessionId = uiState.value.currentSessionId ?: return
        val currentScope = sendScope()
        sendStore
            .all()
            .filter {
                it.scope == currentScope &&
                    it.sessionId == sessionId &&
                    it.userRowId == userRowId &&
                    it.state in setOf(PendingSendState.SENDING, PendingSendState.ACCEPTED, PendingSendState.UNKNOWN)
            }.forEach { removePendingSend(it.id) }
    }

    fun removeUnconfirmedBubble(messageId: String) {
        val row = uiState.value.messages.firstOrNull { it.id == messageId && it.canonicalRestId == null } ?: return
        uiState.update { state -> state.copy(messages = state.messages.filterNot { it.id == row.id }) }
        scope.launch(ioDispatcher) { repo.deleteMessage(row.id) }
    }

    private fun failOutgoingBeforeSubmit(
        messageId: String,
        reason: UiText,
        generation: Long = sessionGeneration,
    ) {
        markPendingSend(messageId, PendingSendState.REJECTED)
        if (generation != sessionGeneration) return
        removeUnconfirmedBubble(messageId)
        uiState.update { it.copy(errorMessage = reason, isAgentTyping = mainTurnBusy()) }
    }

    /** #1427: serialize submissions, not durable-history reconciliation; never replay uncertain rows. */
    @Synchronized
    fun drainPendingQueue() {
        val sessionId = uiState.value.currentSessionId ?: return
        val runtimeId = runtimeSessionId ?: return
        val currentScope = sendScope()
        if (mainTurnBusy() ||
            !uiState.value.isSessionReady ||
            wsClient.connectionStatus.value != ConnectionStatus.CONNECTED
        ) {
            return
        }
        if (queueDrainJob?.isActive == true) return
        if (hasPendingSendReservation(currentScope, sessionId)) return
        val rows = sendStore.all().filter { it.scope == currentScope && it.sessionId == sessionId }
        if (rows.any { it.state == PendingSendState.SENDING }) {
            return
        }
        val next = rows.firstOrNull { it.state == PendingSendState.QUEUED } ?: return
        if (queuedStagingIds.contains(next.id)) return
        val owner = captureSendOwner(sessionId, runtimeId, currentScope, sessionGeneration)
        queueDrainJob =
            scope.launch(ioDispatcher) {
                try {
                    val staged = stageQueuedAttachments(next)
                    if (withCurrentSendOwner(owner) { true } != true) return@launch
                    val message =
                        uiState.value.messages.firstOrNull { it.id == next.id }
                            ?: ChatMessage(
                                id = next.id,
                                role = MessageRole.USER,
                                content = next.text,
                                attachments = staged.attachments,
                            )
                    dispatchPrompt(
                        text = next.text,
                        attachments = staged.attachments,
                        wasStreaming = false,
                        storageSessionId = owner.storageSessionId,
                        agentSessionId = owner.agentSessionId,
                        userMessage = message,
                        mode = BusySendMode.QUEUE,
                        queued = true,
                        owner = owner,
                        pendingReceipt =
                            staged.copy(
                                state = PendingSendState.SENDING,
                                attempts = next.attempts + 1,
                            ),
                        rollbackReceipt = next,
                    ).join()
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    failOutgoingBeforeSubmit(
                        next.id,
                        if (e is QueuedAttachmentTooLargeException) {
                            attachmentTooLargeMessage(e.attachment)
                        } else {
                            UiText.res(R.string.chat_msg_retain_queued_attachment_failed)
                        },
                    )
                } finally {
                    if (queueDrainJob === currentCoroutineContext()[Job]) {
                        queueDrainJob = null
                        // Preparation can restore the same known-unsent row. Leave it for explicit recovery.
                        val restored = sendStore.all().any { it.id == next.id && it.state == PendingSendState.QUEUED }
                        if (currentCoroutineContext().isActive && !restored) drainPendingQueue()
                    }
                }
            }
    }

    private fun stageQueuedAttachments(row: PendingSend): PendingSend {
        if (row.attachments.isEmpty()) return row
        val dir = File(filesDir(), "chat-send/${row.id}")
        if (!dir.exists() && !dir.mkdirs()) error("Could not create attachment snapshot")
        val staged =
            row.attachments.mapIndexed { index, attachment ->
                val uri = Uri.parse(attachment.uri)
                val target = File(dir, index.toString())
                if (target.exists()) {
                    attachment.copy(uri = Uri.fromFile(target).toString(), size = target.length())
                } else {
                    val partial = File(dir, "$index.part")
                    var copied = 0L
                    try {
                        val input = openInputStream(uri) ?: error("Attachment unavailable")
                        input.use { source ->
                            partial.outputStream().use { output ->
                                val buffer = ByteArray(8192)
                                while (true) {
                                    val count = source.read(buffer)
                                    if (count < 0) break
                                    copied += count
                                    if (copied > attachment.maxSourceBytes()) {
                                        throw QueuedAttachmentTooLargeException(attachment)
                                    }
                                    output.write(buffer, 0, count)
                                }
                            }
                        }
                        if (!partial.renameTo(target)) error("Could not save attachment snapshot")
                        attachment.copy(uri = Uri.fromFile(target).toString(), size = copied)
                    } catch (e: Exception) {
                        partial.delete()
                        throw e
                    }
                }
            }
        return row.copy(attachments = staged)
    }

    fun refreshSendReceipts() {
        val sessionId = uiState.value.currentSessionId ?: return
        if (sendStore.all().any {
                it.scope == sendScope() &&
                    it.sessionId == sessionId &&
                    it.state in setOf(PendingSendState.SENDING, PendingSendState.ACCEPTED, PendingSendState.UNKNOWN)
            }
        ) {
            if (sessionHasServerPresence()) syncCurrentSession() else loadSessionMessages(sessionId, sessionGeneration)
        } else {
            drainPendingQueue()
        }
    }

    /** Discard is destructive; uncertain sends retain their conversation and receipt. */
    @Synchronized
    fun discardPendingSend(id: String) {
        val row = sendStore.all().firstOrNull { it.id == id } ?: return
        if (row.scope != sendScope() ||
            row.sessionId != uiState.value.currentSessionId ||
            row.state == PendingSendState.SENDING ||
            row.state == PendingSendState.UNKNOWN ||
            synchronized(pendingSendReservationLock) { pendingSendReservations.any { it.pending.id == id } }
        ) {
            return
        }
        removeUnconfirmedBubble(id)
        removePendingSend(id)
        drainPendingQueue()
    }

    /** Acknowledgment is local metadata, not a delivery receipt or a queue release barrier. */
    @Synchronized
    fun acknowledgePendingSend(id: String) {
        val snapshot = sendStore.all().firstOrNull { it.id == id } ?: return
        val state = uiState.value
        val generation = sessionGeneration
        if (snapshot.state != PendingSendState.UNKNOWN ||
            snapshot.userOrderingReleased ||
            snapshot.scope != sendScope() ||
            snapshot.sessionId != state.currentSessionId ||
            !isCurrentSessionRequest(snapshot.sessionId, generation) ||
            runtimeSessionId == null ||
            !state.isSessionReady ||
            wsClient.connectionStatus.value != ConnectionStatus.CONNECTED ||
            mainTurnBusy() ||
            queueDrainJob?.isActive == true ||
            queuedStagingIds.contains(id) ||
            sendStore.all().any {
                it.scope == snapshot.scope &&
                    it.sessionId == snapshot.sessionId &&
                    it.state == PendingSendState.SENDING
            } ||
            synchronized(pendingSendReservationLock) {
                pendingSendReservations.any { it.scope == snapshot.scope && it.storageSessionId == snapshot.sessionId }
            }
        ) {
            return
        }
        // Recheck the captured identity just before persisting; no REST/WS call or queue drain.
        if (generation != sessionGeneration || sendStore.all().firstOrNull { it.id == id } != snapshot) return
        try {
            sendStore.update(id) { it.copy(userOrderingReleased = true) }
        } catch (_: IllegalStateException) {
            uiState.update {
                it.copy(
                    errorMessage = UiText.res(R.string.chat_pending_acknowledge_failed),
                )
            }
            return
        }
        publishPendingSends()
    }

    /** Forget only the captured local receipt; leave conversation and attachment files untouched. */
    @Synchronized
    fun removeAcknowledgedPendingSend(snapshot: PendingSend) {
        val generation = sessionGeneration
        if (snapshot.scope != sendScope() ||
            snapshot.sessionId != uiState.value.currentSessionId ||
            !isCurrentSessionRequest(snapshot.sessionId, generation) ||
            synchronized(pendingSendReservationLock) { pendingSendReservations.any { it.pending.id == snapshot.id } }
        ) {
            return
        }
        val removed =
            try {
                sendStore.dismissReleasedUnknown(snapshot)
            } catch (_: IllegalStateException) {
                uiState.update {
                    it.copy(errorMessage = UiText.res(R.string.chat_pending_remove_failed))
                }
                return
            }
        if (!removed) return
        publishPendingSends()
    }

    /** A manual promotion is the only path that may retry an uncertain send. */
    @Synchronized
    fun sendQueuedNow(id: String) {
        val row = sendStore.all().firstOrNull { it.id == id } ?: return
        if (row.scope != sendScope() ||
            row.sessionId != uiState.value.currentSessionId ||
            runtimeSessionId == null ||
            !uiState.value.isSessionReady ||
            wsClient.connectionStatus.value != ConnectionStatus.CONNECTED
        ) {
            return
        }
        if (row.state !in
            setOf(
                PendingSendState.QUEUED,
                PendingSendState.PARKED,
                PendingSendState.REJECTED,
                PendingSendState.UNKNOWN,
                PendingSendState.ACCEPTED,
            )
        ) {
            return
        }
        if (queueDrainJob?.isActive == true ||
            synchronized(pendingSendReservationLock) { pendingSendReservations.any { it.pending.id == id } }
        ) {
            return
        }
        val others =
            sendStore.all().any {
                it.id != id &&
                    it.scope == row.scope &&
                    it.sessionId == row.sessionId &&
                    it.state == PendingSendState.SENDING
            }
        if (others) {
            uiState.update { it.copy(errorMessage = UiText.res(R.string.chat_msg_wait_for_send)) }
            return
        }
        if (row.attachments.isNotEmpty()) {
            val runtimeId = runtimeSessionId ?: return
            val generation = sessionGeneration
            val wasStreaming = mainTurnBusy()
            val message =
                uiState.value.messages.firstOrNull { it.id == row.id }
                    ?: ChatMessage(
                        id = row.id,
                        role = MessageRole.USER,
                        content = row.text,
                        attachments = row.attachments,
                    )
            enqueuePendingSendReservation(
                PendingSendReservation(
                    pending =
                        row.copy(
                            mode = if (wasStreaming) BusySendMode.INTERRUPT else BusySendMode.QUEUE,
                            state = PendingSendState.SENDING,
                            attempts = row.attempts + 1,
                            // A retry is a new attempt; the earlier local acknowledgment is not transferable.
                            userOrderingReleased = false,
                        ),
                    userMessage = message,
                    wasStreaming = wasStreaming,
                    storageSessionId = row.sessionId,
                    agentSessionId = runtimeId,
                    scope = row.scope,
                    generation = generation,
                    mainTurnEpoch = mainTurnEpoch(),
                    originalPending = row,
                ),
            )
            return
        }
        sendStore.promote(id)
        publishPendingSends()
        if (mainTurnBusy()) {
            val runtimeId = runtimeSessionId ?: return
            val owner = captureSendOwner(row.sessionId, runtimeId, row.scope, sessionGeneration)
            val interruptedTurnEpoch = mainTurnEpoch()
            scope.launch {
                commitReceiptAndEnqueue(
                    owner,
                    row.copy(
                        state = PendingSendState.SENDING,
                        attempts = row.attempts + 1,
                        userOrderingReleased = false,
                    ),
                    row,
                    deleteSnapshotOnRollback = false,
                ) {
                    wsClient.send(
                        RpcMethods.SESSION_INTERRUPT,
                        SessionInterruptParams(owner.agentSessionId),
                        onSent = { requestId -> trackHardInterrupt(requestId, id, owner, interruptedTurnEpoch) },
                    )
                }
            }
        } else {
            drainPendingQueue()
        }
    }

    fun canSubmitMessage(): Boolean =
        uiState.value.pendingReasoningLevel == null &&
            wsClient.connectionStatus.value == ConnectionStatus.CONNECTED &&
            (
                (uiState.value.isSessionReady && runtimeSessionId != null) ||
                    (
                        uiState.value.currentSessionId == null &&
                            pendingInitialPrompt == null &&
                            requestTracker.hasLiveSessionCreate()
                    )
            )

    fun sendMessage(
        text: String,
        modeOverride: BusySendMode? = null,
        plainText: Boolean = false,
    ): Boolean {
        if (!canSubmitMessage()) return false
        val stagedAttachments = if (plainText) emptyList() else uiState.value.pendingAttachments
        if (text.isBlank() && stagedAttachments.isEmpty()) return false

        val trimmed = text.trim()
        if (!plainText && trimmed.startsWith("/", ignoreCase = true)) {
            if (isModelPickerCommand(trimmed)) {
                openModelPicker()
                return true
            }
            handleSlashCommand(trimmed)
            return true
        }

        val oversizedAttachment =
            stagedAttachments.firstOrNull {
                it.size > it.maxSourceBytes()
            }
        if (oversizedAttachment != null) {
            uiState.update {
                it.copy(
                    errorMessage = attachmentTooLargeMessage(oversizedAttachment),
                )
            }
            return false
        }

        val attachments = stagedAttachments.toList()
        val submissionKey =
            listOf(uiState.value.currentSessionId, text, attachments.joinToString { it.uri }).joinToString("\u001f")
        val now = nowNanos()
        if (submissionKey == lastSubmissionKey && now - lastSubmissionAt < 500_000_000L) return false
        val wasStreaming = mainTurnBusy()
        val clickedMainTurnEpoch = mainTurnEpoch()
        val hasOutstandingDelivery =
            sendStore.all().any {
                it.scope == sendScope() &&
                    it.sessionId == uiState.value.currentSessionId &&
                    it.state == PendingSendState.SENDING
            } ||
                hasPendingSendReservation(sendScope(), uiState.value.currentSessionId)
        val busy = wasStreaming || hasOutstandingDelivery
        val selectedMode = modeOverride ?: uiState.value.busySendMode
        val mode =
            when {
                selectedMode == BusySendMode.INTERRUPT && !wasStreaming && hasOutstandingDelivery -> {
                    BusySendMode.QUEUE
                }

                busy &&
                    selectedMode != BusySendMode.INTERRUPT &&
                    (attachments.isNotEmpty() || !wasStreaming) -> {
                    BusySendMode.QUEUE
                }

                else -> {
                    selectedMode
                }
            }

        val userMessage =
            ChatMessage(
                role = MessageRole.USER,
                content = text,
                attachments = if (attachments.isNotEmpty()) attachments else null,
                tokenCount = TokenEstimator.estimate(text).takeIf { it > 0 },
                messageProvenance = MessageProvenance.LOCAL_PENDING,
            )

        val storageSessionId = uiState.value.currentSessionId
        val agentSessionId = runtimeSessionId
        val currentScope = sendScope()
        val createdAt = nextPendingSendCreatedAt()
        if (storageSessionId != null &&
            agentSessionId != null &&
            (attachments.isNotEmpty() || hasPendingSendReservation(currentScope, storageSessionId))
        ) {
            val generation = sessionGeneration
            val pending =
                PendingSend(
                    id = userMessage.id,
                    scope = currentScope,
                    sessionId = storageSessionId,
                    text = text,
                    attachments = attachments,
                    mode = mode,
                    state =
                        if (busy && mode == BusySendMode.QUEUE) {
                            PendingSendState.QUEUED
                        } else {
                            PendingSendState.SENDING
                        },
                    createdAt = createdAt,
                )
            lastSubmissionKey = submissionKey
            lastSubmissionAt = now
            if (!plainText) clearAttachments()
            enqueuePendingSendReservation(
                PendingSendReservation(
                    pending = pending,
                    userMessage = userMessage,
                    wasStreaming = wasStreaming,
                    storageSessionId = storageSessionId,
                    agentSessionId = agentSessionId,
                    scope = currentScope,
                    generation = generation,
                    mainTurnEpoch = clickedMainTurnEpoch,
                ),
            )
            return true
        }
        if (storageSessionId != null && agentSessionId != null && busy && mode == BusySendMode.QUEUE) {
            try {
                sendStore.put(
                    PendingSend(
                        id = userMessage.id,
                        scope = currentScope,
                        sessionId = storageSessionId,
                        text = text,
                        attachments = attachments,
                        mode = mode,
                        createdAt = createdAt,
                        state =
                            if (busy && mode == BusySendMode.QUEUE) {
                                PendingSendState.QUEUED
                            } else {
                                PendingSendState.SENDING
                            },
                    ),
                )
            } catch (e: Exception) {
                uiState.update { it.copy(errorMessage = UiText.res(R.string.chat_msg_save_for_delivery_failed)) }
                return false
            }
        }
        lastSubmissionKey = submissionKey
        lastSubmissionAt = now
        if (!plainText) clearAttachments()

        uiState.update { state ->
            state.copy(
                messages = state.messages + userMessage,
                isSending = true,
            )
        }
        publishPendingSends()

        if (storageSessionId == null || agentSessionId == null) {
            pendingInitialPrompt =
                PendingPrompt(text, attachments, wasStreaming, userMessage, createdAt, clickedMainTurnEpoch)
            publishPendingSends()
            return true
        }

        if (busy && mode == BusySendMode.QUEUE) {
            queuedStagingIds.add(userMessage.id)
            scope.launch(ioDispatcher) {
                try {
                    stageQueuedAttachments(sendStore.all().first { it.id == userMessage.id })
                    repo.persistMessage(userMessage, storageSessionId)
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    failOutgoingBeforeSubmit(
                        userMessage.id,
                        UiText.res(R.string.chat_msg_retain_queued_attachment_failed),
                    )
                } finally {
                    queuedStagingIds.remove(userMessage.id)
                    drainPendingQueue()
                }
            }
            return true
        }

        if (wasStreaming && mode == BusySendMode.INTERRUPT) {
            val owner = captureSendOwner(storageSessionId, agentSessionId, currentScope, sessionGeneration)
            val interruptedTurnEpoch = mainTurnEpoch()
            val receipt =
                PendingSend(
                    id = userMessage.id,
                    scope = currentScope,
                    sessionId = storageSessionId,
                    text = text,
                    attachments = attachments,
                    mode = mode,
                    state = PendingSendState.SENDING,
                    createdAt = createdAt,
                )
            scope.launch {
                commitReceiptAndEnqueue(owner, receipt, null, deleteSnapshotOnRollback = false) {
                    wsClient.send(
                        RpcMethods.SESSION_INTERRUPT,
                        SessionInterruptParams(owner.agentSessionId),
                        onSent = { id -> trackHardInterrupt(id, userMessage.id, owner, interruptedTurnEpoch) },
                    )
                }
            }
            return true
        }

        dispatchPrompt(
            text = text,
            attachments = attachments,
            wasStreaming = wasStreaming,
            storageSessionId = storageSessionId,
            agentSessionId = agentSessionId,
            userMessage = userMessage,
            mode = if (wasStreaming) mode else BusySendMode.CORRECT,
            owner = captureSendOwner(storageSessionId, agentSessionId, currentScope),
            pendingReceipt =
                PendingSend(
                    id = userMessage.id,
                    scope = currentScope,
                    sessionId = storageSessionId,
                    text = text,
                    attachments = attachments,
                    mode = if (wasStreaming) mode else BusySendMode.CORRECT,
                    state = PendingSendState.SENDING,
                    createdAt = createdAt,
                ),
        )
        return true
    }

    fun handleQueueCommand(
        command: String,
        userMessage: ChatMessage,
    ) {
        val arg = command.split(" ", limit = 2).getOrElse(1) { "" }.trim()
        if (arg.isBlank()) {
            addAssistantMessage("usage: /queue <prompt>")
            return
        }
        val storageId = uiState.value.currentSessionId ?: return
        val runtimeId = runtimeSessionId ?: return
        val busy =
            mainTurnBusy() ||
                sendStore.all().any {
                    it.scope == sendScope() && it.sessionId == storageId && it.state == PendingSendState.SENDING
                }
        try {
            sendStore.put(
                PendingSend(
                    id = userMessage.id,
                    scope = sendScope(),
                    sessionId = storageId,
                    text = arg,
                    mode = BusySendMode.QUEUE,
                    state = if (busy) PendingSendState.QUEUED else PendingSendState.SENDING,
                ),
            )
        } catch (e: Exception) {
            removeUnconfirmedBubble(userMessage.id)
            uiState.update { it.copy(errorMessage = UiText.res(R.string.chat_msg_save_for_delivery_failed)) }
            return
        }
        publishPendingSends()
        if (busy) {
            scope.launch(ioDispatcher) { repo.persistMessage(userMessage, storageId) }
        } else {
            dispatchPrompt(
                text = arg,
                attachments = emptyList(),
                wasStreaming = false,
                storageSessionId = storageId,
                agentSessionId = runtimeId,
                userMessage = userMessage,
                mode = BusySendMode.QUEUE,
                queued = true,
            )
        }
    }

    fun dispatchPrompt(
        text: String,
        attachments: List<Attachment>,
        wasStreaming: Boolean,
        storageSessionId: String,
        agentSessionId: String,
        userMessage: ChatMessage? = null,
        mode: BusySendMode = BusySendMode.CORRECT,
        queued: Boolean = false,
        owner: SendOwner = captureSendOwner(storageSessionId, agentSessionId),
        pendingReceipt: PendingSend? = null,
        rollbackReceipt: PendingSend? = null,
        deleteSnapshotOnRollback: Boolean = false,
        outboundAlreadyStarted: Boolean = false,
    ): Job {
        val dispatchGeneration = owner.generation
        onLastOpenedSessionId(storageSessionId)
        val msgToPersist =
            userMessage ?: ChatMessage(
                role = MessageRole.USER,
                content = text,
                attachments = if (attachments.isNotEmpty()) attachments else null,
                tokenCount = TokenEstimator.estimate(text).takeIf { it > 0 },
                messageProvenance = MessageProvenance.LOCAL_PENDING,
            )
        val attemptedReceipt =
            pendingReceipt
                ?: sendStore.all().firstOrNull { it.id == msgToPersist.id }?.copy(state = PendingSendState.SENDING)
                ?: PendingSend(
                    id = msgToPersist.id,
                    scope = owner.scope,
                    sessionId = owner.storageSessionId,
                    text = text,
                    attachments = attachments,
                    mode = mode,
                    state = PendingSendState.SENDING,
                )

        return scope.launch(ioDispatcher) {
            val fileRefs = mutableListOf<String>()
            val preparedAttachments = mutableListOf<PreparedAttachment>()
            var receiptCommitted = outboundAlreadyStarted
            var outboundStarted = outboundAlreadyStarted

            suspend fun <T> enqueueOwned(action: () -> T): T? {
                val value =
                    if (!receiptCommitted) {
                        commitReceiptAndEnqueue(
                            owner,
                            attemptedReceipt,
                            rollbackReceipt,
                            deleteSnapshotOnRollback,
                            action,
                        )
                    } else {
                        withCurrentSendOwner(owner, action)
                    }
                if (value == null) {
                    if (outboundStarted) {
                        sendStore.update(msgToPersist.id) { it.copy(state = PendingSendState.UNKNOWN) }
                        publishPendingSends()
                    }
                    return null
                }
                receiptCommitted = true
                outboundStarted = true
                return value
            }

            try {
                for (attachment in attachments) {
                    when (val result = prepareAttachment(attachment)) {
                        is PrepareAttachmentResult.Success -> {
                            preparedAttachments += result.prepared
                        }

                        PrepareAttachmentResult.TooLarge -> {
                            if (!outboundStarted) {
                                restoreKnownUnsentReceipt(
                                    attemptedReceipt,
                                    rollbackReceipt,
                                    deleteSnapshotOnRollback,
                                )
                            }
                            if (!outboundStarted && rollbackReceipt != null) {
                                withCurrentSendOwner(owner) {
                                    removeUnconfirmedBubble(msgToPersist.id)
                                    uiState.update { it.copy(errorMessage = attachmentTooLargeMessage(attachment)) }
                                }
                            } else {
                                rejectOversizedAttachment(
                                    attachment,
                                    attachments,
                                    msgToPersist,
                                    wasStreaming,
                                    dispatchGeneration,
                                )
                            }
                            return@launch
                        }

                        PrepareAttachmentResult.Unreadable -> {
                            if (!outboundStarted) {
                                restoreKnownUnsentReceipt(
                                    attemptedReceipt,
                                    rollbackReceipt,
                                    deleteSnapshotOnRollback,
                                )
                            }
                            if (!outboundStarted && rollbackReceipt != null) {
                                withCurrentSendOwner(owner) {
                                    removeUnconfirmedBubble(msgToPersist.id)
                                    uiState.update {
                                        it.copy(
                                            errorMessage =
                                                UiText.res(R.string.chat_msg_attachment_unavailable, attachment.name),
                                            isAgentTyping = mainTurnBusy(),
                                        )
                                    }
                                }
                            } else {
                                failOutgoingBeforeSubmit(
                                    msgToPersist.id,
                                    UiText.res(R.string.chat_msg_attachment_unavailable, attachment.name),
                                    dispatchGeneration,
                                )
                            }
                            return@launch
                        }
                    }
                }

                if (withCurrentSendOwner(owner) { true } != true) {
                    if (!outboundStarted) {
                        retainPromptAfterOwnerLoss(
                            attemptedReceipt,
                            rollbackReceipt,
                            deleteSnapshotOnRollback,
                        )
                    }
                    return@launch
                }
                try {
                    repo.persistMessage(msgToPersist, owner.storageSessionId)
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    Log.e(TAG, "Failed to persist outgoing message", e)
                    if (outboundStarted) {
                        sendStore.update(msgToPersist.id) { it.copy(state = PendingSendState.UNKNOWN) }
                    } else {
                        restoreKnownUnsentReceipt(attemptedReceipt, rollbackReceipt, deleteSnapshotOnRollback)
                    }
                    if (sessionContext.isCurrentSend(owner)) {
                        uiState.update { state ->
                            state.copy(
                                messages = state.messages.filterNot { it.id == msgToPersist.id },
                                pendingAttachments = attachments + state.pendingAttachments,
                                composerTextToRestore = msgToPersist.content,
                                errorMessage = UiText.res(R.string.chat_msg_save_message_failed),
                                isAgentTyping = wasStreaming,
                            )
                        }
                    }
                    return@launch
                }

                for ((attachment, encodedFile) in preparedAttachments) {
                    try {
                        val b64 = encodedFile.readText(Charsets.US_ASCII)
                        if (attachment.isImage) {
                            val deferred =
                                enqueueOwned {
                                    wsClient.requestTyped(
                                        RpcMethods.IMAGE_ATTACH_BYTES,
                                        ImageAttachBytesParams(
                                            sessionId = owner.agentSessionId,
                                            contentBase64 = "data:${attachment.mimeType};base64,$b64",
                                            filename = attachment.name,
                                            ext = attachment.fileExtension,
                                        ),
                                    )
                                } ?: return@launch
                            val response = deferred.await()
                            val result = if (response is JsonElement) response.toAny() else response

                            @Suppress("UNCHECKED_CAST")
                            val ok = (result as? Map<String, Any?>)?.get("attached") as? Boolean
                            if (ok != true) error("Image attachment was not accepted")
                        } else {
                            val deferred =
                                enqueueOwned {
                                    wsClient.requestTyped(
                                        RpcMethods.FILE_ATTACH,
                                        FileAttachParams(
                                            sessionId = owner.agentSessionId,
                                            dataUrl = "data:${attachment.mimeType};base64,$b64",
                                            name = attachment.name,
                                        ),
                                    )
                                } ?: return@launch
                            val response = deferred.await()
                            val result = if (response is JsonElement) response.toAny() else response

                            @Suppress("UNCHECKED_CAST")
                            val refText = (result as? Map<String, Any?>)?.get("ref_text") as? String
                            if (refText.isNullOrBlank()) error("File attachment was not accepted")
                            fileRefs.add(refText)
                        }
                    } catch (e: Exception) {
                        if (e is CancellationException) throw e
                        Log.e(TAG, "Failed to upload attachment ${attachment.name}", e)
                        failOutgoingBeforeSubmit(
                            msgToPersist.id,
                            UiText.res(R.string.chat_msg_upload_failed, attachment.name),
                            dispatchGeneration,
                        )
                        return@launch
                    }
                }

                val fullText =
                    if (fileRefs.isEmpty()) {
                        text
                    } else {
                        fileRefs.joinToString("\n") +
                            if (text.isNotBlank()) "\n\n$text" else ""
                    }
                if (sessionContext.isCurrentSend(owner)) {
                    io.wutz.apollo.data.session.ActiveSessionHolder.set(
                        owner.agentSessionId,
                        owner.storageSessionId,
                    )
                }
                captureTurnUsageBaselineIfNeeded()
                if (wasStreaming && attachments.isEmpty() && !queued) {
                    val sent =
                        if (mode == BusySendMode.GUIDE) {
                            enqueueOwned {
                                wsClient.send(
                                    RpcMethods.SESSION_STEER,
                                    SessionCorrectionParams(owner.agentSessionId, fullText),
                                    onSent = { id ->
                                        trackOutgoingRequest(
                                            id,
                                            msgToPersist.id,
                                            WsMethods.SESSION_STEER,
                                            dispatchGeneration,
                                            owner.storageSessionId,
                                        )
                                    },
                                )
                            }
                        } else {
                            enqueueOwned {
                                wsClient.sendRedirect(
                                    owner.agentSessionId,
                                    fullText,
                                    onSent = { id ->
                                        trackOutgoingRequest(
                                            id,
                                            msgToPersist.id,
                                            WsMethods.SESSION_REDIRECT,
                                            dispatchGeneration,
                                            owner.storageSessionId,
                                        )
                                    },
                                )
                            }
                        }
                    if (sent == null) return@launch
                } else {
                    if (!queued) prepareTurnCorrelation(owner.storageSessionId)
                    val sent =
                        enqueueOwned {
                            wsClient.sendMessage(
                                owner.agentSessionId,
                                fullText,
                                onSent = { id ->
                                    trackOutgoingRequest(
                                        id,
                                        msgToPersist.id,
                                        WsMethods.PROMPT_SUBMIT,
                                        dispatchGeneration,
                                        owner.storageSessionId,
                                    )
                                },
                                queued = queued,
                            )
                        }
                    if (sent == null) return@launch
                }
            } finally {
                preparedAttachments.forEach { it.encodedFile.delete() }
            }
        }
    }

    suspend fun prepareTurnCorrelation(storageSessionId: String?) {
        if (storageSessionId.isNullOrBlank()) return
        turnBoundaryCapture(correlationScopeId(), storageSessionId)
    }

    private fun captureTurnUsageBaselineIfNeeded() {
        if (streamingState.value.turnUsageBaselineCaptured) return
        streamingState.update {
            if (it.turnUsageBaselineCaptured) {
                it
            } else {
                it.copy(
                    turnUsageBaseline = uiState.value.sessionUsage,
                    turnUsageBaselineCaptured = true,
                )
            }
        }
    }

    private suspend fun prepareAttachment(attachment: Attachment): PrepareAttachmentResult {
        var encodedFile: File? = null
        var downscaled: PreparedUploadImage? = null
        return try {
            val uri = Uri.parse(attachment.uri)
            downscaled = prepareImage(attachment)
            encodedFile = File.createTempFile("chat-attachment-", ".b64", cacheDir())
            val result =
                (downscaled?.file?.inputStream() ?: openInputStream(uri))?.use { input ->
                    encodedFile.outputStream().buffered().use { output ->
                        encodeAttachmentBase64(input, output)
                    }
                } ?: return PrepareAttachmentResult.Unreadable.also { encodedFile.delete() }

            when (result) {
                AttachmentSizeResult.WITHIN_LIMIT -> {
                    PrepareAttachmentResult.Success(
                        PreparedAttachment(downscaled?.attachment ?: attachment, encodedFile),
                    )
                }

                AttachmentSizeResult.TOO_LARGE -> {
                    PrepareAttachmentResult.TooLarge.also { encodedFile.delete() }
                }
            }
        } catch (e: Exception) {
            encodedFile?.delete()
            if (e is CancellationException) throw e
            Log.e(TAG, "Failed to prepare attachment: ${e.message}", e)
            PrepareAttachmentResult.Unreadable
        } finally {
            downscaled?.file?.delete()
        }
    }

    private fun rejectOversizedAttachment(
        attachment: Attachment,
        attachments: List<Attachment>,
        message: ChatMessage,
        wasStreaming: Boolean,
        generation: Long,
    ) {
        Log.w(TAG, "Rejecting oversized attachment: ${attachment.name}")
        if (generation != sessionGeneration) return
        removePendingSend(message.id)
        uiState.update { state ->
            state.copy(
                messages = state.messages.filterNot { it.id == message.id },
                pendingAttachments = attachments + state.pendingAttachments,
                composerTextToRestore = message.content,
                errorMessage = attachmentTooLargeMessage(attachment),
                isAgentTyping = wasStreaming,
            )
        }
    }

    private fun attachmentTooLargeMessage(attachment: Attachment): UiText =
        UiText.res(R.string.chat_msg_attachment_too_large, attachment.name)
}
