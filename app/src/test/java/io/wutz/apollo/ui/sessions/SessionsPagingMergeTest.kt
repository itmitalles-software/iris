package io.wutz.apollo.ui.sessions

import io.wutz.apollo.data.model.SessionInfo
import org.junit.Assert.assertEquals
import org.junit.Test

class SessionsPagingMergeTest {
    private fun row(
        id: String,
        lastActive: Int,
        root: String? = null,
    ) = SessionInfo(id = id, last_active = lastActive.toDouble(), lineageRootId = root)

    private val loaded = listOf(row("a", 90), row("b", 80), row("c", 70), row("d", 60), row("e", 50), row("f", 40))

    private fun merge(
        vararg page: SessionInfo,
        pageSize: Int = 3,
    ) = SessionsPaging.mergeFirstPage(loaded, page.toList(), pageSize).map { it.id }

    @Test
    fun `an unchanged page keeps the rows below it`() {
        assertEquals(listOf("a", "b", "c", "d", "e", "f"), merge(row("a", 90), row("b", 80), row("c", 70)))
    }

    @Test
    fun `a new session pushes the others down`() {
        assertEquals(listOf("new", "a", "b", "c", "d", "e", "f"), merge(row("new", 99), row("a", 90), row("b", 80)))
    }

    @Test
    fun `a session that became active moves up from a later page`() {
        assertEquals(listOf("e", "a", "b", "c", "d", "f"), merge(row("e", 99), row("a", 90), row("b", 80)))
    }

    @Test
    fun `a session missing from the page it belongs to was removed`() {
        assertEquals(listOf("new", "a", "c", "d", "e", "f"), merge(row("new", 99), row("a", 90), row("c", 70)))
    }

    @Test
    fun `a compressed session replaces its old row`() {
        assertEquals(
            listOf("e2", "a", "b", "c", "d", "f"),
            merge(row("e2", 99, root = "e"), row("a", 90), row("b", 80)),
        )
    }

    @Test
    fun `pinned rows added to the page do not remove the rows above them`() {
        assertEquals(
            listOf("a", "b", "c", "f", "d", "e"),
            merge(row("a", 90), row("b", 80), row("c", 70), row("f", 40)),
        )
    }

    @Test
    fun `a short page is the whole list and an unconnected page replaces it`() {
        assertEquals(listOf("a", "c"), merge(row("a", 90), row("c", 70)))
        assertEquals(listOf("x", "y", "z"), merge(row("x", 103), row("y", 102), row("z", 101)))
    }
}
