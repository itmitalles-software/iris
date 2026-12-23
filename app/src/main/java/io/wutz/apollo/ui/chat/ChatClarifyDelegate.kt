package io.wutz.apollo.ui.chat

import io.wutz.apollo.R
import io.wutz.apollo.data.ws.HermesWsClient
import io.wutz.apollo.data.ws.HermesWsConnection
import io.wutz.apollo.data.ws.WsMethods
import io.wutz.apollo.ui.common.UiText
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal fun buildLegacyClarifyBatchResponses(
    questions: List<ClarifyQuestionUi>,
    answers: Map<String, String>,
    lockedAnswers: Map<String, String>,
): List<Pair<String, String>> =
    questions
        .asSequence()
        // A replayed pending_clarify can contain answers already locked by the
        // server. ClarifyBubble has no editable input for those rows, so its
        // answer map carries an empty placeholder. Never send that placeholder
        // back through legacy clarify.respond and overwrite accepted state.
        .filterNot { it.qid in lockedAnswers }
        .map { it.qid to answers[it.qid]?.trim().orEmpty() }
        .toList()

class ChatClarifyDelegate(
    private val uiState: MutableStateFlow<ChatUiState>,
    private val scope: CoroutineScope,
    private val ioDispatcher: CoroutineDispatcher,
    private val persistMessage: suspend (ChatMessage, String) -> Unit,
    private val wsClient: HermesWsConnection = HermesWsClient,
    private val trackRequest: (String, String) -> Unit = { _, _ -> },
    /** Returns false when the answer could not be handed to the socket. */
    private val respondToServerRequest: ((String, JsonElement) -> Boolean)? = null,
    /** Gateway runtime session (differs from the stored id after session.resume). */
    private val runtimeSessionId: () -> String? = { null },
) {
    fun respondToClarify(option: String) {
        val clarify = uiState.value.clarifyRequest
        // Only use synthesized qid when this is a true batch or legacy with explicit qid.
        val qid =
            if (clarify != null &&
                (clarify.questionId != null || clarify.questions.isNotEmpty())
            ) {
                clarify.resolvedQuestions.firstOrNull()?.qid ?: clarify.questionId
            } else {
                null
            }
        if (qid != null && clarify?.resolvedQuestions?.size == 1) {
            respondToClarifyBatch(mapOf(qid to option))
        } else {
            respondToClarifyBatch(emptyMap(), singleFallbackAnswer = option)
        }
    }

    fun respondToClarifyBatch(
        answers: Map<String, String>,
        singleFallbackAnswer: String? = null,
    ) {
        val sessionId = uiState.value.currentSessionId ?: return
        // Legacy clarify.respond addresses the gateway session like the other prompt RPCs;
        // the stored id is only for local persistence.
        val rpcSessionId = runtimeSessionId() ?: sessionId
        val clarify = uiState.value.clarifyRequest
        val clarifyId = clarify?.clarifyId
        val serverRequestId = clarify?.serverRequestId
        val lockedAnswers = clarify?.lockedAnswers.orEmpty()
        val isBatch = !clarify?.questions.isNullOrEmpty()
        val questions = clarify?.resolvedQuestions.orEmpty()
        uiState.update { it.copy(clarifyRequest = null) }

        val displayContent =
            if (questions.size > 1) {
                questions
                    .mapIndexed { index, q ->
                        val ans =
                            answers[q.qid]?.trim()?.takeIf { it.isNotEmpty() }
                                ?: lockedAnswers[q.qid].orEmpty()
                        "${index + 1}. ${ans.ifEmpty { "(Skipped)" }}"
                    }.joinToString("\n")
            } else {
                val loneAns = answers.values.firstOrNull()?.trim() ?: singleFallbackAnswer?.trim().orEmpty()
                loneAns
            }

        val userMessage =
            ChatMessage(
                role = MessageRole.USER,
                content = displayContent,
                displayKind = DisplayKind.CLARIFY_RESPONSE,
            )

        uiState.update { state ->
            state.copy(
                messages = state.messages + userMessage,
                isAgentTyping = true,
            )
        }

        scope.launch(ioDispatcher) {
            if (serverRequestId != null && respondToServerRequest != null) {
                val finalAnswers =
                    buildMap {
                        putAll(lockedAnswers)
                        answers.forEach { (qid, answer) ->
                            answer.trim().takeIf { it.isNotEmpty() }?.let { put(qid, it) }
                        }
                    }
                val result =
                    if (isBatch) {
                        buildJsonObject {
                            put(
                                "answers",
                                buildJsonObject {
                                    for ((qid, answer) in finalAnswers) {
                                        put(qid, answer)
                                    }
                                },
                            )
                        }
                    } else {
                        buildJsonObject {
                            put("answer", answers.values.firstOrNull()?.trim() ?: singleFallbackAnswer.orEmpty())
                        }
                    }
                if (respondToServerRequest.invoke(serverRequestId, result)) {
                    persistMessage(userMessage, sessionId)
                } else {
                    // The agent is still waiting: take the answer back and show the question again.
                    uiState.update { state ->
                        state.copy(
                            messages = state.messages.filterNot { it.id == userMessage.id },
                            clarifyRequest =
                                state.clarifyRequest ?: clarify.takeIf { state.currentSessionId == sessionId },
                            isAgentTyping = false,
                            errorMessage = UiText.res(R.string.chat_msg_answer_unsent),
                        )
                    }
                }
                return@launch
            }
            persistMessage(userMessage, sessionId)

            if (isBatch) {
                for ((questionId, ans) in buildLegacyClarifyBatchResponses(
                    questions = questions,
                    answers = answers,
                    lockedAnswers = lockedAnswers,
                )) {
                    val params =
                        mutableMapOf<String, Any>(
                            "session_id" to rpcSessionId,
                            "response" to ans,
                            "answer" to ans,
                            "question_id" to questionId,
                        )
                    if (clarifyId != null) {
                        params["clarify_id"] = clarifyId
                        params["request_id"] = clarifyId
                    }
                    wsClient.send(
                        method = WsMethods.CLARIFY_RESPOND,
                        params = params,
                        onSent = { id -> trackRequest(id, WsMethods.CLARIFY_RESPOND) },
                    )
                }
            } else {
                // Legacy single: only include question_id when explicitly present.
                val qid = clarify?.questionId
                val ans = answers.values.firstOrNull() ?: singleFallbackAnswer.orEmpty()
                val params =
                    mutableMapOf<String, Any>(
                        "session_id" to rpcSessionId,
                        "response" to ans,
                        "answer" to ans,
                    )
                if (clarifyId != null) {
                    params["clarify_id"] = clarifyId
                    params["request_id"] = clarifyId
                }
                if (qid != null) {
                    params["question_id"] = qid
                }
                wsClient.send(
                    method = WsMethods.CLARIFY_RESPOND,
                    params = params,
                    onSent = { id -> trackRequest(id, WsMethods.CLARIFY_RESPOND) },
                )
            }
        }
    }
}
