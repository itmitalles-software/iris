package io.wutz.apollo.data.local

/**
 * Persistence constants and row-identity rules shared by Room storage ([ChatMessageDao],
 * [ChatMessageEntity]) and the UI chat layer (`SystemNotice`, `RestMessageId`, mappers).
 *
 * Keeping these rules in `data/local` avoids any `data -> ui` dependency while preserving the
 * Room schema and stored strings identically.
 */
object ChatMessagePersistenceRules {
    const val REST_MESSAGE_ID_PREFIX = "rest-"
    const val SESSION_CREATED_MARKER = "Session created"
    const val SESSION_BRANCHED_MARKER = "Session branched"
    val SESSION_START_MARKERS: Set<String> = setOf(SESSION_CREATED_MARKER, SESSION_BRANCHED_MARKER)

    const val DISPLAY_KIND_CLARIFY_RESPONSE = "clarify_response"
    const val DISPLAY_KIND_LOCAL_FEEDBACK = "local_feedback"
}

/** Only the exact session prefix and a nonnegative decimal suffix identify a canonical row. */
internal fun canonicalMessageOrder(
    id: String,
    sessionId: String,
): Long? {
    val prefix = "${ChatMessagePersistenceRules.REST_MESSAGE_ID_PREFIX}$sessionId-"
    if (!id.startsWith(prefix)) return null
    val suffix = id.removePrefix(prefix)
    return suffix.takeIf { it.isNotEmpty() && it.all { char -> char in '0'..'9' } }?.toLongOrNull()
}

internal fun ChatMessageEntity.isSessionStartMarker(): Boolean =
    role == "SYSTEM" && content in ChatMessagePersistenceRules.SESSION_START_MARKERS

internal fun ChatMessageEntity.isPermanentlyLocal(): Boolean =
    role == "SYSTEM" ||
        (
            role == "USER" &&
                (content.startsWith("/") || displayKind == ChatMessagePersistenceRules.DISPLAY_KIND_CLARIFY_RESPONSE)
        ) ||
        (role == "ASSISTANT" && displayKind == ChatMessagePersistenceRules.DISPLAY_KIND_LOCAL_FEEDBACK)
