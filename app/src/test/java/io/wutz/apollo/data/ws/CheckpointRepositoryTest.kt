package io.wutz.apollo.data.ws

import io.wutz.apollo.data.remote.OkHttpProvider
import io.wutz.apollo.data.ws.contract.RollbackListResult
import io.wutz.apollo.data.ws.contract.RollbackRestoreResult
import io.wutz.apollo.data.ws.contract.RpcMethod
import io.wutz.apollo.data.ws.contract.TypedRpcCaller
import io.wutz.apollo.ui.chat.CheckpointFixtures
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The caller below decodes like [RpcChannel.awaitResult]: encode the params, answer a JSON element, decode it. */
private class ScriptedCaller(
    private val answer: (method: String, params: JsonObject) -> JsonElement,
) : TypedRpcCaller {
    val sent = mutableListOf<Pair<String, JsonObject>>()

    override suspend fun <P, R> call(
        method: RpcMethod<P, R>,
        params: P,
    ): R {
        val encoded = OkHttpProvider.json.encodeToJsonElement(method.params, params) as JsonObject
        sent += method.name to encoded
        return OkHttpProvider.json.decodeFromJsonElement(method.result, answer(method.name, encoded))
    }
}

class CheckpointRepositoryTest {
    @Test
    fun `list sends only the session id and decodes the recorded live answer`() =
        runTest {
            val caller = ScriptedCaller { _, _ -> CheckpointFixtures.obj("list") }

            val result = HermesCheckpointRepository(caller).list("sess-1")

            val value = (result as CheckpointResult.Success).value
            assertTrue(value.enabled)
            assertEquals(2, value.checkpoints.size)
            assertEquals("add parameter to greet()", value.checkpoints[0].message)
            assertEquals("rollback.list", caller.sent.single().first)
            assertEquals(
                setOf("session_id"),
                caller.sent
                    .single()
                    .second.keys,
            )
        }

    @Test
    fun `a gateway with checkpointing off answers enabled false`() =
        runTest {
            val caller = ScriptedCaller { _, _ -> CheckpointFixtures.obj("list_disabled") }

            val value = (HermesCheckpointRepository(caller).list("sess-1") as CheckpointResult.Success).value

            assertFalse(value.enabled)
            assertTrue(value.checkpoints.isEmpty())
        }

    @Test
    fun `diff sends session and hash`() =
        runTest {
            val caller = ScriptedCaller { _, _ -> CheckpointFixtures.obj("diff_two_files") }

            val value = (HermesCheckpointRepository(caller).diff("sess-1", "abc123") as CheckpointResult.Success).value

            assertTrue(value.diff.startsWith("diff --git"))
            assertNull(value.rendered)
            assertEquals(
                setOf("session_id", "hash"),
                caller.sent
                    .single()
                    .second.keys,
            )
        }

    @Test
    fun `restore of one file sends file_path and a full restore omits it`() =
        runTest {
            val caller =
                ScriptedCaller { _, params ->
                    CheckpointFixtures.obj(if ("file_path" in params) "restore_file" else "restore_all")
                }
            val repo = HermesCheckpointRepository(caller)

            val file = (repo.restore("sess-1", "abc123", "src/app.py") as CheckpointResult.Success).value
            val all = (repo.restore("sess-1", "abc123") as CheckpointResult.Success).value

            assertEquals(setOf("session_id", "hash", "file_path"), caller.sent[0].second.keys)
            assertEquals(setOf("session_id", "hash"), caller.sent[1].second.keys)
            assertEquals("src/app.py", file.file)
            assertNull(file.historyRemoved)
            assertEquals(2, all.historyRemoved)
        }

    @Test
    fun `a blank file path is treated as a full restore`() =
        runTest {
            val caller = ScriptedCaller { _, _ -> CheckpointFixtures.obj("restore_all") }

            HermesCheckpointRepository(caller).restore("sess-1", "abc123", "  ")

            assertEquals(
                setOf("session_id", "hash"),
                caller.sent
                    .single()
                    .second.keys,
            )
        }

    @Test
    fun `a failed restore result keeps the gateway's error text`() {
        val result = CheckpointFixtures.decode<RollbackRestoreResult>("restore_unknown_hash")

        assertFalse(result.success)
        assertEquals("Checkpoint 'deadbeef' not found", result.error)
    }

    @Test
    fun `method not found becomes Unsupported`() =
        runTest {
            val caller = failingCaller(HermesWsClient.HermesRpcException("unknown method: rollback.list", -32601))

            assertEquals(CheckpointResult.Unsupported, HermesCheckpointRepository(caller).list("sess-1"))
            assertEquals(CheckpointResult.Unsupported, HermesCheckpointRepository(caller).diff("sess-1", "h"))
            assertEquals(CheckpointResult.Unsupported, HermesCheckpointRepository(caller).restore("sess-1", "h"))
        }

    @Test
    fun `other gateway errors keep code and message`() =
        runTest {
            val caller = failingCaller(HermesWsClient.HermesRpcException("session not found", 4001))

            val failure = HermesCheckpointRepository(caller).list("sess-1") as CheckpointResult.Failure

            assertEquals(4001, failure.code)
            assertEquals("session not found", failure.message)
        }

    @Test
    fun `a malformed answer becomes a failure instead of crashing`() =
        runTest {
            val caller = ScriptedCaller { _, _ -> JsonPrimitive("nonsense") }

            assertTrue(HermesCheckpointRepository(caller).list("sess-1") is CheckpointResult.Failure)
        }

    @Test
    fun `list result tolerates unknown keys and missing fields`() {
        val parsed =
            OkHttpProvider.json.decodeFromString<RollbackListResult>(
                """{"enabled":true,"checkpoints":[{"hash":"abc","files_changed":3}],"future":1}""",
            )

        assertEquals("abc", parsed.checkpoints.single().hash)
        assertEquals("", parsed.checkpoints.single().message)
    }

    private fun failingCaller(error: Exception): TypedRpcCaller =
        object : TypedRpcCaller {
            override suspend fun <P, R> call(
                method: RpcMethod<P, R>,
                params: P,
            ): R = throw error
        }
}
