package io.wutz.apollo.ui.connectors

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.wutz.apollo.R
import io.wutz.apollo.data.local.AuthManager
import io.wutz.apollo.data.local.DataScope
import io.wutz.apollo.data.model.AccountConnectorResult
import io.wutz.apollo.data.model.ConnectorAccount
import io.wutz.apollo.data.model.ConnectorCatalogEntry
import io.wutz.apollo.data.model.ConnectorError
import io.wutz.apollo.data.model.ConnectorItem
import io.wutz.apollo.data.model.ConnectorListResult
import io.wutz.apollo.data.model.ConnectorPolicy
import io.wutz.apollo.data.model.ConnectorTool
import io.wutz.apollo.data.ws.AccountConnectorRepository
import io.wutz.apollo.data.ws.HermesWsClient
import io.wutz.apollo.data.ws.WsEvent
import io.wutz.apollo.ui.chat.ChatConnectionOperationDelegate
import io.wutz.apollo.ui.chat.ConnectionOperationRequest
import io.wutz.apollo.ui.chat.ConnectionOperationRequester
import io.wutz.apollo.ui.common.UiText
import io.wutz.apollo.util.ConnectorAlias
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class AccountConnectorsState(
    val loading: Boolean = true,
    val error: UiText? = null,
    val unavailable: Boolean = false,
    val catalog: List<ConnectorCatalogEntry> = emptyList(),
    val connectorStates: List<ConnectorItem> = emptyList(),
    val accounts: List<ConnectorAccount> = emptyList(),
    val tools: Map<String, List<ConnectorTool>> = emptyMap(),
    val toolsLoading: Set<String> = emptySet(),
    val policy: ConnectorPolicy? = null,
    val busy: Boolean = false,
    val scope: DataScope? = null,
    /** The gateway answered method-not-found for `connectors.accounts.rename`: it predates Hermes v0.22.0. */
    val renameUnsupported: Boolean = false,
    /** A rename succeeded on this gateway, so it also understands `alias` on connect. */
    val renameConfirmed: Boolean = false,
) {
    /**
     * Whether the connect flow may offer an optional account name. The gateway validates `connectors.connect`
     * strictly and rejects keys it does not know, so the field only appears once the gateway has shown that
     * it is Hermes v0.22.0 or newer (an account row with the `disabled` key, or an earlier successful rename).
     */
    val aliasOnConnectAvailable: Boolean
        get() = !renameUnsupported && (renameConfirmed || accounts.any { it.reportsDisabled })
}

