package io.wutz.apollo.data.ws

import io.wutz.apollo.data.ws.contract.RpcMethod
import io.wutz.apollo.data.ws.contract.SessionMutateParams
import io.wutz.apollo.data.ws.contract.TypedRpcCaller
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionMutationsTest {
    private val sent = mutableListOf<SessionMutateParams>()
    private val answers = ArrayDeque<() -> JsonElement>()
    private val rpc =
        object : TypedRpcCaller {
            @Suppress("UNCHECKED_CAST")
            override suspend fun <P, R> call(
                method: RpcMethod<P, R>,
                params: P,
            ): R {
                assertEquals(WsMethods.SESSION_MUTATE, method.name)
                sent += params as SessionMutateParams
                return answers.removeFirst()() as R
            }
        }
    private var ids = 0
    private val mutations = SessionMutations(rpc) { "request-${++ids}" }

    private fun refusal(
        reason: String,
        revision: Long? = null,
        generation: Long? = null,
    ) = HermesWsClient.HermesRpcException(
        reason,
        code = 4001,
        data =
            buildJsonObject {
                put("reason", reason)
                revision?.let { put("revision", it) }
                generation?.let { put("execution_generation", it) }
            },
    )

    @Test
    fun anOutdatedPairIsRepeatedWithTheValuesOfTheRefusal() =
        runTest {
            answers += { throw refusal("revision_conflict", revision = 6, generation = 5) }
            answers += { buildJsonObject { put("branched_session_id", "copy") } }

            assertEquals("copy", mutations.branch("s", "My branch"))

            assertEquals(listOf(0L to 0L, 6L to 5L), sent.map { it.expectedRevision to it.expectedGeneration })
            assertEquals(listOf("request-1", "request-2"), sent.map { it.requestId })
            assertTrue(
                sent.all {
                    it.operation == "branch" &&
                        it.payload == buildJsonObject { put("title", "My branch") }
                },
            )
        }

    @Test
    fun aSecondRefusalReachesTheCaller() =
        runTest {
            answers += { throw refusal("revision_conflict", revision = 6, generation = 5) }
            answers += { throw refusal("revision_conflict", revision = 7, generation = 5) }

            val error = runCatching { mutations.compress("s", null) }.exceptionOrNull()

            assertEquals("revision_conflict", (error as HermesWsClient.HermesRpcException).reason)
            assertEquals(2, sent.size)
            assertEquals(JsonObject(emptyMap()), sent.last().payload)
        }

    @Test
    fun aRefusalWithoutCurrentValuesIsNotRepeated() =
        runTest {
            answers += { throw refusal(SESSION_BUSY_REASON) }

            val error = runCatching { mutations.compress("s", "keep the API") }.exceptionOrNull()

            assertEquals(SESSION_BUSY_REASON, (error as HermesWsClient.HermesRpcException).reason)
            assertEquals(1, sent.size)
            assertEquals(buildJsonObject { put("focus", "keep the API") }, sent.single().payload)
        }

    @Test
    fun aBranchWithoutAnIdIsAnError() {
        answers += { JsonObject(emptyMap()) }
        assertThrows(IllegalArgumentException::class.java) { runTest { mutations.branch("s", null) } }
    }

    @Test
    fun onlyAnUnknownMethodFallsBack() =
        runTest {
            val unknown = HermesWsClient.HermesRpcException("unknown method", code = RPC_METHOD_NOT_FOUND)
            assertEquals("new", withUnknownMethodFallback({ throw unknown }, { "new" }))
            assertEquals("old", withUnknownMethodFallback({ "old" }, { error("not called") }))
            val other = runCatching { withUnknownMethodFallback({ throw refusal("other") }, { "new" }) }
            assertEquals("other", other.exceptionOrNull()?.message)
        }
}
