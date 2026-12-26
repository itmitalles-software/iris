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
 * - [NEUTRAL] (default): the neutral base accent ([irisBaseScheme]) everywhere, also for the selected
 *   drawer destination. Stored as "RAINBOW", its name until 2026-12-24.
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

/**
 * The rainbow of the illustrations, red to violet: vivid on black, darker on white, so that
 * every stop (yellow above all) stays visible on its background.
 */
fun irisArtRainbow(dark: Boolean): List<Color> = if (dark) ArtRainbowDark else ArtRainbowLight

private val ArtRainbowDark =
    listOf(0xFFFF4B47, 0xFFFE8000, 0xFFFCFC00, 0xFF49F942, 0xFF00FDFD, 0xFF3D76FF, 0xFFA250FF).map(::Color)

private val ArtRainbowLight =
    listOf(0xFFD92B20, 0xFFC96100, 0xFFA88400, 0xFF2E8B2E, 0xFF008A97, 0xFF2B5BE0, 0xFF8A3FD9).map(::Color)

/** A full Iris scheme for a hue in the current mode, e.g. for the live accent preview in Settings. */
@Composable
fun irisPreviewScheme(hue: Int): ColorScheme? {
    val accent = LocalIrisAccent.current ?: return null
    return irisScheme(hue, accent.dark)
}

/** Colors for a rainbow track over the whole hue circle (0..360). */
fun hueRainbow(): List<Color> = (0..360 step 30).map { hueSwatch(it) }
