package io.wutz.apollo.data.ws

import io.wutz.apollo.data.local.AuthManager
import io.wutz.apollo.data.remote.CookieManager
import io.wutz.apollo.data.remote.DashboardSessionTokenRefresher
import io.wutz.apollo.data.remote.PasswordLoginClient
import io.wutz.apollo.data.remote.WsTicketResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Where a [HermesWsConnection] gets its endpoint and credentials from.
 *
 * Production uses [AuthManagerWsAuthSource]; tests and the live check pass their own so an
 * isolated connection does not depend on the global [AuthManager] state.
 */
internal interface WsAuthSource {
    /** WebSocket URL carrying the current token or ticket. */
    fun wsUrl(): String

    fun isAutoReconnect(): Boolean

    /** True when the server hands out short-lived WS tickets; throws [IllegalStateException] while not ready yet. */
    fun isTicketGated(): Boolean

    fun getToken(): String?

    fun setToken(token: String)

    /** Re-reads the loopback dashboard session token (regenerated on every server restart); null on failure. */
    suspend fun refreshDashboardToken(): String?

    /** Mints a WS ticket on a gated server. May throw; the caller treats an exception as transient. */
    suspend fun mintTicket(): WsTicketResult
}

/** The production [WsAuthSource]: the selected server in [AuthManager]. */
internal class AuthManagerWsAuthSource : WsAuthSource {
    private val passwordLoginClient = PasswordLoginClient()

    override fun wsUrl(): String = AuthManager.wsUrl()

    override fun isAutoReconnect(): Boolean = AuthManager.isAutoReconnect()

    override fun isTicketGated(): Boolean = AuthManager.serverStore.getLatestState().wsAuthParam == "ticket"

    override fun getToken(): String? = AuthManager.getToken()

    override fun setToken(token: String) = AuthManager.setToken(token)

    override suspend fun refreshDashboardToken(): String? = DashboardSessionTokenRefresher.refreshAsync()

    override suspend fun mintTicket(): WsTicketResult {
        val endpoint = AuthManager.endpointForBuild()
        if (CookieManager.isInitialized()) {
            withContext(Dispatchers.IO) {
                CookieManager.useStore(CookieManager.cookieJar.currentServer())
            }
        }
        return passwordLoginClient.mintTicket(endpoint)
    }
}
