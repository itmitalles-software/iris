package io.wutz.apollo.data.ws

import io.mockk.every
import io.mockk.mockkObject
import io.mockk.unmockkAll
import io.wutz.apollo.data.local.AuthManager
import io.wutz.apollo.data.model.AccountConnectorResult
import io.wutz.apollo.data.model.ConnectorError
import io.wutz.apollo.data.remote.OkHttpProvider
import io.wutz.apollo.data.ws.contract.ConnectorsAccountsRenameParams
import io.wutz.apollo.data.ws.contract.RpcMethods
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Hermes v0.22.0: `connectors.accounts.rename` and `alias` on `connectors.connect` (issue #41). */
class AccountConnectorAliasRepositoryTest {
    @Before fun setup() {
        mockkObject(AuthManager)
        every { AuthManager.activeProfileId } returns MutableStateFlow("work")
        every { AuthManager.currentDataScope() } returns null
    }

    @After fun teardown() = unmockkAll()

    private fun row(
        alias: String? = "work",
        extra: Map<String, Any?> = emptyMap(),
    ) = mapOf(
        "connection_id" to "conn-1",
        "connector" to "drive",
        "label" to "me@example.com",
        "status" to "active",
        "alias" to alias,
        "active" to true,
        "created_at" to "2026-12-01T00:00:00Z",
        "updated_at" to "2026-12-02T00:00:00Z",
    ) + extra

    @Test fun `rename sends connection id alias and profile and parses the returned row`() =
        runTest {
            val calls = mutableListOf<Pair<String, Map<String, Any>>>()
            val repo =
                HermesAccountConnectorRepository(
                    caller =
                        fakeCaller { method, params ->
                            calls += method to params
                            row(alias = "work", extra = mapOf("disabled" to false))
                        },
                )

            val result = repo.rename("conn-1", "work") as AccountConnectorResult.Success

            assertEquals(
                listOf(
                    WsMethods.CONNECTORS_ACCOUNTS_RENAME to
                        mapOf("profile" to "work", "connection_id" to "conn-1", "alias" to "work"),
                ),
                calls,
            )
            assertEquals("work", result.value.alias)
            assertEquals("me@example.com", result.value.label)
            assertTrue(result.value.reportsDisabled)
        }

    @Test fun `rename refuses an alias the gateway would reject without calling it`() =
        runTest {
            var called = false
            val repo =
                HermesAccountConnectorRepository(
                    caller =
                        fakeCaller { _, _ ->
                            called = true
                            row()
                        },
                )

            for (bad in listOf("", "Work", "work space", "a".repeat(33))) {
                assertTrue("'$bad'", repo.rename("conn-1", bad) is AccountConnectorResult.Failure)
            }
            assertTrue(repo.rename("", "work") is AccountConnectorResult.Failure)
            assertFalse(called)
        }

    @Test fun `rename on a gateway without the method reports an unsupported backend`() =
        runTest {
            val repo =
                HermesAccountConnectorRepository(
                    caller =
                        fakeCaller { _, _ -> throw HermesWsClient.HermesRpcException("unknown method", -32601, null) },
                )
            val failure = repo.rename("conn-1", "work") as AccountConnectorResult.Failure
            assertTrue(failure.error is ConnectorError.UnsupportedBackend)
        }

    @Test fun `a taken name is told apart from other refusals with the same code`() =
        runTest {
            fun failing(reason: String) =
                HermesAccountConnectorRepository(
                    caller =
                        fakeCaller { _, _ ->
                            val data = buildJsonObject { put("reason", reason) }
                            throw HermesWsClient.HermesRpcException("refused", 4090, data)
                        },
                )

            val taken = failing("ALIAS_TAKEN").rename("conn-1", "work") as AccountConnectorResult.Failure
            val org = failing("ORG_REQUIRED").rename("conn-1", "work") as AccountConnectorResult.Failure
            assertTrue(taken.error is ConnectorError.AliasTaken)
            assertFalse(org.error is ConnectorError.AliasTaken)
        }

    @Test fun `rename rejects an answer for another connection`() =
        runTest {
            val repo =
                HermesAccountConnectorRepository(
                    caller = fakeCaller { _, _ -> row() + ("connection_id" to "conn-other") },
                )
            assertTrue(repo.rename("conn-1", "work") is AccountConnectorResult.Failure)
        }

    @Test fun `connect sends the alias only when one is given`() =
        runTest {
            val calls = mutableListOf<Map<String, Any>>()
            val repo =
                HermesAccountConnectorRepository(
                    caller =
                        fakeCaller { _, params ->
                            calls += params
                            mapOf(
                                "op_id" to "op-a",
                                "seq" to 1,
                                "deadline_at" to 2000000000.0,
                                "settled" to false,
                                "targets" to
                                    listOf(
                                        mapOf(
                                            "name" to "drive",
                                            "kind" to "connector",
                                            "action" to "authorize",
                                            "state" to "initiated",
                                            "connect_url" to "https://example.com/authorize",
                                        ),
                                    ),
                            )
                        },
                )

            assertTrue(repo.connect(listOf("drive"), alias = "work") is AccountConnectorResult.Success)
            assertTrue(repo.connect(listOf("drive")) is AccountConnectorResult.Success)

            assertEquals("work", calls[0]["alias"])
            assertFalse("alias" in calls[1])
        }

    @Test fun `connect refuses an invalid alias without calling the gateway`() =
        runTest {
            var called = false
            val repo =
                HermesAccountConnectorRepository(
                    caller =
                        fakeCaller { _, _ ->
                            called = true
                            null
                        },
                )
            assertTrue(repo.connect(listOf("drive"), alias = "Not Valid") is AccountConnectorResult.Failure)
            assertFalse(called)
        }

    @Test fun `rename is a registered profile-scoped contract method`() {
        assertEquals("connectors.accounts.rename", RpcMethods.CONNECTORS_ACCOUNTS_RENAME.name)
        assertTrue(RpcMethods.all.contains(RpcMethods.CONNECTORS_ACCOUNTS_RENAME))
        assertTrue(WsMethods.CONNECTORS_ACCOUNTS_RENAME in WsMethods.PROFILE_SCOPED_METHODS)
        val encoded =
            OkHttpProvider.json.encodeToJsonElement(
                ConnectorsAccountsRenameParams.serializer(),
                ConnectorsAccountsRenameParams("conn-1", "work"),
            )
        assertEquals(setOf("connection_id", "alias"), (encoded as JsonObject).keys)
    }

    @Test fun `account rows tell whether the gateway reports the v0_22_0 disabled key`() =
        runTest {
            val repo =
                HermesAccountConnectorRepository(
                    caller =
                        fakeCaller { _, _ ->
                            mapOf(
                                "accounts" to
                                    listOf(
                                        row(alias = null),
                                        row(
                                            alias = "x",
                                            extra = mapOf("connection_id" to "conn-2", "disabled" to false),
                                        ),
                                    ),
                            )
                        },
                )
            val accounts = (repo.accounts() as AccountConnectorResult.Success).value
            assertEquals(listOf(false, true), accounts.map { it.reportsDisabled })
            assertNull(accounts[0].alias)
            assertEquals("x", accounts[1].alias)
        }
}
