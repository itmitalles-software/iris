package io.wutz.apollo.ui.chat

import io.wutz.apollo.R
import io.wutz.apollo.data.model.SessionMessagesResponse
import io.wutz.apollo.data.remote.HermesApiService
import io.wutz.apollo.data.remote.NetworkResult
import io.wutz.apollo.data.remote.safeApiCall
import io.wutz.apollo.notification.ReplyNotificationTarget
import io.wutz.apollo.ui.common.toUiText
import io.wutz.apollo.util.UiText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Coordinates Room cache paging, REST history hydration, incremental sync, older-page loading,
 * history merging, and out-of-window pending-receipt reconciliation (issue #31 phase 2).
 */
internal class ChatHistoryCoordinator(
    private val scope: CoroutineScope,
    private val ioDispatcher: CoroutineDispatcher,
    private val historyDispatcher: CoroutineDispatcher,
    private val uiState: MutableStateFlow<ChatUiState>,
    private val streamingState: MutableStateFlow<StreamingState>,
    private val repo: ChatPersistenceRepository,
    private val sendStore: ChatSendStore,
    private val sessionContext: ChatSessionContext,
    private val sendScope: () -> String,
    private val activeProfile: () -> String,
    private val api: () -> HermesApiService,
    private val activeReplyTarget: () -> ReplyNotificationTarget?,
    private val gatewayMediaUrl: (String) -> String?,
    private val isCurrentSessionRequest: (sessionId: String?, generation: Long) -> Boolean,
    private val sessionHasServerPresence: () -> Boolean,
    private val onServerPresenceConfirmed: () -> Unit,
    private val mainTurnBusy: () -> Boolean,
    private val mainTurnEpoch: () -> Long,
    private val lastMainCompletionAt: () -> Long,
    private val hasAcceptedTurnAtOrBefore: (messageId: String, epoch: Long) -> Boolean,
    private val removePendingSend: (String) -> Unit,
    private val markPendingSend: (String, PendingSendState) -> Unit,
    private val publishPendingSends: () -> Unit,
    private val drainPendingQueue: () -> Unit,
    private val releaseUnreferencedSnapshots: () -> Unit,
    private val finishResumeWhenHydrated: (Long) -> Unit,
    private val handleResumeFailure: (sessionId: String, generation: Long, logMsg: String, uiMsg: UiText) -> Unit,
    private val pageSize: Int = MESSAGE_PAGE_SIZE,
) {
    private var historyPager = ChatHistoryPager(pageSize)
    private var isSyncingMessages = false
    private var cacheCursor: ChatPersistenceRepository.Cursor? = null
    private var cacheHasOlder = false
    private var cacheLoaded = false
    private var cacheJob: Job? = null
    private var hydrationJob: Job? = null
    private var olderJob: Job? = null
    private var syncJob: Job? = null
    private var receiptLookupJob: Job? = null
    private var receiptLookupCursor = 0L
    private val historyFetchMutex = Mutex()
    private var hydrationRequestSequence = 0L
    private var activeHydrationRequestSequence = 0L

    var hydratedGeneration: Long = -1L

    val latestPaging: Boolean get() = historyPager.latest

    private val sessionGeneration: Long get() = sessionContext.generation

    fun isCurrentHydration(
        sessionId: String?,
        generation: Long,
        requestSequence: Long,
    ): Boolean = requestSequence == activeHydrationRequestSequence && isCurrentSessionRequest(sessionId, generation)

    fun olderHistoryPosition(): Triple<Int, ChatPersistenceRepository.Cursor?, Int> =
        Triple(uiState.value.messages.size, cacheCursor, historyPager.offset)

    suspend fun joinOlderJob() {
        olderJob?.join()
    }

    fun resetReceiptLookup() {
        receiptLookupJob?.cancel()
        receiptLookupJob = null
        receiptLookupCursor = 0L
    }

    fun cancelForDisconnect() {
        hydratedGeneration = -1L
        activeHydrationRequestSequence = ++hydrationRequestSequence
        hydrationJob?.cancel()
        olderJob?.cancel()
        syncJob?.cancel()
        cacheJob?.cancel()
        isSyncingMessages = false
    }

    fun loadCachedIfNeeded(sessionId: String) {
        if (!cacheLoaded) loadCachedMessages(sessionId, sessionGeneration)
    }

    fun resetOnSessionReset() {
        hydratedGeneration = -1L
        cacheJob?.cancel()
        hydrationJob?.cancel()
        olderJob?.cancel()
        syncJob?.cancel()
        resetReceiptLookup()
        activeHydrationRequestSequence = 0L
        cacheCursor = null
        cacheHasOlder = false
        cacheLoaded = false
        historyPager = ChatHistoryPager(pageSize)
        isSyncingMessages = false
    }

    /**
     * CPU work never runs in StateFlow.update: it may retry. If a WS event or another
     * page changes the transcript during compute, recompute against that newer snapshot.
     */
    internal suspend fun mergeHistoryPage(
        isCurrent: () -> Boolean,
        cached: Boolean = false,
        prepend: Boolean = false,
        pageIsNewest: Boolean = false,
        pageIsComplete: Boolean = false,
        mapPage: (List<ChatMessage>) -> List<ChatMessage>,
    ): List<ChatMessage>? {
        var attempt = 0
        while (isCurrent()) {
            attempt++
            val snapshot = uiState.value
            val visibleIds = snapshot.messages.map { it.id }.toSet()
            val currentSendScope = sendScope()
            val receiptRows =
                sendStore
                    .all()
                    .filter { it.scope == currentSendScope && it.sessionId == snapshot.currentSessionId }
            val receiptsById = receiptRows.associateBy { it.id }
            val receiptBackedIds =
                receiptRows
                    .filter {
                        it.state in
                            setOf(PendingSendState.SENDING, PendingSendState.ACCEPTED, PendingSendState.UNKNOWN)
                    }.mapTo(mutableSetOf()) { it.id }
            val restoredAcceptedReceiptIds =
                receiptRows
                    .filter { it.state == PendingSendState.ACCEPTED && it.requiresExactReconciliation }
                    .mapTo(mutableSetOf()) { it.id }
            val receiptCandidates =
                if (cached) {
                    emptyList()
                } else {
                    receiptRows
                        .filter {
                            it.id !in visibleIds &&
                                (
                                    (it.state != PendingSendState.UNKNOWN && !it.requiresExactReconciliation) ||
                                        it.userRowId != null
                                ) &&
                                it.state in
                                setOf(PendingSendState.SENDING, PendingSendState.ACCEPTED, PendingSendState.UNKNOWN)
                        }.map {
                            ChatMessage(
                                id = it.id,
                                role = MessageRole.USER,
                                content = it.text,
                                attachments = it.attachments,
                                timestamp = it.createdAt,
                                serverRowId = it.userRowId,
                            )
                        }
                }
            val receiptCandidateIds = receiptCandidates.map { it.id }.toSet()
            val exactOnlyIds =
                receiptRows
                    .filter { it.state == PendingSendState.UNKNOWN || it.requiresExactReconciliation }
                    .mapTo(mutableSetOf()) { it.id }
            exactOnlyIds.addAll(
                snapshot.messages
                    .filter { it.isRestoredUnconfirmed && it.messageProvenance == MessageProvenance.LOCAL_PENDING }
                    .map { it.id },
            )
            val merge = {
                val mapped = mapPage(snapshot.messages)
                val currentById = snapshot.messages.associateBy { it.id }
                val page =
                    if (cached) {
                        mapped.map { message ->
                            val receipt = receiptsById[message.id]
                            val coldPendingOrphan =
                                message.role == MessageRole.USER &&
                                    message.messageProvenance == MessageProvenance.LOCAL_PENDING &&
                                    message.canonicalRestId == null &&
                                    message.localAnchorOrder == null &&
                                    message.localPredecessorId == null &&
                                    !message.isPermanentlyLocal() &&
                                    (
                                        receipt == null ||
                                            (
                                                receipt.state == PendingSendState.ACCEPTED &&
                                                    receipt.requiresExactReconciliation
                                            )
                                    )
                            message.copy(
                                isHistoricalCache =
                                    when {
                                        currentById[message.id]?.isHistoricalCache == false -> false
                                        message.isPermanentlyLocal() -> false
                                        message.messageProvenance == MessageProvenance.LOCAL_PENDING -> false
                                        message.canonicalRestId != null -> true
                                        message.role == MessageRole.USER -> false
                                        else -> true
                                    },
                                isRestoredUnconfirmed =
                                    when {
                                        message.role != MessageRole.USER ||
                                            message.canonicalRestId != null ||
                                            message.isPermanentlyLocal() ||
                                            (
                                                message.messageProvenance == MessageProvenance.LOCAL_PENDING &&
                                                    !coldPendingOrphan
                                            ) ||
                                            (
                                                message.id in receiptBackedIds &&
                                                    message.id !in restoredAcceptedReceiptIds
                                            ) -> {
                                            false
                                        }

                                        currentById[message.id] != null -> {
                                            currentById.getValue(message.id).isRestoredUnconfirmed
                                        }

                                        else -> {
                                            true
                                        }
                                    },
                            )
                        }
                    } else {
                        mapped
                    }
                val contentMatchExcludedIds =
                    exactOnlyIds +
                        page
                            .filter {
                                it.isRestoredUnconfirmed &&
                                    it.messageProvenance == MessageProvenance.LOCAL_PENDING
                            }.map { it.id }
                val merged =
                    if (cached) {
                        mergeCachedTranscriptPage(
                            page,
                            snapshot.messages,
                            contentMatchExcludedIds = contentMatchExcludedIds,
                        )
                    } else {
                        val offered = snapshot.messages + receiptCandidates
                        mergeTranscriptWithLive(
                            page,
                            offered,
                            chronological = !prepend,
                            preserveLiveIds = true,
                            contentMatchExcludedIds = contentMatchExcludedIds,
                            supersededRowIds =
                                if (prepend) {
                                    emptySet()
                                } else {
                                    supersededUserRowIds(page, snapshot.messages, pageIsNewest, pageIsComplete)
                                },
                        ).filterNot { it.id in receiptCandidateIds && it.canonicalRestId == null }
                    }
                val stableMessages = if (merged == snapshot.messages) snapshot.messages else merged
                Triple(page, stableMessages, hydrateTodosFromMessages(merged).ifEmpty { snapshot.todos })
            }
            val computed =
                if (attempt <= MAX_BACKGROUND_HISTORY_MERGES) withContext(historyDispatcher) { merge() } else merge()
            if (!isCurrent()) return null
            var applied = false
            uiState.update { current ->
                applied = isCurrent() && current.messages === snapshot.messages && current.todos === snapshot.todos
                if (applied) current.copy(messages = computed.second, todos = computed.third) else current
            }
            if (applied) {
                ChatImageDiagnostics.history(snapshot.messages, computed.first, computed.second, cached)
                if (!cached) releaseUnreferencedSnapshots()
                return computed.first
            }
        }
        return null
    }

    private fun publishHistoryAvailability() {
        uiState.update { it.copy(hasOlderMessages = cacheHasOlder || historyPager.hasOlder) }
    }

    private suspend fun readCachedPage(
        sessionId: String,
        generation: Long,
        isCurrent: () -> Boolean = { isCurrentSessionRequest(sessionId, generation) },
    ): Boolean {
        val before = cacheCursor
        val page = withContext(historyDispatcher) { repo.loadPage(sessionId, before, pageSize) }
        val valid = { isCurrent() && cacheCursor == before }
        if (!valid()) return false
        mergeHistoryPage(valid, cached = true) {
            page.messages.map { message ->
                if (message.role == MessageRole.USER && message.attachments.isNullOrEmpty()) {
                    message.copy(
                        attachments =
                            userImageAttachments(
                                message.content,
                                gatewayMediaUrl,
                            ).takeIf { it.isNotEmpty() },
                    )
                } else {
                    message
                }
            }
        } ?: return false
        if (!valid()) return false
        cacheCursor = page.cursor
        cacheHasOlder = page.hasOlder
        cacheLoaded = true
        publishHistoryAvailability()
        return true
    }

    fun loadCachedMessages(
        sessionId: String,
        generation: Long,
    ): Job {
        cacheJob?.cancel()
        return scope
            .launch {
                try {
                    readCachedPage(sessionId, generation)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (isCurrentSessionRequest(sessionId, generation)) {
                        cacheHasOlder = true
                        publishHistoryAvailability()
                        uiState.update {
                            it.copy(
                                errorMessage =
                                    UiText.res(R.string.chat_msg_load_cached_failed, e.message ?: e.toString()),
                            )
                        }
                    }
                } finally {
                    if (isCurrentSessionRequest(sessionId, generation) && uiState.value.messages.isNotEmpty()) {
                        uiState.update { it.copy(isLoading = false) }
                    }
                }
            }.also { cacheJob = it }
    }

    fun loadSessionMessages(
        sessionId: String,
        generation: Long,
    ): Job {
        if (activeHydrationRequestSequence != 0L && cacheJob?.isActive == true) {
            cacheJob?.cancel()
            if (!cacheLoaded) loadCachedMessages(sessionId, generation)
        }
        val requestSequence = ++hydrationRequestSequence
        activeHydrationRequestSequence = requestSequence
        hydrationJob?.cancel()
        receiptLookupJob?.cancel()
        receiptLookupJob = null
        olderJob?.cancel()
        syncJob?.cancel()
        isSyncingMessages = false
        uiState.update { it.copy(isLoadingOlder = false) }
        val valid = { isCurrentHydration(sessionId, generation, requestSequence) }
        return scope
            .launch {
                try {
                    val latestResult = fetchMessagePage(sessionId, 0, pageSize, order = "latest")
                    if (!valid()) return@launch
                    val useLatest =
                        latestResult is NetworkResult.Success && historyPager.acceptProbe(latestResult.data)
                    val (result, requestedOffset) =
                        if (useLatest || latestResult is NetworkResult.Failure) {
                            latestResult to 0
                        } else {
                            val count = fetchServerMessageCount(sessionId, generation, requestSequence)
                            if (!valid()) return@launch
                            val offset = (count - pageSize).coerceAtLeast(0)
                            fetchMessagePage(sessionId, offset, pageSize) to offset
                        }
                    if (!valid()) return@launch
                    when (result) {
                        is NetworkResult.Success -> {
                            val serverOffset = result.data.effectiveOffset(requestedOffset)
                            val raw = result.data.messages
                            val page =
                                mergeHistoryPage(
                                    valid,
                                    pageIsNewest = useLatest && serverOffset == 0,
                                    pageIsComplete = raw.size < pageSize,
                                ) { current ->
                                    mapServerMessages(
                                        sessionId,
                                        raw,
                                        serverOffset,
                                        useLatest,
                                        current,
                                        activeReplyTarget = activeReplyTarget(),
                                        mediaUrl = gatewayMediaUrl,
                                    )
                                } ?: return@launch
                            persistHistoryPage(page, sessionId)
                            if (!valid()) return@launch
                            historyPager.hydrated(result.data, serverOffset, useLatest)
                            onServerPresenceConfirmed()
                            publishHistoryAvailability()
                            hydratedGeneration = generation
                            finishResumeWhenHydrated(generation)
                        }

                        is NetworkResult.Failure -> {
                            val error = result.error.message
                            if (error.contains("404", ignoreCase = true) ||
                                error.contains("not found", ignoreCase = true)
                            ) {
                                historyPager.unavailable()
                                publishHistoryAvailability()
                                hydratedGeneration = generation
                                finishResumeWhenHydrated(generation)
                            } else {
                                if (hydratedGeneration == generation) hydratedGeneration = -1L
                                handleResumeFailure(
                                    sessionId,
                                    generation,
                                    "Failed to load messages: $error",
                                    UiText.res(R.string.chat_msg_load_messages_failed, error),
                                )
                            }
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (valid()) {
                        hydratedGeneration = -1L
                        handleResumeFailure(
                            sessionId,
                            generation,
                            "Failed to load messages: ${e.message}",
                            UiText.res(R.string.chat_msg_load_messages_failed, e.message ?: e.toString()),
                        )
                    }
                } finally {
                    if (valid()) uiState.update { it.copy(isLoading = false) }
                }
            }.also { hydrationJob = it }
    }

    private suspend fun persistHistoryPage(
        page: List<ChatMessage>,
        sessionId: String,
    ) {
        val currentScope = sendScope()
        val generation = sessionGeneration
        val pageIds = page.mapNotNull { it.canonicalRestId }.toSet()
        val aliases = uiState.value.messages.filter { it.restId in pageIds && !RestMessageId.isRest(it.id) }
        withContext(historyDispatcher) {
            repo.persistMessages(
                page.mapNotNull { message -> message.canonicalRestId?.let { message.copy(id = it, restId = null) } },
                sessionId,
            )
            repo.confirmIdentities(aliases, sessionId)
        }
        if (!isCurrentSessionRequest(sessionId, generation) || currentScope != sendScope()) return
        val scopedPending =
            sendStore.all().filter { it.scope == currentScope && it.sessionId == sessionId }
        val pageRowIds = page.mapNotNull { it.serverRowId }.toSet()
        (
            pendingSendIdsConfirmedByDurableAliases(aliases + page, scopedPending) +
                pendingSendIdsConfirmedByRowIds(pageRowIds, scopedPending)
        ).forEach(removePendingSend)
        publishPendingSends()
        drainPendingQueue()
        reconcileOlderPendingReceipts(sessionId)
    }

    /** Confirm acknowledged rows outside the latest page without replacing the visible transcript. */
    private fun reconcileOlderPendingReceipts(sessionId: String) {
        if (receiptLookupJob?.isActive == true) return
        val currentScope = sendScope()
        val generation = sessionGeneration
        val requestSequence = activeHydrationRequestSequence
        val profile = activeProfile()
        val service = api()
        val eligibleStates = setOf(PendingSendState.SENDING, PendingSendState.ACCEPTED, PendingSendState.UNKNOWN)
        val candidates =
            sendStore.all().filter {
                it.scope == currentScope && it.sessionId == sessionId && it.state in eligibleStates &&
                    it.userRowId != null && it.userRowId in 1L..Int.MAX_VALUE.toLong()
            }
        val rowIds = candidates.mapNotNull { it.userRowId }.distinct().sorted()
        val batch =
            (rowIds.filter { it > receiptLookupCursor } + rowIds.filter { it <= receiptLookupCursor })
                .take(MAX_PENDING_RECEIPT_LOOKUPS)
        if (batch.isEmpty()) return
        val valid = {
            isCurrentHydration(sessionId, generation, requestSequence) && currentScope == sendScope()
        }
        receiptLookupJob =
            scope.launch {
                for (rowId in batch) {
                    if (!valid()) return@launch
                    receiptLookupCursor = rowId
                    try {
                        val result =
                            withContext(ioDispatcher) {
                                safeApiCall {
                                    service.getSessionMessagesAround(sessionId, rowId.toInt(), profile, limit = 1)
                                }
                            }
                        if (!valid()) return@launch
                        if (result !is NetworkResult.Success) continue
                        val response = result.data
                        if ((response.session_id != null && response.session_id != sessionId) ||
                            (response.profile != null && response.profile != profile) ||
                            (response.pagination.row_id != null && response.pagination.row_id.toLong() != rowId) ||
                            response.messages.size != 1 ||
                            response.messages.none { it.id?.toLong() == rowId && it.role == "user" }
                        ) {
                            continue
                        }
                        val proven = candidates.filter { it.userRowId == rowId }
                        sendStore
                            .all()
                            .filter { current ->
                                current in proven && current.state in eligibleStates
                            }.forEach { removePendingSend(it.id) }
                        drainPendingQueue()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        // Missing/unsupported endpoints and transient failures leave delivery unknown.
                    }
                }
            }
    }

    fun loadOlderMessages() {
        val state = uiState.value
        val sessionId = state.currentSessionId ?: return
        if (!state.hasOlderMessages || state.isLoadingOlder || olderJob?.isActive == true) return
        if (cacheJob?.isActive == true) return
        val fromCache = cacheHasOlder || !cacheLoaded
        if (!fromCache && (hydrationJob?.isActive == true || isSyncingMessages || !historyPager.hasOlder)) return
        val generation = sessionGeneration
        val requestSequence = activeHydrationRequestSequence
        val valid = { isCurrentHydration(sessionId, generation, requestSequence) }
        uiState.update { it.copy(isLoadingOlder = true) }
        olderJob =
            scope.launch {
                try {
                    while (cacheHasOlder || !cacheLoaded) {
                        val beforeMessages = uiState.value.messages
                        if (!readCachedPage(sessionId, generation, valid)) return@launch
                        val afterMessages = uiState.value.messages
                        val addedRows =
                            withContext(historyDispatcher) {
                                val previousIds = beforeMessages.mapTo(HashSet()) { it.id }
                                afterMessages.any { it.id !in previousIds }
                            }
                        if (!valid()) return@launch
                        if (addedRows) return@launch
                    }
                    if (hydrationJob?.isActive == true || isSyncingMessages) return@launch
                    val request = historyPager.olderRequest() ?: return@launch
                    val useLatest = historyPager.latest
                    val result = fetchMessagePage(sessionId, request.offset, request.limit, request.order)
                    if (!valid()) return@launch
                    when (result) {
                        is NetworkResult.Success -> {
                            val returnedOffset = result.data.effectiveOffset(request.offset)
                            val raw = result.data.messages
                            val page =
                                mergeHistoryPage(valid, prepend = true) { current ->
                                    mapServerMessages(
                                        sessionId,
                                        raw,
                                        returnedOffset,
                                        useLatest,
                                        current,
                                        isPagingOlder = true,
                                        activeReplyTarget = activeReplyTarget(),
                                        mediaUrl = gatewayMediaUrl,
                                    )
                                } ?: return@launch
                            persistHistoryPage(page, sessionId)
                            if (!valid()) return@launch
                            historyPager.loadedOlder(returnedOffset, raw.size)
                            publishHistoryAvailability()
                        }

                        is NetworkResult.Failure -> {
                            uiState.update {
                                it.copy(
                                    errorMessage =
                                        UiText.res(
                                            R.string.chat_msg_load_older_failed,
                                            result.error.toUiText(),
                                        ),
                                )
                            }
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (valid()) {
                        uiState.update {
                            it.copy(
                                errorMessage =
                                    UiText.res(R.string.chat_msg_load_older_failed, e.message ?: e.toString()),
                            )
                        }
                    }
                } finally {
                    if (valid()) uiState.update { it.copy(isLoadingOlder = false) }
                }
            }
    }

    fun syncCurrentSession() {
        if (!sessionHasServerPresence()) return
        val state = uiState.value
        val sessionId = state.currentSessionId ?: return
        if (isSyncingMessages ||
            hydrationJob?.isActive == true ||
            state.isLoading ||
            state.isLoadingOlder ||
            state.isAgentTyping ||
            streamingState.value.streamingMessage != null
        ) {
            return
        }
        val generation = sessionGeneration
        val requestSequence = activeHydrationRequestSequence
        val valid = { isCurrentHydration(sessionId, generation, requestSequence) }
        val useLatest = historyPager.latest
        val completionAt = lastMainCompletionAt()
        val completedTurnEpoch = mainTurnEpoch()
        val unverifiedAccepted =
            sendStore.all().filter {
                it.scope == sendScope() &&
                    it.sessionId == sessionId &&
                    it.state == PendingSendState.ACCEPTED &&
                    it.createdAt <= completionAt &&
                    hasAcceptedTurnAtOrBefore(it.id, completedTurnEpoch)
            }
        val nextOffset =
            if (useLatest) {
                0
            } else {
                state.messages
                    .mapNotNull { serverMessageIndex(it.canonicalRestId ?: it.id, sessionId) }
                    .maxOrNull()
                    ?.plus(1)
                    ?: historyPager.offset
            }
        val probeLatest = historyPager.needsProbe
        isSyncingMessages = true
        syncJob =
            scope.launch {
                try {
                    var latestOrder = useLatest
                    var result =
                        fetchMessagePage(
                            sessionId,
                            if (probeLatest) 0 else nextOffset,
                            pageSize,
                            if (latestOrder || probeLatest) "latest" else null,
                        )
                    if (!valid()) return@launch
                    if (probeLatest) {
                        val probe = result
                        if (probe is NetworkResult.Success && historyPager.acceptProbe(probe.data)) {
                            latestOrder = true
                        } else {
                            result = fetchMessagePage(sessionId, nextOffset, pageSize, null)
                            if (!valid()) return@launch
                        }
                    }
                    if (result is NetworkResult.Success) {
                        val offset = result.data.effectiveOffset(if (latestOrder) 0 else nextOffset)
                        val page =
                            mergeHistoryPage(
                                valid,
                                pageIsNewest = latestOrder && offset == 0,
                                pageIsComplete = result.data.messages.size < pageSize,
                            ) { current ->
                                mapServerMessages(
                                    sessionId,
                                    result.data.messages,
                                    offset,
                                    latestOrder,
                                    current,
                                    isPagingOlder = false,
                                    activeReplyTarget = activeReplyTarget(),
                                    mediaUrl = gatewayMediaUrl,
                                )
                            } ?: return@launch
                        persistHistoryPage(page, sessionId)
                        if (!valid()) return@launch
                        if (latestOrder) {
                            historyPager.syncedLatest(result.data, offset)
                            publishHistoryAvailability()
                        }
                        if (!mainTurnBusy() && mainTurnEpoch() == completedTurnEpoch) {
                            unverifiedAccepted.forEach { receipt ->
                                if (canDemoteAcceptedReceipt(receipt) && sendStore.all().any { it == receipt }) {
                                    markPendingSend(receipt.id, PendingSendState.UNKNOWN)
                                }
                            }
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (valid()) {
                        uiState.update {
                            it.copy(
                                errorMessage =
                                    UiText.res(R.string.chat_msg_sync_failed, e.message ?: e.toString()),
                            )
                        }
                    }
                } finally {
                    if (valid()) isSyncingMessages = false
                }
            }
    }

    private suspend fun fetchServerMessageCount(
        sessionId: String,
        generation: Long,
        requestSequence: Long,
    ): Int {
        val known =
            uiState.value.sessions
                .find { it.id == sessionId }
                ?.messageCount
        if (known != null) return known
        val result =
            withContext(ioDispatcher) {
                safeApiCall { api().getSessions(limit = 100, offset = 0, order = "recent") }
            }
        if (result is NetworkResult.Success) {
            val sessions = result.data.sessions.orEmpty()
            val count = sessions.find { it.id == sessionId }?.message_count
            if (count != null) {
                uiState.update { current ->
                    if (isCurrentHydration(sessionId, generation, requestSequence)) {
                        current.copy(
                            sessions =
                                current.sessions.map {
                                    if (it.id == sessionId) {
                                        it.copy(messageCount = count)
                                    } else {
                                        it
                                    }
                                },
                        )
                    } else {
                        current
                    }
                }
                return count
            }
        }
        return known
            ?: if (isCurrentHydration(sessionId, generation, requestSequence)) {
                uiState.value.messages.size
            } else {
                0
            }
    }

    private suspend fun fetchMessagePage(
        sessionId: String,
        offset: Int,
        limit: Int,
        order: String? = null,
    ): NetworkResult<SessionMessagesResponse> =
        historyFetchMutex.withLock {
            withContext(ioDispatcher) {
                safeApiCall {
                    api().getSessionMessages(
                        sessionId = sessionId,
                        limit = limit,
                        offset = offset,
                        includeCompacted = true,
                        order = order,
                    )
                }
            }
        }

    companion object {
        internal const val MESSAGE_PAGE_SIZE = 150
        internal const val MAX_PENDING_RECEIPT_LOOKUPS = 8
        internal const val MAX_BACKGROUND_HISTORY_MERGES = 3
    }
}
