package io.wutz.apollo.ui.sessions

import io.wutz.apollo.data.model.SessionInfo

data class SessionPaginationResolution(
    val hasMore: Boolean,
    val total: Int,
)

object SessionsPaging {
    /**
     * The loaded rows after a silent refresh of page one: [firstPage] in its new order, then the loaded rows that
     * still rank below it. Rows are listed by latest activity, so every loaded row above one that is on the page
     * with unchanged activity would have to be on the page too; if it is missing there, it was removed. Without such
     * an unchanged row nothing connects the page to the loaded rows, and only the page is kept.
     */
    fun mergeFirstPage(
        loaded: List<SessionInfo>,
        firstPage: List<SessionInfo>,
        pageSize: Int,
    ): List<SessionInfo> {
        if (firstPage.size < pageSize) return firstPage
        // Rows past the page size are pinned rows the server adds; they say nothing about the order.
        val activityOnPage = firstPage.take(pageSize).associate { it.rowKey to it.last_active }
        val lastUnchanged =
            loaded.indexOfLast { it.last_active != null && activityOnPage[it.rowKey] == it.last_active }
        if (lastUnchanged < 0) return firstPage
        val keysOnPage = firstPage.mapTo(HashSet()) { it.rowKey }
        return firstPage + loaded.drop(lastUnchanged + 1).filterNot { it.rowKey in keysOnPage }
    }

    /** A compressed conversation continues under a new id but keeps its root. */
    private val SessionInfo.rowKey: String get() = lineageRootId ?: id

    /**
     * Computes hasMore and effective total when refreshing or loading the initial page of sessions.
     */
    fun resolveInitialPaging(
        receivedCount: Int,
        pageSize: Int,
        backendTotal: Int,
        accumulatedCount: Int,
    ): SessionPaginationResolution {
        val hasMore = receivedCount >= pageSize && backendTotal > accumulatedCount
        return SessionPaginationResolution(
            hasMore = hasMore,
            total = if (hasMore) backendTotal else accumulatedCount,
        )
    }

    /**
     * Computes hasMore and effective total when appending a page of sessions.
     */
    fun resolveLoadMorePaging(
        receivedCount: Int,
        pageSize: Int,
        addedNewItems: Boolean,
        backendTotal: Int,
        accumulatedCount: Int,
    ): SessionPaginationResolution {
        val receivedFullPage = receivedCount >= pageSize
        val hasMore = receivedFullPage && addedNewItems && backendTotal > accumulatedCount
        return SessionPaginationResolution(
            hasMore = hasMore,
            total = if (hasMore) backendTotal else accumulatedCount,
        )
    }
}
