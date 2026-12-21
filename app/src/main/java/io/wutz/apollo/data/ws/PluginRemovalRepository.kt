package io.wutz.apollo.data.ws

import io.wutz.apollo.data.remote.OkHttpProvider
import io.wutz.apollo.data.ws.contract.HermesRpcCaller
import io.wutz.apollo.data.ws.contract.PluginsManageParams
import io.wutz.apollo.data.ws.contract.RpcMethods
import io.wutz.apollo.data.ws.contract.TypedRpcCaller
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.decodeFromJsonElement

@Serializable
data class PluginRemovalResult(
    val ok: Boolean,
    val name: String? = null,
    val error: String? = null,
)

/** Removes a user-installed plugin through the gateway's canonical plugin manager. */
class PluginRemovalRepository(
    private val caller: TypedRpcCaller = HermesRpcCaller,
) {
    suspend fun remove(name: String): PluginRemovalResult {
        val result = caller.call(RpcMethods.PLUGINS_MANAGE, PluginsManageParams(action = "remove", name = name))
        return OkHttpProvider.json.decodeFromJsonElement<PluginRemovalResult>(result)
    }
}
