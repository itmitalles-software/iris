package io.wutz.apollo.data.session

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * App-wide mirror of the active chat session id.
 *
 * The desktop `process.list` / `process.kill` RPCs are session-scoped — the
 * gateway returns `4001 "session not found"` without a valid `session_id`, and
 * mobile has no global "current session" holder (ChatViewModel keeps it
 * privately). This singleton holds the last-known active session id so
 * session-scoped drawer screens (e.g. the Processes screen, issue #532) can
 * issue those RPCs. ChatViewModel writes here on every switch/resume; it is a
 * best-effort mirror and may be null when no chat session has been opened yet.
 */
object ActiveSessionHolder {
    private val _activeSessionId = MutableStateFlow<String?>(null)
    private var activeStoredSessionId: String? = null

    /** Runtime id -> stored id of the chats opened so far, least recent first; survives [clear]. */
    private val knownStoredIds = LinkedHashMap<String, String>()

    /** The chat that was active last, still known after a dropped socket cleared the active one. */
    @Volatile
    var lastActiveSessionId: String? = null
        private set

    /** The currently active chat session id, or null if none is known yet. */
    val activeSessionId: StateFlow<String?> = _activeSessionId.asStateFlow()

    /** Update the active session id. Pass null to clear (e.g. on logout). */
    @Synchronized
    fun set(
        sessionId: String?,
        storedSessionId: String? = null,
    ) {
        _activeSessionId.value = sessionId
        activeStoredSessionId = storedSessionId
        if (sessionId == null) return
        lastActiveSessionId = sessionId
        // Equal ids only mean that the caller did not know the other one.
        if (storedSessionId != null && storedSessionId != sessionId) {
            knownStoredIds.remove(sessionId)
            knownStoredIds[sessionId] = storedSessionId
            while (knownStoredIds.size > MAX_KNOWN_SESSIONS) knownStoredIds.remove(knownStoredIds.keys.first())
        }
    }

    /** Stored id of a chat that was opened earlier, active or not; null when [sessionId] is unknown. */
    @Synchronized
    fun knownStoredSessionId(sessionId: String): String? = knownStoredIds[sessionId]

    @Synchronized
    fun resolveStoredSessionId(sessionId: String?): String? =
        if (sessionId == _activeSessionId.value) activeStoredSessionId ?: sessionId else sessionId

    @Synchronized
    fun resolveRuntimeSessionId(sessionId: String): String? =
        _activeSessionId.value.takeIf { activeStoredSessionId == sessionId }

    @Synchronized
    fun clear() {
        _activeSessionId.value = null
        activeStoredSessionId = null
    }

    /** [clear] plus everything remembered about earlier chats: the connection or login changes. */
    @Synchronized
    fun forgetAll() {
        clear()
        knownStoredIds.clear()
        lastActiveSessionId = null
    }

    private const val MAX_KNOWN_SESSIONS = 64
}
