package io.wutz.apollo.data.ws

import io.wutz.apollo.data.ws.contract.RpcMethods
import io.wutz.apollo.data.ws.contract.SessionMutateParams
import io.wutz.apollo.data.ws.contract.TypedRpcCaller
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.util.UUID

/** The gateway refuses the edit because a reply is running in the session. */
const val SESSION_BUSY_REASON = "session_busy"

val HermesWsClient.HermesRpcException.reason: String?
    get() = ((data as? JsonObject)?.get("reason") as? JsonPrimitive)?.contentOrNull

/**
 * Compressing and branching on Hermes 0.22.7 and newer (`session.mutate`), where `session.compress` and
 * `session.branch_whole` answer "unknown method".
 *
 * The gateway accepts an edit only with the session's current revision and generation, and it names both when it
 * refuses an outdated pair. Both edits here mean "the session as it is now", so nothing is tracked: the first
 * attempt asks with the values of a new session, and a refusal supplies the current ones. A refused edit wrote
 * nothing. A second refusal means that another client changed the session in between; it reaches the caller.
 */
class SessionMutations(
    private val rpc: TypedRpcCaller,
    private val newRequestId: () -> String = { UUID.randomUUID().toString() },
) {
    /** [focus] is the raw argument of `/compress`; the gateway parses its options. */
    suspend fun compress(
        sessionId: String,
        focus: String?,
    ): JsonElement = mutate(sessionId, "compress", buildJsonObject { focus?.let { put("focus", it) } })

    /** Copies the whole conversation and returns the id of the copy. */
    suspend fun branch(
        sessionId: String,
        title: String?,
    ): String {
        val result = mutate(sessionId, "branch", buildJsonObject { title?.let { put("title", it) } })
        val branched = ((result as? JsonObject)?.get("branched_session_id") as? JsonPrimitive)?.contentOrNull
        return requireNotNull(branched?.takeIf { it.isNotBlank() }) { "session.mutate returned no branched session" }
    }

    private suspend fun mutate(
        sessionId: String,
        operation: String,
        payload: JsonObject,
    ): JsonElement {
        suspend fun attempt(fences: Fences) =
            rpc.call(
                RpcMethods.SESSION_MUTATE,
                SessionMutateParams(sessionId, newRequestId(), fences.revision, fences.generation, operation, payload),
            )
        return try {
            attempt(NEW_SESSION)
        } catch (e: HermesWsClient.HermesRpcException) {
            attempt(e.currentFences()?.takeIf { it != NEW_SESSION } ?: throw e)
        }
    }

    private data class Fences(
        val revision: Long,
        val generation: Long,
    )

    private fun HermesWsClient.HermesRpcException.currentFences(): Fences? {
        val refusal = data as? JsonObject ?: return null
        val revision = (refusal["revision"] as? JsonPrimitive)?.longOrNull ?: return null
        val generation = (refusal["execution_generation"] as? JsonPrimitive)?.longOrNull ?: return null
        return Fences(revision, generation)
    }

    private companion object {
        val NEW_SESSION = Fences(revision = 0, generation = 0)
    }
}

/** Runs [current] when the gateway does not know the method of [legacy]. */
suspend fun <T> withUnknownMethodFallback(
    legacy: suspend () -> T,
    current: suspend () -> T,
): T =
    try {
        legacy()
    } catch (e: HermesWsClient.HermesRpcException) {
        if (e.code != RPC_METHOD_NOT_FOUND) throw e
        current()
    }
