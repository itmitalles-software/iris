package io.wutz.apollo.data.ws

import kotlinx.serialization.json.JsonElement

/** Connection status for the WebSocket client. */
enum class ConnectionStatus {
    DISCONNECTED,
    CONNECTING,
    CONNECTED,
    RECONNECTING,
    NO_NETWORK,
    AUTH_EXPIRED,
}

/**
 * The app's single WebSocket connection to the Hermes Dashboard JSON-RPC 2.0 interface.
 * All behavior lives in [HermesWsConnection]; this object is the production instance.
 */
object HermesWsClient : HermesWsConnection() {
    /** [deliveryUnknown]: the request went out but was never answered, so the server may have executed it. */
    class HermesRpcException(
        message: String,
        val code: Int = 0,
        val data: JsonElement? = null,
        val deliveryUnknown: Boolean = false,
    ) : Exception(message)

    const val REQUEST_TIMEOUT_MS: Long = 120_000L
}
