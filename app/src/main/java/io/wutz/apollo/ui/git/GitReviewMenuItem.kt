package io.wutz.apollo.ui.git

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Difference
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.wutz.apollo.GitReviewKey
import io.wutz.apollo.NavigationController
import io.wutz.apollo.R
import io.wutz.apollo.data.local.AuthManager
import io.wutz.apollo.data.remote.ApiClient
import io.wutz.apollo.data.remote.NetworkResult
import io.wutz.apollo.data.remote.safeApiCall
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * Whether a server offers the git routes, per base URL. Unknown until probed; a probe that fails
 * for another reason (offline, auth, 5xx) leaves it unknown, so the next menu opening retries.
 */
internal object GitReviewSupport {
    /**
     * A path that is not a repository: status answers `null` without touching any user files.
     * A server without the route answers 404 (`hermes serve`) or 405.
     */
    private const val PROBE_PATH = "/"

    private val _supported = MutableStateFlow<Map<String, Boolean>>(emptyMap())
    val supported: StateFlow<Map<String, Boolean>> = _supported.asStateFlow()

    suspend fun probe(baseUrl: String) {
        if (baseUrl.isBlank() || _supported.value.containsKey(baseUrl.trimEnd('/'))) return
        when (val result = safeApiCall(retries = 0) { ApiClient.hermesApi.getGitStatus(PROBE_PATH) }) {
            is NetworkResult.Success -> record(baseUrl, true)
            is NetworkResult.Failure -> if (result.error.isMissingRoute()) record(baseUrl, false)
        }
    }

    fun markUnsupported(baseUrl: String) = record(baseUrl, false)

    internal fun record(
        baseUrl: String,
        supported: Boolean,
    ) {
        _supported.update { it + (baseUrl.trimEnd('/') to supported) }
    }

    internal fun reset() {
        _supported.value = emptyMap()
    }
}

/**
 * "Changes" entry of the chat session menu (issue #35). Shown only once the server is known to
 * offer the git routes; disabled until the chat has a stored session.
 */
@Composable
fun GitReviewMenuItem(
    sessionId: String?,
    onDismissMenu: () -> Unit,
) {
    val baseUrl by AuthManager.baseUrlFlow.collectAsStateWithLifecycle()
    val supported by GitReviewSupport.supported.collectAsStateWithLifecycle()
    LaunchedEffect(baseUrl) { GitReviewSupport.probe(baseUrl) }
    if (supported[baseUrl.trimEnd('/')] != true) return
    GitReviewMenuItemContent(
        enabled = sessionId != null,
        onClick = {
            onDismissMenu()
            sessionId?.let { NavigationController.navigateTo(GitReviewKey(it)) }
        },
    )
}

@Composable
internal fun GitReviewMenuItemContent(
    enabled: Boolean,
    onClick: () -> Unit,
) {
    DropdownMenuItem(
        text = { Text(stringResource(R.string.git_review_menu_item)) },
        leadingIcon = { Icon(imageVector = Icons.Filled.Difference, contentDescription = null) },
        enabled = enabled,
        onClick = onClick,
        modifier = Modifier.testTag("chat_menu_git_review"),
    )
}
