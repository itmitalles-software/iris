package io.wutz.apollo.ui.profiles.components

import androidx.compose.runtime.saveable.SaverScope
import io.wutz.apollo.data.model.McpServerConfigInput
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/** Server contract: `ProfileCreate` in hermes_cli/web_models.py (`keep_skills: list[str]`, `no_skills: bool`). */
class ProfileBuilderRequestTest {
    private fun body(selectedSkills: Set<String>?) =
        Json
            .encodeToJsonElement(
                buildCreateProfileRequest(
                    name = "scout",
                    description = "",
                    provider = "",
                    model = "",
                    selectedSkills = selectedSkills,
                    hubSkills = emptyList(),
                    mcpServers = emptyList(),
                ),
            ).jsonObject

    @Test
    fun `selected skills are sent as a list`() {
        val body = body(setOf("pdf", "git"))

        assertEquals("""["git","pdf"]""", body["keep_skills"].toString())
        assertFalse("no_skills" in body)
    }

    @Test
    fun `selecting no skill opts out instead of sending an empty list`() {
        val body = body(emptySet())

        assertFalse("keep_skills" in body)
        assertEquals("true", body["no_skills"].toString())
    }

    @Test
    fun `default skills send neither field`() {
        assertEquals(setOf("name"), body(null).keys)
    }

    @Test
    fun `mcp servers survive saving and restoring`() {
        val servers =
            listOf(
                McpServerConfigInput(name = "docs", transport = "sse", url = "http://localhost:8000/sse"),
                McpServerConfigInput(name = "db", transport = "stdio", command = "npx", args = listOf("-y", "pg")),
            )

        val saved = with(McpServersSaver) { SaverScope { true }.save(servers) }

        assertEquals(servers, McpServersSaver.restore(saved!!))
    }

    @Test
    fun `chosen hub skills survive saving with id and name`() {
        val skills = mapOf("a/tool" to "tool", "b/tool" to "tool")

        val saved = with(HubSkillsSaver) { SaverScope { true }.save(skills) }

        assertEquals(skills, HubSkillsSaver.restore(saved!!))
    }
}
