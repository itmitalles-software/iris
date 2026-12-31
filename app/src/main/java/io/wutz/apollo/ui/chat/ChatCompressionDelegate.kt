package io.wutz.apollo.ui.chat

import android.util.Log
import io.wutz.apollo.R
import io.wutz.apollo.data.model.SessionCompressResponse
import io.wutz.apollo.data.remote.OkHttpProvider
import io.wutz.apollo.data.ws.HermesWsClient
import io.wutz.apollo.data.ws.SESSION_BUSY_REASON
import io.wutz.apollo.data.ws.SessionMutations
import io.wutz.apollo.data.ws.contract.RpcMethods
import io.wutz.apollo.data.ws.contract.SessionCompressParams
import io.wutz.apollo.data.ws.contract.TimeoutHermesRpcCaller
import io.wutz.apollo.data.ws.contract.TypedRpcCaller
import io.wutz.apollo.data.ws.reason
import io.wutz.apollo.data.ws.toAny
import io.wutz.apollo.data.ws.toJsonElement
import io.wutz.apollo.data.ws.withUnknownMethodFallback
import io.wutz.apollo.notification.ReplyNotificationTarget
import io.wutz.apollo.ui.common.UiText
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.decodeFromJsonElement

private const val TAG = "ChatViewModel"
private const val COMPRESS_TIMEOUT_MS = 300_000L

private const val STATUS_ABORTED = "aborted"
private const val STATUS_PENDING = "pending"
private const val STATUS_PREVIEW = "preview"
private val KNOWN_STATUSES = setOf("ok", "compressed", "noop", STATUS_ABORTED, STATUS_PENDING, STATUS_PREVIEW)

/**
 * Runs `/compress` (`session.compress`, or `session.mutate` on newer gateways) and reconciles the transcript
 * with the compacted history. The old method returns display rows (`text`, `row_id`), so the history is reloaded
 * over REST; only rows that carry stable message ids replace the transcript directly through [transcriptWriter].
 * Every step is bound to the session and generation that started it.
 *
 * Extracted behaviour-preservingly from [ChatViewModel].
 */
