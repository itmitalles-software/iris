package io.wutz.apollo.data.local

import android.content.Context
import android.content.SharedPreferences
import io.mockk.every
import io.mockk.mockk
import io.wutz.apollo.data.model.SessionInfo
import io.wutz.apollo.data.model.SessionListResponse
import kotlinx.coroutines.asCoroutineDispatcher
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class SessionListCacheStoreTest {
    private lateinit var mockPrefs: SharedPreferences
    private lateinit var mockEditor: SharedPreferences.Editor
    private lateinit var mockContext: Context
    private val prefStorage = mutableMapOf<String, String>()

    @Before
    fun setUp() {
        prefStorage.clear()
        mockPrefs = mockk(relaxed = true)
        mockEditor = mockk(relaxed = true)
        mockContext = mockk(relaxed = true)

        every { mockContext.applicationContext } returns mockContext
        every { mockContext.getSharedPreferences(any(), any()) } returns mockPrefs
        every { mockPrefs.edit() } returns mockEditor

        every { mockEditor.putString(any(), any()) } answers {
            prefStorage[firstArg()] = secondArg()
            mockEditor
        }
        every { mockPrefs.getString(any(), any()) } answers {
            prefStorage[firstArg()] ?: secondArg()
        }
        every { mockEditor.remove(any()) } answers {
            prefStorage.remove(firstArg())
            mockEditor
        }
        every { mockEditor.clear() } answers {
            prefStorage.clear()
            mockEditor
        }
        every { mockEditor.apply() } returns Unit
        every { mockPrefs.all } answers { prefStorage.toMap() }

        SessionListCacheStore.resetForTesting(mockPrefs)
    }

    @After
    fun tearDown() {
        SessionListCacheStore.resetForTesting(null)
    }

    @Test
    fun testPutAndGet() {
        val sample =
            SessionListResponse(
                sessions =
                    listOf(
                        SessionInfo(
                            id = "s-123",
                            title = "Test Session",
                        ),
                    ),
                total = 1,
            )

        SessionListCacheStore.put("active", sample)
        val loaded = SessionListCacheStore.get("active")

        assertNotNull(loaded)
        assertEquals(1, loaded?.total)
        assertEquals("s-123", loaded?.sessions?.firstOrNull()?.id)
        assertEquals("Test Session", loaded?.sessions?.firstOrNull()?.title)
    }

    @Test
    fun testCacheMiss() {
        assertNull(SessionListCacheStore.get("nonexistent"))
    }

    @Test
    fun testCorruptedJsonReturnsNull() {
        prefStorage["sessions_page_corrupt"] = "{ not valid json }"
        assertNull(SessionListCacheStore.get("corrupt"))
    }

    @Test
    fun testScopePartitioningCoexistence() {
        val scopeA = DataScope("conn-a", "http://server-a", "profile-a")
        val scopeB = DataScope("conn-b", "http://server-b", "profile-b")

        val keyA = scopeA.persistentKey("recent")
        val keyB = scopeB.persistentKey("recent")

        val responseA = SessionListResponse(sessions = listOf(SessionInfo(id = "a-1", title = "Session A")), total = 1)
        val responseB = SessionListResponse(sessions = listOf(SessionInfo(id = "b-1", title = "Session B")), total = 1)

        SessionListCacheStore.put(keyA, responseA)
        SessionListCacheStore.put(keyB, responseB)

        val loadedA = SessionListCacheStore.get(keyA)
        val loadedB = SessionListCacheStore.get(keyB)

        assertNotNull(loadedA)
        assertNotNull(loadedB)
        assertEquals("Session A", loadedA?.sessions?.first()?.title)
        assertEquals("Session B", loadedB?.sessions?.first()?.title)

        // Removing keyA does not remove keyB
        SessionListCacheStore.remove(keyA)
        assertNull(SessionListCacheStore.get(keyA))
        assertNotNull(SessionListCacheStore.get(keyB))
    }

    @Test
    fun testClearRemovesAll() {
        val sample = SessionListResponse(sessions = emptyList(), total = 0)
        SessionListCacheStore.put("k1", sample)
        SessionListCacheStore.put("k2", sample)

        SessionListCacheStore.clear()
        assertNull(SessionListCacheStore.get("k1"))
        assertNull(SessionListCacheStore.get("k2"))
    }

    @Test
    fun writesRunOffTheCallerThreadInCallOrder() {
        val writer = Executors.newSingleThreadExecutor { Thread(it, "cache-writer-test") }
        val writeThreads = mutableListOf<String>()
        every { mockEditor.putString(any(), any()) } answers {
            writeThreads += Thread.currentThread().name.substringBefore(" @coroutine")
            prefStorage[firstArg()] = secondArg()
            mockEditor
        }
        try {
            SessionListCacheStore.resetForTesting(mockPrefs, writer.asCoroutineDispatcher())
            val sample = SessionListResponse(sessions = emptyList(), total = 0)

            SessionListCacheStore.put("k1", sample)
            SessionListCacheStore.remove("k1")
            SessionListCacheStore.put("k2", sample)
            writer.submit {}.get(5, TimeUnit.SECONDS)

            assertNull(SessionListCacheStore.get("k1"))
            assertNotNull(SessionListCacheStore.get("k2"))
            // Every write (pages and their order index) ran on the writer thread.
            assertTrue(writeThreads.isNotEmpty())
            assertEquals(setOf("cache-writer-test"), writeThreads.toSet())
        } finally {
            writer.shutdownNow()
        }
    }

    @Test
    fun evictionKeepsTheMostRecentlyWrittenPages() {
        val sample = SessionListResponse(sessions = emptyList(), total = 0)
        for (i in 0 until 20) SessionListCacheStore.put("k$i", sample)

        // Rewriting k0 makes it the newest page; the next page written evicts k1 instead.
        SessionListCacheStore.put("k0", sample)
        SessionListCacheStore.put("k20", sample)

        assertNotNull(SessionListCacheStore.get("k0"))
        assertNull(SessionListCacheStore.get("k1"))
        for (i in 2..20) assertNotNull("k$i", SessionListCacheStore.get("k$i"))
        assertEquals(20, prefStorage.keys.count { it.startsWith("sessions_page_") })
    }

    @Test
    fun pagesWithoutOrderEntryAreEvictedFirstAndRemoveDropsTheOrderEntry() {
        val sample = SessionListResponse(sessions = emptyList(), total = 0)
        // Pages cached before the order index existed.
        prefStorage["sessions_page_legacy"] = "{}"
        for (i in 0 until 19) SessionListCacheStore.put("k$i", sample)

        SessionListCacheStore.put("current", sample)

        assertNull(prefStorage["sessions_page_legacy"])
        assertNotNull(SessionListCacheStore.get("current"))
        assertNotNull(SessionListCacheStore.get("k0"))

        SessionListCacheStore.remove("k0")
        SessionListCacheStore.put("next", sample)
        // k0 was removed, so nothing else had to make room for "next".
        assertNotNull(SessionListCacheStore.get("k1"))
        assertEquals(20, prefStorage.keys.count { it.startsWith("sessions_page_") })
    }
}
