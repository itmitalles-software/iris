package io.wutz.apollo.data.local

import android.content.Context
import android.content.SharedPreferences
import androidx.annotation.VisibleForTesting
import io.wutz.apollo.data.model.SessionListResponse
import io.wutz.apollo.data.remote.OkHttpProvider
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer

/**
 * Lightweight disk cache for the initial page of sessions.
 * Persists the first page JSON to SharedPreferences so the History screen
 * can render instantly even after app kill / process death.
 *
 * Writes (JSON encoding plus the preferences edit) run off the main thread, one
 * at a time in call order, so a later [remove] or [clear] is never overtaken by
 * an earlier [put]. [get] stays synchronous: it runs once per process, on the
 * first History load after start.
 */
object SessionListCacheStore {
    private const val PREFS_NAME = "hermes_sessions_cache"
    private const val KEY_PREFIX = "sessions_page_"
    private const val MAX_STORED_KEYS = 20

    /** Write order of the stored pages (oldest first); outside [KEY_PREFIX], so not a page itself. */
    private const val KEY_ORDER = "sessions_order"
    private val orderSerializer = ListSerializer(String.serializer())

    @Volatile
    private var prefs: SharedPreferences? = null

    private val writeScope = CoroutineScope(SupervisorJob())

    @Volatile
    private var writeDispatcher: CoroutineDispatcher = Dispatchers.IO.limitedParallelism(1)

    fun init(context: Context) {
        if (prefs == null) {
            synchronized(this) {
                if (prefs == null) {
                    prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                }
            }
        }
    }

    fun get(key: String): SessionListResponse? {
        val p = prefs ?: return null
        val raw = p.getString(KEY_PREFIX + key, null) ?: return null
        return try {
            OkHttpProvider.json.decodeFromString<SessionListResponse>(raw)
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Stores [data] as the most recently written page. Beyond [MAX_STORED_KEYS] pages the least
     * recently written ones are evicted (pages from before the order index count as the oldest),
     * so the page just written, typically the one on screen, always survives.
     */
    fun put(
        key: String,
        data: SessionListResponse,
    ) {
        val p = prefs ?: return
        write {
            try {
                val json = OkHttpProvider.json.encodeToString(SessionListResponse.serializer(), data)
                val entryKey = KEY_PREFIX + key
                val stored = p.all.keys.filterTo(LinkedHashSet()) { it.startsWith(KEY_PREFIX) && it != entryKey }
                val ordered = readOrder(p).filter { it in stored }
                val oldestFirst = (stored - ordered.toSet()).toList() + ordered
                val evictCount = (oldestFirst.size - MAX_STORED_KEYS + 1).coerceAtLeast(0)
                val editor = p.edit()
                oldestFirst.take(evictCount).forEach(editor::remove)
                editor
                    .putString(entryKey, json)
                    .putString(KEY_ORDER, encodeOrder(oldestFirst.drop(evictCount) + entryKey))
                    .apply()
            } catch (_: Exception) {
                // Ignore serialization issues on cache save
            }
        }
    }

    fun remove(key: String) {
        val p = prefs ?: return
        write {
            val entryKey = KEY_PREFIX + key
            p
                .edit()
                .remove(entryKey)
                .putString(KEY_ORDER, encodeOrder(readOrder(p) - entryKey))
                .apply()
        }
    }

    fun clear() {
        val p = prefs ?: return
        write { p.edit().clear().apply() }
    }

    private fun readOrder(p: SharedPreferences): List<String> =
        p
            .getString(KEY_ORDER, null)
            ?.let { raw -> runCatching { OkHttpProvider.json.decodeFromString(orderSerializer, raw) }.getOrNull() }
            .orEmpty()

    private fun encodeOrder(order: List<String>): String = OkHttpProvider.json.encodeToString(orderSerializer, order)

    private fun write(block: () -> Unit) {
        writeScope.launch(writeDispatcher) { block() }
    }

    /** Swap the preferences; writes then run inline on [dispatcher] (unconfined by default). */
    @VisibleForTesting
    internal fun resetForTesting(
        testPrefs: SharedPreferences? = null,
        dispatcher: CoroutineDispatcher = Dispatchers.Unconfined,
    ) {
        synchronized(this) {
            prefs = testPrefs
            writeDispatcher = dispatcher
        }
    }
}
