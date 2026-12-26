package io.wutz.apollo.data.ws

import io.wutz.apollo.data.local.AuthManager
import io.wutz.apollo.data.model.AccountConnectorResult
import io.wutz.apollo.data.model.ConnectorAccount
import io.wutz.apollo.data.model.ConnectorCatalogEntry
import io.wutz.apollo.data.model.ConnectorError
import io.wutz.apollo.data.model.ConnectorPolicy
import io.wutz.apollo.data.model.ConnectorTool
import io.wutz.apollo.data.ws.contract.ConnectionRespondParams
import io.wutz.apollo.data.ws.contract.ConnectorOwner
import io.wutz.apollo.data.ws.contract.ConnectorsAccountsParams
import io.wutz.apollo.data.ws.contract.ConnectorsAccountsRemoveParams
import io.wutz.apollo.data.ws.contract.ConnectorsAccountsRenameParams
import io.wutz.apollo.data.ws.contract.ConnectorsCatalogParams
import io.wutz.apollo.data.ws.contract.ConnectorsConnectParams
import io.wutz.apollo.data.ws.contract.ConnectorsListParams
import io.wutz.apollo.data.ws.contract.ConnectorsOperationStatusParams
import io.wutz.apollo.data.ws.contract.ConnectorsPolicyGetParams
import io.wutz.apollo.data.ws.contract.ConnectorsPolicySetParams
import io.wutz.apollo.data.ws.contract.ConnectorsToolsParams
import io.wutz.apollo.data.ws.contract.RpcMethod
import io.wutz.apollo.data.ws.contract.RpcMethods
import io.wutz.apollo.data.ws.contract.TypedRpcCaller
import io.wutz.apollo.util.ConnectorAlias
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

// #1477: account connector failures are rendered by their owner, not the shared chat error banner.
private object AccountConnectorRpcCaller : TypedRpcCaller {
    override suspend fun <P, R> call(
        method: RpcMethod<P, R>,
        params: P,
    ): R = HermesWsClient.call(method, params, suppressErrorEvent = true)
}

interface AccountConnectorRepository {
    suspend fun catalog(): AccountConnectorResult<List<ConnectorCatalogEntry>>

    suspend fun listConnectors(): io.wutz.apollo.data.model.ConnectorListResult

    /** [alias] names the new account (Hermes v0.22.0 or newer); it is only sent when it is not null. */
    suspend fun connect(
        slugs: List<String>,
        reconnect: Boolean = false,
        alias: String? = null,
    ): AccountConnectorResult<io.wutz.apollo.data.model.ConnectionOperationSnapshot>

    suspend fun accounts(): AccountConnectorResult<List<ConnectorAccount>>

    suspend fun remove(connectionId: String): AccountConnectorResult<Unit>

    /**
     * Sets the alias of one account and returns the updated row. A gateway older than Hermes v0.22.0 answers
     * method-not-found, which arrives as [ConnectorError.UnsupportedBackend].
     */
    suspend fun rename(
        connectionId: String,
        alias: String,
    ): AccountConnectorResult<ConnectorAccount>

    suspend fun tools(
        slug: String,
        refresh: Boolean = false,
    ): AccountConnectorResult<List<ConnectorTool>>

    suspend fun policy(): AccountConnectorResult<ConnectorPolicy>

    suspend fun setConnectorEnabled(
        slug: String,
        enabled: Boolean,
        expectedRevision: String,
    ): AccountConnectorResult<ConnectorPolicy>

    suspend fun setDisabledTools(
        slug: String,
        disabled: List<String>,
        expectedRevision: String,
    ): AccountConnectorResult<ConnectorPolicy>

    suspend fun operationRespond(params: ConnectionRespondParams): Any?

    suspend fun operationWake(params: ConnectorsOperationStatusParams): Any?

    suspend fun operationStatus(
        opId: String,
    ): AccountConnectorResult<io.wutz.apollo.data.model.ConnectionOperationSnapshot>

    companion object : AccountConnectorRepository by HermesAccountConnectorRepository()
}

