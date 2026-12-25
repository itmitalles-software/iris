package io.wutz.apollo.ui.chat

import io.wutz.apollo.R
import io.wutz.apollo.data.config.ServerEndpoint
import io.wutz.apollo.data.local.AuthManager
import io.wutz.apollo.data.remote.PasswordLoginClient
import io.wutz.apollo.data.remote.WsTicketResult
import io.wutz.apollo.ui.authlogin.failureText
import io.wutz.apollo.ui.authlogin.parseAuthProviders
import io.wutz.apollo.ui.common.UiText
import io.wutz.apollo.ui.common.currentDataScopeOrNull
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The in-chat re-login after the connection reached AUTH_EXPIRED: the same password login and
 * ticket minting the login screen uses ([PasswordLoginClient]), with the same localized errors.
 */
internal class ChatReloginAuthenticator(
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val client: PasswordLoginClient = PasswordLoginClient(ioDispatcher = ioDispatcher),
    private val endpoint: () -> ServerEndpoint = AuthManager::endpointForBuild,
    private val authSnapshot: () -> Any? = {
        runCatching { currentDataScopeOrNull() to AuthManager.getToken() }.getOrNull()
    },
    private val authLock: Any = AuthManager,
) {
    /** Signs in again and installs a fresh WebSocket ticket. Returns null on success, else the message to show. */
    suspend fun relogin(
        username: String,
        password: String,
    ): UiText? {
        val beforeAuth = authSnapshot()
        val target =
            try {
                endpoint()
            } catch (e: IllegalArgumentException) {
                return UiText.res(R.string.connect_error_connection_failed, e.message ?: "")
            }
        client.login(target, username, password, passwordProvider(target)).failureText()?.let { return it }
        val ticket = client.mintTicket(target)
        if (ticket !is WsTicketResult.Success) return ticket.failureText()
        val installed =
            withContext(ioDispatcher) {
                synchronized(authLock) {
                    if (authSnapshot() != beforeAuth) {
                        false
                    } else {
                        AuthManager.setWsAuthParam("ticket")
                        AuthManager.setToken(ticket.ticket)
                        true
                    }
                }
            }
        return if (installed) null else UiText.res(R.string.chat_relogin_superseded)
    }

    /** The server's first provider that takes a password, like the login screen; "basic" when it lists none. */
    private suspend fun passwordProvider(target: ServerEndpoint): String =
        client
            .fetchProviders(target)
            ?.let(::parseAuthProviders)
            ?.firstOrNull { it.supportsPassword }
            ?.name ?: "basic"
}
