package io.wutz.apollo.ui.chat

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.wutz.apollo.data.local.AuthManager
import io.wutz.apollo.data.session.ActiveSessionHolder
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * Scoped ViewModel hosting [ChatCheckpointsDelegate] across configuration changes (issue #36). A change of the
 * active session, profile or server drops the sheet and forgets whether the server supports checkpoints.
 */
class ChatCheckpointsViewModel(
    delegate: ChatCheckpointsDelegate? = null,
) : ViewModel() {
    private val delegateInstance: ChatCheckpointsDelegate =
        delegate ?: ChatCheckpointsDelegate(scope = viewModelScope)

    val uiState: StateFlow<ChatCheckpointsUiState> = delegateInstance.uiState

    init {
        var lastContext: Triple<String?, String?, String?>? = null
        viewModelScope.launch {
            combine(
                ActiveSessionHolder.activeSessionId,
                AuthManager.activeProfileId,
                AuthManager.baseUrlFlow,
            ) { sessionId, profileId, baseUrl -> Triple(sessionId, profileId, baseUrl) }
                .collect { current ->
                    val previous = lastContext
                    lastContext = current
                    // First emission: nothing to forget. A new session id alone keeps the "unsupported" verdict.
                    if (previous != null) {
                        val serverChanged = previous.second != current.second || previous.third != current.third
                        delegateInstance.onActiveSessionChanged(serverChanged)
                    }
                }
        }
    }

    fun show() = delegateInstance.show()

    fun hide() = delegateInstance.hide()

    fun refresh() = delegateInstance.refresh()

    fun select(item: CheckpointItem) = delegateInstance.select(item)

    fun back() = delegateInstance.back()

    fun refreshDetail() = delegateInstance.refreshDetail()

    fun requestRestore(filePath: String? = null) = delegateInstance.requestRestore(filePath)

    fun cancelRestore() = delegateInstance.cancelRestore()

    fun confirmRestore() = delegateInstance.confirmRestore()

    fun dismissOutcome() = delegateInstance.dismissOutcome()

    fun historyReloadHandled() = delegateInstance.historyReloadHandled()
}
