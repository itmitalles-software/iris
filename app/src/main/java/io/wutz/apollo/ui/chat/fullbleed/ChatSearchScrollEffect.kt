package io.wutz.apollo.ui.chat.fullbleed

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import io.wutz.apollo.ui.chat.ChatMessage
import io.wutz.apollo.ui.chat.ChatSearchState
import io.wutz.apollo.ui.chat.SearchTarget
import io.wutz.apollo.ui.chat.components.ChatScrollController
import io.wutz.apollo.ui.chat.searchTextFor
import io.wutz.apollo.ui.chat.tool.rememberToolText

/** Remembers the hit the list was moved to: a rescan that keeps it must not take the reader back there. */
internal class SearchScrollTracker {
    private var shown: Triple<String, SearchTarget, Int>? = null

    /** No hit is selected, so the next one is moved to even if it is the same again. */
    fun reset() {
        shown = null
    }

    /** True once for each newly selected hit. */
    fun claim(
        messageId: String,
        target: SearchTarget,
        contentOffset: Int,
    ): Boolean {
        val hit = Triple(messageId, target, contentOffset)
        if (hit == shown) return false
        shown = hit
        return true
    }
}

/** Resolve a search hit against emitted lazy rows, including hoisted reasoning and tool rows. */
@Composable
internal fun ChatSearchScrollEffect(
    searchState: ChatSearchState,
    messages: List<ChatMessage>,
    renderedFirstId: String?,
    turns: List<ChatTurn>,
    scrollController: ChatScrollController,
) {
    val toolText = rememberToolText()
    val tracker = remember { SearchScrollTracker() }
    LaunchedEffect(
        searchState.isActive,
        searchState.currentIndex,
        searchState.matchIndices,
        searchState.matchOffsets,
        searchState.matchTargets,
        searchState.currentMatchId,
        messages,
        renderedFirstId,
    ) {
        val index = searchState.currentIndex
        if (!searchState.isActive || index !in searchState.matchIndices.indices) {
            tracker.reset()
            return@LaunchedEffect
        }
        val messageIndex = searchState.matchIndices[index]
        val message = messages.getOrNull(messageIndex) ?: return@LaunchedEffect
        // Do not scroll to a different row while a presentation transition is being rescanned.
        if (message.id != searchState.currentMatchId) return@LaunchedEffect
        val target = searchState.matchTargets.getOrNull(index) ?: return@LaunchedEffect
        val match =
            io.wutz.apollo.ui.chat.SearchMatch(
                messageIndex = messageIndex,
                contentOffset = searchState.matchOffsets.getOrElse(index) { 0 },
                target = target,
            )
        // A hit in a staged history prefix is retried when the prefix enters layout.
        val lazyIndex = searchMatchToLazyIndex(turns, messages, match) ?: return@LaunchedEffect
        if (!tracker.claim(message.id, target, match.contentOffset)) return@LaunchedEffect
        scrollController.scrollToSearchMatch(
            lazyIndex,
            match.contentOffset,
            searchTextFor(message, target, toolText).length,
        )
    }
}
