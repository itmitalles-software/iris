package io.wutz.apollo.ui.chat.markdown

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class MarkdownBlockCacheTest {
    private val parsed = mutableListOf<String>()

    private fun cache(
        maxEntries: Int = 4,
        maxChars: Int = 1_000,
        maxEntryChars: Int = maxChars,
    ) = MarkdownBlockCache(maxEntries, maxChars, maxEntryChars) { text ->
        synchronized(parsed) { parsed += text }
        renderedMarkdownBlocks(text)
    }

    @Test
    fun `blocks equal what MarkdownText renders and a hit does not parse again`() {
        val cache = cache(maxChars = 100_000)
        val text = MarkdownStreamingCorpus.realReplyOne
        val first = cache.blocksFor(text)
        assertEquals(coalesceBulletRuns(parseBlocks(text)), first)
        assertSame(first, cache.blocksFor(text))
        assertEquals(1, parsed.size)
        assertEquals(1, cache.misses)
    }

    @Test
    fun `least recently used entries are evicted by count`() {
        val cache = cache(maxEntries = 2)
        cache.blocksFor("a")
        cache.blocksFor("b")
        cache.blocksFor("a")
        cache.blocksFor("c")
        assertNull(cache.get("b"))
        assertEquals(2, cache.size)
        assertTrue(cache.get("a") != null && cache.get("c") != null)
    }

    @Test
    fun `entries are evicted by total characters and oversized texts are not cached`() {
        val cache = cache(maxEntries = 100, maxChars = 10, maxEntryChars = 6)
        cache.blocksFor("aaaa")
        cache.blocksFor("bbbb")
        cache.blocksFor("cccc")
        assertNull(cache.get("aaaa"))
        assertEquals(8L, cache.totalChars)
        cache.blocksFor("x".repeat(7))
        assertNull(cache.get("x".repeat(7)))
        assertEquals(8L, cache.totalChars)
        cache.clear()
        assertEquals(0, cache.size)
        assertEquals(0L, cache.totalChars)
    }

    @Test
    fun `prewarm parses only missing texts in order and stops when cancelled`() {
        val cache = cache(maxEntries = 10)
        cache.blocksFor("one")
        parsed.clear()
        assertEquals(2, cache.prewarm(sequenceOf("one", "two", "three")))
        assertEquals(listOf("two", "three"), parsed)
        var budget = 1
        assertEquals(1, cache.prewarm(sequenceOf("four", "five")) { budget-- > 0 })
        assertNull(cache.get("five"))
    }

    @Test
    fun `background prewarm and main-thread lookups agree`() {
        val cache = MarkdownBlockCache(maxEntries = 64, maxChars = 1_000_000)
        val texts = MarkdownStreamingCorpus.documents.map { it.second }
        val executor = Executors.newSingleThreadExecutor()
        val started = CountDownLatch(1)
        val future =
            executor.submit<Int> {
                started.countDown()
                cache.prewarm(texts.asSequence())
            }
        started.await()
        texts.reversed().forEach { assertEquals(renderedMarkdownBlocks(it), cache.blocksFor(it)) }
        future.get(30, TimeUnit.SECONDS)
        executor.shutdown()
        texts.forEach { assertEquals(renderedMarkdownBlocks(it), cache.get(it)) }
    }
}
