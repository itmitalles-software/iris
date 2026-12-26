package io.wutz.apollo.ui.chat

import io.wutz.apollo.R
import io.wutz.apollo.data.ws.WsEvent
import io.wutz.apollo.data.ws.WsMethods
import io.wutz.apollo.data.ws.contract.ApprovalPendingParams
import io.wutz.apollo.data.ws.contract.ApprovalReceivedParams
import io.wutz.apollo.data.ws.contract.ApprovalRespondParams
import io.wutz.apollo.data.ws.contract.RpcMethods
import io.wutz.apollo.data.ws.contract.TypedRpcSender
import io.wutz.apollo.ui.common.UiText
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Owns approval rendering, deduplication, user response submission, and
 * reconnect/resume pending approval replay.
 *
 * Extracted behavior-preservingly from [ChatViewModel].
 */
class ChatApprovalsDelegate(
    private val scope: CoroutineScope,
    private val ioDispatcher: CoroutineDispatcher,
    private val uiState: MutableStateFlow<ChatUiState>,
    private val runtimeSessionId: () -> String?,
    private val rpc: TypedRpcSender,
    private val trackRequest: (id: String, method: String) -> Unit,
    private val addSystemMessage: (text: String) -> Unit,
    /** Returns false when the answer could not be handed to the socket. */
    private val respondToServerRequest: ((String, JsonElement) -> Boolean)? = null,
    answeredElsewhere: Flow<String> = emptyFlow(),
) {
    init {
        // An approval answered from its notification must not keep live buttons in the chat.
        scope.launch { answeredElsewhere.collect(::clearAnsweredElsewhere) }
    }

    /** Drops the buttons of the card answered outside the chat ([id] is its server or request id). */
    fun clearAnsweredElsewhere(id: String) {
        uiState.update { state ->
            if (state.messages.none { it.approvalInfo.matches(id) }) {
                state
            } else {
                state.copy(
                    messages =
                        state.messages.map { message ->
                            if (message.approvalInfo.matches(id)) message.copy(approvalInfo = null) else message
                        },
                )
            }
        }
    }

    private fun ApprovalInfo?.matches(id: String): Boolean = this != null && (serverRequestId == id || requestId == id)

    fun handleApprovalRequest(event: WsEvent.ApprovalRequest) {
        val existingIndex =
            uiState.value.messages.indexOfLast { message ->
                val approval = message.approvalInfo ?: return@indexOfLast false
                (event.serverRequestId != null && approval.serverRequestId == event.serverRequestId) ||
                    (event.requestId != null && approval.requestId == event.requestId)
            }
        if (existingIndex >= 0) {
            // `approval.pending` can arrive before the live server request during
            // reconnect. Upgrade that legacy card with the direct server id so
            // the user's next action answers the same JSON-RPC request instead of
            // creating a duplicate prompt.
            if (event.serverRequestId != null) {
                uiState.update { state ->
                    state.copy(
                        messages =
                            state.messages.mapIndexed { index, message ->
                                if (index != existingIndex) {
                                    message
                                } else {
                                    val approval = message.approvalInfo
                                    message.copy(
                                        approvalInfo =
                                            approval?.copy(
                                                command = event.command ?: approval.command,
                                                description = event.description ?: approval.description,
                                                patternKeys = event.patternKeys ?: approval.patternKeys,
                                                requestId = event.requestId ?: approval.requestId,
                                                serverRequestId = event.serverRequestId,
                                                choices = event.choices ?: approval.choices,
                                                allowPermanent = event.allowPermanent ?: approval.allowPermanent,
                                                smartDenied = event.smartDenied ?: approval.smartDenied,
                                            ),
                                    )
                                }
                            },
                    )
                }
            }
            return
        }
        val description = event.description ?: event.command ?: "Unknown command"
        val content = "${SystemNotice.APPROVAL_REQUIRED_HEADING}\n$description"
        val msg =
            ChatMessage(
                role = MessageRole.SYSTEM,
                content = content,
                approvalInfo =
                    ApprovalInfo(
                        command = event.command,
                        description = event.description,
                        patternKeys = event.patternKeys,
                        requestId = event.requestId,
                        serverRequestId = event.serverRequestId,
                        choices = event.choices,
                        allowPermanent = event.allowPermanent,
                        smartDenied = event.smartDenied,
                    ),
            )
        uiState.update { state ->
            state.copy(
                messages = state.messages + msg,
                isAgentTyping = false,
            )
        }
        // Desktop parity (`prompts.ts` receiveApprovalRequest): ack the render
        // so the backend knows this client holds the prompt. Fire-and-forget.
        val requestId = event.requestId
        val sessionId = runtimeSessionId() ?: event.sessionId ?: uiState.value.currentSessionId
        if (event.serverRequestId == null && requestId != null && sessionId != null) {
            scope.launch(ioDispatcher) {
                runCatching {
                    rpc.send(
                        RpcMethods.APPROVAL_RECEIVED,
                        ApprovalReceivedParams(
                            sessionId = sessionId,
                            requestId = requestId,
                        ),
                    )
                }
            }
        }
    }

    fun replayPendingApproval(sessionId: String) {
        val targetSessionId = runtimeSessionId() ?: sessionId
        scope.launch(ioDispatcher) {
            rpc.send(
                RpcMethods.APPROVAL_PENDING,
                ApprovalPendingParams(sessionId = targetSessionId),
            ) { id -> trackRequest(id, WsMethods.APPROVAL_PENDING) }
        }
    }

    fun handleApprovalPendingResult(result: Any?) {
        @Suppress("UNCHECKED_CAST")
        val approvals = (result as? Map<*, *>)?.get("approvals") as? List<*>
        val first = approvals?.filterIsInstance<Map<*, *>>()?.firstOrNull() ?: return
        val requestId = first["request_id"] as? String ?: return
        val sessionId = runtimeSessionId() ?: uiState.value.currentSessionId
        val alreadyShown =
            uiState.value.messages.any { it.approvalInfo?.requestId == requestId }
        if (alreadyShown) return
        handleApprovalRequest(parseApprovalMap(first, sessionId))
    }

    fun handleApprovalRespondResult(result: Any?) {
        val map = result as? Map<*, *>
        val resolved = (map?.get("resolved") as? Number)?.toInt() ?: 0
        if (resolved > 0) {
            addSystemMessage(SystemNotice.APPROVAL_SUBMITTED)
        }
    }

    fun maybeSurfacePendingApproval(
        map: Map<*, *>,
        sessionId: String?,
    ) {
        val requestId = map["request_id"] as? String
        val alreadyShown =
            requestId != null &&
                uiState.value.messages.any { it.approvalInfo?.requestId == requestId }
        if (!alreadyShown) {
            handleApprovalRequest(parseApprovalMap(map, sessionId))
        }
    }

    /**
     * Answer the approval card [messageId]. Each card answers only its own request: with
     * several pending approvals, answering "the newest" would approve a command the user
     * never saw. Without [messageId] (programmatic callers) the newest card is answered.
     */
    fun respondToApproval(
        action: String,
        messageId: String? = null,
    ) {
        val state = uiState.value
        val approvalMsg =
            if (messageId != null) {
                state.messages.firstOrNull { it.id == messageId && it.approvalInfo != null }
            } else {
                state.messages.lastOrNull { it.approvalInfo != null }
            } ?: return
        val sessionId = runtimeSessionId() ?: state.currentSessionId ?: return
        // Desktop sends `once` for a single run; legacy mobile sent `approve`
        // (any non-deny still unblocks, but stay on-spec going forward).
        val choice = if (action == "approve") "once" else action
        val requestId = approvalMsg.approvalInfo?.requestId
        val serverRequestId = approvalMsg.approvalInfo?.serverRequestId

        // Clear buttons immediately
        uiState.update { s ->
            s.copy(
                messages =
                    s.messages.map {
                        if (it.id == approvalMsg.id) {
                            it.copy(approvalInfo = null)
                        } else {
                            it
                        }
                    },
            )
        }

        scope.launch(ioDispatcher) {
            if (serverRequestId != null && respondToServerRequest != null) {
                val sent =
                    respondToServerRequest.invoke(
                        serverRequestId,
                        buildJsonObject {
                            put("choice", choice)
                            put("all", false)
                        },
                    )
                if (!sent) reopenUnsentApproval(approvalMsg)
                return@launch
            }
            rpc.send(
                RpcMethods.APPROVAL_RESPOND,
                ApprovalRespondParams(
                    sessionId = sessionId,
                    choice = choice,
                    all = false,
                    requestId = requestId,
                ),
            ) { id -> trackRequest(id, WsMethods.APPROVAL_RESPOND) }
            // The queue can hold more pendings — surface the next one.
            replayPendingApproval(sessionId)
        }
    }

    /** The agent is still waiting: bring the buttons back unless the request was shown again meanwhile. */
    private fun reopenUnsentApproval(approvalMsg: ChatMessage) {
        val serverRequestId = approvalMsg.approvalInfo?.serverRequestId ?: return
        uiState.update { state ->
            val shownAgain = state.messages.any { it.approvalInfo?.serverRequestId == serverRequestId }
            state.copy(
                messages =
                    state.messages.map {
                        if (!shownAgain && it.id == approvalMsg.id) {
                            it.copy(approvalInfo = approvalMsg.approvalInfo)
                        } else {
                            it
                        }
                    },
                errorMessage = UiText.res(R.string.chat_msg_answer_unsent),
            )
        }
    }

    fun cancelServerRequest(requestId: String) {
        uiState.update { state ->
            state.copy(
                messages =
                    state.messages.map { message ->
                        if (message.approvalInfo?.serverRequestId == requestId) {
                            message.copy(approvalInfo = null)
                        } else {
                            message
                        }
                    },
            )
        }
    }
}

