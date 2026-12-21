package io.wutz.apollo.ui.chat

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import io.wutz.apollo.ui.sessions.components.contrastRatio

/** Contrast that the time, copy icon and token count on a filled bubble must keep (WCAG AA for small text). */
internal const val BUBBLE_META_MIN_CONTRAST = 4.5f

private const val BUBBLE_META_ALPHA_STEP = 0.05f

/**
 * The colour for secondary text or icons on a filled bubble: [content] at [preferredAlpha], raised towards
 * full strength only as far as needed to keep [BUBBLE_META_MIN_CONTRAST] against [container]. On the Iris
 * light bubble the content colour itself only just reaches 4.5:1, so there it stays at full strength.
 */
internal fun secondaryOnBubble(
    content: Color,
    container: Color,
    preferredAlpha: Float,
): Color {
    var alpha = preferredAlpha
    while (alpha < 1f) {
        val candidate = content.copy(alpha = alpha)
        if (contrastRatio(candidate.compositeOver(container), container) >= BUBBLE_META_MIN_CONTRAST) return candidate
        alpha = minOf(1f, alpha + BUBBLE_META_ALPHA_STEP)
    }
    return content
}
