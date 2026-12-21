package io.wutz.apollo.ui.sessions

import io.wutz.apollo.data.model.SessionInfo
import io.wutz.apollo.data.remote.NetworkError

/**
 * True for a row of the unified list that belongs to a profile other than [activeProfile]. A row
 * without a profile tag (the plain list, older servers) always belongs to the active scope.
 */
internal fun SessionInfo.isOfOtherProfile(activeProfile: String): Boolean =
    !profile.isNullOrBlank() && profile != activeProfile

/** The server does not know the route: HTTP 404 (unknown path) or 405 (path exists, other methods only). */
internal fun NetworkError.isMissingRoute(): Boolean = this is NetworkError.Http && (code == 404 || code == 405)