/**
 * Convert a backend approval map (snake_case, from `approval.pending` or
 * `session.info` `pending_approval`) into a typed event. Mirrors
 * [EventParser] defaults so replay and live paths agree.
 */
internal fun parseApprovalMap(
    map: Map<*, *>,
    sessionId: String?,
): WsEvent.ApprovalRequest {
    @Suppress("UNCHECKED_CAST")
    val patternKeys = (map["pattern_keys"] as? List<*>)?.filterIsInstance<String>()

    @Suppress("UNCHECKED_CAST")
    val rawChoices = (map["choices"] as? List<*>)?.filterIsInstance<String>()
    val allowPermanent = map["allow_permanent"] as? Boolean
    val allowSession = map["allow_session"] as? Boolean
    val smartDenied = map["smart_denied"] as? Boolean
    val choices =
        rawChoices ?: run {
            if (smartDenied == true) {
                listOf("once", "deny")
            } else {
                buildList {
                    add("once")
                    if (allowSession != false) {
                        add("session")
                        if (allowPermanent != false) add("always")
                    }
                    add("deny")
                }
            }
        }
    return WsEvent.ApprovalRequest(
        command = map["command"] as? String,
        description = map["description"] as? String,
        patternKeys = patternKeys,
        sessionId = sessionId,
        requestId = map["request_id"] as? String,
        serverRequestId = null,
        choices = choices,
        allowPermanent = allowPermanent,
        smartDenied = smartDenied,
    )
}