internal class ChatCompressionDelegate(
    private val scope: CoroutineScope,
    private val ioDispatcher: CoroutineDispatcher,
    private val historyDispatcher: CoroutineDispatcher,
    private val uiState: MutableStateFlow<ChatUiState>,
    private val transcriptWriter: ChatLocalTranscriptWriter,
    private val runtimeSessionId: () -> String?,
    private val sessionGeneration: () -> Long,
    private val latestPaging: () -> Boolean,
    private val isCurrent: (sessionId: String, generation: Long) -> Boolean,
    private val activeReplyTarget: () -> ReplyNotificationTarget?,
    private val mediaUrl: (String) -> String?,
    private val localized: (UiText) -> String,
    private val addAssistantMessage: (String) -> Unit,
    private val reloadHistory: suspend (sessionId: String, generation: Long) -> Boolean,
    private val fetchContextUsage: () -> Unit,
    private val loadSessions: () -> Unit,
    private val handleSessionInfo: (Map<String, Any?>?) -> Unit,
    private val onServerPresenceConfirmed: () -> Unit,
    // Failures are reported in the chat, so they do not reach the shared error banner.
    private val rpc: TypedRpcCaller = TimeoutHermesRpcCaller(COMPRESS_TIMEOUT_MS, quiet = true),
    private val compressRpc: suspend (SessionCompressParams) -> JsonElement = { params ->
        withUnknownMethodFallback(
            legacy = { rpc.call(RpcMethods.SESSION_COMPRESS, params) },
            current = { SessionMutations(rpc).compress(params.sessionId, params.focusTopic) },
        )
    },
) {
    @Volatile
    private var pendingCompressionGeneration: Long? = null

    private fun addAssistantMessage(text: UiText) = addAssistantMessage(localized(text))

    fun clearPendingCompression() {
        pendingCompressionGeneration = null
    }

    fun onGatewayError(generation: Long) {
        if (pendingCompressionGeneration == generation) {
            pendingCompressionGeneration = null
        }
    }

    fun onGatewayStatusUpdate(
        kind: String?,
        sessionId: String?,
        generation: Long,
        isAgentTyping: Boolean,
    ) {
        val pending = pendingCompressionGeneration ?: return
        if (pending != generation) {
            pendingCompressionGeneration = null
            return
        }
        when (kind) {
            "ready" -> {
                pendingCompressionGeneration = null
            }

            "compacted" -> {
                pendingCompressionGeneration = null
                if (sessionId == null || isAgentTyping) return
                scope.launch(ioDispatcher) {
                    if (!isCurrent(sessionId, generation)) return@launch
                    val reloaded = reloadHistory(sessionId, generation)
                    if (!isCurrent(sessionId, generation)) return@launch
                    if (!reloaded) {
                        addAssistantMessage(
                            localized(
                                UiText.res(
                                    R.string.chat_msg_compressed_history_incomplete,
                                    localized(UiText.res(R.string.chat_msg_context_compressed)),
                                ),
                            ),
                        )
                    }
                    fetchContextUsage()
                    loadSessions()
                    if (isCurrent(sessionId, generation)) onServerPresenceConfirmed()
                }
            }
        }
    }

    fun compressSession(focusTopic: String) {
        val sessionId = uiState.value.currentSessionId
        // Fix #1437: session.compress resolves a runtime ID, not the persisted history key.
        // Keep the stored ID below for generation guards and transcript persistence.
        val rpcSessionId = runtimeSessionId()
        if (sessionId == null || rpcSessionId == null) {
            addAssistantMessage(UiText.res(R.string.chat_msg_compress_no_session))
            return
        }
        if (uiState.value.isCompressing) return
        pendingCompressionGeneration = null
        val generation = sessionGeneration()
        val current = { isCurrent(sessionId, generation) }
        uiState.update { it.copy(isCompressing = true, compressionStatus = SystemNotice.COMPRESSING_CONTEXT) }
        scope.launch(ioDispatcher) {
            try {
                val result =
                    compressRpc(
                        SessionCompressParams(
                            sessionId = rpcSessionId,
                            focusTopic = focusTopic.takeIf { it.isNotBlank() },
                        ),
                    )
                if (current()) handleCompressionResult(result, sessionId, generation)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!current()) return@launch
                if ((e as? HermesWsClient.HermesRpcException)?.reason == SESSION_BUSY_REASON) {
                    addAssistantMessage(UiText.res(R.string.chat_msg_compress_busy))
                } else {
                    addAssistantMessage("/compress: ${e.message ?: "compression failed"}")
                }
            } finally {
                if (current()) uiState.update { it.copy(isCompressing = false, compressionStatus = null) }
            }
        }
    }

    private suspend fun handleCompressionResult(
        result: Any?,
        sessionId: String,
        generation: Long,
    ) {
        val response =
            try {
                OkHttpProvider.json.decodeFromJsonElement<SessionCompressResponse>(result.toJsonElement())
            } catch (e: Exception) {
                Log.e(TAG, "Failed to decode session.compress response", e)
                null
            }
        if (!isCurrent(sessionId, generation)) return
        if (response == null ||
            (response.status != null && response.status !in KNOWN_STATUSES) ||
            (
                response.status == null && response.messages == null && response.summary == null &&
                    response.message == null && response.compressed == null
            )
        ) {
            throw IllegalStateException("Unrecognized session.compress response; history was not reconciled")
        }
        if (response.status == STATUS_PENDING) {
            // The compression outlived the gateway's wait and goes on there; reload when compacted arrives.
            pendingCompressionGeneration = generation
            addAssistantMessage(response.message ?: localized(UiText.res(R.string.chat_msg_compress_pending)))
            return
        }
        pendingCompressionGeneration = null
        if (response.status == STATUS_PREVIEW) {
            addAssistantMessage(response.lines.orEmpty().joinToString("\n"))
            return
        }
        val aborted = response.status == STATUS_ABORTED || response.summary?.aborted == true
        var historyIncomplete = false
        val replaced = response.messages != null || response.revision != null
        if (!replaced || aborted) {
            // Nothing was replaced on the server.
        } else if (!response.messages.isNullOrEmpty() && response.messages.all { it.id != null }) {
            val replacement =
                withContext(historyDispatcher) {
                    mapServerMessages(
                        sessionId = sessionId,
                        messages = response.messages,
                        offset = 0,
                        latestPaging = latestPaging(),
                        liveMessages = emptyList(),
                        activeReplyTarget = activeReplyTarget(),
                        mediaUrl = mediaUrl,
                    )
                }
            if (!transcriptWriter.replaceCanonicalHistory(sessionId, generation, replacement)) return
        } else {
            // loadSessionMessages starts a child job; joining it is essential before feedback.
            historyIncomplete = !reloadHistory(sessionId, generation)
            if (!isCurrent(sessionId, generation)) return
        }
        if (!isCurrent(sessionId, generation)) return
        val summary = response.summary
        val feedback =
            listOfNotNull(
                summary?.headline?.takeIf { it.isNotBlank() },
                summary?.token_line?.takeIf { it.isNotBlank() },
                summary?.note?.takeIf { it.isNotBlank() },
            ).takeIf { it.isNotEmpty() }?.joinToString("\n") ?: response.message
                ?: localized(
                    UiText.res(
                        if (aborted) R.string.chat_msg_compress_aborted else R.string.chat_msg_context_compressed,
                    ),
                )
        addAssistantMessage(
            if (historyIncomplete) {
                localized(UiText.res(R.string.chat_msg_compressed_history_incomplete, feedback))
            } else {
                feedback
            },
        )
        if (!isCurrent(sessionId, generation)) return
        fetchContextUsage()
        loadSessions()
        if (!isCurrent(sessionId, generation)) return
        response.info?.let { infoElement ->
            val infoMap = (infoElement.toAny() as? Map<*, *>)?.filterKeys { it is String } as? Map<String, Any?>
            handleSessionInfo(infoMap)
        }
        if (isCurrent(sessionId, generation)) onServerPresenceConfirmed()
    }
}
