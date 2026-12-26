package io.wutz.apollo.ui.analytics

import android.app.Application
import androidx.annotation.StringRes
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.wutz.apollo.R
import io.wutz.apollo.data.local.AnalyticsCacheStore
import io.wutz.apollo.data.local.DataScope
import io.wutz.apollo.data.model.AnalyticsResponse
import io.wutz.apollo.data.model.ModelsAnalyticsResponse
import io.wutz.apollo.data.remote.ApiClient
import io.wutz.apollo.data.remote.NetworkError
import io.wutz.apollo.data.remote.NetworkResult
import io.wutz.apollo.data.remote.safeApiCall
import io.wutz.apollo.ui.common.UiText
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

private val DAY_OPTIONS = listOf(7, 30, 90)

/**
 * Drives the Analytics screen (issue #537): historical usage + per-model stats
 * from `GET /api/analytics/usage` and `GET /api/analytics/models`.
 *
 * `days` selects the trailing window (7 / 30 / 90). `profile` is optional and
 * forwarded to the backend for multi-profile parity (#5) — `null` means the
 * active/default profile, matching the desktop `getManagementProfile()` default.
 */
data class AnalyticsUiState(
    val isLoading: Boolean = false,
    val days: Int = 30,
    val profile: String? = null,
    val usage: AnalyticsResponse? = null,
    val models: ModelsAnalyticsResponse? = null,
    // Issue #537 follow-up (B): the two endpoints have very different latencies —
    // /models is fast (~0.1s) while /usage runs the insights engine and can take
    // tens of seconds on a cold backend. Split the render so the fast half
    // (models + totals) shows immediately and the slow half (usage charts) streams
    // in behind a slim placeholder instead of holding the whole tab hostage.
    val usageLoading: Boolean = false,
    val errorMessage: UiText? = null,
)

