package io.wutz.apollo.ui.chat

import io.wutz.apollo.data.model.PaginationInfo
import io.wutz.apollo.data.model.SessionMessage
import io.wutz.apollo.data.model.SessionMessagesResponse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatHistoryPagerTest {
    private val pager = ChatHistoryPager(pageSize = 3)

    private fun page(vararg ids: Int) =
        SessionMessagesResponse(
            messages = ids.map { SessionMessage(id = it) },
            pagination = PaginationInfo(order = "latest"),
        )

    @Test
    fun firstSyncInNewChatCanPageBackWithoutHydration() {
        val first = page(7, 18, 30)
        assertTrue(pager.needsProbe)
        assertTrue(pager.acceptProbe(first))
        pager.syncedLatest(first, serverOffset = 0)
        assertFalse(pager.needsProbe)
        assertEquals(ChatHistoryPager.Request(3, 3, "latest"), pager.olderRequest())
    }

    @Test
    fun partialOverlapAcrossSparseIdsPreservesProgressAndUpdatesTheAnchor() {
        pager.hydrated(page(3, 6, 12), serverOffset = 0, useLatest = true)
        pager.loadedOlder(serverOffset = 3, rowCount = 3)
        pager.syncedLatest(page(12, 77, 80), serverOffset = 0)
        pager.syncedLatest(page(80, 87, 100), serverOffset = 0)
        assertEquals(ChatHistoryPager.Request(6, 3, "latest"), pager.olderRequest())

        pager.syncedLatest(page(143, 180, 400), serverOffset = 0)
        assertEquals(ChatHistoryPager.Request(3, 3, "latest"), pager.olderRequest())
    }

    @Test
    fun unchangedFullPageDoesNotReopenExhaustedHistory() {
        val first = page(3, 5, 7)
        pager.hydrated(first, serverOffset = 0, useLatest = true)
        pager.loadedOlder(serverOffset = 3, rowCount = 0)
        pager.syncedLatest(first, serverOffset = 0)
        assertNull(pager.olderRequest())
    }

    @Test
    fun fullWindowAfterTemporaryNotFoundRestoresPaging() {
        val first = page(3, 5, 7)
        pager.hydrated(first, serverOffset = 0, useLatest = true)
        pager.unavailable()
        assertNull(pager.olderRequest())
        pager.syncedLatest(first, serverOffset = 0)
        assertEquals(ChatHistoryPager.Request(3, 3, "latest"), pager.olderRequest())
    }

    @Test
    fun repeatedServerOffsetStopsPaging() {
        pager.hydrated(page(3, 5, 7), serverOffset = 0, useLatest = true)
        pager.loadedOlder(serverOffset = 0, rowCount = 3)
        assertNull(pager.olderRequest())
    }

    @Test
    fun latestEchoWithMissingIdsUsesLegacyAbsoluteOffsets() {
        val response = page(10, 11).copy(messages = listOf(SessionMessage(id = 10), SessionMessage()))
        assertFalse(pager.acceptProbe(response))
        assertFalse(pager.needsProbe)
        pager.hydrated(response, serverOffset = 4, useLatest = false)
        assertEquals(ChatHistoryPager.Request(1, 3, null), pager.olderRequest())
        pager.loadedOlder(serverOffset = 1, rowCount = 3)
        assertEquals(ChatHistoryPager.Request(0, 1, null), pager.olderRequest())
        pager.loadedOlder(serverOffset = 0, rowCount = 1)
        assertNull(pager.olderRequest())
    }
}
