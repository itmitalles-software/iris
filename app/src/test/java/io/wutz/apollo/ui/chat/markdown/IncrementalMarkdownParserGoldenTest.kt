package io.wutz.apollo.ui.chat.markdown

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/**
 * Golden test for issue #155: every intermediate state of the incremental streaming parser must
 * equal the batch [parseBlocks] of the same text. Blocks are compared with their data-class
 * equality and, for readable failures, as a structural dump.
 */
class IncrementalMarkdownParserGoldenTest {
    private fun assertSameBlocks(
        label: String,
        text: String,
        actual: List<MdBlock>,
    ) {
        val expected = parseBlocks(text)
        if (expected != actual) {
            assertEquals("$label\n--- text ---\n$text\n---", dump(expected), dump(actual))
            assertEquals(label, expected, actual)
        }
    }

    /** Feeds [chunks] cumulatively and checks every intermediate state. */
    private fun assertStreams(
        label: String,
        text: String,
        cuts: List<Int>,
        parser: IncrementalMarkdownParser = IncrementalMarkdownParser(),
    ) {
        for (cut in cuts) {
            val prefix = text.substring(0, cut)
            assertSameBlocks("$label @$cut", prefix, parser.update(prefix))
            checkedStates++
            checkedChars += prefix.length
        }
    }

    private var checkedStates = 0
    private var checkedChars = 0L

    @org.junit.After
    fun printWork() {
        println("GOLDEN_CHECKS: $checkedStates intermediate states, $checkedChars characters compared")
    }

    private fun everyPrefix(text: String) = (0..text.length).toList()

    private fun fixedChunks(
        text: String,
        size: Int,
    ) = ((size..text.length step size) + text.length).distinct()

    private fun randomChunks(
        text: String,
        seed: Int,
        maxChunk: Int = 80,
    ): List<Int> {
        val random = Random(seed)
        val cuts = mutableListOf<Int>()
        var at = 0
        while (at < text.length) {
            at = (at + 1 + random.nextInt(maxChunk)).coerceAtMost(text.length)
            cuts += at
        }
        return cuts
    }

    @Test
    fun `every prefix of every corpus document equals the batch parse`() {
        assertTrue(MarkdownStreamingCorpus.documents.size >= 20)
        assertTrue(MarkdownStreamingCorpus.documents.sumOf { it.second.length } > 10_000)
        MarkdownStreamingCorpus.documents.forEach { (name, text) ->
            assertStreams("$name every prefix", text, everyPrefix(text))
        }
    }

    @Test
    fun `chunk sizes 1, 3, 17 and 64 equal the batch parse`() {
        MarkdownStreamingCorpus.documents.forEach { (name, text) ->
            listOf(1, 3, 17, 64).forEach { size ->
                assertStreams("$name chunk $size", text, fixedChunks(text, size))
            }
        }
    }

    @Test
    fun `seeded random chunkings equal the batch parse`() {
        MarkdownStreamingCorpus.documents.forEach { (name, text) ->
            repeat(25) { seed ->
                assertStreams("$name seed $seed", text, randomChunks(text, seed))
            }
        }
    }

    @Test
    fun `typing caret that blinks on and off at every step equals the batch parse`() {
        // The typing effect shows `prefix + "▍"` and `prefix` alternately; the caret is never
        // part of a committed line, so the incremental state survives the blink.
        MarkdownStreamingCorpus.documents.forEach { (name, text) ->
            val parser = IncrementalMarkdownParser()
            randomChunks(text, seed = 7, maxChunk = 40).forEach { cut ->
                val prefix = text.substring(0, cut)
                assertSameBlocks("$name caret @$cut", "$prefix▍", parser.update("$prefix▍"))
                assertSameBlocks("$name no caret @$cut", prefix, parser.update(prefix))
            }
        }
    }

    @Test
    fun `the long reply streamed in realistic deltas equals the batch parse at every delta`() {
        val text = MarkdownStreamingCorpus.longReply()
        assertStreams("long reply", text, randomChunks(text, seed = 155, maxChunk = 60))
    }

    @Test
    fun `random documents built from tricky lines equal the batch parse at every prefix`() {
        val random = Random(155)
        repeat(2000) { doc ->
            val text = (1..random.nextInt(4, 22)).joinToString(randomSeparator(random)) { TRICKY_LINES.random(random) }
            assertStreams("random doc $doc", text, everyPrefix(text))
        }
    }

    // ---- Fallbacks: a later character changes a block that is already shown ----
    // Each case first proves with the batch parser that the case is real (a block emitted for
    // `before` changes in `after`, or splitting the text at a blank line would give a different
    // result than the batch parse), then that the incremental parser matches the batch parse
    // at `before`, at `after`, and at every prefix of `after`.

