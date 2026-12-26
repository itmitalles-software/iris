package io.wutz.apollo.ui.skills.components

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import io.wutz.apollo.R
import io.wutz.apollo.ui.common.StatusBadge
import io.wutz.apollo.ui.common.StatusBadgeType

/** Localized name of a skill source; `agent` covers skills written by the agent or by hand. */
@Composable
internal fun skillSourceLabel(source: String): String =
    when (source) {
        "hub" -> stringResource(R.string.skills_source_badge_hub)
        "bundled", "built-in" -> stringResource(R.string.skills_source_badge_builtin)
        "optional" -> stringResource(R.string.skills_source_badge_optional)
        "external" -> stringResource(R.string.skills_source_badge_external)
        "agent" -> stringResource(R.string.skills_source_badge_agent)
        else -> source
    }

@Composable
internal fun SourceBadge(
    source: String,
    modifier: Modifier = Modifier,
) {
    StatusBadge(
        text = skillSourceLabel(source),
        status = if (source == "hub") StatusBadgeType.INFO else StatusBadgeType.NEUTRAL,
        modifier = modifier,
    )
}
