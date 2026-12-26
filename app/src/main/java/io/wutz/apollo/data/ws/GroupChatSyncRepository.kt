package io.wutz.apollo.data.ws

import io.wutz.apollo.data.ws.contract.HermesRpcCaller
import io.wutz.apollo.data.ws.contract.ProfilesConfigureParams
import io.wutz.apollo.data.ws.contract.ProfilesListParams
import io.wutz.apollo.data.ws.contract.RpcMethods
import io.wutz.apollo.data.ws.contract.TypedRpcCaller
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

/**
 * Edits the shared group chat projection. Every edit starts from a fresh `profiles.list`, because the REST profile
 * list has no ui_meta and a cached copy would undo what Desktop or another phone wrote since.
 */
class GroupChatSyncRepository(
    private val caller: TypedRpcCaller = HermesRpcCaller,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    /**
     * Applies [change] and stores the result; [change] returns false when there is nothing to store. It runs again on
     * the new state when another client wrote in between. Returns false when the server did not take the write;
     * connection and server errors are thrown.
     */
    suspend fun edit(change: GroupChatSyncDocument.() -> Boolean): Boolean {
        repeat(MAX_ATTEMPTS) {
            val profile = defaultProfile() ?: return false
            // Servers without revisions do not send the field; they only support plain writes.
            val revisions = profile["ui_meta_revisions"] as? JsonObject
            val revision = (revisions?.get(META_KEY) as? JsonPrimitive)?.intOrNull ?: 0
            val stored = (profile["ui_meta"] as? JsonObject)?.get(META_KEY) as? JsonObject
            val document = GroupChatSyncDocument(stored, writeRevision = revision + 1L, now = clock())
            if (!document.change()) return true

            val result =
                caller.call(
                    RpcMethods.PROFILES_CONFIGURE,
                    ProfilesConfigureParams(
                        name = profile.name(),
                        uiMeta = JsonObject(mapOf(META_KEY to document.toJson())),
                        uiMetaExpectedRevisions = revisions?.let { mapOf(META_KEY to revision) },
                    ),
                )
            val applied = (result as? JsonObject)?.get("applied") as? JsonObject
            if ((applied?.get("ui_meta") as? JsonPrimitive)?.booleanOrNull != false) return true
            if ("ui_meta_conflicts" !in applied) return false
        }
        return false
    }

    private suspend fun defaultProfile(): JsonObject? {
        val result: JsonElement = caller.call(RpcMethods.PROFILES_LIST, ProfilesListParams)
        val profiles = ((result as? JsonObject)?.get("profiles") as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
        return profiles.find { (it["is_default"] as? JsonPrimitive)?.booleanOrNull == true || it.name() == "default" }
    }

    private fun JsonObject.name(): String? = (this["name"] as? JsonPrimitive)?.contentOrNull

    private companion object {
        const val META_KEY = "hermes-bots-groups"
        const val MAX_ATTEMPTS = 4
    }
}
