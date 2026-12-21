package io.wutz.apollo.ui.chat.fullbleed

import io.wutz.apollo.ui.chat.ChatMessage
import io.wutz.apollo.ui.chat.MessageRole
import io.wutz.apollo.ui.chat.MessageSegment
import io.wutz.apollo.ui.chat.splitByMedia

/** Messages on each side of the viewport whose Markdown is parsed ahead of the first scroll. */
internal const val MARKDOWN_PREWARM_RADIUS = 40

/** Shorter texts parse in well under a millisecond on the main thread; not worth a cache slot. */
internal const val MARKDOWN_PREWARM_MIN_CHARS = 240

/**
 * The Markdown texts the chat list will hand to [io.wutz.apollo.ui.chat.MarkdownText] for the
 * settled assistant messages around [anchorIndex], nearest first (the anchor, then alternately
 * one message above and one below). Each text is exactly a [MessageSegment.Text] of
 * [splitByMedia], as [FullBleedAgentMessage] renders it, so a prewarmed cache entry is hit.
 */
internal fun markdownPrewarmTexts(
    messages: List<ChatMessage>,
    anchorIndex: Int,
    radius: Int = MARKDOWN_PREWARM_RADIUS,
    minChars: Int = MARKDOWN_PREWARM_MIN_CHARS,
): Sequence<String> =
    sequence {
        if (messages.isEmpty()) return@sequence
        val anchor = anchorIndex.coerceIn(0, messages.lastIndex)
        for (distance in 0..radius) {
            val above = anchor - distance
            val below = anchor + distance
            if (above < 0 && below > messages.lastIndex) break
            if (above >= 0) yieldAll(proseTexts(messages[above], minChars))
            if (distance > 0 && below <= messages.lastIndex) yieldAll(proseTexts(messages[below], minChars))
        }
    }

private fun proseTexts(
    message: ChatMessage,
    minChars: Int,
): Sequence<String> {
    if (message.role != MessageRole.ASSISTANT || message.isStreaming || message.content.length < minChars) {
        return emptySequence()
    }
    return splitByMedia(message.content, message.attachments)
        .asSequence()
        .filterIsInstance<MessageSegment.Text>()
        .map { it.text }
        .filter { it.length >= minChars }
}

/**
 * Index of the message shown in the first visible list item, from the list's item keys
 * (`user-<id>`, `prose-<id>`, `reasoning-<id>`, …). Falls back to the newest message, where a
 * freshly opened session starts.
 */
internal fun markdownPrewarmAnchor(
    messages: List<ChatMessage>,
    visibleKeys: List<Any>,
): Int {
    if (messages.isEmpty() || visibleKeys.isEmpty()) return messages.lastIndex
    val indexById = HashMap<String, Int>(messages.size * 2)
    messages.forEachIndexed { index, message -> indexById[message.id] = index }
    for (key in visibleKeys) {
        val id = (key as? String)?.substringAfter('-', missingDelimiterValue = "") ?: continue
        indexById[id]?.let { return it }
    }
    return messages.lastIndex
}
