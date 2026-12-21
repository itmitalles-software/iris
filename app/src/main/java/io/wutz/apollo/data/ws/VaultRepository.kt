package io.wutz.apollo.data.ws

import io.wutz.apollo.data.model.VaultItem
import io.wutz.apollo.data.model.VaultListResponse
import io.wutz.apollo.data.model.VaultLockResponse
import io.wutz.apollo.data.model.VaultSource
import io.wutz.apollo.data.model.VaultSourceSetResponse
import io.wutz.apollo.data.model.VaultSourcesResponse
import io.wutz.apollo.data.model.VaultUnlockResponse
import io.wutz.apollo.data.remote.OkHttpProvider
import io.wutz.apollo.data.ws.contract.EmptyParams
import io.wutz.apollo.data.ws.contract.RpcMethods
import io.wutz.apollo.data.ws.contract.VaultLockParams
import io.wutz.apollo.data.ws.contract.VaultSourceSetParams
import io.wutz.apollo.data.ws.contract.VaultUnlockParams

/**
 * Repository for Credential Vault RPC operations over WebSocket (issue #1090).
 */
object VaultRepository {
    private val json get() = OkHttpProvider.json

    private inline fun <reified T> decode(result: Any?): T? = decodeRpcResult(result, json)

    suspend fun getSources(): List<VaultSource> {
        val result = HermesWsClient.call(RpcMethods.VAULT_SOURCES, EmptyParams)
        return decode<VaultSourcesResponse>(result)?.sources ?: emptyList()
    }

    suspend fun setSourceEnabled(
        name: String,
        enabled: Boolean,
    ): Boolean {
        val result =
            HermesWsClient.call(
                RpcMethods.VAULT_SOURCE_SET,
                VaultSourceSetParams(name = name, enabled = enabled),
            )
        return decode<VaultSourceSetResponse>(result)?.enabled == enabled
    }

    suspend fun unlockSource(
        name: String,
        password: String,
    ): Boolean {
        val result =
            HermesWsClient.call(
                RpcMethods.VAULT_UNLOCK,
                VaultUnlockParams(name = name, password = password),
            )
        return decode<VaultUnlockResponse>(result)?.unlocked == true
    }

    suspend fun lockSource(name: String? = null): Boolean {
        val params = VaultLockParams(name = name)
        val result = HermesWsClient.call(RpcMethods.VAULT_LOCK, params)
        return decode<VaultLockResponse>(result)?.locked == true
    }

    suspend fun listItems(): List<VaultItem> {
        val result = HermesWsClient.call(RpcMethods.VAULT_LIST, EmptyParams)
        return decode<VaultListResponse>(result)?.items ?: emptyList()
    }
}
