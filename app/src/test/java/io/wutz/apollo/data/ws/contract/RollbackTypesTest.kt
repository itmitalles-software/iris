package io.wutz.apollo.data.ws.contract

import io.wutz.apollo.data.remote.OkHttpProvider
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RollbackTypesTest {
    private val json = OkHttpProvider.json

    @Test
    fun `list params carry only the session id`() {
        val encoded = json.encodeToJsonElement(RollbackListParams(sessionId = "s1"))
        assertEquals(buildJsonObject { put("session_id", "s1") }, encoded)
    }

    @Test
    fun `diff params carry session id and hash`() {
        val encoded = json.encodeToJsonElement(RollbackDiffParams(sessionId = "s1", hash = "abc"))
        val expected =
            buildJsonObject {
                put("session_id", "s1")
                put("hash", "abc")
            }
        assertEquals(expected, encoded)
    }

    @Test
    fun `restore params omit file_path for a full restore and carry it for one file`() {
        val full = json.encodeToJsonElement(RollbackRestoreParams(sessionId = "s1", hash = "abc")) as JsonObject
        val file = json.encodeToJsonElement(RollbackRestoreParams("s1", "abc", "src/a.kt")) as JsonObject

        assertEquals(setOf("session_id", "hash"), full.keys)
        assertEquals(setOf("session_id", "hash", "file_path"), file.keys)
    }

    @Test
    fun `restore result decodes history_removed and tolerates extra and missing keys`() {
        val full =
            json.decodeFromString<RollbackRestoreResult>(
                """{"success":true,"restored_to":"a65f458b","history_removed":2,"debug":{"x":1},"new":1}""",
            )
        val bare = json.decodeFromString<RollbackRestoreResult>("""{}""")

        assertEquals(true, full.success)
        assertEquals(2, full.historyRemoved)
        assertEquals(false, bare.success)
        assertNull(bare.historyRemoved)
    }

    @Test
    fun `diff result decodes without the ANSI rendering`() {
        val result = json.decodeFromString<RollbackDiffResult>("""{"stat":"s","diff":"d"}""")

        assertEquals("d", result.diff)
        assertNull(result.rendered)
    }

    @Test
    fun `all three methods are registered under the gateway's names`() {
        assertEquals("rollback.list", RpcMethods.ROLLBACK_LIST.name)
        assertEquals("rollback.diff", RpcMethods.ROLLBACK_DIFF.name)
        assertEquals("rollback.restore", RpcMethods.ROLLBACK_RESTORE.name)
        assertEquals(
            listOf("rollback.list", "rollback.diff", "rollback.restore"),
            RpcMethods.all.map { it.name }.filter { it.startsWith("rollback.") },
        )
    }
}