class AccountConnectorsViewModel(
    private val repository: AccountConnectorRepository = AccountConnectorRepository,
    private val scopes: StateFlow<DataScope?> = AuthManager.dataScopeFlow,
    private val currentScope: () -> DataScope? = AuthManager::currentDataScope,
    events: Flow<WsEvent> = HermesWsClient.events,
) : ViewModel() {
    private val _state = MutableStateFlow(AccountConnectorsState())
    val state: StateFlow<AccountConnectorsState> = _state.asStateFlow()
    private var generation = 0L
    private var loadJob: Job? = null
    private val scopedJobs = mutableListOf<Job>()
    private val operation =
        ChatConnectionOperationDelegate(
            requester =
                ConnectionOperationRequester { action ->
                    when (action) {
                        is ConnectionOperationRequest.Respond -> repository.operationRespond(action.params)
                        is ConnectionOperationRequest.Wake -> repository.operationWake(action.params)
                    }
                },
            accountOwned = true,
        )
    val connectionState = operation.state

    init {
        viewModelScope.launch {
            scopes.collect { scope ->
                generation++
                loadJob?.cancel()
                scopedJobs.forEach(Job::cancel)
                scopedJobs.clear()
                operation.reset()
                _state.value = AccountConnectorsState(scope = scope)
                if (scope != null) load() else _state.update { it.copy(loading = false) }
            }
        }
        viewModelScope.launch {
            events.collect { event ->
                if (event is WsEvent.GatewayReady) refresh()
                val snapshot = (event as? WsEvent.ConnectionUpdate)?.snapshot ?: return@collect
                // Never adopt an unsolicited account event: only our acknowledged operation belongs here.
                if (isCurrent(generation) && snapshot.accountOwned &&
                    snapshot.opId ==
                    operation.state.value.operation
                        ?.opId && operation.acceptUpdate(snapshot)
                ) {
                    if (snapshot.settled) load()
                }
            }
        }
    }

    private fun isCurrent(epoch: Long): Boolean = epoch == generation && _state.value.scope == currentScope()

    fun refresh() {
        if (!_state.value.busy) {
            load()
            if (connectionState.value.operation != null) operationAction { }
        }
    }

    private fun load() {
        loadJob?.cancel()
        val epoch = generation
        _state.update { it.copy(loading = true, error = null) }
        loadJob =
            viewModelScope.launch {
                val list = async { repository.listConnectors() }
                val catalog = async { repository.catalog() }
                val accounts = async { repository.accounts() }
                val policy = async { repository.policy() }
                val listResult = list.await()
                val catalogResult = catalog.await()
                val accountsResult = accounts.await()
                val policyResult = policy.await()
                if (!isCurrent(epoch)) return@launch
                // #1477: preserve entitlement failures as a capability state, not a generic error.
                val unavailable =
                    (listResult as? ConnectorListResult.Success)?.available == false ||
                        listOfNotNull(
                            listResult.errorOrNull(),
                            (catalogResult as? AccountConnectorResult.Failure)?.error,
                            (accountsResult as? AccountConnectorResult.Failure)?.error,
                            (policyResult as? AccountConnectorResult.Failure)?.error,
                        ).any { it is ConnectorError.Unavailable }
                if (unavailable) {
                    scopedJobs.forEach(Job::cancel)
                    scopedJobs.clear()
                    operation.reset()
                    _state.value =
                        AccountConnectorsState(loading = false, unavailable = true, scope = _state.value.scope)
                    return@launch
                }
                _state.update {
                    it.copy(
                        loading = false,
                        unavailable = false,
                        error =
                            listResult.errorOrNull()?.message?.let(UiText::raw) ?: catalogResult.errorMessage()
                                ?: accountsResult.errorMessage() ?: policyResult.errorMessage(),
                        catalog = catalogResult.valueOrNull().orEmpty(),
                        connectorStates = listResult.getOrNull().orEmpty(),
                        accounts = accountsResult.valueOrNull().orEmpty(),
                        policy = policyResult.valueOrNull(),
                    )
                }
            }
    }

    fun loadTools(slug: String) {
        scopedJobs.removeAll { it.isCompleted }
        if (_state.value.unavailable || slug in _state.value.toolsLoading || !isCurrent(generation)) return
        val epoch = generation
        _state.update { it.copy(toolsLoading = it.toolsLoading + slug) }
        scopedJobs +=
            viewModelScope.launch {
                val result = repository.tools(slug)
                if (!isCurrent(epoch)) return@launch
                _state.update {
                    it.copy(
                        tools = result.valueOrNull()?.let { tools -> it.tools + (slug to tools) } ?: it.tools,
                        toolsLoading = it.toolsLoading - slug,
                        error = result.errorMessage(),
                    )
                }
            }
    }

    fun connect(
        slug: String,
        reconnect: Boolean = false,
        alias: String? = null,
    ) = mutate {
        val epoch = generation
        // Blank means "no name". Anything else must already be a valid alias; the dialog checks it as it is typed.
        val name = alias?.let(ConnectorAlias::normalize)?.takeIf { it.isNotEmpty() }
        if (name != null &&
            !ConnectorAlias.isValid(name)
        ) {
            return@mutate UiText.res(R.string.account_connectors_alias_invalid)
        }
        val result = repository.connect(listOf(slug), reconnect, name)
        if (isCurrent(epoch)) {
            result.valueOrNull()?.let { snapshot ->
                operation.acceptRequest(snapshot)
                if (snapshot.settled) load()
            }
        }
        result.errorMessage()
    }

    fun remove(connectionId: String) =
        mutate {
            val epoch = generation
            val result = repository.remove(connectionId)
            if (isCurrent(epoch) && result is AccountConnectorResult.Success) load()
            result.errorMessage()
        }

    /** Sets the alias of one account (never clears it: the gateway requires a valid alias). */
    fun rename(
        connectionId: String,
        alias: String,
    ) = mutate {
        val epoch = generation
        val name = ConnectorAlias.normalize(alias)
        if (!ConnectorAlias.isValid(name)) return@mutate UiText.res(R.string.account_connectors_alias_invalid)
        when (val result = repository.rename(connectionId, name)) {
            is AccountConnectorResult.Success -> {
                if (isCurrent(epoch)) {
                    val row = result.value
                    _state.update { state ->
                        state.copy(
                            accounts = state.accounts.map { if (it.connectionId == row.connectionId) row else it },
                            renameConfirmed = true,
                        )
                    }
                }
                null
            }

            is AccountConnectorResult.Failure -> {
                if (result.error is ConnectorError.UnsupportedBackend) {
                    // Method-not-found: an older gateway. Hide the control and say why, once.
                    if (isCurrent(epoch)) _state.update { it.copy(renameUnsupported = true) }
                    UiText.res(R.string.account_connectors_rename_unsupported)
                } else {
                    result.errorMessage()
                }
            }
        }
    }

    fun setEnabled(
        slug: String,
        enabled: Boolean,
    ) = updatePolicy {
        repository.setConnectorEnabled(
            slug,
            enabled,
            _state.value.policy
                ?.member
                ?.revision
                .orEmpty(),
        )
    }

    fun setDisabledTools(
        slug: String,
        disabled: List<String>,
    ) = updatePolicy {
        repository.setDisabledTools(
            slug,
            disabled,
            _state.value.policy
                ?.member
                ?.revision
                .orEmpty(),
        )
    }

    private fun updatePolicy(action: suspend () -> AccountConnectorResult<ConnectorPolicy>) =
        mutate {
            val epoch = generation
            val result = action()
            if (isCurrent(epoch)) result.valueOrNull()?.let { policy -> _state.update { it.copy(policy = policy) } }
            result.errorMessage()
        }

    // Reserve synchronously, not inside launch: repeated taps must not start concurrent writes.
    private fun mutate(action: suspend () -> UiText?) {
        scopedJobs.removeAll { it.isCompleted }
        if (_state.value.scope == null || _state.value.busy || _state.value.loading ||
            _state.value.unavailable || !isCurrent(generation)
        ) {
            return
        }
        val epoch = generation
        _state.update { it.copy(busy = true, error = null) }
        scopedJobs +=
            viewModelScope.launch {
                try {
                    if (!isCurrent(epoch)) return@launch
                    val error = action()
                    if (isCurrent(epoch)) _state.update { it.copy(busy = false, error = error) }
                } catch (e: CancellationException) {
                    throw e
                } finally {
                    if (isCurrent(epoch)) _state.update { it.copy(busy = false) }
                }
            }
    }

    fun respond(
        target: String,
        env: Map<String, String>,
        approved: Boolean,
    ) = operationAction {
        operation.respond(target, env, approved)
    }

    fun continueOperation() = operationAction { operation.continueOperation() }

    fun onBrowserReturn(opId: String) = operationAction { operation.wake(opId) }

    private fun operationAction(action: suspend () -> Unit) {
        scopedJobs.removeAll { it.isCompleted }
        if (!isCurrent(generation)) return
        val epoch = generation
        val opId = connectionState.value.operation?.opId ?: return
        scopedJobs +=
            viewModelScope.launch {
                action()
                if (!isCurrent(epoch)) return@launch
                val result = repository.operationStatus(opId)
                if (!isCurrent(epoch)) return@launch
                when (result) {
                    is AccountConnectorResult.Success -> {
                        operation.acceptUpdate(result.value)
                        if (result.value.settled) load()
                    }

                    is AccountConnectorResult.Failure -> {
                        _state.update { it.copy(error = UiText.raw(result.error.message)) }
                    }
                }
            }
    }

    fun browserLaunchFailed() {
        _state.update { it.copy(error = UiText.res(R.string.connectors_msg_browser_launch_failed)) }
    }
}

private fun <T> AccountConnectorResult<T>.valueOrNull(): T? = (this as? AccountConnectorResult.Success)?.value

/** Connector errors come from the gateway and stay raw, except a taken name: the user can fix that one. */
private fun AccountConnectorResult<*>.errorMessage(): UiText? =
    when (val error = (this as? AccountConnectorResult.Failure)?.error) {
        null -> null
        is ConnectorError.AliasTaken -> UiText.res(R.string.account_connectors_alias_taken)
        else -> UiText.raw(error.message)
    }
