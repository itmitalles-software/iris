package io.wutz.apollo.ui.chat

import io.wutz.apollo.data.model.MessageReaction
import io.wutz.apollo.data.model.SessionMessage
import io.wutz.apollo.notification.ReplyNotificationTarget
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Issue #1337: the REST mapper runs on plain inputs, with no Android, AuthManager, or tracker state. */
class ChatServerMessageMapperPurityTest {
    private fun assistant(
        id: Int,
        text: String,
    ) = SessionMessage(id = id, role = "assistant", content = JsonPrimitive(text))

    @Test
    fun mediaAttachmentsUseTheInjectedUrlBuilder() {
        val mapped =
            mapServerMessages(
                "s",
                listOf(assistant(1, "Chart MEDIA:/opt/hermes/chart.png")),
                0,
                true,
                emptyList(),
                mediaUrl = { path -> "gw://$path" },
            ).single()

        assertEquals("Chart", mapped.content.trim())
        assertEquals(listOf("gw:///opt/hermes/chart.png"), mapped.attachments?.map { it.uri })
    }

    @Test
    fun mediaWithoutAGatewayStripsTheTokenAndAddsNoAttachment() {
        val mapped =
            mapServerMessages("s", listOf(assistant(1, "Chart MEDIA:/opt/hermes/chart.png")), 0, true, emptyList())
                .single()

        assertEquals("Chart", mapped.content.trim())
        assertNull(mapped.attachments)
    }

    @Test
    fun activeReplyTargetIsAPlainInputScopedToItsSession() {
        val rows = listOf(assistant(100, "Done"), assistant(200, "Done"))
        val target = ReplyNotificationTarget("default", "s", "comp", 1L, serverMessageId = 100)

        val bound = mapServerMessages("s", rows, 0, true, emptyList(), activeReplyTarget = target)
        val otherSession =
            mapServerMessages("s", rows, 0, true, emptyList(), activeReplyTarget = target.copy(sessionId = "x"))

        assertEquals(listOf("comp", null), bound.map { it.completionId })
        assertEquals(listOf(null, null), otherSession.map { it.completionId })
    }

    @Test
    fun rowsWithoutTimestampsUseTheInjectedClock() {
        val mapped = mapServerMessages("s", listOf(assistant(1, "Hi")), 0, true, emptyList(), nowMs = 42L)

        assertEquals(42L, mapped.single().timestamp)
    }

    @Test
    fun persistedReactionsHydrateFromDisplayMetadata() {
        val row =
            SessionMessage(
                id = 5,
                role = "user",
                content = JsonPrimitive("hello"),
                display_metadata =
                    buildJsonObject {
                        put(
                            "reactions",
                            buildJsonArray {
                                add(
                                    buildJsonObject {
                                        put("emoji", "\uD83D\uDE02")
                                        put("author", "agent")
                                    },
                                )
                                add(buildJsonObject { put("author", "user") })
                            },
                        )
                    },
            )
        val mapped = mapServerMessages("s", listOf(row), 0, true, emptyList()).single()
        assertEquals(listOf(MessageReaction("\uD83D\uDE02", "agent")), mapped.reactions)
        assertEquals(
            emptyList<MessageReaction>(),
            mapServerMessages("s", listOf(assistant(6, "x")), 0, true, emptyList()).single().reactions,
        )
    }

    @Test
    fun toolRowsKeepTheNameOfTheirTool() {
        val row =
            io.wutz.apollo.data.remote.OkHttpProvider.json.decodeFromString<SessionMessage>(
                """{"id":7,"role":"tool","tool_call_id":"c1","tool_name":"terminal","content":"{\"output\":\"ok\"}"}""",
            )

        val mapped = mapServerMessages("s", listOf(row, row.copy(id = 8, tool_name = "")), 0, true, emptyList())

        assertEquals(listOf("terminal", null), mapped.map { it.toolName })
        assertEquals("c1", mapped.first().toolCallId)
    }
}
