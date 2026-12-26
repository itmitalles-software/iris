package io.wutz.apollo.ui.chat

import io.mockk.mockk
import io.wutz.apollo.R
import io.wutz.apollo.testutil.MainDispatcherRule
import io.wutz.apollo.ui.common.UiText
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ChatCompressionDelegateTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private class Harness(
        scope: TestScope,
        dispatcher: kotlinx.coroutines.CoroutineDispatcher,
        var generation: Long = 1L,
        var current: Boolean = true,
        var reloadResult: Boolean = true,
    ) {
        val uiState = MutableStateFlow(ChatUiState(currentSessionId = "s-1"))
        val messages = mutableListOf<String>()
        var reloadCalls = 0
        var usageCalls = 0
        var sessionListCalls = 0
        var presenceCalls = 0

        val delegate =
            ChatCompressionDelegate(
                scope = scope,
                ioDispatcher = dispatcher,
                historyDispatcher = dispatcher,
                uiState = uiState,
                transcriptWriter = mockk(relaxed = true),
                runtimeSessionId = { "rt-1" },
                sessionGeneration = { generation },
                latestPaging = { true },
                isCurrent = { sid, gen -> current && sid == uiState.value.currentSessionId && gen == generation },
                activeReplyTarget = { null },
                mediaUrl = { null },
                localized = { text ->
                    when (text) {
                        is UiText.Resource -> {
                            when (text.id) {
                                R.string.chat_msg_compressed_history_incomplete -> {
                                    "incomplete:${text.args.joinToString(",")}"
                                }

                                R.string.chat_msg_context_compressed -> {
                                    "compressed"
                                }

                                R.string.chat_msg_compress_pending -> {
                                    "pending"
                                }

                                else -> {
                                    "res-${text.id}"
                                }
                            }
                        }

                        is UiText.Raw -> {
                            text.text
                        }

                        else -> {
                            text.toString()
                        }
                    }
                },
                addAssistantMessage = { messages += it },
                reloadHistory = { _, _ ->
                    reloadCalls++
                    reloadResult
                },
                fetchContextUsage = { usageCalls++ },
                loadSessions = { sessionListCalls++ },
                handleSessionInfo = {},
                onServerPresenceConfirmed = { presenceCalls++ },
                compressRpc = {
                    buildJsonObject {
                        put("status", "pending")
                        put("message", "still running")
                    }
                },
            )
    }

    @Test
    fun `pending compression reloads once on compacted status`() =
        runTest(mainDispatcherRule.dispatcher) {
            val h = Harness(this, mainDispatcherRule.dispatcher)

            h.delegate.compressSession("")
            advanceUntilIdle()
            assertEquals(0, h.reloadCalls)

            h.delegate.onGatewayStatusUpdate("compacted", "s-1", generation = 1L, isAgentTyping = false)
            advanceUntilIdle()
            assertEquals(1, h.reloadCalls)
            assertEquals(1, h.usageCalls)
            assertEquals(1, h.sessionListCalls)
            assertEquals(1, h.presenceCalls)

            // Consumed: duplicate compacted event does not reload again.
            h.delegate.onGatewayStatusUpdate("compacted", "s-1", generation = 1L, isAgentTyping = false)
            advanceUntilIdle()
            assertEquals(1, h.reloadCalls)
        }

    @Test
    fun `compacted status without pending compress does not reload`() =
        runTest(mainDispatcherRule.dispatcher) {
            val h = Harness(this, mainDispatcherRule.dispatcher)

            h.delegate.onGatewayStatusUpdate("compacted", "s-1", generation = 1L, isAgentTyping = false)
            advanceUntilIdle()
            assertEquals(0, h.reloadCalls)
        }

    @Test
    fun `stale generation clears pending state without reloading`() =
        runTest(mainDispatcherRule.dispatcher) {
            val h = Harness(this, mainDispatcherRule.dispatcher)

            h.delegate.compressSession("")
            advanceUntilIdle()
            h.generation = 2L

            h.delegate.onGatewayStatusUpdate("compacted", "s-1", generation = 2L, isAgentTyping = false)
            advanceUntilIdle()
            assertEquals(0, h.reloadCalls)
        }

    @Test
    fun `ready status and gateway error clear pending state`() =
        runTest(mainDispatcherRule.dispatcher) {
            val h = Harness(this, mainDispatcherRule.dispatcher)

            h.delegate.compressSession("")
            advanceUntilIdle()
            h.delegate.onGatewayStatusUpdate("ready", "s-1", generation = 1L, isAgentTyping = false)
            h.delegate.onGatewayStatusUpdate("compacted", "s-1", generation = 1L, isAgentTyping = false)
            advanceUntilIdle()
            assertEquals(0, h.reloadCalls)

            h.delegate.compressSession("")
            advanceUntilIdle()
            h.delegate.onGatewayError(generation = 1L)
            h.delegate.onGatewayStatusUpdate("compacted", "s-1", generation = 1L, isAgentTyping = false)
            advanceUntilIdle()
            assertEquals(0, h.reloadCalls)
        }

    @Test
    fun `compacted status while agent is typing does not reload mid turn`() =
        runTest(mainDispatcherRule.dispatcher) {
            val h = Harness(this, mainDispatcherRule.dispatcher)

            h.delegate.compressSession("")
            advanceUntilIdle()
            h.delegate.onGatewayStatusUpdate("compacted", "s-1", generation = 1L, isAgentTyping = true)
            advanceUntilIdle()
            assertEquals(0, h.reloadCalls)
        }

    @Test
    fun `failed history reload after compacted status posts incomplete warning`() =
        runTest(mainDispatcherRule.dispatcher) {
            val h = Harness(this, mainDispatcherRule.dispatcher, reloadResult = false)

            h.delegate.compressSession("")
            advanceUntilIdle()
            h.delegate.onGatewayStatusUpdate("compacted", "s-1", generation = 1L, isAgentTyping = false)
            advanceUntilIdle()

            assertEquals(1, h.reloadCalls)
            assertTrue(h.messages.last().startsWith("incomplete:"))
        }
}
