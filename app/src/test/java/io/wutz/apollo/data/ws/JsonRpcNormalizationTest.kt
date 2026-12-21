package io.wutz.apollo.data.ws

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class JsonRpcNormalizationTest {
    @Serializable
    private data class Payload(
        val name: String = "",
        val count: Int = 0,
        val tags: List<String> = emptyList(),
    )

    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun `anyToJsonElement maps scalars containers and null`() {
        assertEquals(JsonNull, anyToJsonElement(null))
        assertEquals(JsonPrimitive("x"), anyToJsonElement("x"))
        assertEquals(JsonPrimitive(true), anyToJsonElement(true))
        assertEquals(JsonPrimitive(7), anyToJsonElement(7))
        assertEquals(JsonPrimitive(1.5), anyToJsonElement(1.5))
        assertEquals(JsonArray(listOf(JsonPrimitive(1), JsonNull)), anyToJsonElement(listOf(1, null)))
        assertEquals(
            JsonObject(mapOf("a" to JsonPrimitive("b"), "c" to JsonArray(listOf(JsonPrimitive(2))))),
            anyToJsonElement(mapOf("a" to "b", "c" to listOf(2))),
        )
    }

    @Test
    fun `anyToJsonElement passes JsonElement through and stringifies unknown types`() {
        val element = buildJsonObject { put("k", "v") }
        assertEquals(element, anyToJsonElement(element))
        assertEquals(JsonPrimitive("1.0.0"), anyToJsonElement(StringBuilder("1.0.0")))
    }

    @Test
    fun `anyToJsonElement keeps whole doubles as doubles unlike toJsonElement`() {
        assertEquals(JsonPrimitive(177.0), anyToJsonElement(177.0))
    }

    @Test
    fun `decodeRpcResult decodes map list and JsonElement results`() {
        val expected = Payload(name = "n", count = 3, tags = listOf("a", "b"))
        val asMap = mapOf("name" to "n", "count" to 3, "tags" to listOf("a", "b"), "extra" to true)
        assertEquals(expected, decodeRpcResult<Payload>(asMap, json))

        val asElement = json.encodeToJsonElement(Payload.serializer(), expected)
        assertEquals(expected, decodeRpcResult<Payload>(asElement, json))

        assertEquals(listOf("a", "b"), decodeRpcResult<List<String>>(listOf("a", "b"), json))
    }

    @Test
    fun `decodeRpcResult returns null for null and wraps other scalars as strings`() {
        assertNull(decodeRpcResult<Payload>(null, json))
        assertEquals("42", decodeRpcResult<String>(42, json))
    }
}
