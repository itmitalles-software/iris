package io.wutz.apollo.ui.chat

import io.mockk.every
import io.mockk.mockkObject
import io.mockk.unmockkObject
import io.mockk.verify
import io.wutz.apollo.R
import io.wutz.apollo.data.config.CleartextPolicy
import io.wutz.apollo.data.config.ServerEndpoint
import io.wutz.apollo.data.local.AuthManager
import io.wutz.apollo.data.remote.PasswordLoginClient
import io.wutz.apollo.data.remote.PasswordLoginResult
import io.wutz.apollo.data.remote.WsTicketResult
import io.wutz.apollo.ui.authlogin.failureText
import io.wutz.apollo.ui.common.UiText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.io.IOException

class ChatReloginAuthenticatorTest {
    private lateinit var server: MockWebServer
    private lateinit var authenticator: ChatReloginAuthenticator

    @BeforeEach
    fun setUp() {
        server = MockWebServer()
        server.start()
        mockkObject(AuthManager)
        every { AuthManager.setWsAuthParam(any()) } returns Unit
        every { AuthManager.setToken(any()) } returns Unit
        val endpoint = ServerEndpoint.parse(server.url("/").toString(), CleartextPolicy.ALLOW_WITH_WARNING)
        authenticator =
            ChatReloginAuthenticator(
                ioDispatcher = Dispatchers.IO,
                client = PasswordLoginClient(clientProvider = { OkHttpClient() }, ioDispatcher = Dispatchers.IO),
                endpoint = { endpoint },
            )
    }

    @AfterEach
    fun tearDown() {
        server.shutdown()
        unmockkObject(AuthManager)
    }

