package io.wutz.apollo.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import io.wutz.apollo.theme.presets.irisPalette
import kotlinx.serialization.Serializable

/**
 * How the Iris preset picks its accent (owner request 2026-12-21).
 * - [COLORFUL] (default): the five [ColorfulAccentHues] are spread evenly over the
 *   app's destinations, one accent per screen ([AccentScope]).
 * - [CUSTOM]: one accent everywhere, generated from the user's hue.
 */
@Serializable
enum class AccentMode { COLORFUL, CUSTOM }

/** Hue the custom accent starts from; it is remembered while [AccentMode.COLORFUL] is active. */
const val DEFAULT_ACCENT_HUE = 210

/** The colorful default in assignment order: cyan, yellow, purple, green, orange (HSV hues). */
val ColorfulAccentHues: List<Int> = listOf(187, 48, 275, 140, 28)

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

/** The hue a colorful accent slot stands for (slots wrap around). */
fun colorfulAccentHue(slot: Int): Int = ColorfulAccentHues[slot.mod(ColorfulAccentHues.size)]

/**
 * Re-provides [MaterialTheme] with the accent families of [slot] while Iris runs in
 * [AccentMode.COLORFUL]. Neutrals, status colors, typography and shapes do not change.
 * In every other case (custom accent, other presets, Material You) it only shows [content].
 */
@Composable
fun AccentScope(
    slot: Int,
    content: @Composable () -> Unit,
) {
    val accent = LocalIrisAccent.current
    if (accent == null || accent.mode != AccentMode.COLORFUL) {
        content()
        return
    }
    MaterialTheme(
        colorScheme = irisScheme(colorfulAccentHue(slot), accent.dark),
        typography = MaterialTheme.typography,
        shapes = MaterialTheme.shapes,
        content = content,
    )
}

/**
 * The text/icon ("ink") color of [slot] when the colorful accent is active, or null
 * when every screen shares the current primary.
 */
@Composable
fun colorfulAccentInk(slot: Int): Color? {
    val accent = LocalIrisAccent.current ?: return null
    if (accent.mode != AccentMode.COLORFUL) return null
    return irisScheme(colorfulAccentHue(slot), accent.dark).primary
}

/** A full Iris scheme for a hue in the current mode, e.g. for the live accent preview in Settings. */
@Composable
fun irisPreviewScheme(hue: Int): ColorScheme? {
    val accent = LocalIrisAccent.current ?: return null
    return irisScheme(hue, accent.dark)
}

/** Colors for a rainbow track over the whole hue circle (0..360). */
fun hueRainbow(): List<Color> = (0..360 step 30).map { hueSwatch(it) }
