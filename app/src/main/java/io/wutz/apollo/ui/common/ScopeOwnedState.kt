package io.wutz.apollo.ui.common

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.wutz.apollo.data.local.AuthManager
import io.wutz.apollo.data.local.DataScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch

private const val SCOPE_BINDING_KEY = "io.wutz.apollo.ui.common.ScopeBinding"

/** The scope a ViewModel's state belongs to; kept in the ViewModel, so it survives Activity recreation. */
private class ScopeBinding(
    var scope: DataScope?,
) : AutoCloseable {
    /** The scope changed since the state was last cleared, even if it changed back meanwhile. */
    var stale = false

    override fun close() = Unit
}

/**
 * Runs [clear] when the server or profile really changed since the last call, and on the first call.
 *
 * Screens call this from `LaunchedEffect(dataScope)`. That effect also restarts when the Activity is recreated
 * (rotation, dark mode, language) and when the user returns to the screen; clearing then would discard open
 * editors, the current folder or a running sign-in although nothing changed. A switch that happens while the
 * screen is not composed is still noticed, also when the user switched back before returning.
 */
fun ViewModel.clearOnScopeChange(
    scope: DataScope?,
    scopes: Flow<DataScope?> = AuthManager.dataScopeFlow,
    clear: () -> Unit,
) {
    val known = getCloseable<ScopeBinding>(SCOPE_BINDING_KEY)
    if (known != null) {
        if (known.scope == scope && !known.stale) return
        known.scope = scope
        known.stale = false
        clear()
        return
    }
    val binding = ScopeBinding(scope)
    addCloseable(SCOPE_BINDING_KEY, binding)
    clear()
    viewModelScope.launch {
        scopes.collect { if (it != binding.scope) binding.stale = true }
    }
}