class AnalyticsViewModel(
    application: Application,
    private val cacheStore: AnalyticsCacheStore = AnalyticsCacheStore(application),
) : AndroidViewModel(application) {
    private val _uiState = MutableStateFlow(AnalyticsUiState())
    val uiState: StateFlow<AnalyticsUiState> = _uiState.asStateFlow()

    private val api get() = ApiClient.hermesApi

    private var loadJob: Job? = null

    /** One day window of one server/profile: usage and costs are never shown or stored under another one. */
    private data class Window(
        val scope: DataScope?,
        val days: Int,
    )

    /** In-memory cache for instant tab switching. */
    private data class CacheEntry(
        val usage: AnalyticsResponse,
        val models: ModelsAnalyticsResponse?,
    )

    private val cache = mutableMapOf<Window, CacheEntry>()

    /** The window that the usage and models in [uiState] belong to. */
    private var shownWindow: Window? = null

    /**
     * Issue #537 follow-up (C): seed the in-memory cache from disk so a cold app launch renders last
     * session's analytics instantly, then refreshes. The read is async, so it never blocks the UI thread;
     * the first [load] falls back to an on-demand fetch if the seed hasn't landed yet.
     */
    private fun seedFromDisk(scope: DataScope?) {
        viewModelScope.launch {
            DAY_OPTIONS.forEach { days ->
                val window = Window(scope, days)
                val (usage, models) = cacheStore.load(days, _uiState.value.profile, scope) ?: return@forEach
                if (window !in cache) cache[window] = CacheEntry(usage, models)
            }
        }
    }

    /**
     * Called whenever the screen appears. This ViewModel outlives the screen, so the server or profile may have
     * changed meanwhile: then reload. Otherwise (rotation, coming back) keep what is already loaded.
     */
    fun loadForCurrentScope() {
        val state = _uiState.value
        val hasData = state.usage != null || state.models != null
        if (!hasData || shownWindow?.scope != cacheStore.currentScope()) load()
    }

    /** Reload both analytics endpoints for the current server/profile and [AnalyticsUiState.days]. */
    fun load() {
        loadJob?.cancel()
        val profile = _uiState.value.profile
        val window = Window(cacheStore.currentScope(), _uiState.value.days)
        if (window != shownWindow) {
            if (window.scope != shownWindow?.scope) seedFromDisk(window.scope)
            shownWindow = window
            _uiState.update { it.copy(usage = null, models = null) }
        }

        // Serve from cache instantly if available.
        cache[window]?.let { cached ->
            _uiState.update {
                it.copy(
                    isLoading = false,
                    usage = cached.usage,
                    models = cached.models,
                    usageLoading = false,
                    errorMessage = null,
                )
            }
            // Refresh in background silently.
            fetchAndCache(window, profile, showLoading = false)
            return
        }

        _uiState.update { it.copy(isLoading = true, usageLoading = true, errorMessage = null) }
        fetchAndCache(window, profile, showLoading = true)
    }

    /** False once the server or profile changed: a late response must not be filed under [window]. */
    private fun isScopeCurrent(window: Window): Boolean = cacheStore.currentScope() == window.scope

    /** Forgets the half-loaded window, so the next [loadForCurrentScope] starts over even back on its server. */
    private fun dropLoad() {
        shownWindow = null
    }

    private fun fetchAndCache(
        window: Window,
        profile: String?,
        showLoading: Boolean,
    ) {
        val days = window.days
        // [load] cancels this job before it shows another window, so the state below always belongs to [window].
        loadJob =
            viewModelScope.launch {
                // Issue #537 follow-up (B): fetch the two endpoints independently and
                // surface the fast one (/models, ~0.1s, carries the totals card) the
                // instant it lands, while /usage streams in behind a placeholder. The
                // usage call is what's slow on a cold backend, so we must not let it
                // block the models/totals render.
                val modelsResult = safeApiCall<ModelsAnalyticsResponse> { api.getModelsAnalytics(days, profile) }
                if (!isScopeCurrent(window)) return@launch dropLoad()
                val models = (modelsResult as? NetworkResult.Success)?.data
                if (models != null) {
                    // Surface models now; only fold it into the cache entry if we
                    // already have usage (otherwise the usage block below creates
                    // the full entry). Never bail the coroutine on a missing usage.
                    cache[window]?.let { existing -> cache[window] = existing.copy(models = models) }
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            models = models,
                            usageLoading = it.usage == null,
                            errorMessage = null,
                        )
                    }
                }

                // Now the slow usage call.
                val usageResult = safeApiCall<AnalyticsResponse> { api.getAnalytics(days, profile) }
                if (!isScopeCurrent(window)) return@launch dropLoad()
                val freshUsage = (usageResult as? NetworkResult.Success)?.data

                if (freshUsage != null) {
                    val finalModels = models ?: _uiState.value.models
                    cache[window] = CacheEntry(freshUsage, finalModels)
                    // Write-through to disk so a cold app launch stays instant (C).
                    cacheStore.save(days, profile, freshUsage, finalModels, window.scope)
                }
                // A failed refresh keeps this window's earlier usage on screen.
                val usage = freshUsage ?: _uiState.value.usage

                // Surface the REAL failure (HTTP code / connection / parse error)
                // instead of a generic string so the root cause is never hidden.
                val failure =
                    when {
                        usageResult is NetworkResult.Failure -> usageResult.error
                        modelsResult is NetworkResult.Failure -> modelsResult.error
                        else -> null
                    }
                val error =
                    when {
                        usage == null && models == null -> {
                            failure.rawOr(R.string.analytics_msg_load_failed)
                        }

                        usage == null -> {
                            failure.rawOr(R.string.analytics_msg_load_usage_failed)
                        }

                        models == null -> {
                            failure.rawOr(R.string.analytics_msg_load_models_failed)
                        }

                        else -> {
                            null
                        }
                    }
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        usage = usage,
                        models = models ?: it.models,
                        usageLoading = false,
                        errorMessage = error,
                    )
                }
                // Prefetch other day windows in the background.
                if (showLoading) {
                    prefetchOtherWindows(window, profile)
                }
            }
    }

    /** Prefetch the other two day windows silently so tab switching is instant. */
    private fun prefetchOtherWindows(
        current: Window,
        profile: String?,
    ) {
        DAY_OPTIONS.filter { it != current.days }.forEach { otherDays ->
            val window = current.copy(days = otherDays)
            if (window in cache) return@forEach
            viewModelScope.launch {
                val usageDeferred =
                    async { safeApiCall<AnalyticsResponse> { api.getAnalytics(otherDays, profile) } }
                val modelsDeferred =
                    async { safeApiCall<ModelsAnalyticsResponse> { api.getModelsAnalytics(otherDays, profile) } }
                val usageResult = (usageDeferred.await() as? NetworkResult.Success)?.data
                val modelsResult = (modelsDeferred.await() as? NetworkResult.Success)?.data
                if (usageResult != null && isScopeCurrent(window)) {
                    cache[window] = CacheEntry(usageResult, modelsResult)
                }
            }
        }
    }

    /** Change the trailing window and reload. */
    fun setDays(days: Int) {
        if (days == _uiState.value.days) return
        _uiState.update { it.copy(days = days) }
        load()
    }
}

/** The real network failure stays raw (never hidden behind a generic text); the fallback is localized. */
private fun NetworkError?.rawOr(
    @StringRes fallback: Int,
): UiText = this?.message?.let(UiText::raw) ?: UiText.res(fallback)
