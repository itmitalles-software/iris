package io.wutz.apollo.data.ws

import io.wutz.apollo.data.model.ModelOptionsResponse
import io.wutz.apollo.data.remote.ApiClient
import io.wutz.apollo.data.remote.NetworkResult
import io.wutz.apollo.data.remote.OkHttpProvider
import io.wutz.apollo.data.remote.safeApiCall
import io.wutz.apollo.data.ws.contract.ModelOptionsParams
import io.wutz.apollo.data.ws.contract.RpcMethods
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.decodeFromJsonElement

/** Issue #1164: profile-configured inventory; never pass a live chat session override. */
class ModelOptionsRepository(
    private val wsClient: HermesWsConnection = HermesWsClient,
    private val connected: () -> Boolean = {
        wsClient.connectionStatus.value == ConnectionStatus.CONNECTED
    },
    private val request: suspend (ModelOptionsParams) -> JsonElement = { params ->
        wsClient.call(RpcMethods.MODEL_OPTIONS, params)
    },
    private val rest: suspend (Boolean) -> NetworkResult<ModelOptionsResponse> = { refresh ->
        safeApiCall { ApiClient.hermesApi.getModelOptions(refresh = refresh, includeUnconfigured = false) }
    },
) {
    suspend fun load(refresh: Boolean = false): NetworkResult<ModelOptionsResponse> {
        currentCoroutineContext().ensureActive()
        if (connected()) {
            try {
                val json = request(ModelOptionsParams(refresh = refresh, includeUnconfigured = false))
                return NetworkResult.Success(OkHttpProvider.json.decodeFromJsonElement<ModelOptionsResponse>(json))
            } catch (e: CancellationException) {
                // A disconnected socket may cancel the independent RPC deferred. Only fall back
                // if the screen's own coroutine is still active; never swallow caller cancellation.
                currentCoroutineContext().ensureActive()
            } catch (_: Exception) {
                // Older gateways and malformed payloads keep the existing HTTP behavior.
            }
        }
        currentCoroutineContext().ensureActive()
        return rest(refresh)
    }
}
