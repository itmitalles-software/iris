package io.wutz.apollo.ui.achievements

import androidx.lifecycle.ViewModel
import io.wutz.apollo.R
import io.wutz.apollo.data.local.SwrCache
import io.wutz.apollo.data.model.Achievement
import io.wutz.apollo.data.model.AchievementsResponse
import io.wutz.apollo.data.model.RecentUnlock
import io.wutz.apollo.data.remote.ApiClient
import io.wutz.apollo.data.remote.safeApiCall
import io.wutz.apollo.ui.common.ToastHost
import io.wutz.apollo.ui.common.clearToast
import io.wutz.apollo.ui.common.currentDataScopeOrNull
import io.wutz.apollo.ui.common.safeLaunchLoad
import io.wutz.apollo.ui.common.safeLaunchSwrLoad
import io.wutz.apollo.ui.common.toUiText
import io.wutz.apollo.util.UiText
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

data class AchievementsUiState(
    val isLoading: Boolean = false,
    val achievements: List<Achievement> = emptyList(),
    val unlockedCount: Int = 0,
    val discoveredCount: Int = 0,
    val secretCount: Int = 0,
    val totalCount: Int = 0,
    val isStale: Boolean = false,
    val generatedAt: Long? = null,
    val errorMessage: UiText? = null,
    // Scan status
    val scanState: String = "idle",
    val scanLastError: String? = null,
    val scanLastDurationMs: Long? = null,
    val scanRunCount: Int = 0,
    // Recent unlocks
    val recentUnlocks: List<RecentUnlock> = emptyList(),
    // Filters
    val categories: List<String> = emptyList(),
    val activeCategory: String? = null,
    val activeState: String? = null,
    // Action states
    val isRescanning: Boolean = false,
    val isResetting: Boolean = false,
    val toastMessage: UiText? = null,
)

