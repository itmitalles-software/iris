package io.wutz.apollo.data.ws

import io.wutz.apollo.data.model.LEGACY_WALL_CLOCK_TOMBSTONE
import io.wutz.apollo.data.model.isGroupRoomDeleted
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull

/**
 * Editable copy of the group chat projection that Desktop and Iris share (`hermes-bots-groups` in the ui_meta of the
 * default profile). The gateway replaces the value as a whole, so this works on the raw JSON: an edit changes only
 * what it names, and other rooms, member objects and fields Iris does not know stay as they are.
 *
 * Rooms are keyed `id:<roomId>` or, without a room id, `name:<name>`. [writeRevision] is the revision the gateway
 * gives this write; rooms and tombstones are ordered by it, never by wall clock.
 */
class GroupChatSyncDocument(
    stored: JsonObject?,
    val writeRevision: Long,
    private val now: Long,
) {
    private val root = stored.orEmpty().toMutableMap()
    private val rooms: MutableMap<String, JsonElement>
    private val deleted: MutableMap<String, Long>

    init {
        val version = root.long("version") ?: 0L
        // Before v3 the keys were plain names, and v1 tombstones carried a wall-clock time instead of a revision.
        val prefix = if (version < ROOM_KEY_VERSION) "name:" else ""
        rooms = (root["rooms"] as? JsonObject).orEmpty().mapKeys { prefix + it.key }.toMutableMap()
        deleted =
            (root["deleted"] as? JsonObject)
                .orEmpty()
                .entries
                .associate { (key, at) ->
                    prefix + key to if (version < 2) 0L else (at as? JsonPrimitive)?.longOrNull ?: 0L
                }.toMutableMap()
        repairWallClockTombstones()
    }

    /** Whether another driver than [driverId] currently leads the discussion in this room. */
    fun isLedByOther(
        groupName: String,
        driverId: String,
    ): Boolean {
        val lease = lease(groupName) ?: return false
        val holder = lease.string("driverId") ?: return false
        return holder != driverId && (lease.long("expiresAt") ?: 0L) > now
    }

    /** Makes [driverId] lead the discussion until [expiresAt]. The caller checks [isLedByOther] first. */
    fun takeLease(
        groupName: String,
        driverId: String,
        epoch: String,
        expiresAt: Long,
    ) {
        editRoom(groupName) {
            put(
                "lease",
                JsonObject(
                    mapOf(
                        "driverId" to JsonPrimitive(driverId),
                        "epoch" to JsonPrimitive(epoch),
                        "expiresAt" to JsonPrimitive(expiresAt),
                    ),
                ),
            )
        }
    }

    /** Ends the lease of [driverId], limited to [epoch] when given. Returns false when it does not hold that lease. */
    fun releaseLease(
        groupName: String,
        driverId: String,
        epoch: String? = null,
    ): Boolean {
        val lease = lease(groupName) ?: return false
        if (lease.string("driverId") != driverId) return false
        if (epoch != null && lease.string("epoch") != epoch) return false
        return editRoom(groupName) { remove("lease") }
    }

    /** Adds the [entries] the stored log does not have yet. Returns false when the room does not exist. */
    fun appendLog(
        groupName: String,
        entries: List<JsonObject>,
    ): Boolean =
        editRoom(groupName) {
            val stored = (this["log"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
            val ids = stored.mapNotNull { it.string("id") }.toSet()
            val contents = stored.map { it.long("at") to it.string("text") }.toSet()
            val added =
                entries.filter { it.string("id") !in ids && (it.long("at") to it.string("text")) !in contents }
            val merged = (stored + added).sortedBy { it.long("at") ?: 0L }
            val kept = merged.takeLast(MAX_LOG_ENTRIES)
            put("log", JsonArray(kept))

            // `omitted` counts earlier messages the log no longer carries; some of them may just have come back.
            val firstStoredAt = stored.firstOrNull()?.long("at")
            val restored = added.count { firstStoredAt != null && (it.long("at") ?: 0L) < firstStoredAt }
            val omitted =
                ((long("omitted") ?: 0L) - restored).coerceAtLeast(0L) + (merged.size - kept.size)
            if (omitted > 0L) put("omitted", JsonPrimitive(omitted)) else remove("omitted")
        }

    fun setLimits(
        groupName: String,
        maxBotMessages: Int,
        maxContinuationPasses: Int,
        systemPrompt: String?,
    ) {
        editRoom(groupName) {
            put("maxBotMessages", JsonPrimitive(maxBotMessages))
            put("maxContinuationPasses", JsonPrimitive(maxContinuationPasses))
            if (systemPrompt == null) remove("systemPrompt") else put("systemPrompt", JsonPrimitive(systemPrompt))
        }
    }

    /** Creates the room unless it exists; an existing room keeps everything and only gains missing members. */
    fun ensureRoom(
        groupName: String,
        memberNames: List<String>,
        addMembers: Boolean = false,
    ) {
        if (findRoomKey(groupName) == null) {
            deleted.keys.removeAll { it.equals("name:$groupName", ignoreCase = true) }
            rooms["name:$groupName"] =
                JsonObject(
                    mapOf(
                        "name" to JsonPrimitive(groupName),
                        "log" to JsonArray(emptyList()),
                        "members" to JsonArray(memberNames.map(::memberNamed)),
                        "revision" to JsonPrimitive(writeRevision),
                        "createdAt" to JsonPrimitive(now),
                        "updatedAt" to JsonPrimitive(now),
                    ),
                )
            return
        }
        editRoom(groupName) {
            val members = (this["members"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
            if (members.isNotEmpty() && !addMembers) return@editRoom
            val missing =
                memberNames.filter { name -> members.none { it.string("name").equals(name, ignoreCase = true) } }
            if (missing.isEmpty()) return@editRoom
            put("members", JsonArray(members + missing.map(::memberNamed)))
            put("revision", JsonPrimitive(writeRevision))
        }
    }

    /**
     * Removes the group and leaves tombstones, so that no other device brings it back. Returns false when no device
     * has stored any group yet.
     */
    fun disband(groupName: String): Boolean {
        if (root.isEmpty()) return false
        val keys = rooms.keys.filter { matches(it, groupName) }
        if (keys.isEmpty()) {
            deleted["name:$groupName"] = maxOf(deleted["name:$groupName"] ?: 0L, writeRevision)
        }
        for (key in keys) {
            val room = rooms.remove(key) as? JsonObject
            val roomId = room?.string("roomId") ?: key.takeIf { it.startsWith("id:") }?.removePrefix("id:")
            // A name tombstone also hits a later group of the same name, so a room with an id never gets one.
            val tombstone = if (roomId != null) "id:$roomId" else key
            deleted[tombstone] = maxOf(deleted[tombstone] ?: 0L, room?.long("revision") ?: 0L, writeRevision)
        }
        return true
    }

    fun toJson(): JsonObject {
        root["version"] = JsonPrimitive(maxOf(root.long("version") ?: 0L, ROOM_KEY_VERSION))
        root["updatedAt"] = JsonPrimitive(now)
        root["rooms"] = JsonObject(rooms)
        root["deleted"] = JsonObject(deleted.mapValues { JsonPrimitive(it.value) })
        return JsonObject(root)
    }

    /**
     * Older Iris versions wrote the wall-clock time as tombstone revision. It outranks every real revision, so
     * Desktop would also delete later groups of that name.
     */
    private fun repairWallClockTombstones() {
        for (key in deleted.filterValues { it >= LEGACY_WALL_CLOCK_TOMBSTONE }.keys) {
            if (key.startsWith("id:")) continue
            val name = key.removePrefix("name:")
            if (rooms.keys.any { matches(it, name) }) deleted.remove(key) else deleted[key] = writeRevision
        }
    }

    private fun lease(groupName: String): JsonObject? =
        findRoomKey(groupName)?.let { rooms[it] as? JsonObject }?.get("lease") as? JsonObject

    private fun editRoom(
        groupName: String,
        edit: MutableMap<String, JsonElement>.() -> Unit,
    ): Boolean {
        val key = findRoomKey(groupName) ?: return false
        val room = (rooms[key] as JsonObject).toMutableMap()
        // Older Iris versions stored bare names; Desktop reads member objects.
        (room["members"] as? JsonArray)?.let { room["members"] = memberObjects(it) }
        room.edit()
        room["updatedAt"] = JsonPrimitive(now)
        rooms[key] = JsonObject(room)
        return true
    }

    private fun findRoomKey(groupName: String): String? =
        listOf(groupName, "name:$groupName", "id:$groupName").firstOrNull { it in rooms && isAlive(it) }
            ?: rooms.keys.firstOrNull { matches(it, groupName) && isAlive(it) }

    private fun matches(
        key: String,
        groupName: String,
    ): Boolean =
        key.equals(groupName, ignoreCase = true) ||
            key.equals("name:$groupName", ignoreCase = true) ||
            key.equals("id:$groupName", ignoreCase = true) ||
            (rooms[key] as? JsonObject)?.string("name").equals(groupName, ignoreCase = true)

    private fun isAlive(key: String): Boolean {
        val room = rooms[key] as? JsonObject ?: return false
        if (room.string("tombstone") == "true") return false
        return !isGroupRoomDeleted(
            key = key,
            roomId = room.string("roomId"),
            name = room.string("name"),
            revision = room.long("revision"),
            deleted = deleted,
        )
    }

    private fun memberObjects(members: JsonArray): JsonArray {
        val known = members.filterIsInstance<JsonObject>().mapNotNull { it.string("name")?.lowercase() }.toSet()
        return JsonArray(
            members.mapNotNull { member ->
                val name = (member as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull member
                memberNamed(name).takeIf { name.lowercase() !in known }
            },
        )
    }

    private fun memberNamed(name: String): JsonObject = JsonObject(mapOf("name" to JsonPrimitive(name)))

    private companion object {
        const val ROOM_KEY_VERSION = 3L
        const val MAX_LOG_ENTRIES = 32
    }
}

private fun Map<String, JsonElement>.string(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull

private fun Map<String, JsonElement>.long(key: String): Long? = (this[key] as? JsonPrimitive)?.longOrNull
