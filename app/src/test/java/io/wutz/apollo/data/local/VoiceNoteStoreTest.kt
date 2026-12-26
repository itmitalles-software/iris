package io.wutz.apollo.data.local

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class VoiceNoteStoreTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val home = DataScope("home", "http://home.local/", "default")
    private val work = DataScope("work", "http://work.local/", "default")

    @Test
    fun aClipIsOnlyOfferedInItsOwnScopeAndAfterANewLogin() {
        val store = VoiceNoteStore(folder.root)
        val clip = folder.newFile("voice_1.m4a").apply { writeBytes(byteArrayOf(1, 2)) }

        store.keep(clip, home)

        assertFalse(clip.exists())
        assertArrayEquals(byteArrayOf(1, 2), store.list(home.copy(inMemoryAuthGeneration = 7)).single().readBytes())
        assertTrue(store.list(work).isEmpty())
        assertTrue(store.list(null).isEmpty())
    }

    @Test
    fun logoutRemovesEveryClip() {
        val store = VoiceNoteStore(folder.root)
        store.keep(folder.newFile("voice_1.m4a"), home)
        store.keep(folder.newFile("voice_2.m4a"), work)

        store.clear()

        assertEquals(0, store.list(home).size + store.list(work).size)
    }
}
