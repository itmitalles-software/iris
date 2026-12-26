package io.wutz.apollo.ui.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HostMediaExtractorTest {
    @Test
    fun `extracts single image path`() {
        val items = HostMediaExtractor.extract("Here: MEDIA:/tmp/foo.png")
        assertEquals(1, items.size)
        assertEquals("/tmp/foo.png", items[0].path)
        assertEquals("MEDIA:/tmp/foo.png", items[0].match)
    }

    @Test
    fun `extracts multiple directives of any type`() {
        val text = "MEDIA:/a/report.pdf and MEDIA:/b/clip.mp3 and MEDIA:/c/x.png"
        val items = HostMediaExtractor.extract(text)
        assertEquals(3, items.size)
        assertTrue(items.any { it.path == "/a/report.pdf" })
        assertTrue(items.any { it.path == "/b/clip.mp3" })
        assertTrue(items.any { it.path == "/c/x.png" })
    }

    @Test
    fun `returns empty when no MEDIA directive`() {
        assertEquals(0, HostMediaExtractor.extract("just text").size)
    }

    @Test
    fun `ignores relative paths`() {
        assertEquals(0, HostMediaExtractor.extract("MEDIA:relative/path.png").size)
    }

    @Test
    fun `strips directives from text`() {
        val out = HostMediaExtractor.strip("See MEDIA:/tmp/a.png for details")
        assertEquals("See for details", out)
        assertFalse(out.contains("MEDIA:"))
    }

    @Test
    fun `strips multiple directives`() {
        val out = HostMediaExtractor.strip("MEDIA:/a/x.pdf MEDIA:/b/y.mp3 end")
        assertEquals("end", out)
    }

    @Test
    fun `handles quoted paths`() {
        val items = HostMediaExtractor.extract("MEDIA:\"/tmp/a b.png\"")
        assertEquals(1, items.size)
        assertEquals("/tmp/a b.png", items[0].path)
    }

    @Test
    fun `keeps indentation and spacing outside the directive`() {
        val code = "```python\ndef f(x):\n    if x:\n        return  x\n\n\n    return 0\n```"
        assertEquals("$code\nSee the chart:", HostMediaExtractor.strip("$code\nSee the chart: MEDIA:/tmp/a.png"))
        assertEquals("- a\n  - b\n    - c", HostMediaExtractor.strip("MEDIA:/tmp/a.png\n- a\n  - b\n    - c"))
        assertEquals("    indented", HostMediaExtractor.strip("MEDIA:/tmp/a.png\n\n    indented"))
    }

    @Test
    fun `closes only the gap of the directive`() {
        assertEquals("Above\n\nBelow", HostMediaExtractor.strip("Above\n\nMEDIA:/tmp/a.png\n\nBelow"))
        assertEquals("Above\n\nBelow", HostMediaExtractor.strip("Above\nMEDIA:/tmp/a.png MEDIA:/tmp/b.png\nBelow"))
        assertEquals("one  two three", HostMediaExtractor.strip("one  two MEDIA:/tmp/a.png three"))
    }

    @Test
    fun `offsets point into the stripped text after indented code`() {
        val text = "```\n    a\n```\nFirst: MEDIA:/tmp/a.png\nSecond: MEDIA:/tmp/b.png\nend"
        val stripped = HostMediaExtractor.strip(text)
        assertEquals("```\n    a\n```\nFirst:\nSecond:\nend", stripped)
        assertEquals(
            listOf("First:", "Second:").map { stripped.indexOf(it) + it.length },
            HostMediaExtractor.extract(text).map { it.offset },
        )
    }
}
