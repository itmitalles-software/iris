package io.wutz.apollo.ui.chat

import io.wutz.apollo.data.ws.HermesWsClient
import io.wutz.apollo.data.ws.contract.CompletePathParams
import io.wutz.apollo.data.ws.contract.CompletionItem
import io.wutz.apollo.data.ws.contract.CompletionItemsResult
import io.wutz.apollo.data.ws.contract.RpcMethod
import io.wutz.apollo.data.ws.contract.RpcMethods
import io.wutz.apollo.data.ws.contract.TypedRpcCaller
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ChatAtContextDelegateTest {
    private val testScope = TestScope()
    private val dispatcher = StandardTestDispatcher(testScope.testScheduler)

    private class FakeCompletePath(
        var onCall: suspend (CompletePathParams) -> CompletionItemsResult,
    ) : TypedRpcCaller {
        val calls = mutableListOf<CompletePathParams>()

        @Suppress("UNCHECKED_CAST")
        override suspend fun <P, R> call(
            method: RpcMethod<P, R>,
            params: P,
        ): R {
            check(method == RpcMethods.COMPLETE_PATH) { "unexpected ${method.name}" }
            val typed = params as CompletePathParams
            calls += typed
            return onCall(typed) as R
        }
    }

    private fun items(vararg texts: String) = CompletionItemsResult(texts.map { CompletionItem(text = it) })

    private fun delegate(
        rpc: TypedRpcCaller,
        sessionId: () -> String? = { "rt-1" },
        generation: () -> Long = { 1L },
    ) = ChatAtContextDelegate(
        scope = testScope,
        ioDispatcher = dispatcher,
        sessionGeneration = generation,
        runtimeSessionId = sessionId,
        rpc = rpc,
        debounceMs = 150L,
    )

    @Test
    fun debouncesKeystrokesAndOnlyQueriesTheLastWord() =
        testScope.runTest {
            val rpc = FakeCompletePath { items("@file:a.kt") }
            val delegate = delegate(rpc)

            delegate.onWordChanged("@f")
            advanceTimeBy(100)
            delegate.onWordChanged("@fi")
            advanceTimeBy(100)
            delegate.onWordChanged("@fil")
            advanceTimeBy(149)
            runCurrent()
            assertTrue("nothing is sent inside the debounce window", rpc.calls.isEmpty())

            advanceTimeBy(2)
            runCurrent()
            assertEquals(listOf(CompletePathParams(word = "@fil", sessionId = "rt-1")), rpc.calls)
            assertEquals("@fil", delegate.state.value.word)
            // The directive "@file:" matches the partial word and leads the gateway's rows.
            assertEquals(
                listOf("@file:", "@file:a.kt"),
                delegate.state.value.items
                    .map { it.text },
            )
        }

    @Test
    fun aNewWordCancelsTheRunningQueryAndItsLateAnswerIsDropped() =
        testScope.runTest {
            val first = CompletableDeferred<CompletionItemsResult>()
            val rpc =
                FakeCompletePath { params ->
                    if (params.word == "@a") first.await() else items("@b-result")
                }
            val delegate = delegate(rpc)

            delegate.onWordChanged("@a")
            advanceTimeBy(151)
            runCurrent()
            delegate.onWordChanged("@b")
            advanceTimeBy(151)
            runCurrent()
            first.complete(items("@a-result"))
            runCurrent()

            assertEquals(listOf("@a", "@b"), rpc.calls.map { it.word })
            assertEquals(
                listOf("@b-result"),
                delegate.state.value.items
                    .map { it.text },
            )
        }

    @Test
    fun theSameWordIsNotQueriedTwiceAndLeavingTheTokenClearsTheRows() =
        testScope.runTest {
            val rpc = FakeCompletePath { items("@diff") }
            val delegate = delegate(rpc)

            delegate.onWordChanged("@")
            advanceTimeBy(151)
            runCurrent()
            delegate.onWordChanged("@")
            advanceTimeBy(500)
            runCurrent()
            assertEquals(1, rpc.calls.size)
            assertEquals(1, delegate.state.value.items.size)

            delegate.onWordChanged(null)
            assertEquals(AtContextState(), delegate.state.value)
        }

    @Test
    fun typingForwardKeepsTheRowsButAnyOtherChangeClearsThem() =
        testScope.runTest {
            val rpc = FakeCompletePath { items("@file:x") }
            val delegate = delegate(rpc)
            delegate.onWordChanged("@fi")
            advanceTimeBy(151)
            runCurrent()

            assertEquals(2, delegate.state.value.items.size)

            delegate.onWordChanged("@fil")
            assertEquals("rows stay while the refined query is pending", 2, delegate.state.value.items.size)

            delegate.onWordChanged("@f")
            assertEquals("backspace must not offer rows of the longer word", 0, delegate.state.value.items.size)
        }

    @Test
    fun methodNotFoundSwitchesTheFeatureOffQuietlyUntilReset() =
        testScope.runTest {
            val rpc =
                FakeCompletePath { throw HermesWsClient.HermesRpcException("unknown method", code = -32601) }
            val delegate = delegate(rpc)

            delegate.onWordChanged("@a")
            advanceTimeBy(151)
            runCurrent()
            assertEquals(AtContextState(), delegate.state.value)
            assertEquals(1, rpc.calls.size)

            delegate.onWordChanged("@ab")
            advanceTimeBy(500)
            runCurrent()
            assertEquals("an unsupported server is not asked again", 1, rpc.calls.size)

            delegate.reset()
            delegate.onWordChanged("@ab")
            advanceTimeBy(151)
            runCurrent()
            assertEquals("a new session probes the server again", 2, rpc.calls.size)
        }

    @Test
    fun otherErrorsHideThePaletteButDoNotSwitchTheFeatureOff() =
        testScope.runTest {
            var fail = true
            val rpc =
                FakeCompletePath {
                    if (fail) throw HermesWsClient.HermesRpcException("boom", code = 5021)
                    items("@diff")
                }
            val delegate = delegate(rpc)

            delegate.onWordChanged("@d")
            advanceTimeBy(151)
            runCurrent()
            assertEquals(AtContextState(), delegate.state.value)

            fail = false
            delegate.onWordChanged("@di")
            advanceTimeBy(151)
            runCurrent()
            assertEquals(
                listOf("@diff"),
                delegate.state.value.items
                    .map { it.text },
            )
        }

    @Test
    fun withoutARuntimeSessionNothingIsSent() =
        testScope.runTest {
            val rpc = FakeCompletePath { items("@diff") }
            val delegate = delegate(rpc, sessionId = { null })

            delegate.onWordChanged("@d")
            advanceTimeBy(151)
            runCurrent()

            assertTrue(rpc.calls.isEmpty())
            assertEquals(AtContextState(), delegate.state.value)
        }

    @Test
    fun anAnswerForAnEarlierSessionGenerationIsDiscarded() =
        testScope.runTest {
            var generation = 1L
            val gate = CompletableDeferred<CompletionItemsResult>()
            val rpc = FakeCompletePath { gate.await() }
            val delegate = delegate(rpc, generation = { generation })

            delegate.onWordChanged("@d")
            advanceTimeBy(151)
            runCurrent()
            generation = 2L
            gate.complete(items("@diff"))
            runCurrent()

            assertEquals(AtContextState(), delegate.state.value)
        }

    @Test
    fun blankRowsAreDroppedAndTheListIsCapped() =
        testScope.runTest {
            val many = (1..40).map { "@file:f$it" } + ""
            val rpc = FakeCompletePath { CompletionItemsResult(many.map { CompletionItem(text = it) }) }
            val delegate = delegate(rpc)

            delegate.onWordChanged("@f")
            advanceTimeBy(151)
            runCurrent()

            assertEquals(ChatAtContextDelegate.MAX_ITEMS, delegate.state.value.items.size)
            assertTrue(
                delegate.state.value.items
                    .none { it.text.isBlank() },
            )
        }

    @Test
    fun directivesMatchingAPartialWordLeadTheRowsWithoutDuplicates() =
        testScope.runTest {
            val rpc = FakeCompletePath { items("@diff", "@src/diff.kt") }
            val delegate = delegate(rpc)

            delegate.onWordChanged("@d")
            advanceTimeBy(151)
            runCurrent()
            assertEquals(
                listOf("@diff", "@src/diff.kt"),
                delegate.state.value.items
                    .map { it.text },
            )

            delegate.onWordChanged("@fo")
            advanceTimeBy(151)
            runCurrent()
            assertEquals(
                listOf("@folder:", "@diff", "@src/diff.kt"),
                delegate.state.value.items
                    .map { it.text },
            )
        }

    @Test
    fun aBareAtAndAnExactFinishedDirectiveAddNothingExtra() =
        testScope.runTest {
            val rpc = FakeCompletePath { items("@diff", "@file:") }
            val delegate = delegate(rpc)

            delegate.onWordChanged("@")
            advanceTimeBy(151)
            runCurrent()
            assertEquals(
                listOf("@diff", "@file:"),
                delegate.state.value.items
                    .map { it.text },
            )

            delegate.onWordChanged("@file:")
            advanceTimeBy(151)
            runCurrent()
            // "@file:" is already typed: it is not offered again, the gateway's own rows stay.
            assertEquals(
                listOf("@diff", "@file:"),
                delegate.state.value.items
                    .map { it.text },
            )
        }

    @Test
    fun noDirectivesAreOfferedWhenTheGatewayFailed() =
        testScope.runTest {
            val rpc = FakeCompletePath { throw HermesWsClient.HermesRpcException("boom", code = 5021) }
            val delegate = delegate(rpc)

            delegate.onWordChanged("@d")
            advanceTimeBy(151)
            runCurrent()

            assertEquals(AtContextState(), delegate.state.value)
        }
}
