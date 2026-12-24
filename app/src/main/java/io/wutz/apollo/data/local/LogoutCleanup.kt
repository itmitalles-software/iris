package io.wutz.apollo.data.local

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Logout: removes the cached chat transcripts, kept voice notes and analytics of every server and profile, as
 * [ComposerDraftStore.clear] does for drafts. Call it only for an explicit logout, never for a
 * transient error. Best effort: a failure leaves the caches as they were.
 */
suspend fun clearCachedUserDataOnLogout(context: Context) {
    val appContext = context.applicationContext
    try {
        HermesDatabase.clearAllMessages(appContext)
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        // The encrypted database could not be opened; nothing else to clean there.
    }
    withContext(Dispatchers.IO) { VoiceNoteStore(appContext.filesDir).clear() }
    AnalyticsCacheStore(appContext).clear()
}
