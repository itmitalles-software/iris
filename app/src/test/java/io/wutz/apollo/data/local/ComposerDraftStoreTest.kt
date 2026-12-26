package io.wutz.apollo.data.local

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ComposerDraftStoreTest {
    private class MemoryEntries : DraftEntries {
        val map = linkedMapOf<String, String>()

        override fun all(): Map<String, String> = map.toMap()

        override fun put(
            key: String,
            value: String,
        ) {
            map[key] = value
        }

        override fun remove(keys: Collection<String>) {
            keys.forEach(map::remove)
        }

        override fun clear() {
            map.clear()
        }
    }

    @Test
    fun savesLoadsRemovesAndClearsDrafts() {
        var now = 100L
        val entries = MemoryEntries()
        val drafts = ComposerDrafts(entries, clock = { now++ }, maxDrafts = 3, maxChars = 10)

        drafts.save("s1", "hello world 12345")
        assertEquals("hello worl", drafts.load("s1"))

        drafts.save("s2", "   ")
        assertNull(drafts.load("s2"))

        drafts.save("s2", "two")
        drafts.save("s3", "three")
        drafts.save("s4", "four")
        assertNull(drafts.load("s1"))
        assertEquals("two", drafts.load("s2"))
        assertEquals("four", drafts.load("s4"))

        drafts.remove("s2")
        assertNull(drafts.load("s2"))

        drafts.clear()
        assertNull(drafts.load("s3"))
        assertNull(drafts.load("s4"))
    }

    @Test
    fun uninitializedStoreReturnsNullAndClearAndAwaitIsSafe() =
        runBlocking {
            assertNull(ComposerDraftStore.load("nonexistent-key"))
            ComposerDraftStore.clearAndAwait()
        }
}
