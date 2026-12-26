package io.wutz.apollo.ui.chat.fullbleed

import io.wutz.apollo.ui.chat.SearchTarget
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchScrollTrackerTest {
    private val tracker = SearchScrollTracker()

    @Test
    fun `a rescan that keeps the hit does not move the list again`() {
        assertTrue(tracker.claim("m1", SearchTarget.CONTENT, 4))
        assertFalse(tracker.claim("m1", SearchTarget.CONTENT, 4))
    }

    @Test
    fun `every other hit moves the list, also within the same message`() {
        assertTrue(tracker.claim("m1", SearchTarget.CONTENT, 4))
        assertTrue(tracker.claim("m1", SearchTarget.CONTENT, 20))
        assertTrue(tracker.claim("m1", SearchTarget.REASONING, 20))
        assertTrue(tracker.claim("m2", SearchTarget.CONTENT, 4))
        assertTrue(tracker.claim("m1", SearchTarget.CONTENT, 4))
    }

    @Test
    fun `a new search moves to the same hit again`() {
        assertTrue(tracker.claim("m1", SearchTarget.CONTENT, 4))
        tracker.reset()
        assertTrue(tracker.claim("m1", SearchTarget.CONTENT, 4))
    }
}
