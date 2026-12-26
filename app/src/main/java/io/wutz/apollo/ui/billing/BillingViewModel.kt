package io.wutz.apollo.ui.billing

import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.wutz.apollo.R
import io.wutz.apollo.data.local.DataScope
import io.wutz.apollo.data.model.SubscriptionChangeRequest
import io.wutz.apollo.data.model.SubscriptionStateResponse
import io.wutz.apollo.data.model.UsageBarsResponse
import io.wutz.apollo.data.ws.BillingRepository
import io.wutz.apollo.data.ws.HermesWsClient
import io.wutz.apollo.ui.common.UiText
import io.wutz.apollo.ui.common.currentDataScopeOrNull
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Drives the Billing / Plan screen (issue #628). Pulls plan state + usage bars
 * over the WebSocket JSON-RPC surface and exposes upgrade / change / resume /
 * cancel actions.
 *
 * `-32601` (removed `credits.view` or any unknown method) arrives as
 * [HermesWsClient.HermesRpcException]; we map it to [BillingUiState.featureUnavailable]
 * so an old cached build or a backend mismatch degrades gracefully instead of crashing.
 */
data class BillingUiState(
    val isLoading: Boolean = false,
    val isActionInFlight: Boolean = false,
    val subscription: SubscriptionStateResponse? = null,
    val usage: UsageBarsResponse? = null,
    val preview: io.wutz.apollo.data.model.SubscriptionPreviewResponse? = null,
    /** Set when an RPC method is unavailable on the connected backend (e.g. -32601). */
    val featureUnavailable: Boolean = false,
    val errorMessage: UiText? = null,
    /** Transient success/info toast after an action (upgrade/resume/cancel). */
    val actionMessage: UiText? = null,
)

class BillingViewModel : ViewModel() {
    private val _uiState = MutableStateFlow(BillingUiState())
    val uiState: StateFlow<BillingUiState> = _uiState.asStateFlow()

    private var loadJob: Job? = null

    /** The server/profile the state belongs to. This ViewModel outlives the screen, so a switch can happen unseen. */
    private var loadedScope: DataScope? = null

    /** Bumped on a switch: a plan action of the previous server must not report into the new one. */
    private var scopeGeneration = 0

    /** Called whenever the screen appears: loads once per server/profile and keeps the data on a rotation. */
    fun loadForCurrentScope() {
        val scope = currentDataScopeOrNull()
        if (scope != loadedScope) {
            loadedScope = scope
            scopeGeneration++
            _uiState.value = BillingUiState()
        }
        val state = _uiState.value
        if (state.subscription == null && state.usage == null && !state.featureUnavailable) load()
    }

    fun load() {
        loadJob?.cancel()
        _uiState.update { it.copy(isLoading = true, errorMessage = null, featureUnavailable = false) }
        loadJob =
            viewModelScope.launch {
                coroutineScope {
                    val subDeferred =
                        async {
                            var sub: SubscriptionStateResponse? = null
                            var unavailable = false
                            var error: UiText? = null
                            try {
                                sub = BillingRepository.getSubscriptionState()
                                if (sub?.ok == false) {
                                    unavailable = true
                                    error = sub.error?.let(UiText::raw) ?: UiText.res(R.string.billing_msg_unavailable)
                                } else if (sub == null) {
                                    if (error == null) error = UiText.res(R.string.billing_msg_no_data)
                                }
                            } catch (e: HermesWsClient.HermesRpcException) {
                                unavailable = true
                                error = e.message?.let(UiText::raw)
                            } catch (e: Exception) {
                                if (e is kotlinx.coroutines.CancellationException) throw e
                                error =
                                    e.message?.let(UiText::raw)
                                        ?: UiText.res(R.string.billing_msg_load_subscription_failed)
                            }
                            Triple(sub, unavailable, error)
                        }

                    val barsDeferred =
                        async {
                            var bars: UsageBarsResponse? = null
                            var error: UiText? = null
                            try {
                                bars = BillingRepository.getUsageBars()
                                if (bars?.ok == false) {
                                    error = UiText.res(R.string.billing_msg_usage_unavailable)
                                }
                            } catch (e: HermesWsClient.HermesRpcException) {
                                // usage unavailable is non-fatal
                            } catch (e: Exception) {
                                if (e is kotlinx.coroutines.CancellationException) throw e
                                error =
                                    e.message?.let(UiText::raw) ?: UiText.res(R.string.billing_msg_load_usage_failed)
                            }
                            Pair(bars, error)
                        }

                    val (sub, unavailable, subError) = subDeferred.await()
                    val (bars, barsError) = barsDeferred.await()
                    val error = subError ?: barsError

                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            subscription = sub,
                            usage = bars,
                            featureUnavailable = unavailable,
                            errorMessage = if (sub == null) error else null,
                        )
                    }
                }
            }
    }

    fun preview(subscriptionTypeId: String) {
        viewModelScope.launch {
            _uiState.update { it.copy(isActionInFlight = true, errorMessage = null, actionMessage = null) }
            val generation = scopeGeneration
            runCatching { BillingRepository.previewSubscription(subscriptionTypeId) }
                .also { if (generation != scopeGeneration) return@launch }
                .onSuccess { preview ->
                    if (preview == null) {
                        _uiState.update {
                            it.copy(isActionInFlight = false, errorMessage = UiText.res(R.string.billing_msg_no_data))
                        }
                        return@onSuccess
                    }
                    if (preview.ok == false) {
                        _uiState.update {
                            it.copy(
                                isActionInFlight = false,
                                errorMessage =
                                    rawOr(
                                        preview.error ?: preview.message,
                                        R.string.billing_msg_preview_unavailable,
                                    ),
                            )
                        }
                    } else {
                        _uiState.update { it.copy(isActionInFlight = false, preview = preview) }
                    }
                }.onFailure { e ->
                    _uiState.update {
                        it.copy(
                            isActionInFlight = false,
                            errorMessage =
                                ((e as? HermesWsClient.HermesRpcException)?.message ?: e.message)?.let(
                                    UiText::raw,
                                ),
                        )
                    }
                }
        }
    }

    fun upgrade(subscriptionTypeId: String) {
        viewModelScope.launch {
            _uiState.update { it.copy(isActionInFlight = true, errorMessage = null, actionMessage = null) }
            val generation = scopeGeneration
            runCatching { BillingRepository.upgradeSubscription(subscriptionTypeId) }
                .also { if (generation != scopeGeneration) return@launch }
                .onSuccess { resp ->
                    if (resp == null) {
                        _uiState.update {
                            it.copy(isActionInFlight = false, errorMessage = UiText.res(R.string.billing_msg_no_data))
                        }
                        return@onSuccess
                    }
                    if (resp.ok == false) {
                        _uiState.update {
                            it.copy(
                                isActionInFlight = false,
                                errorMessage =
                                    rawOr(
                                        resp.error ?: resp.message,
                                        R.string.billing_msg_upgrade_unavailable,
                                    ),
                            )
                        }
                        return@onSuccess
                    }
                    val msg =
                        when {
                            resp.requires_action == true && resp.recovery_url != null -> {
                                UiText.res(R.string.billing_msg_action_required, resp.recovery_url)
                            }

                            resp.payment_failed == true -> {
                                rawOr(resp.message, R.string.billing_msg_payment_failed)
                            }

                            resp.ok == true -> {
                                UiText.res(R.string.billing_msg_upgrade_successful)
                            }

                            else -> {
                                rawOr(resp.message, R.string.billing_msg_upgrade_requested)
                            }
                        }
                    _uiState.update { it.copy(isActionInFlight = false, actionMessage = msg) }
                    load()
                }.onFailure { e ->
                    _uiState.update {
                        it.copy(
                            isActionInFlight = false,
                            errorMessage =
                                ((e as? HermesWsClient.HermesRpcException)?.message ?: e.message)?.let(
                                    UiText::raw,
                                ),
                        )
                    }
                }
        }
    }

    fun change(
        subscriptionTypeId: String? = null,
        cancel: Boolean? = null,
    ) {
        viewModelScope.launch {
            _uiState.update { it.copy(isActionInFlight = true, errorMessage = null, actionMessage = null) }
            val generation = scopeGeneration
            runCatching { BillingRepository.changeSubscription(SubscriptionChangeRequest(subscriptionTypeId, cancel)) }
                .also { if (generation != scopeGeneration) return@launch }
                .onSuccess { resp ->
                    if (resp == null) {
                        _uiState.update {
                            it.copy(isActionInFlight = false, errorMessage = UiText.res(R.string.billing_msg_no_data))
                        }
                        return@onSuccess
                    }
                    if (resp.ok == false) {
                        _uiState.update {
                            it.copy(
                                isActionInFlight = false,
                                errorMessage =
                                    rawOr(
                                        resp.error ?: resp.message,
                                        R.string.billing_msg_plan_change_unavailable,
                                    ),
                            )
                        }
                        return@onSuccess
                    }
                    _uiState.update {
                        it.copy(
                            isActionInFlight = false,
                            actionMessage =
                                rawOr(
                                    resp.message,
                                    if (cancel ==
                                        true
                                    ) {
                                        R.string.billing_msg_cancellation_scheduled
                                    } else {
                                        R.string.billing_msg_plan_changed
                                    },
                                ),
                        )
                    }
                    load()
                }.onFailure { e ->
                    _uiState.update {
                        it.copy(
                            isActionInFlight = false,
                            errorMessage =
                                ((e as? HermesWsClient.HermesRpcException)?.message ?: e.message)?.let(
                                    UiText::raw,
                                ),
                        )
                    }
                }
        }
    }

    fun resume() {
        viewModelScope.launch {
            _uiState.update { it.copy(isActionInFlight = true, errorMessage = null, actionMessage = null) }
            val generation = scopeGeneration
            runCatching { BillingRepository.resumeSubscription() }
                .also { if (generation != scopeGeneration) return@launch }
                .onSuccess { resp ->
                    if (resp == null) {
                        _uiState.update {
                            it.copy(isActionInFlight = false, errorMessage = UiText.res(R.string.billing_msg_no_data))
                        }
                        return@onSuccess
                    }
                    if (resp.ok == false) {
                        _uiState.update {
                            it.copy(
                                isActionInFlight = false,
                                errorMessage =
                                    rawOr(
                                        resp.error ?: resp.message,
                                        R.string.billing_msg_resume_unavailable,
                                    ),
                            )
                        }
                        return@onSuccess
                    }
                    _uiState.update {
                        it.copy(
                            isActionInFlight = false,
                            actionMessage = rawOr(resp.message, R.string.billing_msg_subscription_resumed),
                        )
                    }
                    load()
                }.onFailure { e ->
                    _uiState.update {
                        it.copy(
                            isActionInFlight = false,
                            errorMessage =
                                ((e as? HermesWsClient.HermesRpcException)?.message ?: e.message)?.let(
                                    UiText::raw,
                                ),
                        )
                    }
                }
        }
    }
}

/** Server-provided text stays raw; the local fallback is localized. */
private fun rawOr(
    serverText: String?,
    @StringRes fallback: Int,
): UiText = serverText?.let(UiText::raw) ?: UiText.res(fallback)
