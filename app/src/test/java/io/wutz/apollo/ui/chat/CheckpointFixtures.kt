package io.wutz.apollo.ui.chat

import io.wutz.apollo.data.remote.OkHttpProvider
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** Responses recorded from an isolated Hermes v0.21.6 (see `rollback-live-v0.21.6.json`). */
internal object CheckpointFixtures {
    private val root: JsonObject by lazy {
        val path = "/checkpoints/rollback-live-v0.21.6.json"
        val stream = requireNotNull(javaClass.getResourceAsStream(path)) { "$path missing from test resources" }
        Json.parseToJsonElement(stream.bufferedReader().use { it.readText() }).jsonObject
    }

    fun obj(key: String): JsonObject = root[key]!!.jsonObject

    fun stat(key: String): String = obj(key)["stat"]!!.jsonPrimitive.content

    fun diff(key: String): String = obj(key)["diff"]!!.jsonPrimitive.content

    inline fun <reified T> decode(key: String): T = OkHttpProvider.json.decodeFromJsonElement(obj(key))
}
