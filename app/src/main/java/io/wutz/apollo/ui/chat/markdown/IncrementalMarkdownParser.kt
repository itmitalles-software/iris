package io.wutz.apollo.ui.chat.markdown

/**
 * What one [parseBlocks] run saw, line by line. Filled only when a trace is passed in.
 *
 * - every block start (the line index where the scanner's main loop began a block, and how
 *   many blocks were emitted before it),
 * - fenced code blocks that found their closing fence,
 * - the first line whose meaning can still change when more text arrives anywhere later:
 *   a footnote definition (all footnotes are emitted together at the very end) or a
 *   display-math opener (`$$` / `\[`) whose closing line was not found yet.
 */
internal class MarkdownParseTrace {
    var lines: List<String> = emptyList()
    private var starts = IntArray(INITIAL_CAPACITY)
    private var blockCounts = IntArray(INITIAL_CAPACITY)
    private var closedFence = BooleanArray(INITIAL_CAPACITY)
    private var size = 0

    /** First footnote definition or unclosed display-math opener, [Int.MAX_VALUE] if none. */
    var firstUnstableLine: Int = Int.MAX_VALUE
        private set

    fun onBlockStart(
        line: Int,
        blocksBefore: Int,
    ) {
        if (size == starts.size) {
            starts = starts.copyOf(size * 2)
            blockCounts = blockCounts.copyOf(size * 2)
            closedFence = closedFence.copyOf(size * 2)
        }
        starts[size] = line
        blockCounts[size] = blocksBefore
        closedFence[size] = false
        size++
    }

    fun onClosedFence(line: Int) {
        if (size > 0 && starts[size - 1] == line) closedFence[size - 1] = true
    }

    fun onFootnote(line: Int) {
        if (line < firstUnstableLine) firstUnstableLine = line
    }

    fun onUnclosedDisplayMath(line: Int) {
        if (line < firstUnstableLine) firstUnstableLine = line
    }

    /**
     * The last line index `k` at which the parsed text can be split for good: whatever is
     * appended to the text later (without changing anything up to and including line `k`),
     * the blocks before `k` stay exactly the blocks emitted before `k` now, and the blocks
     * from `k` on are the parse of the text from line `k` on.
     *
     * `k` must be a block start that
     * - is not the last or second-to-last line (line `k` and the line before it are complete,
     *   so no later character can extend or merge them),
     * - is not after a footnote definition or an unclosed display-math opener,
     * - follows either a blank line that was itself a block start (lists, paragraphs, tables,
     *   quotes and definition lists all end at it; the next non-blank line `k`, which a list
     *   looks ahead to, is complete), or a fenced code block whose closing fence was found.
     *
     * Everything else (an open fence, a list that may continue, a table whose delimiter row
     * may follow, a paragraph that may grow) stays in the re-parsed tail.
     */
    fun lastStableBoundary(): StableBoundary? {
        for (index in size - 1 downTo 1) {
            val line = starts[index]
            if (line > lines.size - 2 || line > firstUnstableLine) continue
            val previous = starts[index - 1]
            val afterBlank = previous == line - 1 && lines[previous].isBlank() && lines[line].isNotBlank()
            if (afterBlank || closedFence[index - 1]) return StableBoundary(line, blockCounts[index])
        }
        return null
    }

    data class StableBoundary(
        val line: Int,
        val blocksBefore: Int,
    )

    private companion object {
        const val INITIAL_CAPACITY = 32
    }
}

/**
 * Parses a growing Markdown text (a streaming reply) without re-parsing all of it on every
 * delta. The batch [parseBlocks] stays the single source of truth: this class only remembers
 * the blocks before the last split point that later text cannot change
 * ([MarkdownParseTrace.lastStableBoundary]) and re-parses the text after it with [parseBlocks].
 *
 * Falls back to a full parse whenever the new text does not start with the text up to and
 * including the line after that split point (edited text, a different message, a removed
 * caret that was part of a committed line). Every result equals `parseBlocks(text)`.
 */
internal class IncrementalMarkdownParser(
    private val parse: (String, MarkdownParseTrace?) -> List<MdBlock> = ::parseBlocks,
) {
    private var headBlocks = ArrayList<MdBlock>()

    /** Offset in the text where the re-parsed tail starts. */
    private var headEnd = 0

    /** The text that fixed [headEnd]; a new text must share its first [guardEnd] characters. */
    private var guardText: String? = null
    private var guardEnd = 0

    /** Characters handed to [parse] so far (work counter for tests and benchmarks). */
    var parsedChars: Long = 0
        private set

    /**
     * How often [update] had to drop the reused blocks because the new text was not an
     * extension of the committed lines (an edit or a different text), and parsed it in full.
     */
    var fallbacks: Int = 0
        private set

    fun update(text: String): List<MdBlock> {
        if (guardText != null && !sharesGuard(text)) {
            fallbacks++
            reset()
        }
        val tail = if (headEnd == 0) text else text.substring(headEnd)
        val trace = MarkdownParseTrace()
        val tailBlocks = parse(tail, trace)
        parsedChars += tail.length

        val result = ArrayList<MdBlock>(headBlocks.size + tailBlocks.size)
        result.addAll(headBlocks)
        result.addAll(tailBlocks)

        val boundary = trace.lastStableBoundary()
        if (boundary != null) {
            val boundaryStart = lineStartOffset(tail, boundary.line)
            headBlocks.addAll(tailBlocks.subList(0, boundary.blocksBefore))
            guardEnd = headEnd + lineEndOffset(tail, boundaryStart) + 1
            headEnd += boundaryStart
            guardText = text
        }
        return result
    }

    fun reset() {
        headBlocks = ArrayList()
        headEnd = 0
        guardText = null
        guardEnd = 0
    }

    private fun sharesGuard(text: String): Boolean {
        val guard = guardText ?: return false
        return text.length >= guardEnd && (text === guard || text.regionMatches(0, guard, 0, guardEnd))
    }
}

/** Offset of the start of line [line], splitting lines exactly like [String.lines]. */
internal fun lineStartOffset(
    text: String,
    line: Int,
): Int {
    var offset = 0
    var current = 0
    while (current < line) {
        val end = lineEndOffset(text, offset)
        require(end < text.length) { "line $line out of range" }
        offset = if (text[end] == '\r' && end + 1 < text.length && text[end + 1] == '\n') end + 2 else end + 1
        current++
    }
    return offset
}

/** Offset of the first line separator (`\r` or `\n`) at or after [from], or the text length. */
internal fun lineEndOffset(
    text: String,
    from: Int,
): Int {
    var i = from
    while (i < text.length) {
        val c = text[i]
        if (c == '\n' || c == '\r') return i
        i++
    }
    return text.length
}
