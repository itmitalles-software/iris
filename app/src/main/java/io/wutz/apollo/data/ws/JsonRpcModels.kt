package io.wutz.apollo.data.ws

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.serializer

/**
 * Outgoing JSON-RPC 2.0 request sent over the WebSocket.
 */
@Serializable
data class JsonRpcRequest(
    val jsonrpc: String = "2.0",
    val id: String,
    val method: String,
    val params: Map<String, JsonElement> = emptyMap(),
)

/**
 * Incoming JSON-RPC 2.0 response, server-to-client request, or notification.
 * Frames carrying both [id] and [method] are classified as server requests by
 * [EventParser], never as responses to a client RPC.
 */
@Serializable
data class JsonRpcResponse(
    val jsonrpc: String? = null,
    val id: String? = null,
    val result: JsonElement? = null,
    val error: JsonRpcError? = null,
    val method: String? = null,
    val params: JsonObject? = null,
)

@Serializable
data class JsonRpcError(
    val code: Int,
    val message: String,
    val data: JsonElement? = null,
)

fun Any?.toJsonElement(): JsonElement =
    when (this) {
        null -> {
            JsonNull
        }

        is JsonElement -> {
            this
        }

        is Boolean -> {
            JsonPrimitive(this)
        }

        is Int -> {
            JsonPrimitive(this)
        }

        is Long -> {
            JsonPrimitive(this)
        }

        is Float -> {
            JsonPrimitive(this)
        }

        is Double -> {
            // Preserve integer semantics: 177.0 → JsonPrimitive(177) not "177.0"
            if (this % 1.0 == 0.0 && this >= Int.MIN_VALUE.toDouble() && this <= Int.MAX_VALUE.toDouble()) {
                JsonPrimitive(this.toInt())
            } else if (this % 1.0 == 0.0 && this >= Long.MIN_VALUE.toDouble() && this <= Long.MAX_VALUE.toDouble()) {
                JsonPrimitive(this.toLong())
            } else {
                JsonPrimitive(this)
            }
        }

        is Number -> {
            JsonPrimitive(this)
        }

        is String -> {
            JsonPrimitive(this)
        }

        is Map<*, *> -> {
            JsonObject(this.map { it.key.toString() to it.value.toJsonElement() }.toMap())
        }

        is List<*> -> {
            JsonArray(this.map { it.toJsonElement() })
        }

        else -> {
            JsonPrimitive(this.toString())
        }
    }

/**
 * Recursively normalizes an untyped RPC value (as produced by `JsonElement.toAny()` in [HermesWsClient])
 * back to a [JsonElement]. Unlike [toJsonElement], numbers are wrapped as-is (no integer coercion) and
 * any unknown type falls back to its `toString()`.
 */
@Suppress("UNCHECKED_CAST")
internal fun anyToJsonElement(value: Any?): JsonElement =
    when (value) {
        null -> {
            JsonNull
        }

        is JsonElement -> {
            value
        }

        is Map<*, *> -> {
            JsonObject(
                (value as Map<String, Any?>).mapValues { (_, v) -> anyToJsonElement(v) },
            )
        }

        is List<*> -> {
            JsonArray(value.map { anyToJsonElement(it) })
        }

        is String -> {
            JsonPrimitive(value)
        }

        is Boolean -> {
            JsonPrimitive(value)
        }

        is Number -> {
            JsonPrimitive(value)
        }

        else -> {
            JsonPrimitive(value.toString())
        }
    }

/**
 * Decodes an untyped RPC `result` (a [JsonElement], or the `Map`/`List` produced by `JsonElement.toAny()`)
 * into [T] using [json]. Returns null for a null result; any other scalar is wrapped via `toString()`.
 */
internal inline fun <reified T> decodeRpcResult(
    result: Any?,
    json: Json,
): T? {
    if (result == null) return null
    val element: JsonElement =
        when (result) {
            is JsonElement -> result
            is Map<*, *> -> anyToJsonElement(result)
            is List<*> -> JsonArray(result.map { anyToJsonElement(it) })
            else -> JsonPrimitive(result.toString())
        }
    return json.decodeFromJsonElement(serializer<T>(), element)
}

// Issue #1163: scalar conversion preserves toAny() type semantics without copying JSON containers.
internal fun JsonElement?.eventStringOrNull(): String? = (this as? JsonPrimitive)?.toAny() as? String

internal fun JsonObject.eventSessionId(): String? =
    get("session_id").eventStringOrNull()
        ?: (get("payload") as? JsonObject)?.get("session_id").eventStringOrNull()

fun JsonElement.toAny(): Any? =
    when (this) {
        is JsonNull -> {
            null
        }

        is JsonPrimitive -> {
            if (isString) {
                content
            } else {
                booleanOrNull ?: intOrNull ?: longOrNull ?: doubleOrNull ?: content
            }
        }

        is JsonObject -> {
            mapValues { it.value.toAny() }
        }

        is JsonArray -> {
            map { it.toAny() }
        }
    }

/**
 * Response body of POST /api/auth/ws-ticket (gated mode). Verified against
 * hermes-agent dashboard_auth/routes.py — the ticket is base64url and can
 * therefore contain characters that only a real JSON decoder survives.
 */
@Serializable
data class WsTicketResponse(
    val ticket: String,
    val ttl_seconds: Int? = null,
)
