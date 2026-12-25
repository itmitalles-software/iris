package io.wutz.apollo.data.ws

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GroupChatSyncDocumentTest {
    private val now = 1_790_000_000_000L

    /** Shape written by Desktop (`groupChatSyncSnapshot` in hermes-bots/group-chat.ts), plus an unknown field. */
    private val desktopSnapshot =
        parse(
            """
            {"version":3,"updatedAt":5,"futureField":{"a":1},
             "rooms":{
               "id:r1":{"name":"Dev Team","roomId":"r1","holdDetection":false,"revision":4,"omitted":7,"image":"img",
                 "members":[{"name":"scout","handle":"sc","connectionId":"c1","connectionKind":"remote",
                   "connectionLabel":"Lab","sourceScoped":true}],
                 "log":[{"id":"m1","from":{"kind":"user","name":"You","source":"desk"},"text":"hi","at":100,
                   "truncated":true}]},
               "name:Other":{"name":"Other","revision":2,"members":[{"name":"coder","handle":"co"}],"log":[],"x":"y"}
             },
             "deleted":{"id:gone":3}}
            """,
        )

    private fun parse(text: String): JsonObject = Json.parseToJsonElement(text.trimIndent()).jsonObject

    private fun document(
        stored: JsonObject? = desktopSnapshot,
        writeRevision: Long = 9L,
    ) = GroupChatSyncDocument(stored, writeRevision, now)

    private fun JsonObject.room(key: String): JsonObject? = getValue("rooms").jsonObject[key]?.jsonObject

    private fun JsonObject.tombstones(): Map<String, Long> =
        getValue("deleted").jsonObject.mapValues { it.value.jsonPrimitive.long }

    private fun entry(
        id: String,
        at: Long,
        text: String = id,
    ) = buildJsonObject {
        put("id", id)
        put("text", text)
        put("at", at)
    }

    @Test
    fun `a message write keeps members, unknown fields and other rooms`() {
        val result = document().apply { assertTrue(appendLog("Dev Team", listOf(entry("m2", 200)))) }.toJson()

        val before = desktopSnapshot.room("id:r1")!!
        val after = result.room("id:r1")!!
        for (key in before.keys - "log") assertEquals(key, before[key], after[key])
        assertEquals(before["log"]!!.jsonArray.first(), after["log"]!!.jsonArray.first())
        assertEquals(listOf("m1", "m2"), after.logIds())
        assertEquals(desktopSnapshot.room("name:Other"), result.room("name:Other"))
        assertEquals(desktopSnapshot["futureField"], result["futureField"])
        assertEquals(mapOf("id:gone" to 3L), result.tombstones())
    }

    @Test
    fun `bare member names of older versions become objects again`() {
        val stored =
            parse(
                """{"version":3,"rooms":{"name:T":{"name":"T","log":[],"members":["scout",{"name":"coder"},"coder"]}}}""",
            )

        val result = document(stored).apply { appendLog("T", emptyList()) }.toJson()

        assertEquals(parse("""{"m":[{"name":"scout"},{"name":"coder"}]}""")["m"], result.room("name:T")!!["members"])
    }

    @Test
    fun `the log is a union, stays bounded and counts what it drops`() {
        val document = document()
        val known = entry("m1", 100, "local copy")
        document.appendLog("Dev Team", listOf(known) + (1..40).map { entry("n$it", 100L + it) })

        val room = document.toJson().room("id:r1")!!
        assertEquals(32, room.logIds().size)
        assertEquals("n40", room.logIds().last())
        assertEquals(JsonPrimitive(7 + 9), room["omitted"])
    }

    @Test
    fun `a message write never recreates a room`() {
        assertFalse(document().appendLog("Unknown", listOf(entry("m", 1))))
        val deletedElsewhere =
            parse("""{"version":3,"rooms":{"id:r1":{"name":"T","roomId":"r1","log":[]}},"deleted":{"id:r1":2}}""")
        assertFalse(document(deletedElsewhere).appendLog("T", listOf(entry("m", 1))))
    }

    @Test
    fun `limits change nothing else`() {
        val result = document().apply { setLimits("dev team", 12, 3, "Be brief") }.toJson().room("id:r1")!!

        assertEquals(JsonPrimitive(12), result["maxBotMessages"])
        assertEquals(JsonPrimitive(3), result["maxContinuationPasses"])
        assertEquals(JsonPrimitive("Be brief"), result["systemPrompt"])
        assertEquals(desktopSnapshot.room("id:r1")!!["members"], result["members"])
        assertEquals(JsonPrimitive(4), result["revision"])
    }

    @Test
    fun `a new room carries the write revision, a log and member objects`() {
        val result = document(stored = null, writeRevision = 1L).apply { ensureRoom("New", listOf("scout")) }.toJson()

        val room = result.room("name:New")!!
        assertEquals(JsonPrimitive(1L), room["revision"])
        assertEquals(JsonArray(emptyList()), room["log"])
        assertEquals(parse("""{"m":[{"name":"scout"}]}""")["m"], room["members"])
        assertEquals(JsonPrimitive(3L), result["version"])
    }

    @Test
    fun `creating a group that exists keeps its history and adds members`() {
        val result = document().apply { ensureRoom("Dev Team", listOf("Scout", "coder"), addMembers = true) }.toJson()

        val room = result.room("id:r1")!!
        assertEquals(listOf("m1"), room.logIds())
        assertEquals(
            desktopSnapshot.room("id:r1")!!["members"]!!.jsonArray.first(),
            room["members"]!!.jsonArray.first(),
        )
        assertEquals(2, room["members"]!!.jsonArray.size)
        assertNull(result.room("name:Dev Team"))
    }

    @Test
    fun `disbanding a room with an id leaves only an id tombstone at the write revision`() {
        val result = document().apply { disband("Dev Team") }.toJson()

        assertNull(result.room("id:r1"))
        assertEquals(mapOf("id:gone" to 3L, "id:r1" to 9L), result.tombstones())
    }

    @Test
    fun `disbanding a room without an id uses a revision, so the name can be used again`() {
        val disbanded = document().apply { disband("Other") }.toJson()
        assertEquals(9L, disbanded.tombstones()["name:Other"])

        val recreated = document(disbanded, writeRevision = 10L).apply { ensureRoom("Other", listOf("coder")) }.toJson()
        assertEquals(JsonPrimitive(10L), recreated.room("name:Other")!!["revision"])
        assertNull(recreated.tombstones()["name:Other"])
    }

    @Test
    fun `disbanding without any stored group writes nothing`() {
        assertFalse(document(stored = null).disband("Dev Team"))
    }

    @Test
    fun `wall-clock tombstones of older versions are repaired`() {
        val stored =
            parse(
                """
                {"version":3,"rooms":{"id:r2":{"name":"Back","roomId":"r2","revision":3,"log":[]}},
                 "deleted":{"name:Old":1780000000000,"name:Back":1780000000000}}
                """,
            )

        assertEquals(mapOf("name:Old" to 9L), document(stored).toJson().tombstones())
    }

    @Test
    fun `projections before version 3 are lifted to room keys`() {
        val v1 = parse("""{"version":1,"rooms":{"T":{"log":[]}},"deleted":{"Old":1700000000000}}""")
        val v2 = parse("""{"version":2,"rooms":{},"deleted":{"Old":4}}""")

        val lifted = document(v1).toJson()
        assertEquals(setOf("name:T"), lifted.getValue("rooms").jsonObject.keys)
        assertEquals(mapOf("name:Old" to 0L), lifted.tombstones())
        assertEquals(mapOf("name:Old" to 4L), document(v2).toJson().tombstones())
    }

    @Test
    fun `leases are respected while they last and released only by their holder`() {
        val document = document()
        assertFalse(document.isLedByOther("Dev Team", "me"))
        document.takeLease("Dev Team", "other", "e1", now + 1)
        assertTrue(document.isLedByOther("Dev Team", "me"))
        assertFalse(document.releaseLease("Dev Team", "me"))
        assertFalse(document.releaseLease("Dev Team", "other", "e2"))
        assertTrue(document.releaseLease("Dev Team", "other", "e1"))
        document.takeLease("Dev Team", "other", "e1", now)
        assertFalse(document.isLedByOther("Dev Team", "me"))
    }

    private fun JsonObject.logIds(): List<String> =
        getValue("log").jsonArray.map {
            it.jsonObject
                .getValue("id")
                .jsonPrimitive.content
        }
}
