package io.wutz.apollo.ui.chat.components

import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import io.wutz.apollo.data.local.ComposerDraftStorage
import io.wutz.apollo.data.local.ComposerDraftStore
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged

/** Draft key of a new chat the user has not written in yet (the desktop's "new chat" draft). */
internal const val NEW_CHAT_DRAFT_KEY = "new-chat"

/**
 * Keeps one unsent draft per conversation, like the Hermes desktop's per-session drafts: switching chats saves the text under the chat that is left and restores the draft of
 * the chat that opens, and drafts survive the app being closed. A restored draft never drops text
 * that is already in the composer (a share-sheet prefill, or typing that raced the load); that text
 * follows the draft.
 */
internal class ComposerDraftSession(
    private val storage: ComposerDraftStorage,
    private val readText: () -> String,
    private val replaceText: (String) -> Unit,
) {
    private var activeKey: String? = null
    private var activeScopeKey: String? = null

    /** False while the active chat's draft is still loading: an empty composer must not erase it. */
    private var loaded = false
    private var generation: Long? = null

    /**
     * Binds the composer to a chat. [sessionId] is null while the chat is an unsent new chat, see
     * [io.wutz.apollo.ui.chat.ChatUiState.isUnsentNewChat]. A new [chatGeneration] means the user
     * opened another conversation; a new key inside one generation means a new chat became a
     * conversation, so the text stays.
     */
    suspend fun onChat(
        chatGeneration: Long,
        sessionId: String?,
        scopeKey: String?,
    ) {
        val switched = generation != null && generation != chatGeneration
        generation = chatGeneration
        val fullKey = scopeKey?.let { "$it|${sessionId ?: NEW_CHAT_DRAFT_KEY}" } ?: return
        val previous = activeKey
        if (fullKey == previous) {
            // A new generation cancels a load that is still running; the draft must come back anyway.
            if (!loaded) loadDraft(fullKey)
            return
        }
        val text = readText()
        when {
            // Another conversation, or another server/profile: park the text and load the new draft.
            previous == null || switched || scopeKey != activeScopeKey -> {
                if (previous != null && loaded) storage.save(previous, text)
                activeKey = fullKey
                activeScopeKey = scopeKey
                loaded = false
                if (previous != null && readText() == text) replaceText("")
                loadDraft(fullKey)
            }

            else -> {
                // Same conversation under a new key (the first message of a new chat was sent): move the text.
                if (loaded) storage.remove(previous)
                activeKey = fullKey
                loaded = true
                storage.save(fullKey, text)
            }
        }
    }

    private suspend fun loadDraft(fullKey: String) {
        val draft = storage.load(fullKey)
        // The chat may have changed again while the draft loaded.
        if (activeKey != fullKey) return
        val current = readText()
        if (!draft.isNullOrBlank() && current != draft) {
            // Text that is already there (a share into this chat, or typing that raced the load) is
            // kept after the draft, so neither is lost.
            replaceText(if (current.isBlank()) draft else "$draft\n\n$current")
        }
        loaded = true
    }

    /** Debounced composer text: store it for the active chat. */
    fun persist(text: String) {
        val key = activeKey ?: return
        if (loaded) storage.save(key, text)
    }

    /** The composer is going away or the app is stopping: store the current text now. */
    fun flush() = persist(readText())

    /** A send was accepted: its text is gone from the composer and the loaded draft is done. */
    fun onSendAccepted() {
        if (loaded) activeKey?.let(storage::remove)
    }
}

/**
 * Binds [inputState] to the per-conversation draft store. Call [ComposerDraftSession.onSendAccepted]
 * after a send was accepted and the composer cleared.
 */
@OptIn(FlowPreview::class)
@Composable
internal fun rememberComposerDrafts(
    inputState: TextFieldState,
    chatGeneration: Long,
    sessionId: String?,
    scopeKey: String?,
    storage: ComposerDraftStorage = ComposerDraftStore,
): ComposerDraftSession {
    val context = LocalContext.current
    val session =
        remember(inputState, storage) {
            ComposerDraftStore.init(context)
            ComposerDraftSession(
                storage = storage,
                readText = { inputState.text.toString() },
                replaceText = { text ->
                    if (text.isEmpty()) inputState.clearText() else inputState.replaceComposerDraft(text)
                },
            )
        }
    LaunchedEffect(session, chatGeneration, sessionId, scopeKey) {
        session.onChat(chatGeneration, sessionId, scopeKey)
    }
    LaunchedEffect(session) {
        snapshotFlow { inputState.text.toString() }
            .distinctUntilChanged()
            .debounce(DRAFT_SAVE_DEBOUNCE_MS)
            .collect(session::persist)
    }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(session, lifecycleOwner) {
        val observer =
            LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_STOP) session.flush()
            }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            session.flush()
        }
    }
    return session
}

private const val DRAFT_SAVE_DEBOUNCE_MS = 400L
