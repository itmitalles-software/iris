package io.wutz.apollo.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import io.wutz.apollo.theme.presets.IrisTheme
import io.wutz.apollo.theme.presets.irisNeutralPalette
import io.wutz.apollo.theme.presets.irisPalette
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * How the Iris preset picks its accent (owner request 2026-12-21).
 * - [NEUTRAL] (default): the neutral base accent ([irisBaseScheme]) everywhere; the highlighted drawer
 *   destination is pastel purple ([irisMenuHighlight]). Stored as "RAINBOW", its name until 2026-12-24.
 * - [COLORFUL]: the five [ColorfulAccentHues] are spread evenly over the app's
 *   destinations, one accent per screen ([AccentScope]); Chat is grey.
 * - [CUSTOM]: one accent everywhere, generated from the user's hue.
 */
@Serializable
enum class AccentMode {
    @SerialName("RAINBOW")
    NEUTRAL,
    COLORFUL,
    CUSTOM,
}

/**
 * Iris purple (HSV hue): where the custom slider starts. The base accent itself is neutral.
 */
const val DEFAULT_ACCENT_HUE = 275

/** The accent mode of a fresh install. */
val DEFAULT_ACCENT_MODE: AccentMode = AccentMode.NEUTRAL

/**
 * The colorful mode in assignment order: cyan, yellow, purple, green, orange (HSV hues). They are the
 * rainbow's own colors, so a real yellow, a bright green and a light orange (owner feedback 2026-12-21).
 */
val ColorfulAccentHues: List<Int> = listOf(180, 60, 275, 120, 30)

/** Slot of a grey accent: Chat in [AccentMode.COLORFUL]. */
const val NEUTRAL_ACCENT_SLOT = -1

/** Slot of screens that keep the app's base accent in every mode, e.g. sign-in. */
const val BASE_ACCENT_SLOT = -2

/** Accent state of the Iris preset; null in the composition when another preset or Material You is active. */
@Immutable
data class IrisAccentState(
    val mode: AccentMode,
    val hue: Int,
    val dark: Boolean,
)

val LocalIrisAccent = staticCompositionLocalOf<IrisAccentState?> { null }

/** Iris color scheme of one accent hue in the given mode. */
internal fun irisScheme(
    hue: Int,
    dark: Boolean,
): ColorScheme = requireNotNull(irisPalette(hue).schemeFor(dark))

/** The base accent of [AccentMode.NEUTRAL] and [AccentMode.COLORFUL]: white-grey in dark mode, granite in light mode. */
internal fun irisBaseScheme(dark: Boolean): ColorScheme = requireNotNull(IrisTheme.schemeFor(dark))

/** Iris color scheme with a grey accent in the given mode. */
internal fun irisNeutralScheme(dark: Boolean): ColorScheme = requireNotNull(irisNeutralPalette().schemeFor(dark))

/** The hue a colorful accent slot stands for (slots wrap around). */
fun colorfulAccentHue(slot: Int): Int = ColorfulAccentHues[slot.mod(ColorfulAccentHues.size)]

/**
 * Re-provides [MaterialTheme] with the accent families of [slot] while Iris runs in
 * [AccentMode.COLORFUL]: a colorful slot, [NEUTRAL_ACCENT_SLOT] for grey, while
 * [BASE_ACCENT_SLOT] keeps the base accent. Neutrals, status colors, typography and
 * shapes do not change. In every other case (neutral, custom accent, other presets,
 * Material You) it only shows [content].
 */
@Composable
fun AccentScope(
    slot: Int,
    content: @Composable () -> Unit,
) {
    val accent = LocalIrisAccent.current
    if (accent == null || accent.mode != AccentMode.COLORFUL || slot == BASE_ACCENT_SLOT) {
        content()
        return
    }
    MaterialTheme(
        colorScheme =
            if (slot == NEUTRAL_ACCENT_SLOT) {
                irisNeutralScheme(accent.dark)
            } else {
                irisScheme(colorfulAccentHue(slot), accent.dark)
            },
        typography = MaterialTheme.typography,
        shapes = MaterialTheme.shapes,
        content = content,
    )
}

/** Fill and content color of a highlighted surface. */
@Immutable
data class AccentFill(
    val container: Color,
    val content: Color,
)

/** The pastel purple of the selected drawer destination (owner request 2026-12-24: not garish). */
internal fun menuHighlight(dark: Boolean): AccentFill =
    if (dark) {
        AccentFill(container = Color(0xFFC9B8E3), content = Color(0xFF241A33))
    } else {
        AccentFill(container = Color(0xFFE3D8F3), content = Color(0xFF2E2140))
    }

/** The selected drawer destination in [AccentMode.NEUTRAL]; null in every other mode, preset or Material You. */
@Composable
fun irisMenuHighlight(): AccentFill? {
    val accent = LocalIrisAccent.current ?: return null
    if (accent.mode != AccentMode.NEUTRAL) return null
    return menuHighlight(accent.dark)
}

/** A full Iris scheme for a hue in the current mode, e.g. for the live accent preview in Settings. */
@Composable
fun irisPreviewScheme(hue: Int): ColorScheme? {
    val accent = LocalIrisAccent.current ?: return null
    return irisScheme(hue, accent.dark)
}

/** Colors for a rainbow track over the whole hue circle (0..360). */
fun hueRainbow(): List<Color> = (0..360 step 30).map { hueSwatch(it) }
