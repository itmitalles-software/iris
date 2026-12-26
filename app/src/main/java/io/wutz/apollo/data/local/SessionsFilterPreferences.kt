package io.wutz.apollo.data.local

import android.content.Context
import android.content.SharedPreferences
import androidx.annotation.VisibleForTesting

/**
 * Local History filter choices that survive a restart. Only the "All profiles" switch lives here; the
 * other History filters (source, project, grouping) are per visit by design.
 */
interface SessionsFilterPreferences {
    fun getAllProfiles(): Boolean

    fun setAllProfiles(enabled: Boolean)
}

/** Backed by plain SharedPreferences: a UI switch, not a credential or a cache of server data. */
object SessionsFilterPreferencesStore : SessionsFilterPreferences {
    private const val PREFS_NAME = "iris_sessions_filters"
    private const val KEY_ALL_PROFILES = "all_profiles"

    @Volatile
    private var prefs: SharedPreferences? = null

    fun init(context: Context) {
        if (prefs == null) {
            synchronized(this) {
                if (prefs == null) {
                    prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                }
            }
        }
    }

    @VisibleForTesting
    internal fun resetForTesting(testPrefs: SharedPreferences? = null) {
        synchronized(this) { prefs = testPrefs }
    }

    // Before init (unit tests, very early start) the switch is off: the default list is the safe one.
    override fun getAllProfiles(): Boolean = prefs?.getBoolean(KEY_ALL_PROFILES, false) ?: false

    override fun setAllProfiles(enabled: Boolean) {
        prefs?.edit()?.putBoolean(KEY_ALL_PROFILES, enabled)?.apply()
    }
}

class InMemorySessionsFilterPreferences(
    private var allProfiles: Boolean = false,
) : SessionsFilterPreferences {
    override fun getAllProfiles(): Boolean = allProfiles

    override fun setAllProfiles(enabled: Boolean) {
        allProfiles = enabled
    }
}