    @Test
    fun `successful relogin installs the fresh ticket`() =
        runTest {
            server.enqueue(MockResponse().setResponseCode(404))
            server.enqueue(MockResponse().setResponseCode(200))
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"ticket":"fresh"}"""))

            assertNull(authenticator.relogin("alice", "s3cret"))

            verify { AuthManager.setWsAuthParam("ticket") }
            verify { AuthManager.setToken("fresh") }
            assertEquals("/api/auth/providers", server.takeRequest().path)
            assertTrue(
                server
                    .takeRequest()
                    .body
                    .readUtf8()
                    .contains(""""provider":"basic""""),
            )
        }

    @Test
    fun `relogin uses the password provider the server advertises`() =
        runTest {
            server.enqueue(
                MockResponse().setBody(
                    """{"providers":[{"name":"oidc","supports_password":false},""" +
                        """{"name":"ldap","supports_password":true}]}""",
                ),
            )
            server.enqueue(MockResponse().setResponseCode(200))
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"ticket":"fresh"}"""))

            assertNull(authenticator.relogin("alice", "s3cret"))

            server.takeRequest()
            val login = server.takeRequest()
            assertEquals("/auth/password-login", login.path)
            assertTrue(login.body.readUtf8().contains(""""provider":"ldap""""))
        }

    @Test
    fun `wrong password shows the localized credentials error and keeps the old token`() =
        runTest {
            server.enqueue(MockResponse().setResponseCode(404))
            server.enqueue(MockResponse().setResponseCode(401))

            assertEquals(UiText.res(R.string.auth_error_invalid_credentials), authenticator.relogin("alice", "x"))

            verify(exactly = 0) { AuthManager.setToken(any()) }
            assertEquals(2, server.requestCount)
        }

    @Test
    fun `ticket failure after a good login is reported`() =
        runTest {
            server.enqueue(MockResponse().setResponseCode(404))
            server.enqueue(MockResponse().setResponseCode(200))
            server.enqueue(MockResponse().setResponseCode(500))

            assertEquals(UiText.res(R.string.auth_error_ws_ticket_http, 500), authenticator.relogin("alice", "s3cret"))

            verify(exactly = 0) { AuthManager.setToken(any()) }
        }

    @Test
    fun `invalid server address is a connection error, not a crash`() =
        runTest {
            val broken =
                ChatReloginAuthenticator(
                    ioDispatcher = Dispatchers.IO,
                    endpoint = { throw IllegalArgumentException("Malformed base URL") },
                )

            assertEquals(
                UiText.res(R.string.connect_error_connection_failed, "Malformed base URL"),
                broken.relogin("alice", "s3cret"),
            )
        }

    @Test
    fun `failure texts map every result to a localized message`() {
        assertNull(PasswordLoginResult.Success.failureText())
        assertEquals(
            UiText.res(R.string.auth_error_invalid_credentials),
            PasswordLoginResult.HttpError(401).failureText(),
        )
        assertEquals(UiText.res(R.string.connect_error_403), PasswordLoginResult.HttpError(403).failureText())
        assertEquals(
            UiText.res(R.string.connect_error_http_code, 502),
            PasswordLoginResult.HttpError(502).failureText(),
        )
        assertEquals(
            UiText.res(R.string.connect_error_connection_failed, "refused"),
            PasswordLoginResult.ConnectionFailed(IOException("refused")).failureText(),
        )
        assertNull(WsTicketResult.Success("t").failureText())
        assertEquals(UiText.res(R.string.auth_error_ws_ticket_http, 401), WsTicketResult.HttpError(401).failureText())
        assertEquals(UiText.res(R.string.auth_login_msg_ws_ticket_failed), WsTicketResult.InvalidTicket.failureText())
        assertEquals(
            UiText.res(R.string.connect_error_connection_failed, ""),
            WsTicketResult.ConnectionFailed(IOException()).failureText(),
        )
    }

    @Test
    fun `late ticket is ignored when server or session changed mid-flight`() =
        runTest {
            var snapshot: Any? = "scope-a:token-1"
            val endpoint = ServerEndpoint.parse(server.url("/").toString(), CleartextPolicy.ALLOW_WITH_WARNING)
            val changing =
                ChatReloginAuthenticator(
                    ioDispatcher = Dispatchers.IO,
                    client = PasswordLoginClient(clientProvider = { OkHttpClient() }, ioDispatcher = Dispatchers.IO),
                    endpoint = { endpoint },
                    authSnapshot = {
                        val current = snapshot
                        snapshot = "scope-b:token-2"
                        current
                    },
                )
            server.enqueue(MockResponse().setResponseCode(404))
            server.enqueue(MockResponse().setResponseCode(200))
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"ticket":"stale"}"""))

            assertEquals(UiText.res(R.string.chat_relogin_superseded), changing.relogin("alice", "s3cret"))

            verify(exactly = 0) { AuthManager.setWsAuthParam(any()) }
            verify(exactly = 0) { AuthManager.setToken(any()) }
        }

    @Test
    fun `unchanged non-null auth snapshot installs the fresh ticket`() =
        runTest {
            val endpoint = ServerEndpoint.parse(server.url("/").toString(), CleartextPolicy.ALLOW_WITH_WARNING)
            val stable =
                ChatReloginAuthenticator(
                    ioDispatcher = Dispatchers.IO,
                    client = PasswordLoginClient(clientProvider = { OkHttpClient() }, ioDispatcher = Dispatchers.IO),
                    endpoint = { endpoint },
                    authSnapshot = { "scope-a:token-1" },
                )
            server.enqueue(MockResponse().setResponseCode(404))
            server.enqueue(MockResponse().setResponseCode(200))
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"ticket":"fresh"}"""))

            assertNull(stable.relogin("alice", "s3cret"))

            verify(exactly = 1) { AuthManager.setWsAuthParam("ticket") }
            verify(exactly = 1) { AuthManager.setToken("fresh") }
        }

    @Test
    fun `provider override takes priority over remembered and server-advertised providers`() =
        runTest {
            val endpoint = ServerEndpoint.parse(server.url("/").toString(), CleartextPolicy.ALLOW_WITH_WARNING)
            val custom =
                ChatReloginAuthenticator(
                    ioDispatcher = Dispatchers.IO,
                    client = PasswordLoginClient(clientProvider = { OkHttpClient() }, ioDispatcher = Dispatchers.IO),
                    endpoint = { endpoint },
                    preferredProvider = { "ldap" },
                )
            server.enqueue(MockResponse().setResponseCode(200))
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"ticket":"fresh"}"""))

            assertNull(custom.relogin("alice", "s3cret", providerOverride = "basic"))

            val login = server.takeRequest()
            assertEquals("/auth/password-login", login.path)
            assertTrue(login.body.readUtf8().contains(""""provider":"basic""""))
        }

    @Test
    fun `remembered provider is used when still advertised, otherwise falls back to first password provider`() =
        runTest {
            val endpoint = ServerEndpoint.parse(server.url("/").toString(), CleartextPolicy.ALLOW_WITH_WARNING)
            var remembered: String? = "basic"
            val custom =
                ChatReloginAuthenticator(
                    ioDispatcher = Dispatchers.IO,
                    client = PasswordLoginClient(clientProvider = { OkHttpClient() }, ioDispatcher = Dispatchers.IO),
                    endpoint = { endpoint },
                    preferredProvider = { remembered },
                )
            val providersBody =
                """{"providers":[{"name":"ldap","supports_password":true},""" +
                    """{"name":"oidc","supports_password":false},""" +
                    """{"name":"basic","supports_password":true}]}"""
            server.enqueue(MockResponse().setBody(providersBody))
            server.enqueue(MockResponse().setResponseCode(200))
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"ticket":"fresh"}"""))

            assertNull(custom.relogin("alice", "s3cret"))
            server.takeRequest()
            assertTrue(
                server
                    .takeRequest()
                    .body
                    .readUtf8()
                    .contains(""""provider":"basic""""),
            )
            server.takeRequest()

            remembered = "removed"
            server.enqueue(MockResponse().setBody(providersBody))
            server.enqueue(MockResponse().setResponseCode(200))
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"ticket":"fresh"}"""))

            assertNull(custom.relogin("alice", "s3cret"))
            server.takeRequest()
            assertTrue(
                server
                    .takeRequest()
                    .body
                    .readUtf8()
                    .contains(""""provider":"ldap""""),
            )
        }

    @Test
    fun `fetchPasswordProviders keeps only password-capable providers`() =
        runTest {
            server.enqueue(
                MockResponse().setBody(
                    """{"providers":[{"name":"ldap","supports_password":true},""" +
                        """{"name":"oidc","supports_password":false},""" +
                        """{"name":"basic","supports_password":true}]}""",
                ),
            )

            assertEquals(listOf("ldap", "basic"), authenticator.fetchPasswordProviders().map { it.name })
        }

    @Test
    fun `remembered provider is kept when server returns no provider list`() =
        runTest {
            val endpoint = ServerEndpoint.parse(server.url("/").toString(), CleartextPolicy.ALLOW_WITH_WARNING)
            val custom =
                ChatReloginAuthenticator(
                    ioDispatcher = Dispatchers.IO,
                    client = PasswordLoginClient(clientProvider = { OkHttpClient() }, ioDispatcher = Dispatchers.IO),
                    endpoint = { endpoint },
                    preferredProvider = { "corp" },
                )
            server.enqueue(MockResponse().setResponseCode(404))
            server.enqueue(MockResponse().setResponseCode(200))
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"ticket":"fresh"}"""))

            assertNull(custom.relogin("alice", "s3cret"))
            server.takeRequest()
            assertTrue(
                server
                    .takeRequest()
                    .body
                    .readUtf8()
                    .contains(""""provider":"corp""""),
            )
        }
}