class HermesAccountConnectorRepository(
    private val caller: TypedRpcCaller = AccountConnectorRpcCaller,
) : AccountConnectorRepository {
    private suspend fun <T> guarded(block: suspend () -> T): AccountConnectorResult<T> =
        try {
            AccountConnectorResult.Success(block())
        } catch (e: CancellationException) {
            throw e
        } catch (e: HermesWsClient.HermesRpcException) {
            AccountConnectorResult.Failure(ConnectorParser.mapRpcError(e.code, e.message, e.data))
        } catch (_: IllegalArgumentException) {
            AccountConnectorResult.Failure(ConnectorError.InvalidResponse())
        } catch (_: IllegalStateException) {
            AccountConnectorResult.Failure(ConnectorError.InvalidResponse())
        } catch (
            _: Exception,
        ) {
            AccountConnectorResult.Failure(ConnectorError.NetworkError("Failed to communicate with gateway."))
        }

    private fun obj(value: Any?): JsonObject = ConnectorParser.toJsonElement(value).jsonObject

    private fun JsonObject.str(k: String) = this[k]?.jsonPrimitive?.contentOrNull.orEmpty()

    private fun JsonObject.bool(k: String) = this[k]?.jsonPrimitive?.contentOrNull == "true"

    private fun JsonObject.array(k: String): JsonArray = this[k]?.jsonArray ?: JsonArray(emptyList())

    private fun JsonObject.stringList(k: String) = array(k).mapNotNull { it.jsonPrimitive.contentOrNull }

    override suspend fun listConnectors(): io.wutz.apollo.data.model.ConnectorListResult =
        try {
            ConnectorParser.parseListResult(
                caller.call(
                    RpcMethods.CONNECTORS_LIST,
                    ConnectorsListParams(
                        owner = ConnectorOwner.account(),
                        profile = AuthManager.activeProfileId.value,
                    ),
                ),
            )
        } catch (
            e: CancellationException,
        ) {
            throw e
        } catch (
            e: HermesWsClient.HermesRpcException,
        ) {
            io.wutz.apollo.data.model.ConnectorListResult.Error(
                ConnectorParser.mapRpcError(e.code, e.message, e.data),
            )
        } catch (
            _: Exception,
        ) {
            io.wutz.apollo.data.model.ConnectorListResult
                .Error(ConnectorError.NetworkError())
        }

    override suspend fun connect(
        slugs: List<String>,
        reconnect: Boolean,
        alias: String?,
    ) = guarded {
        require(slugs.isNotEmpty() && slugs.all(ConnectorRepository::isValidSlug))
        require(alias == null || ConnectorAlias.isValid(alias))
        parseOperation(
            caller.call(
                RpcMethods.CONNECTORS_CONNECT,
                ConnectorsConnectParams(
                    owner = ConnectorOwner.account(),
                    connectors = slugs,
                    reconnect = reconnect,
                    profile = AuthManager.activeProfileId.value,
                    alias = alias,
                ),
            ),
        )
    }

    override suspend fun operationRespond(params: ConnectionRespondParams): Any? =
        caller.call(
            RpcMethods.CONNECTION_RESPOND,
            params.copy(
                owner = ConnectorOwner.account(),
                profile = AuthManager.activeProfileId.value,
            ),
        )

    override suspend fun operationWake(params: ConnectorsOperationStatusParams): Any? =
        caller.call(
            RpcMethods.CONNECTORS_OPERATION_WAKE,
            params.copy(
                owner = ConnectorOwner.account(),
                profile = AuthManager.activeProfileId.value,
            ),
        )

    override suspend fun operationStatus(opId: String) =
        guarded {
            parseOperation(
                caller.call(
                    RpcMethods.CONNECTORS_OPERATION_STATUS,
                    ConnectorsOperationStatusParams(
                        owner = ConnectorOwner.account(),
                        opId = opId,
                        profile = AuthManager.activeProfileId.value,
                    ),
                ),
            )
        }

    @Suppress("UNCHECKED_CAST")
    private fun parseOperation(raw: Any?): io.wutz.apollo.data.model.ConnectionOperationSnapshot =
        checkNotNull(
            ConnectionOperationParser.parse(
                (ConnectorParser.toJsonElement(raw).toAny() as Map<String, Any?>) +
                    ("owner" to mapOf("type" to "account")),
            ),
        )

    override suspend fun catalog() =
        guarded {
            val response =
                caller.call(
                    RpcMethods.CONNECTORS_CATALOG,
                    ConnectorsCatalogParams(
                        profile = AuthManager.activeProfileId.value,
                    ),
                )
            checkNotNull(obj(response)["connectors"]) { "Missing connectors" }.jsonArray.map {
                val row = it.jsonObject
                ConnectorCatalogEntry(row.str("slug"), row.str("name"), row.str("description"), row.str("category"))
            }
        }

    override suspend fun accounts() =
        guarded {
            val response =
                caller.call(
                    RpcMethods.CONNECTORS_ACCOUNTS,
                    ConnectorsAccountsParams(
                        profile = AuthManager.activeProfileId.value,
                    ),
                )
            checkNotNull(obj(response)["accounts"]) { "Missing accounts" }.jsonArray.map { e ->
                parseAccount(e.jsonObject)
            }
        }

    private fun parseAccount(r: JsonObject) =
        ConnectorAccount(
            r.str("connection_id"),
            r.str("connector"),
            r.str("status"),
            r["status_reason"]?.jsonPrimitive?.contentOrNull,
            r.str("label"),
            r["alias"]?.jsonPrimitive?.contentOrNull,
            r.bool("active"),
            r.str("created_at"),
            r.str("updated_at"),
            // Absent before Hermes v0.22.0, where it defaults to false.
            disabled = r.bool("disabled"),
            reportsDisabled = "disabled" in r,
        )

    override suspend fun remove(connectionId: String) =
        guarded {
            require(connectionId.isNotBlank())
            val response =
                obj(
                    caller.call(
                        RpcMethods.CONNECTORS_ACCOUNTS_REMOVE,
                        ConnectorsAccountsRemoveParams(
                            connectionId = connectionId,
                            profile = AuthManager.activeProfileId.value,
                        ),
                    ),
                )
            check(response.str("status") == "removed" && response.str("connection_id") == connectionId)
            Unit
        }

    override suspend fun rename(
        connectionId: String,
        alias: String,
    ) = guarded {
        require(connectionId.isNotBlank())
        require(ConnectorAlias.isValid(alias))
        val row =
            obj(
                caller.call(
                    RpcMethods.CONNECTORS_ACCOUNTS_RENAME,
                    ConnectorsAccountsRenameParams(
                        connectionId = connectionId,
                        alias = alias,
                        profile = AuthManager.activeProfileId.value,
                    ),
                ),
            )
        check(row.str("connection_id") == connectionId)
        parseAccount(row)
    }

    override suspend fun tools(
        slug: String,
        refresh: Boolean,
    ) = guarded {
        require(ConnectorRepository.isValidSlug(slug))
        val response =
            caller.call(
                RpcMethods.CONNECTORS_TOOLS,
                ConnectorsToolsParams(
                    slug = slug,
                    refresh = if (refresh) true else null,
                    profile = AuthManager.activeProfileId.value,
                ),
            )
        checkNotNull(obj(response)["tools"]) { "Missing tools" }.jsonArray.map { e ->
            val r = e.jsonObject
            ConnectorTool(
                r.str("slug"),
                r.str("name"),
                r.str("description"),
                r.str("facet"),
                r.bool("deprecated"),
                r.stringList("hints"),
            )
        }
    }

    override suspend fun policy() =
        guarded {
            val root =
                obj(
                    caller.call(
                        RpcMethods.CONNECTORS_POLICY_GET,
                        ConnectorsPolicyGetParams(
                            profile = AuthManager.activeProfileId.value,
                        ),
                    ),
                )
            val layers = root.array("layers").map { it.jsonObject }
            val member = layers.firstOrNull { it.str("kind") == "member" }
            parsePolicy(checkNotNull(root["effective"]) { "Missing effective policy" }.jsonObject).copy(
                member =
                    member?.let {
                        parsePolicy(checkNotNull(it["body"]) { "Missing policy body" }.jsonObject, it.str("revision"))
                    },
                inherited =
                    layers.filter { it.str("kind") != "member" }.map {
                        parsePolicy(checkNotNull(it["body"]) { "Missing policy body" }.jsonObject, it.str("revision"))
                    },
            )
        }

    override suspend fun setConnectorEnabled(
        slug: String,
        enabled: Boolean,
        expectedRevision: String,
    ) = setPolicy(
        expectedRevision,
        mapOf(
            "type" to "connector",
            "connector" to slug,
            "enabled" to enabled,
        ),
    )

    override suspend fun setDisabledTools(
        slug: String,
        disabled: List<String>,
        expectedRevision: String,
    ) = setPolicy(
        expectedRevision,
        mapOf(
            "type" to "tools",
            "connector" to slug,
            "disabled_tools" to disabled,
        ),
    )

    private suspend fun setPolicy(
        expectedRevision: String,
        change: Map<String, Any>,
    ) = guarded {
        val scope = AuthManager.currentDataScope()
        require(ConnectorRepository.isValidSlug(change["connector"] as? String))
        require(expectedRevision.isNotBlank())
        check(scope == AuthManager.currentDataScope()) { "Account scope changed" }
        val result =
            obj(
                caller.call(
                    RpcMethods.CONNECTORS_POLICY_SET,
                    ConnectorsPolicySetParams(
                        change = ConnectorParser.toJsonElement(change) as JsonObject,
                        expectedRevision = expectedRevision,
                        profile = AuthManager.activeProfileId.value,
                    ),
                ),
            )
        check(scope == AuthManager.currentDataScope()) { "Account scope changed" }
        when (val refreshed = policy()) {
            is AccountConnectorResult.Success -> {
                refreshed.value
            }

            is AccountConnectorResult.Failure -> {
                parsePolicy(checkNotNull(result["effective"]) { "Missing effective policy" }.jsonObject)
            }
        }
    }

    private fun parsePolicy(
        r: JsonObject,
        revision: String = r.str("revision"),
    ) = ConnectorPolicy(
        revision,
        r.str("mode"),
        r.stringList("connectors"),
        r.stringList("disabled_connectors"),
        (r["tools"] as? JsonObject)?.mapValues { (_, v) ->
            (v as? JsonArray)?.mapNotNull { it.jsonPrimitive.contentOrNull }
                ?: emptyList()
        }
            ?: emptyMap(),
        enabledTags =
            (r["tags"] as? JsonObject)
                ?.let {
                    (it["enable"] as? JsonArray)?.mapNotNull { tag ->
                        tag.jsonPrimitive.contentOrNull
                    }
                }.orEmpty(),
        disabledTags =
            (r["tags"] as? JsonObject)
                ?.let {
                    (it["disable"] as? JsonArray)?.mapNotNull { tag ->
                        tag.jsonPrimitive.contentOrNull
                    }
                }.orEmpty(),
    )
}