    private fun assertShownBlockChanges(
        before: String,
        after: String,
    ) {
        val a = parseBlocks(before)
        val b = parseBlocks(after)
        val changed = a.indices.any { a[it] != b.getOrNull(it) }
        assertTrue("expected a shown block to change:\n${dump(a)}\n=>\n${dump(b)}", changed)
    }

    /** Splitting [text] at [offset] and parsing both halves separately is wrong for this text. */
    private fun assertNaiveSplitIsWrong(
        text: String,
        offset: Int,
    ) {
        val split = parseBlocks(text.substring(0, offset)) + parseBlocks(text.substring(offset))
        assertNotEquals("a split at $offset must not be safe here", parseBlocks(text), split)
    }

    private fun assertFallback(
        before: String,
        after: String,
        naiveSplitAt: Int? = null,
    ) {
        assertTrue(after.startsWith(before))
        if (naiveSplitAt ==
            null
        ) {
            assertShownBlockChanges(before, after)
        } else {
            assertNaiveSplitIsWrong(after, naiveSplitAt)
        }
        val parser = IncrementalMarkdownParser()
        assertSameBlocks("before", before, parser.update(before))
        assertSameBlocks("after", after, parser.update(after))
        assertStreams("every prefix", after, everyPrefix(after))
    }

    @Test
    fun `fallback - dash underline turns the paragraph above into a paragraph plus a rule`() {
        // The parser has no setext headings; `---` under text ends the paragraph and draws a rule.
        assertFallback("Intro.\n\nTitle\nmore\n--", "Intro.\n\nTitle\nmore\n---\n\nNext.")
    }

    @Test
    fun `fallback - equals underline stays part of the paragraph above`() {
        val after = "Intro.\n\nTitle\n===\n\nNext."
        assertEquals(MdBlock.Paragraph("Title\n==="), parseBlocks(after)[1])
        assertFallback("Intro.\n\nTitle\n==", after.substring(0, after.indexOf("\n\nNext")) + "=")
    }

    @Test
    fun `fallback - table delimiter row turns the line above into a table header`() {
        val before = "Intro.\n\nName | Value\n"
        assertFallback(before, "Intro.\n\nName | Value\n---|---\na | 1\n\nafter")
        assertFallback(before, "Intro.\n\nName | Value\n---|---\na | 1\n\nafter", naiveSplitAt = before.length)
    }

    @Test
    fun `fallback - blank line between list items keeps the list open (loose list)`() {
        // Ordered numbering continues across the blank line, so the list cannot be split there.
        val loose = "1. a\n\n1. b\n\n1. c\n\nText"
        assertFallback("1. a\n\n", loose, naiveSplitAt = "1. a\n\n".length)
        assertStreams("loose bullets", "- a\n\n- b\n\n- c\n\nText", everyPrefix("- a\n\n- b\n\n- c\n\nText"))
    }

    @Test
    fun `fallback - indented line after a blank extends the previous list item`() {
        val before = "- a\n- b\n\n"
        val after = "- a\n- b\n\n  indented continuation of b\n\nText"
        assertFallback(before, after)
        assertFallback(before, after, naiveSplitAt = before.length)
    }

    @Test
    fun `fallback - indented fence after a blank becomes nested content of the list item`() {
        val before = "1. step\n\n"
        assertFallback(before, "1. step\n\n   ```\n   code\n   ```\n2. next\n\nText", naiveSplitAt = before.length)
    }

    @Test
    fun `fallback - footnote definitions move to one block at the end`() {
        val before = "Text[^1].\n\n[^1]: note\n\nMore text.\n\n"
        assertFallback(before, before + "[^2]: second note\n\nEnd.", naiveSplitAt = before.length)
    }

    @Test
    fun `fallback - a later closing line turns an open display-math block into math`() {
        val dollars = "Intro.\n\n$$\nx = 1\n\nnot math yet\n\n"
        assertFallback(dollars, dollars + "$$\n\nAfter.")
        assertFallback(dollars, dollars + "$$\n\nAfter.", naiveSplitAt = dollars.length)
        val brackets = "A.\n\n\\[\ny\n\nz\n\n"
        assertFallback(brackets, brackets + "\\]\n\nB.", naiveSplitAt = brackets.length)
    }

    @Test
    fun `fallback - definition line turns the paragraph line above into a term`() {
        val before = "Intro.\n\nTerm\n"
        assertFallback(before, "Intro.\n\nTerm\n: the definition\n\nAfter.")
        assertFallback(before, "Intro.\n\nTerm\n: the definition\n\nAfter.", naiveSplitAt = before.length)
    }

    @Test
    fun `fallback - unterminated code fence keeps blank lines and block syntax inside the fence`() {
        val before = "Intro.\n\n```\ncode\n\n# not a heading\n\n- not a list\n"
        val after = before + "```\n\n# Heading"
        assertFallback(before, after)
        assertFallback(before, after, naiveSplitAt = before.indexOf("# not"))
    }

