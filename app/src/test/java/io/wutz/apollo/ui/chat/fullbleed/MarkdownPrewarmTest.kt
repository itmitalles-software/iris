package io.wutz.apollo.ui.chat.fullbleed

import io.wutz.apollo.data.model.Attachment
import io.wutz.apollo.ui.chat.ChatMessage
import io.wutz.apollo.ui.chat.MessageRole
import io.wutz.apollo.ui.chat.RecentMarkdownParses
import io.wutz.apollo.ui.chat.markdown.MarkdownBlockCache
import io.wutz.apollo.ui.chat.markdown.MarkdownStreamingCorpus
import io.wutz.apollo.ui.chat.markdown.renderedMarkdownBlocks
import io.wutz.apollo.ui.chat.splitByMedia
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class MarkdownPrewarmTest {
    private val replies =
        listOf(
            MarkdownStreamingCorpus.realReplyOne,
            MarkdownStreamingCorpus.realReplyTwo,
            MarkdownStreamingCorpus.realReplyThree,
            MarkdownStreamingCorpus.lists,
            MarkdownStreamingCorpus.tables,
            MarkdownStreamingCorpus.codeFences,
        )

    /** A 100-message session: user question, assistant reply, alternating. */
    private fun session(size: Int = 100): List<ChatMessage> =
        (0 until size).map { i ->
            if (i % 2 == 0) {
                ChatMessage(id = "m$i", role = MessageRole.USER, content = "Question $i", timestamp = i.toLong())
            } else {
                ChatMessage(
                    id = "m$i",
                    role = MessageRole.ASSISTANT,
                    content = "Answer $i\n\n" + replies[i % replies.size],
                    timestamp = i.toLong(),
                )
            }
        }

    /** The texts the chat list hands to MarkdownText for [messages], in composition order. */
    private fun renderedTexts(messages: List<ChatMessage>): List<String> =
        messages
            .filter { it.role == MessageRole.ASSISTANT }
            .flatMap { splitByMedia(it.content, it.attachments) }
            .filterIsInstance<io.wutz.apollo.ui.chat.MessageSegment.Text>()
            .map { it.text }

    @Test
    fun `texts come nearest to the anchor first and skip users, streaming and short replies`() {
        val messages =
            listOf(
                ChatMessage(id = "a", role = MessageRole.ASSISTANT, content = "A".repeat(300), timestamp = 0),
                ChatMessage(id = "u", role = MessageRole.USER, content = "U".repeat(300), timestamp = 1),
                ChatMessage(id = "s", role = MessageRole.ASSISTANT, content = "short", timestamp = 2),
                ChatMessage(id = "b", role = MessageRole.ASSISTANT, content = "B".repeat(300), timestamp = 3),
                ChatMessage(id = "c", role = MessageRole.ASSISTANT, content = "C".repeat(300), timestamp = 4),
                ChatMessage(
                    id = "live",
                    role = MessageRole.ASSISTANT,
                    content = "L".repeat(300),
                    isStreaming = true,
                    timestamp = 5,
                ),
            )
        val texts = markdownPrewarmTexts(messages, anchorIndex = 3, radius = 5).map { it.first() }.toList()
        assertEquals(listOf('B', 'C', 'A'), texts)
        assertEquals(
            listOf('B'),
            markdownPrewarmTexts(messages, anchorIndex = 3, radius = 0).map { it.first() }.toList(),
        )
    }

    @Test
    fun `texts are the same segments the message renders, split around inline media`() {
        val content = "First part ${"x".repeat(300)}\nMEDIA line\nSecond part ${"y".repeat(300)}"
        val attachment =
            Attachment(
                uri = "/tmp/a.png",
                name = "a.png",
                mimeType = "image/png",
                contentOffset = content.indexOf("MEDIA"),
            )
        val message =
            ChatMessage(
                id = "a",
                role = MessageRole.ASSISTANT,
                content = content,
                attachments = listOf(attachment),
                timestamp = 0,
            )
        assertEquals(renderedTexts(listOf(message)), markdownPrewarmTexts(listOf(message), 0).toList())
        assertEquals(2, markdownPrewarmTexts(listOf(message), 0).count())
    }

    @Test
    fun `anchor comes from the first visible item key and falls back to the newest message`() {
        val messages = session(10)
        assertEquals(9, markdownPrewarmAnchor(messages, emptyList()))
        assertEquals(5, markdownPrewarmAnchor(messages, listOf("tool-x", "prose-m5", "user-m6")))
        assertEquals(9, markdownPrewarmAnchor(messages, listOf(42, "unknown")))
        assertEquals(-1, markdownPrewarmAnchor(emptyList(), emptyList()))
    }

    /**
     * Main-thread parse work on the first scroll of a freshly opened 100-message session.
     *
     * The session opens at the newest message; the initial viewport (the last two messages) is
     * composed before any background work can run. The first scroll then composes the replies
     * from the bottom up to message 40. Each composed reply asks its own [RecentMarkdownParses]
     * for blocks on the test (main) thread, as `MarkdownText` does.
     * Before: every composed reply is parsed on the main thread.
     * After: the prewarm parsed the replies within [MARKDOWN_PREWARM_RADIUS] messages of the
     * viewport on a background thread; only the replies beyond it are parsed on the main thread.
     */
    @Test
    fun `prewarm moves the first-scroll parses of a 100-message session off the main thread`() {
        val messages = session(100)
        val mainThread = Thread.currentThread()
        val viewport = messages.subList(98, 100)
        val firstScroll = messages.subList(40, 98).reversed()

        // Before: no shared cache; each RecentMarkdownParses parses on a miss.
        var beforeMainParses = 0
        val beforeStart = System.nanoTime()
        (viewport + firstScroll).forEach { message ->
            renderedTexts(listOf(message)).forEach { text ->
                RecentMarkdownParses(parse = {
                    if (Thread.currentThread() === mainThread) beforeMainParses++
                    renderedMarkdownBlocks(it)
                }).blocksFor(text)
            }
        }
        val beforeNanos = System.nanoTime() - beforeStart

        // After: shared cache, viewport composed first, then the background prewarm, then the scroll.
        var afterMainParses = 0
        var backgroundParses = 0
        val cache =
            MarkdownBlockCache { text ->
                if (Thread.currentThread() ===
                    mainThread
                ) {
                    afterMainParses++
                } else {
                    synchronized(this) { backgroundParses++ }
                }
                renderedMarkdownBlocks(text)
            }
        viewport.forEach { message ->
            renderedTexts(listOf(message)).forEach { RecentMarkdownParses(parse = cache::blocksFor).blocksFor(it) }
        }
        val viewportMainParses = afterMainParses
        val executor = Executors.newSingleThreadExecutor()
        executor
            .submit {
                cache.prewarm(markdownPrewarmTexts(messages, markdownPrewarmAnchor(messages, emptyList())))
            }.get(30, TimeUnit.SECONDS)
        executor.shutdown()
        val scrollStart = System.nanoTime()
        firstScroll.forEach { message ->
            renderedTexts(listOf(message)).forEach { RecentMarkdownParses(parse = cache::blocksFor).blocksFor(it) }
        }
        val scrollNanos = System.nanoTime() - scrollStart
        val scrollMainParses = afterMainParses - viewportMainParses

        val scrolledReplies = renderedTexts(firstScroll).size
        val beyondRadius =
            renderedTexts(
                firstScroll.filter {
                    messages.indexOf(it) <
                        messages.lastIndex - MARKDOWN_PREWARM_RADIUS
                },
            ).size
        assertEquals(renderedTexts(viewport + firstScroll).size, beforeMainParses)
        assertEquals(beyondRadius, scrollMainParses)
        assertTrue(scrollMainParses < scrolledReplies)
        assertTrue(backgroundParses > 0)

        println(
            "BENCHMARK_RESULT: first scroll of a 100-message session over $scrolledReplies replies: " +
                "main-thread parses before=${beforeMainParses -
                    renderedTexts(
                        viewport,
                    ).size
                } after=$scrollMainParses " +
                "(background prewarm parsed $backgroundParses); main-thread time incl. viewport before=" +
                "${beforeNanos / 1_000_000.0} ms, scroll after=${scrollNanos / 1_000_000.0} ms",
        )
    }
}
