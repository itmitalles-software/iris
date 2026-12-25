package io.wutz.apollo.ui.chat

/**
 * Issue #724: parse agent-delivered `MEDIA:<path>` directives out of message
 * text so they can be attached (and rendered) as real files.
 *
 * The gateway's WebSocket stream delivers the raw `MEDIA:<path>` directive the
 * desktop app resolves via `mediaExternalUrl` — an authenticated
 * `/api/files/download?path=<enc>&token=<enc>` URL that streams the host file's
 * bytes over HTTP. Mobile turns each directive into an [Attachment] (see
 * [io.wutz.apollo.ui.chat.ChatViewModel.attachHostMedia]) so the
 * renderer can show images inline and offer every other file type as a
 * tappable, fetchable attachment — including on a *remote* phone.
 *
 * Matches ANY absolute (or `~/`) host path regardless of extension, so images,
 * audio, video, CSV, PDF and arbitrary files are all supported. The pure parse
 * logic lives here so it can be unit-tested without an Android context.
 */
internal object HostMediaExtractor {
    /** A single `MEDIA:<path>` directive found in message text. */
    data class Item(
        val match: String, // the full matched directive (for stripping)
        val path: String, // normalized absolute path
        // Issue #1367: char offset into strip(text) where the directive sat.
        val offset: Int = 0,
    )

    /** Matches `MEDIA:<path>` (any extension), supporting quotes/backticks around the path. */
    private val MEDIA_TAG_RE =
        Regex(
            """[`"']?MEDIA:\s*(?:"([^"]+)"|'([^']+)'|`([^`]+)`|((?:~|/|[A-Za-z]:)[^\s`"')]*))[`"']?""",
            RegexOption.IGNORE_CASE,
        )

    private val LEADING_BLANK_LINES_RE = Regex("""^(?:[ \t]*\n)+""")

    /** Extract every `MEDIA:<path>` directive from [text] as a normalized item. */
    fun extract(text: String): List<Item> = split(text).second

    /** Remove all `MEDIA:<path>` directives from [text] (leaves other content). */
    fun strip(text: String): String = split(text).first

    /**
     * The text without its directives, and the directives with their position in that text. Only the gap a removed
     * directive leaves is closed. All other whitespace stays, because it carries meaning in code blocks and lists.
     */
    private fun split(text: String): Pair<String, List<Item>> {
        if (!text.contains("MEDIA:")) return text to emptyList()
        val kept = StringBuilder()
        val items = mutableListOf<Item>()
        var cursor = 0
        for (m in MEDIA_TAG_RE.findAll(text)) {
            // A gap already closed after the previous directive may reach up to this one.
            if (m.range.first > cursor) kept.append(text, cursor, m.range.first)
            cursor = closeGap(kept, text, m.range.last + 1)
            val path =
                m.groupValues
                    .drop(1)
                    .firstOrNull { it.isNotBlank() }
                    ?.let(::normalizePath) ?: continue
            items += Item(match = m.value, path = path, offset = kept.trimEnd().length)
        }
        kept.append(text, cursor, text.length)
        val leading = LEADING_BLANK_LINES_RE.find(kept)?.value?.length ?: 0
        val stripped = kept.substring(leading).trimEnd()
        return stripped to items.map { it.copy(offset = (it.offset - leading).coerceIn(0, stripped.length)) }
    }

    /**
     * Joins [kept] and the rest of [text] from [end] on: one blank between words, none at a line end, and at most
     * one empty line. Returns where the rest continues.
     */
    private fun closeGap(
        kept: StringBuilder,
        text: String,
        end: Int,
    ): Int {
        val isBlank = { c: Char -> c == ' ' || c == '\t' }
        var next = end
        while (next < text.length && isBlank(text[next])) next++
        if (next < text.length && text[next] != '\n') {
            val separated = kept.isEmpty() || kept.last() == '\n' || isBlank(kept.last())
            return if (separated) next else end
        }
        while (kept.isNotEmpty() && isBlank(kept.last())) kept.setLength(kept.length - 1)
        val before = kept.length - kept.trimEnd('\n').length
        var after = 0
        while (next + after < text.length && text[next + after] == '\n') after++
        return next + (before + after - 2).coerceIn(0, after)
    }

    /** Expand ~/ and verify the path is absolute. Null if not an absolute path. */
    internal fun normalizePath(raw: String): String? {
        val trimmed =
            raw
                .trim()
                .removeSurrounding("`")
                .removeSurrounding("\"")
                .removeSurrounding("'")
        val expanded =
            if (trimmed.startsWith("~")) {
                val home = System.getenv("HOME") ?: return null
                home + trimmed.removePrefix("~")
            } else {
                trimmed
            }
        if (!expanded.startsWith("/") &&
            !Regex("^[A-Za-z]:[/\\\\]").containsMatchIn(expanded)
        ) {
            return null
        }
        return expanded
    }
}
