package io.wutz.apollo.ui.chat

import io.wutz.apollo.R
import io.wutz.apollo.data.ws.WsEvent
import io.wutz.apollo.data.ws.contract.RpcMethod
import io.wutz.apollo.data.ws.contract.TypedRpcSender
import io.wutz.apollo.ui.common.UiText
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** An answer given while the socket is down must not look as if it had been sent. */
@OptIn(ExperimentalCoroutinesApi::class)
class ChatUnsentAnswersTest {
    private val dispatcher = StandardTestDispatcher()
    private val scope = TestScope(dispatcher)
    private val uiState = MutableStateFlow(ChatUiState(currentSessionId = "session-1"))
    private val unsent = UiText.res(R.string.chat_msg_answer_unsent)
    private var connected = false

    @Test
    fun approvalKeepsItsButtonsUntilTheAnswerIsSent() {
        val delegate =
            ChatApprovalsDelegate(
                scope = scope,
                ioDispatcher = dispatcher,
                uiState = uiState,
                runtimeSessionId = { "runtime-1" },
                rpc =
                    object : TypedRpcSender {
                        override fun <P> send(
                            method: RpcMethod<P, *>,
                            params: P,
                            onSent: ((String) -> Unit)?,
                        ): String = error("must answer the server request")
                    },
                trackRequest = { _, _ -> },
                addSystemMessage = {},
                respondToServerRequest = { _, _ -> connected },
            )
        delegate.handleApprovalRequest(
            WsEvent.ApprovalRequest("ls", null, null, "session-1", serverRequestId = "srq-1"),
        )

        delegate.respondToApproval("approve")
        scope.advanceUntilIdle()

        assertEquals(
            "srq-1",
            uiState.value.messages
                .single()
                .approvalInfo
                ?.serverRequestId,
        )
        assertEquals(unsent, uiState.value.errorMessage)

        connected = true
        delegate.respondToApproval("approve")
        scope.advanceUntilIdle()
        assertNull(
            uiState.value.messages
                .single()
                .approvalInfo,
        )
    }

    @Test
    fun clarifyQuestionReturnsAndTheAnswerIsNotStored() {
        val stored = mutableListOf<ChatMessage>()
        val question = ClarifyUi(text = "Which one?", options = listOf("a", "b"), serverRequestId = "srq-2")
        uiState.value = uiState.value.copy(clarifyRequest = question)
        val delegate =
            ChatClarifyDelegate(
                uiState = uiState,
                scope = scope,
                ioDispatcher = dispatcher,
                persistMessage = { message, _ -> stored += message },
                respondToServerRequest = { _, _ -> connected },
            )

        delegate.respondToClarify("a")
        scope.advanceUntilIdle()

        assertEquals(question, uiState.value.clarifyRequest)
        assertTrue(uiState.value.messages.isEmpty())
        assertTrue(stored.isEmpty())
        assertEquals(unsent, uiState.value.errorMessage)

        connected = true
        delegate.respondToClarify("a")
        scope.advanceUntilIdle()
        assertNull(uiState.value.clarifyRequest)
        assertEquals("a", stored.single().content)
    }

    @Test
    fun credentialPromptReturnsWhenTheValueWasNotSent() {
        val delegate =
            ChatCredentialPromptsDelegate(
                scope = scope,
                ioDispatcher = dispatcher,
                uiState = uiState,
                wsSend = { _, _, _ -> error("must answer the server request") },
                trackRequest = { _, _ -> },
                respondToServerRequest = { _, _ -> connected },
            )
        delegate.handleSudoRequest(WsEvent.SudoRequest(null, "session-1", serverRequestId = "srq-3"))

        delegate.respondToSudo("example")
        scope.advanceUntilIdle()

        assertEquals("srq-3", uiState.value.sudoPrompt?.serverRequestId)
        assertEquals(unsent, uiState.value.errorMessage)
    }
}