class AchievementsViewModel :
    ViewModel(),
    ToastHost {
    private val _uiState = MutableStateFlow(AchievementsUiState())
    val uiState: StateFlow<AchievementsUiState> = _uiState.asStateFlow()

    private val api get() = ApiClient.hermesApi
    private val achievementsCache = SwrCache<String, AchievementsResponse>()

    fun clearScopeOwnedState() {
        _uiState.update {
            it.copy(
                isLoading = false,
                achievements = emptyList(),
                unlockedCount = 0,
                discoveredCount = 0,
                secretCount = 0,
                totalCount = 0,
                categories = emptyList(),
                recentUnlocks = emptyList(),
                errorMessage = null,
            )
        }
    }

    fun loadAchievements(forceRefresh: Boolean = false) {
        safeLaunchSwrLoad(
            cache = achievementsCache,
            forceRefresh = forceRefresh,
            onCacheHit = { data ->
                val categories =
                    data.achievements
                        ?.mapNotNull { it.category }
                        ?.distinct()
                        ?.sorted() ?: emptyList()
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        achievements = data.achievements.orEmpty(),
                        unlockedCount = data.unlockedCount,
                        discoveredCount = data.discoveredCount,
                        secretCount = data.secretCount,
                        totalCount = data.totalCount,
                        isStale = data.isStale,
                        generatedAt = data.generatedAt,
                        scanState = data.scanMeta?.status?.state ?: "idle",
                        scanLastError = data.scanMeta?.status?.lastError,
                        scanLastDurationMs = data.scanMeta?.status?.lastDurationMs,
                        scanRunCount = data.scanMeta?.status?.runCount ?: 0,
                        categories = categories,
                        errorMessage = null,
                    )
                }
            },
            apiCall = { safeApiCall { api.getAchievements() } },
            onStart = {
                _uiState.update { it.copy(isLoading = true, errorMessage = null) }
            },
            onSuccess = { data ->
                val categories =
                    data.achievements
                        ?.mapNotNull { it.category }
                        ?.distinct()
                        ?.sorted() ?: emptyList()
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        achievements = data.achievements.orEmpty(),
                        unlockedCount = data.unlockedCount,
                        discoveredCount = data.discoveredCount,
                        secretCount = data.secretCount,
                        totalCount = data.totalCount,
                        isStale = data.isStale,
                        generatedAt = data.generatedAt,
                        scanState = data.scanMeta?.status?.state ?: "idle",
                        scanLastError = data.scanMeta?.status?.lastError,
                        scanLastDurationMs = data.scanMeta?.status?.lastDurationMs,
                        scanRunCount = data.scanMeta?.status?.runCount ?: 0,
                        categories = categories,
                    )
                }
            },
            onError = { errorMsg ->
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        errorMessage = UiText.res(R.string.achievements_msg_load_failed, errorMsg.toUiText()),
                    )
                }
            },
        )
    }

    fun loadRecentUnlocks() {
        safeLaunchLoad(
            apiCall = { safeApiCall { api.getRecentUnlocks() } },
            onStart = { /* silent background refresh */ },
            onSuccess = { unlocks ->
                _uiState.update { it.copy(recentUnlocks = unlocks) }
            },
            onError = { /* silent — recent unlocks is non-critical */ },
        )
    }

    fun rescan() {
        val requestScope = currentDataScopeOrNull()
        safeLaunchLoad(
            apiCall = { safeApiCall { api.rescanAchievements() } },
            onStart = {
                _uiState.update { it.copy(isRescanning = true) }
            },
            onSuccess = { data ->
                val categories =
                    data.achievements
                        ?.mapNotNull { it.category }
                        ?.distinct()
                        ?.sorted() ?: emptyList()
                // A successful rescan is a mutation: publish the fresh payload into the
                // scoped cache, otherwise the next SWR revisit replays the pre-rescan list.
                val currentScope = currentDataScopeOrNull()
                if (requestScope != null && currentScope == requestScope) {
                    achievementsCache.put(requestScope.scopedKey("default"), data)
                }
                _uiState.update {
                    it.copy(
                        isRescanning = false,
                        achievements = data.achievements.orEmpty(),
                        unlockedCount = data.unlockedCount,
                        discoveredCount = data.discoveredCount,
                        secretCount = data.secretCount,
                        totalCount = data.totalCount,
                        isStale = data.isStale,
                        generatedAt = data.generatedAt,
                        scanState = data.scanMeta?.status?.state ?: "idle",
                        scanLastError = data.scanMeta?.status?.lastError,
                        scanLastDurationMs = data.scanMeta?.status?.lastDurationMs,
                        scanRunCount = data.scanMeta?.status?.runCount ?: 0,
                        categories = categories,
                        toastMessage = UiText.res(R.string.achievements_msg_rescan_complete),
                    )
                }
            },
            onError = { errorMsg ->
                _uiState.update {
                    it.copy(
                        isRescanning = false,
                        toastMessage = UiText.failure(R.string.achievements_msg_rescan_failed, errorMsg.toUiText()),
                    )
                }
            },
        )
    }

    fun resetState() {
        safeLaunchLoad(
            apiCall = { safeApiCall { api.resetAchievementState() } },
            onStart = {
                _uiState.update { it.copy(isResetting = true) }
            },
            onSuccess = {
                // After reset, clear everything and reload
                _uiState.update {
                    AchievementsUiState(
                        isLoading = true,
                        toastMessage = UiText.res(R.string.achievements_msg_reset_done),
                    )
                }
                loadAchievements(forceRefresh = true)
            },
            onError = { errorMsg ->
                _uiState.update {
                    it.copy(
                        isResetting = false,
                        toastMessage = UiText.failure(R.string.achievements_msg_reset_failed, errorMsg.toUiText()),
                    )
                }
            },
        )
    }

    /** The "All" chip selects an empty value, which means no filter. */
    fun setActiveCategory(category: String?) {
        _uiState.update { it.copy(activeCategory = category?.ifEmpty { null }) }
    }

    fun setActiveState(state: String?) {
        _uiState.update { it.copy(activeState = state?.ifEmpty { null }) }
    }

    override fun clearToast() {
        _uiState.clearToast { copy(toastMessage = it) }
    }
}
