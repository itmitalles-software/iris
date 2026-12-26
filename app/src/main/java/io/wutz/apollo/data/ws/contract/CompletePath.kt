package io.wutz.apollo.data.ws.contract

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * `complete.path`: path and `@`-reference completions for the composer. [word] is the token under the cursor
 * including its `@`; [sessionId] (the runtime session) picks the directory the listing resolves against, so
 * no [cwd] is sent for an open session. The profile is not a field: the gateway resolves it from the session.
 */
@Serializable
data class CompletePathParams(
    @SerialName("word") val word: String? = null,
    @SerialName("cwd") val cwd: String? = null,
    @SerialName("session_id") val sessionId: String? = null,
)

/** One completion row. [text] replaces the whole token; [display] and [meta] are for the popover only. */
@Serializable
data class CompletionItem(
    @SerialName("text") val text: String,
    @SerialName("display") val display: String = "",
    @SerialName("meta") val meta: String = "",
    @SerialName("kind") val kind: String? = null,
)

@Serializable
data class CompletionItemsResult(
    @SerialName("items") val items: List<CompletionItem> = emptyList(),
)
