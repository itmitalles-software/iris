package io.wutz.apollo.notification

import io.wutz.apollo.data.model.SessionMessage
import io.wutz.apollo.ui.chat.HostMediaExtractor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

internal data class RecoveredTurnReply(
    val serverMessageId: Int,
    val text: String,
)

/**
 * Resolves the one persisted REST assistant row produced by a completed
 * mobile-originated turn.
 *
 * Design rules (all of them are load-bearing):
 * - Only rows strictly above [TurnBoundary.beforeMessageId] are candidates, so
 *   historical duplicates can never win.
 * - The FULL completion text is compared, never the 100-character notification
 *   preview.
 * - Exactly one candidate resolves. Zero candidates retry (the row may not be
 *   persisted yet). More than one candidate is ambiguous and fails closed —
 *   `firstOrNull`, `lastOrNull`, `maxBy` and "newest match" are all guessing.
 * - Never compares Android notification time with server timestamps.
 */
internal class TurnRowResolver(
    private val fetchLatestRows: suspend (String) -> List<SessionMessage>?,
    /** Attempt delays; the first attempt runs immediately. */
    private val retryDelaysMs: List<Long> = listOf(0L, 200L, 400L),
) {
    suspend fun resolve(
        sessionId: String,
        boundary: TurnBoundary,
        completionText: String,
    ): Int? {
        val wanted = assistantTextKey(completionText)
        if (wanted.isEmpty) return null
        if (sessionId.isBlank()) return null

        for ((attempt, delayMs) in retryDelaysMs.withIndex()) {
            if (attempt > 0) delay(delayMs)
            val rows = fetchRows(sessionId) ?: continue
            val candidates =
                rows.mapNotNull { row ->
                    val id = row.id ?: return@mapNotNull null
                    if (id <= boundary.beforeMessageId) return@mapNotNull null
                    if (!row.role.equals("assistant", ignoreCase = true)) return@mapNotNull null
                    if (assistantTextKey(row.contentText) != wanted) return@mapNotNull null
                    id
                }
            if (candidates.size == 1) return candidates.single()
            // Two rows above the boundary match this completion: the turn's own
            // row cannot be told apart from the other. Leave the notification
            // active rather than bind it to a coin flip.
            if (candidates.size > 1) return null
        }
        return null
    }

    /**
     * Recovers a substantive assistant reply persisted strictly above [boundary]
     * when the live `message.complete` event was missed during a disconnect gap.
     * Fails closed (`null`) if more than one real user turn appears above the
     * boundary, or if no substantive assistant reply follows the user turn.
     */
    suspend fun recoverReply(
        sessionId: String,
        boundary: TurnBoundary,
    ): RecoveredTurnReply? {
        if (sessionId.isBlank()) return null

        for ((attempt, delayMs) in retryDelaysMs.withIndex()) {
            if (attempt > 0) delay(delayMs)
            val rows = fetchRows(sessionId) ?: continue
            val aboveBoundary = rows.filter { (it.id ?: Int.MIN_VALUE) > boundary.beforeMessageId }
            if (aboveBoundary.isEmpty()) continue
            val realUserRows =
                aboveBoundary.filter {
                    it.role.equals("user", ignoreCase = true) && it.display_kind == null
                }
            if (realUserRows.size > 1) return null
            val maxUserRowId = realUserRows.mapNotNull { it.id }.maxOrNull() ?: Int.MIN_VALUE
            val assistants =
                aboveBoundary.mapNotNull { row ->
                    val id = row.id ?: return@mapNotNull null
                    if (id <= maxUserRowId) return@mapNotNull null
                    if (!row.role.equals("assistant", ignoreCase = true)) return@mapNotNull null
                    val text = (row.displayContentText ?: row.contentText).trim()
                    if (assistantTextKey(text).isEmpty) return@mapNotNull null
                    RecoveredTurnReply(serverMessageId = id, text = text)
                }
            if (assistants.isNotEmpty()) return assistants.maxBy { it.serverMessageId }
        }
        return null
    }

    private suspend fun fetchRows(sessionId: String): List<SessionMessage>? =
        try {
            fetchLatestRows(sessionId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
}

/**
 * Normalized comparison key for an assistant row.
 *
 * Text replies compare their trimmed full text. `MEDIA:` replies compare the
 * directive-stripped text PLUS the extracted host paths, using the same
 * canonicalization the chat mapper applies before rendering — so a MEDIA row
 * and the matching completion agree on both halves, and a MEDIA-only reply
 * (which strips to an empty string) still compares by its paths instead of
 * degenerating into "any assistant row".
 */
internal data class AssistantTextKey(
    val text: String,
    val media: List<String>,
) {
    val isEmpty: Boolean
        get() = text.isBlank() && media.isEmpty()
}

private const val MEDIA_DIRECTIVE = "MEDIA:"

internal fun assistantTextKey(raw: String): AssistantTextKey {
    val trimmed = raw.trim()
    if (!trimmed.contains(MEDIA_DIRECTIVE)) return AssistantTextKey(trimmed, emptyList())
    return AssistantTextKey(
        text = HostMediaExtractor.strip(trimmed).trim(),
        media = HostMediaExtractor.extract(trimmed).map { it.path },
    )
}
