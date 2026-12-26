package io.wutz.apollo.ui.chat

import io.wutz.apollo.ui.chat.markdown.IncrementalMarkdownParser
import io.wutz.apollo.ui.chat.markdown.MarkdownStreamingCorpus
import io.wutz.apollo.ui.chat.markdown.MdBlock
import io.wutz.apollo.ui.chat.markdown.coalesceBulletRuns
import io.wutz.apollo.ui.chat.markdown.parseBlocks
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/**
 * Issue #155: parse work while a long reply streams. Asserts work done (characters handed to
 * the batch parser); the wall times are printed for the PR description only.
 */
class StreamingMarkdownParseWorkTest {
    /** Display texts of a reply streamed in 20-80 character deltas, with the blinking caret. */
    private fun streamedDisplayTexts(text: String): List<String> {
        val random = Random(155)
        val out = mutableListOf<String>()
        var at = 0
        var caret = true
        while (at < text.length) {
            at = (at + 20 + random.nextInt(61)).coerceAtMost(text.length)
            val prefix = text.substring(0, at)
            out += if (caret) "$prefix▍" else prefix
            caret = !caret
        }
        return out
    }

    private class Run(
        val parsedChars: Long,
        val nanos: Long,
        val results: List<List<MdBlock>>,
    )

    private fun runOld(texts: List<String>): Run {
        var chars = 0L
        val parses =
            RecentMarkdownParses(parse = { text ->
                chars += text.length
                coalesceBulletRuns(parseBlocks(text))
            })
        val results = ArrayList<List<MdBlock>>(texts.size)
        val start = System.nanoTime()
        texts.forEach { results += parses.blocksFor(it) }
        return Run(chars, System.nanoTime() - start, results)
    }

    private fun runIncremental(texts: List<String>): Pair<Run, IncrementalMarkdownParser> {
        val incremental = IncrementalMarkdownParser()
        val parses = RecentMarkdownParses(parse = { error("settled path not expected") }, streaming = incremental)
        val results = ArrayList<List<MdBlock>>(texts.size)
        val start = System.nanoTime()
        texts.forEach { results += parses.blocksFor(it, isStreaming = true) }
        return Run(incremental.parsedChars, System.nanoTime() - start, results) to incremental
    }

    @Test
    fun `a 25k reply streamed in realistic deltas parses a small fraction of the text again`() {
        val reply = MarkdownStreamingCorpus.longReply(25_000)
        val texts = streamedDisplayTexts(reply)

        // Warm both paths once so the printed times are not dominated by class loading / JIT.
        runOld(texts.take(50))
        runIncremental(texts.take(50))

        val old = runOld(texts)
        val (new, incremental) = runIncremental(texts)

        assertEquals(old.results, new.results)
        assertEquals(0, incremental.fallbacks)
        assertTrue("incremental ${new.parsedChars} vs full ${old.parsedChars}", new.parsedChars * 20 < old.parsedChars)

        println(
            "BENCHMARK_RESULT: streaming ${reply.length} chars in ${texts.size} deltas: " +
                "full re-parse ${old.parsedChars} chars ${old.nanos / 1_000_000.0} ms, " +
                "incremental ${new.parsedChars} chars ${new.nanos / 1_000_000.0} ms",
        )
    }
}
