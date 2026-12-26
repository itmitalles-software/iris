package io.wutz.apollo.ui.chat

import io.wutz.apollo.R
import io.wutz.apollo.data.config.ServerEndpoint
import io.wutz.apollo.data.local.AuthManager
import io.wutz.apollo.data.remote.CookieManager
import io.wutz.apollo.data.remote.PasswordLoginClient
import io.wutz.apollo.data.remote.SESSION_PROVIDER_COOKIE_NAME
import io.wutz.apollo.data.remote.WsTicketResult
import io.wutz.apollo.ui.authlogin.AuthProviderOption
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
    private val preferredProvider: () -> String? = {
        runCatching { CookieManager.cookieJar.getCookie(SESSION_PROVIDER_COOKIE_NAME)?.value }
            .getOrNull()
            ?.takeIf { it.isNotBlank() }
    },
) {
    /** Returns the server's password-capable login providers, or an empty list if unavailable. */
    suspend fun fetchPasswordProviders(): List<AuthProviderOption> {
        val target = runCatching { endpoint() }.getOrNull() ?: return emptyList()
        return client
            .fetchProviders(target)
            ?.let(::parseAuthProviders)
            ?.filter { it.supportsPassword }
            .orEmpty()
    }

    /** Signs in again and installs a fresh WebSocket ticket. Returns null on success, else the message to show. */
    suspend fun relogin(
        username: String,
        password: String,
        providerOverride: String? = null,
    ): UiText? {
        val beforeAuth = authSnapshot()
        val target =
            try {
                endpoint()
            } catch (e: IllegalArgumentException) {
                return UiText.res(R.string.connect_error_connection_failed, e.message ?: "")
            }
        val provider = resolvePasswordProvider(target, providerOverride)
        client.login(target, username, password, provider).failureText()?.let { return it }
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

    /**
     * Picks the password provider in priority order:
     * 1. Explicit [providerOverride] when non-blank.
     * 2. Remembered provider cookie ([preferredProvider]) when it is still a valid password provider,
     *    or when the server did not advertise a provider list.
     * 3. First password provider returned by the server.
     * 4. `"basic"` fallback.
     */
    private suspend fun resolvePasswordProvider(
        target: ServerEndpoint,
        providerOverride: String?,
    ): String {
        providerOverride?.takeIf { it.isNotBlank() }?.let { return it }
        val remembered = preferredProvider()?.takeIf { it.isNotBlank() }
        val passwordProviders =
            client
                .fetchProviders(target)
                ?.let(::parseAuthProviders)
                ?.filter { it.supportsPassword }
                .orEmpty()
        if (remembered != null &&
            (passwordProviders.isEmpty() || passwordProviders.any { it.name == remembered })
        ) {
            return remembered
        }
        return passwordProviders.firstOrNull()?.name ?: "basic"
    }
}
