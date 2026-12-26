package io.wutz.apollo

import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.annotation.StringRes
import androidx.core.content.pm.ShortcutManagerCompat
import io.wutz.apollo.data.local.AuthManager
import io.wutz.apollo.share.ShareInbox
import io.wutz.apollo.share.ShareIntentParser
import io.wutz.apollo.share.SharedContent
import io.wutz.apollo.shortcuts.AppShortcuts
import io.wutz.apollo.shortcuts.SessionShortcuts
import io.wutz.apollo.shortcuts.ShortcutRequest
import io.wutz.apollo.util.LocaleContextWrapper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Delivers shares and launcher shortcuts that [MainActivity] received. The activity consumes each intent once, but it
 * can be recreated (rotation, saved display language on a cold start) before the content is read and the settings are
 * loaded. The work therefore runs in the process and only uses the application context.
 */
internal object LaunchIntentDelivery {
    private val processScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    /**
     * Stage share-sheet content in a new chat (never sent automatically).
     * Signed-out users get a hint instead, so content cannot linger and
     * surface in an unrelated chat later.
     */
    fun deliverShare(
        appContext: Context,
        shared: Intent,
        parse: suspend () -> SharedContent? = { parseShare(appContext, shared) },
    ): Job =
        processScope.launch {
            val content = parse()
            awaitSettings()
            if (content == null) {
                toast(appContext, R.string.share_nothing_usable)
                return@launch
            }
            if (!isSignedIn()) {
                toast(appContext, R.string.share_sign_in_first)
                return@launch
            }
            // A direct share to a conversation shortcut goes into that chat, if it belongs to the
            // current connection and profile; otherwise it falls back to a new chat.
            val targetSession =
                AppShortcuts
                    .sessionIdFromShortcutId(shared.getStringExtra(ShortcutManagerCompat.EXTRA_SHORTCUT_ID))
                    ?.takeIf { SessionShortcuts.isCurrent(appContext, it, AuthManager.currentDataScope()) }
            ShareInbox.offer(content, targetSession)
            if (targetSession != null) {
                NavigationController.openChatSession(targetSession)
            } else {
                NavigationController.openNewChat()
            }
        }

    fun deliverShortcut(
        appContext: Context,
        request: ShortcutRequest,
    ): Job =
        processScope.launch {
            awaitSettings()
            if (!isSignedIn()) return@launch
            when (request) {
                ShortcutRequest.NewChat -> {
                    NavigationController.openNewChat()
                }

                ShortcutRequest.VoiceChat -> {
                    NavigationController.openNewVoiceChat()
                }

                ShortcutRequest.History -> {
                    NavigationController.requestScreen(HistoryScreen)
                }

                is ShortcutRequest.Session -> {
                    if (SessionShortcuts.matchesScope(request.scopeKey, AuthManager.currentDataScope())) {
                        ShortcutManagerCompat.reportShortcutUsed(
                            appContext,
                            AppShortcuts.SESSION_SHORTCUT_PREFIX + request.sessionId,
                        )
                        NavigationController.openChatSession(request.sessionId)
                    } else {
                        // Another connection or profile: its session id means nothing here.
                        toast(appContext, R.string.shortcut_session_other_scope)
                        NavigationController.requestScreen(HistoryScreen)
                    }
                }
            }
        }

    /** Provider queries can be slow (cloud documents, many items): keep them off the main thread. */
    private suspend fun parseShare(
        appContext: Context,
        shared: Intent,
    ): SharedContent? =
        withContext(Dispatchers.IO) {
            ShareIntentParser.parse(
                intent = shared,
                ownAuthority = "${appContext.packageName}.fileprovider",
                resolver = ShareIntentParser.contentResolverDescriber(appContext.contentResolver),
            )
        }

    private suspend fun awaitSettings() {
        AuthManager.initializationState.first { it == AuthManager.InitializationState.Ready }
    }

    private fun isSignedIn(): Boolean = AuthManager.isGatedMode() || !AuthManager.getToken().isNullOrBlank()

    /** The application context follows the system language, so the chosen display language is applied here. */
    private fun toast(
        appContext: Context,
        @StringRes message: Int,
    ) {
        val text = LocaleContextWrapper.wrapWithCode(appContext, AuthManager.getAppLanguage()).getString(message)
        Toast.makeText(appContext, text, Toast.LENGTH_LONG).show()
    }
}
