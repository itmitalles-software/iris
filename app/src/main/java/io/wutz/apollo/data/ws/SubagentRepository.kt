package io.wutz.apollo.data.ws

import android.util.Log
import io.wutz.apollo.data.model.SubagentListResponse
import io.wutz.apollo.data.model.SubagentTailResponse
import io.wutz.apollo.data.ws.contract.RpcMethods
import io.wutz.apollo.data.ws.contract.SessionIdParams
import io.wutz.apollo.data.ws.contract.SubagentTailParams
import io.wutz.apollo.util.SharedJson
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.serializer

/**
 * WebSocket RPC repository for subagent operations: `subagent.list` and `subagent.tail` (issue #1089).
 */
object SubagentRepository {
    private const val TAG = "SubagentRepository"

    private val json = SharedJson.lenientCoercing

    /**
     * Request the current active subagent roster for a given [sessionId].
     *
     * Returns null if RPC fails or is unsupported by server.
     */
    suspend fun listSubagents(
        sessionId: String,
        wsClient: HermesWsConnection = HermesWsClient,
    ): SubagentListResponse? {
        if (sessionId.isBlank()) return null
        return try {
            val result =
                wsClient.call(
                    RpcMethods.SUBAGENT_LIST,
                    SessionIdParams(sessionId),
                    suppressErrorEvent = true,
                )
            decode<SubagentListResponse>(result)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "subagent.list request failed for session $sessionId: ${e.message}")
            null
        }
    }

    /**
     * Request a rolling live transcript tail for [subagentId].
     *
     * Supplies [sessionId] when available so gateway authority checks pass cleanly.
     * Throws or returns null if unavailable.
     */
    suspend fun tailSubagent(
        sessionId: String,
        subagentId: String,
        wsClient: HermesWsConnection = HermesWsClient,
    ): SubagentTailResponse? {
        // Contract (SubagentIdParams): session_id and subagent_id are required, extra keys forbidden (#1379).
        if (subagentId.isBlank() || sessionId.isBlank()) return null
        val result =
            wsClient.call(
                RpcMethods.SUBAGENT_TAIL,
                SubagentTailParams(sessionId, subagentId),
                suppressErrorEvent = true,
            )
        return decode<SubagentTailResponse>(result)
    }

    @Suppress("UNCHECKED_CAST")
    internal inline fun <reified T> decode(result: Any?): T? {
        if (result == null) return null
        val element: JsonElement =
            when (result) {
                is JsonElement -> {
                    result
                }

                is Map<*, *> -> {
                    anyToJsonElement(result)
                }

                is List<*> -> {
                    JsonArray(result.map { anyToJsonElement(it) })
                }

                else -> {
                    val str = result.toString()
                    try {
                        json.parseToJsonElement(str)
                    } catch (_: Exception) {
                        JsonPrimitive(str)
                    }
                }
            }
        return json.decodeFromJsonElement(serializer<T>(), element)
    }
}
