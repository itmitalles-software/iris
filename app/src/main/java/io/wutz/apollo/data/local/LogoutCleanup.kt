package io.wutz.apollo.data.local

import android.content.Context
import kotlinx.coroutines.CancellationException

/**
 * Logout: removes the cached chat transcripts and analytics of every server and profile, as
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
    AnalyticsCacheStore(appContext).clear()
}
