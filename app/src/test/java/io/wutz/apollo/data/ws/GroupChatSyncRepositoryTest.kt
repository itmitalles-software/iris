package io.wutz.apollo.data.ws

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GroupChatSyncRepositoryTest {
    private val writes = mutableListOf<Map<String, Any>>()
    private var revisions = ArrayDeque(listOf(4))
    private var supportsRevisions = true

    private fun repository(answer: (attempt: Int) -> Map<String, Any?>): GroupChatSyncRepository =
        GroupChatSyncRepository(
            fakeCaller { method, params ->
                if (method == WsMethods.PROFILES_LIST) {
                    val revision = if (revisions.size > 1) revisions.removeFirst() else revisions.first()
                    val row =
                        mapOf("name" to "default", "ui_meta" to mapOf("hermes-bots-groups" to storedAt(revision)))
                    val meta = mapOf("ui_meta_revisions" to mapOf("hermes-bots-groups" to revision))
                    mapOf("profiles" to listOf(mapOf("name" to "scout"), if (supportsRevisions) row + meta else row))
                } else {
                    writes += params
                    mapOf("ok" to true, "applied" to answer(writes.size))
                }
            },
            clock = { 1L },
        )

    private fun storedAt(revision: Int) =
        mapOf(
            "version" to 3,
            "rooms" to mapOf("name:R$revision" to mapOf("name" to "R$revision", "log" to emptyList<Any>())),
        )

    private fun conflict() =
        mapOf(
            "ui_meta" to false,
            "ui_meta_conflicts" to mapOf("hermes-bots-groups" to mapOf("actual" to 5)),
        )

    @Suppress("UNCHECKED_CAST")
    private fun Map<String, Any>.roomNames(): Set<String> {
        val value = (this["ui_meta"] as Map<String, Any>)["hermes-bots-groups"] as Map<String, Any>
        return (value["rooms"] as Map<String, Any>).keys
    }

    @Suppress("UNCHECKED_CAST")
    private fun Map<String, Any>.expectedRevision(): Int? =
        ((this["ui_meta_expected_revisions"] as? Map<String, Any>)?.get("hermes-bots-groups") as? Number)?.toInt()

    private fun GroupChatSyncDocument.addRoom(): Boolean {
        ensureRoom("New", listOf("scout"))
        return true
    }

    @Test
    fun `a write states the revision it is based on`() =
        runTest {
            assertTrue(repository { mapOf("ui_meta" to true) }.edit { addRoom() })

            assertEquals("default", writes.single()["name"])
            assertEquals(4, writes.single().expectedRevision())
            assertEquals(setOf("name:R4", "name:New"), writes.single().roomNames())
        }

    @Test
    fun `a conflict is applied again to the newer state`() =
        runTest {
            revisions = ArrayDeque(listOf(4, 5))

            assertTrue(repository { if (it == 1) conflict() else mapOf("ui_meta" to true) }.edit { addRoom() })

            assertEquals(listOf(4, 5), writes.map { it.expectedRevision() })
            assertEquals(setOf("name:R5", "name:New"), writes.last().roomNames())
        }

    @Test
    fun `endless conflicts end after a few attempts`() =
        runTest {
            assertFalse(repository { conflict() }.edit { addRoom() })
            assertEquals(4, writes.size)
        }

    @Test
    fun `a refused write is not repeated`() =
        runTest {
            assertFalse(repository { mapOf("ui_meta" to false) }.edit { addRoom() })
            assertEquals(1, writes.size)
        }

    @Test
    fun `servers without revisions get a plain write`() =
        runTest {
            supportsRevisions = false

            assertTrue(repository { mapOf("ui_meta" to true) }.edit { addRoom() })
            assertFalse("ui_meta_expected_revisions" in writes.single())
        }

    @Test
    fun `nothing is written without a change or without the server's own state`() =
        runTest {
            assertTrue(repository { mapOf("ui_meta" to true) }.edit { false })
            assertFalse(GroupChatSyncRepository(fakeCaller { _, _ -> null }).edit { addRoom() })
            assertTrue(writes.isEmpty())
        }
}
