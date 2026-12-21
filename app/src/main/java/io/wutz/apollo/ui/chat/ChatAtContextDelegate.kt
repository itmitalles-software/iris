package io.wutz.apollo.ui.chat

import io.wutz.apollo.data.ws.HermesWsClient
import io.wutz.apollo.data.ws.contract.CompletePathParams
import io.wutz.apollo.data.ws.contract.CompletionItem
import io.wutz.apollo.data.ws.contract.RpcMethod
import io.wutz.apollo.data.ws.contract.RpcMethods
import io.wutz.apollo.data.ws.contract.TypedRpcCaller
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Completion is advisory: a failure (for example -32601 on a gateway without the method) is handled by the
 * delegate and must not also surface as the shared chat error banner, which the default caller would raise.
 */
private object QuietRpcCaller : TypedRpcCaller {
    override suspend fun <P, R> call(
        method: RpcMethod<P, R>,
        params: P,
    ): R = HermesWsClient.call(method, params, suppressErrorEvent = true)
}

/** The suggestions the gateway last returned for [word]; [items] is empty when there is nothing to show. */
internal data class AtContextState(
    val word: String? = null,
    val items: List<CompletionItem> = emptyList(),
)

/**
 * Completes `@` context tokens of the main composer through the gateway RPC `complete.path`
 * (`@file:`, `@folder:`, `@diff`, `@git:`, `@url:`, agent profiles, plugin providers). Hermes expands the
 * references itself when the prompt is sent; the app only completes and inserts the token.
 *
 * Queries are debounced and a newer word cancels the running one. Everything fails quietly: a server
 * without the method (JSON-RPC -32601) switches the feature off until [reset]; any other error, a timeout
 * or a missing runtime session just leaves the palette empty.
 */
internal class ChatAtContextDelegate(
    private val scope: CoroutineScope,
    private val ioDispatcher: CoroutineDispatcher,
    private val sessionGeneration: () -> Long,
    private val runtimeSessionId: () -> String?,
    private val rpc: TypedRpcCaller = QuietRpcCaller,
    private val debounceMs: Long = DEBOUNCE_MS,
) {
    private val _state = MutableStateFlow(AtContextState())
    val state: StateFlow<AtContextState> = _state

    private var job: Job? = null
    private var requestedWord: String? = null
    private var unsupported = false

    /** The cursor entered, left or moved inside an `@` token; [word] is the whole token or null. */
    fun onWordChanged(word: String?) {
        if (word == requestedWord) return
        requestedWord = word
        job?.cancel()
        job = null
        if (word == null) {
            _state.value = AtContextState()
            return
        }
        // Typing forward keeps the previous rows on screen until the refined answer lands; any other change
        // (backspace, a different token) must not offer rows that belong to another word.
        val previous = _state.value.word
        if (previous == null || !word.startsWith(previous)) _state.value = AtContextState()
        if (unsupported) return
        job =
            scope.launch(ioDispatcher) {
                delay(debounceMs)
                query(word)
            }
    }

    /** Session switch or reconnect: drop everything and probe the (possibly different) server again. */
    fun reset() {
        job?.cancel()
        job = null
        requestedWord = null
        unsupported = false
        _state.value = AtContextState()
    }

    private suspend fun query(word: String) {
        val sessionId = runtimeSessionId()
        if (sessionId == null) {
            _state.value = AtContextState()
            return
        }
        val generation = sessionGeneration()
        val items =
            try {
                withTimeoutOrNull(QUERY_TIMEOUT_MS) {
                    rpc.call(RpcMethods.COMPLETE_PATH, CompletePathParams(word = word, sessionId = sessionId)).items
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: HermesWsClient.HermesRpcException) {
                if (e.code == METHOD_NOT_FOUND) unsupported = true
                null
            } catch (_: Exception) {
                null
            }
        currentCoroutineContext().ensureActive()
        if (generation != sessionGeneration() || requestedWord != word) return
        if (items == null) {
            _state.value = AtContextState()
            return
        }
        _state.value = AtContextState(word = word, items = withDirectives(word, items).take(MAX_ITEMS))
    }

    /**
     * The gateway lists the built-in directives only for a bare `@`; a partial `@di` goes to its file search.
     * So after a successful answer the matching directives (the closed set of `agent/context_references.py`)
     * lead the rows, which keeps `@d` -> `@diff` and `@f` -> `@file:` / `@folder:` reachable.
     */
    private fun withDirectives(
        word: String,
        items: List<CompletionItem>,
    ): List<CompletionItem> {
        val rows = items.filter { it.text.isNotBlank() }
        if (word == "@") return rows
        val known = rows.mapTo(HashSet()) { it.text }
        val directives =
            DIRECTIVES.filter { directive ->
                directive.text.startsWith(word, ignoreCase = true) &&
                    !(directive.text == word && directive.text.endsWith(":")) &&
                    directive.text !in known
            }
        return directives + rows
    }

    companion object {
        const val DEBOUNCE_MS = 150L
        const val QUERY_TIMEOUT_MS = 5_000L
        const val MAX_ITEMS = 30
        private const val METHOD_NOT_FOUND = -32601

        /** Built-in `@` directives of Hermes' context references; the labels are localized in the palette. */
        private val DIRECTIVES =
            listOf("@diff", "@staged", "@file:", "@folder:", "@url:", "@git:").map { CompletionItem(it, it) }
    }
}
