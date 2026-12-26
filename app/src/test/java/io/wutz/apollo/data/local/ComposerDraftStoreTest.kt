package io.wutz.apollo.data.local

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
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

    private class MemorySecretStore : SecretStore {
        private val data = linkedMapOf<String, Any>()

        override fun getString(
            key: String,
            defaultValue: String?,
        ): String? = data[key] as? String ?: defaultValue

        override fun getBoolean(
            key: String,
            defaultValue: Boolean,
        ): Boolean = data[key] as? Boolean ?: defaultValue

        override fun getInt(
            key: String,
            defaultValue: Int,
        ): Int = data[key] as? Int ?: defaultValue

        override fun contains(key: String): Boolean = key in data

        override fun all(): Map<String, Any> = data.toMap()

        override fun edit(): SecretStoreEditor =
            object : SecretStoreEditor {
                override fun putString(
                    key: String,
                    value: String?,
                ) = apply { if (value == null) data.remove(key) else data[key] = value }

                override fun putBoolean(
                    key: String,
                    value: Boolean,
                ) = apply { data[key] = value }

                override fun putInt(
                    key: String,
                    value: Int,
                ) = apply { data[key] = value }

                override fun remove(key: String) = apply { data.remove(key) }

                override fun clear() = apply { data.clear() }

                override fun apply() = Unit

                override fun commit(): Boolean = true
            }
    }

    /** The chat screen restarts its load when the session id changes, often while the store still opens. */
    @Test
    fun aLoadCancelledWhileTheStoreOpensDoesNotSwitchDraftsOff() =
        runBlocking {
            val opening = CompletableDeferred<Unit>()
            val proceed = CompletableDeferred<Unit>()
            var opened = 0
            ComposerDraftStore.resetForTest {
                opened++
                opening.complete(Unit)
                proceed.await()
                MemorySecretStore()
            }
            try {
                val first = launch(Dispatchers.Default) { ComposerDraftStore.load("s1") }
                opening.await()
                first.cancel()
                proceed.complete(Unit)
                first.join()

                ComposerDraftStore.save("s1", "still here")
                assertEquals("still here", withTimeout(5_000) { ComposerDraftStore.load("s1") })
                assertEquals("the store is opened once", 1, opened)
            } finally {
                ComposerDraftStore.resetForTest()
            }
        }

    @Test
    fun uninitializedStoreReturnsNullAndClearAndAwaitIsSafe() =
        runBlocking {
            assertNull(ComposerDraftStore.load("nonexistent-key"))
            ComposerDraftStore.clearAndAwait()
        }
}