    @Test
    fun `fallback - a partial last line can still become a list item or a fence`() {
        val text = "Text.\n\n1. one\n\n2. two\n\n```\nx\n```\n"
        assertStreams("partial", text, everyPrefix(text))
    }

    @Test
    fun `fallback - text that is not an extension of the previous text is parsed in full`() {
        val parser = IncrementalMarkdownParser()
        val first = "# Title\n\nPara one.\n\nPara two.\n\nPara three."
        parser.update(first)
        assertEquals(0, parser.fallbacks)
        val edited = "# Title\n\nPara ONE.\n\nPara two.\n\nPara three."
        assertSameBlocks("edited", edited, parser.update(edited))
        assertEquals(1, parser.fallbacks)
        val shorter = "# Title"
        assertSameBlocks("shorter", shorter, parser.update(shorter))
    }

    @Test
    fun `fallback - CR followed later by LF is one line break`() {
        val text = "Para one.\r\n\r\nPara two.\r\n\r\n- a\r\n- b\r\n\r\nEnd."
        assertStreams("crlf split", text, everyPrefix(text))
    }

    // ---- Incrementality: the reused part really is reused ----

    @Test
    fun `streaming a long reply re-parses only the open tail`() {
        val text = MarkdownStreamingCorpus.longReply()
        val parser = IncrementalMarkdownParser()
        val cuts = randomChunks(text, seed = 42, maxChunk = 60)
        var batchChars = 0L
        cuts.forEach { cut ->
            parser.update(text.substring(0, cut))
            batchChars += cut
        }
        assertEquals(0, parser.fallbacks)
        assertTrue("parsed ${parser.parsedChars} of $batchChars", parser.parsedChars * 20 < batchChars)
    }

    @Test
    fun `line offsets split exactly like String lines`() {
        listOf("", "a", "a\nb", "a\r\nb", "a\rb", "a\n\nb\r\n\r\nc\rd\n", "\n", "\r\n\r\n", "x\r").forEach { text ->
            val lines = text.lines()
            lines.indices.forEach { index ->
                val start = lineStartOffset(text, index)
                assertEquals(text, lines[index], text.substring(start, lineEndOffset(text, start)))
            }
        }
    }

    @Test
    fun `the stable boundary never passes a line that may still change`() {
        val trace = MarkdownParseTrace()
        parseBlocks("Para.\n\nNext para.\n\nLast", trace)
        assertEquals(MarkdownParseTrace.StableBoundary(line = 2, blocksBefore = 1), trace.lastStableBoundary())

        val open = MarkdownParseTrace()
        parseBlocks("Para.\n\n```\ncode\n\nmore\n\n", open)
        assertEquals(MarkdownParseTrace.StableBoundary(line = 2, blocksBefore = 1), open.lastStableBoundary())

        val closed = MarkdownParseTrace()
        parseBlocks("```\ncode\n```\nText\nmore", closed)
        assertEquals(MarkdownParseTrace.StableBoundary(line = 3, blocksBefore = 1), closed.lastStableBoundary())

        val math = MarkdownParseTrace()
        parseBlocks("A.\n\n$$\nx\n\nB.\n\nC.\n\nD", math)
        assertEquals(2, math.firstUnstableLine)
        assertNotEquals(null, math.lastStableBoundary())
        assertTrue(math.lastStableBoundary()!!.line <= 2)
    }

    private fun randomSeparator(random: Random): String =
        when (random.nextInt(10)) {
            0 -> "\r\n"
            1 -> "\n\n"
            2 -> "\n\n\n"
            else -> "\n"
        }

    private companion object {
        val TRICKY_LINES =
            listOf(
                "",
                "",
                "   ",
                "Plain text",
                "More **bold** text",
                "# Heading",
                "## Heading two",
                "#NoSpace",
                "---",
                "***",
                "===",
                "- bullet",
                "- [ ] task",
                "- [x] done",
                "* star",
                "1. one",
                "2. two",
                "  - nested",
                "    deep indent",
                "  continuation",
                "\tTabbed",
                "> quote",
                ">",
                "```",
                "```kotlin",
                "~~~",
                "````",
                "  ```",
                "a | b",
                "|---|---|",
                "---|---",
                "| x | y |",
                ":",
                ": definition",
                "Term",
                "$$",
                "\$\$x\$\$",
                "\\[",
                "\\]",
                "[^1]: footnote",
                "[^x]",
                "![img](https://e.org/a.png)",
                "![vid](https://e.org/a.mp4)",
                "[ref]: https://e.org",
                "`code",
                "😀 emoji 中文",
            )

        /** Structural dump: one line per block, nested values spelled out. */
        fun dump(blocks: List<MdBlock>): String = blocks.joinToString("\n") { it.toString() }
    }
}
