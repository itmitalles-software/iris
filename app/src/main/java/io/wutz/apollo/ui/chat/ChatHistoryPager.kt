package io.wutz.apollo.ui.chat

import io.wutz.apollo.data.model.SessionMessagesResponse

/**
 * Server cursor for one chat. Room pages have an independent cursor. Only commit a server page
 * after mapping, persistence and the ViewModel's request-generation check have succeeded.
 */
internal class ChatHistoryPager(
    private val pageSize: Int,
) {
    data class Request(
        val offset: Int,
        val limit: Int,
        val order: String?,
    )

    var latest = false
        private set
    var needsProbe = true
        private set
    var hasOlder = false
        private set
    var offset = 0
        private set

    private var newestRowId: Int? = null

    /** #5, #859: only a latest-order echo with stable IDs can be reused across cold starts. */
    fun acceptProbe(response: SessionMessagesResponse): Boolean {
        val supported = response.pagination?.order == "latest" && response.messages.all { it.id != null }
        // A successful legacy probe is conclusive. Retry a failed request on the next sync.
        if (!supported) needsProbe = false
        return supported
    }

    fun hydrated(
        response: SessionMessagesResponse,
        serverOffset: Int,
        useLatest: Boolean,
    ) {
        latest = useLatest
        needsProbe = false
        val rows = response.messages
        // Count raw rows, including hidden reasoning and placeholders.
        offset = if (latest) serverOffset + rows.size else serverOffset
        hasOlder = rows.isNotEmpty() && if (latest) rows.size >= pageSize else serverOffset > 0
        newestRowId = if (latest && serverOffset == 0) rows.lastOrNull()?.id else null
    }

    fun unavailable() {
        hasOlder = false
        // A 404 is not proof that we reached the first row. Re-evaluate the next full window.
        newestRowId = null
    }

    fun olderRequest(): Request? {
        if (!hasOlder) return null
        if (latest) return Request(offset, pageSize, "latest")
        val start = (offset - pageSize).coerceAtLeast(0)
        return Request(start, offset - start, null)
    }

    fun loadedOlder(
        serverOffset: Int,
        rowCount: Int,
    ) {
        val previous = offset
        offset = if (latest) serverOffset + rowCount else serverOffset
        hasOlder = rowCount > 0 &&
            if (latest) {
                offset > previous && rowCount >= pageSize
            } else {
                offset < previous && offset > 0
            }
    }

    fun syncedLatest(
        response: SessionMessagesResponse,
        serverOffset: Int,
    ) {
        val rows = response.messages
        // A burst can move the entire previous window beyond this page. Resume from the
        // new boundary even if we had reached the start, or the intervening rows are lost.
        // On overlap preserve paging progress. Row IDs can be sparse across sessions.
        if (!latest || (serverOffset == 0 && rows.size >= pageSize && rows.none { it.id == newestRowId })) {
            hydrated(response, serverOffset, useLatest = true)
        } else if (serverOffset == 0) {
            newestRowId = rows.lastOrNull()?.id
        }
    }
}

internal fun SessionMessagesResponse.effectiveOffset(requested: Int): Int = pagination?.offset ?: offset ?: requested
