package io.wutz.apollo.data.model

import io.wutz.apollo.data.remote.OkHttpProvider
import kotlinx.serialization.encodeToString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Wire shapes of `/api/providers/custom-endpoints` (hermes_cli/web_routers/config_env.py, issue #38). */
class CustomEndpointSerializationTest {
    private val json = OkHttpProvider.json

    @Test
    fun `list response decodes rows, the current slot and ignores the key preview`() {
        val body =
            """
            {
              "endpoints": [
                {"id": "local-127.0.0.1:8283", "name": "Local", "base_url": "http://127.0.0.1:8283/v1",
                 "model": "qwen", "models": ["qwen", "llama"], "api_mode": "chat_completions",
                 "context_length": 32768, "discover_models": true, "has_api_key": true,
                 "api_key_preview": "${'$'}{CUSTOM_LOCAL_API_KEY}", "is_current": true, "source": "providers"},
                {"id": "bare", "name": "Bare", "base_url": "https://x/v1", "model": "", "models": [],
                 "api_mode": "", "context_length": null, "discover_models": false, "has_api_key": false,
                 "api_key_preview": null, "is_current": false, "source": "custom_providers"}
              ],
              "current": {"provider": "local-127.0.0.1:8283", "model": "qwen", "base_url": "http://127.0.0.1:8283/v1"},
              "ok": true
            }
            """.trimIndent()

        val response = json.decodeFromString<CustomEndpointsResponse>(body)

        assertEquals(2, response.endpoints.size)
        val local = response.endpoints[0]
        assertEquals("local-127.0.0.1:8283", local.id)
        assertEquals(listOf("qwen", "llama"), local.models)
        assertEquals("32768", local.contextLength)
        assertTrue(local.hasApiKey)
        assertTrue(local.isCurrent)
        val bare = response.endpoints[1]
        assertNull(bare.contextLength)
        assertFalse(bare.discoverModels)
        assertFalse(bare.hasApiKey)
        assertEquals("qwen", response.current.model)
        assertEquals(true, response.ok)
    }

    @Test
    fun `a minimal row falls back to defaults and shows the id as name`() {
        val response = json.decodeFromString<CustomEndpointsResponse>("""{"endpoints":[{"id":"x"}]}""")
        val row = response.endpoints.single()
        assertEquals("x", row.displayName)
        assertTrue(row.discoverModels)
        assertEquals("", response.current.provider)
    }

    @Test
    fun `validation decodes ok, warning and unreachable answers`() {
        val ok =
            json.decodeFromString<CustomEndpointValidation>(
                """{"ok":true,"reachable":true,"message":"","models":["a","b"],
                    "model_details":[{"id":"a","canonical_model":"gpt","reasoning_effort":"high"},{"id":"b"}],
                    "transport_checked":"chat_completions","resolved_base_url":"http://h:1/v1"}""",
            )
        assertTrue(ok.ok)
        assertEquals(listOf("a", "b"), ok.models)
        assertEquals(CustomEndpointModelDetail("a", "gpt", "high"), ok.modelDetails[0])
        assertEquals("http://h:1/v1", ok.resolvedBaseUrl)

        val unreachable =
            json.decodeFromString<CustomEndpointValidation>(
                """{"ok":false,"reachable":false,"message":"Could not reach http://h:1/models.","models":[]}""",
            )
        assertFalse(unreachable.ok)
        assertFalse(unreachable.reachable)
        assertNull(unreachable.resolvedBaseUrl)
    }

    @Test
    fun `save request uses the server field names and omits unset optionals`() {
        val minimal = json.encodeToString(CustomEndpointRequest(name = "N", baseUrl = "http://h/v1", model = "m"))
        assertEquals("""{"name":"N","base_url":"http://h/v1","model":"m"}""", minimal)

        val full =
            json.encodeToString(
                CustomEndpointRequest(
                    name = "N",
                    baseUrl = "http://h/v1",
                    model = "m",
                    apiKey = "sk-1",
                    models = listOf("m"),
                    modelDetails = listOf(CustomEndpointModelDetail("m", canonicalModel = "c")),
                ),
            )
        assertEquals(
            """{"name":"N","base_url":"http://h/v1","model":"m","api_key":"sk-1","models":["m"],""" +
                """"model_details":[{"id":"m","canonical_model":"c"}]}""",
            full,
        )
    }

    @Test
    fun `a request never prints its key`() {
        val text =
            CustomEndpointRequest(
                name = "N",
                baseUrl = "http://h",
                model = "m",
                apiKey = "sk-very-secret",
            ).toString()
        assertFalse(text.contains("sk-very-secret"))
        assertTrue(text.contains("apiKey=***"))
    }
}
