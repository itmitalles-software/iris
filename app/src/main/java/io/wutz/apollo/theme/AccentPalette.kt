package io.wutz.apollo.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import kotlin.math.atan2
import kotlin.math.cbrt
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin

/**
 * The accent roles of one hue: the primary/secondary/tertiary families, their fixed
 * roles and the inverse primary. Neutral roles (surfaces, outlines) and status colors
 * stay with the preset; only the accent comes from here.
 */
internal data class AccentRoles(
    val primary: Color,
    val onPrimary: Color,
    val primaryContainer: Color,
    val onPrimaryContainer: Color,
    val secondary: Color,
    val onSecondary: Color,
    val secondaryContainer: Color,
    val onSecondaryContainer: Color,
    val tertiary: Color,
    val onTertiary: Color,
    val tertiaryContainer: Color,
    val onTertiaryContainer: Color,
    val primaryFixed: Color,
    val primaryFixedDim: Color,
    val onPrimaryFixed: Color,
    val onPrimaryFixedVariant: Color,
    val secondaryFixed: Color,
    val secondaryFixedDim: Color,
    val onSecondaryFixed: Color,
    val onSecondaryFixedVariant: Color,
    val tertiaryFixed: Color,
    val tertiaryFixedDim: Color,
    val onTertiaryFixed: Color,
    val onTertiaryFixedVariant: Color,
    val inversePrimary: Color,
)

/** The neutral context an accent must hold contrast against (the preset's surface and outline). */
internal data class AccentNeutrals(
    val surface: Color,
    val outline: Color,
    val inverseSurface: Color,
)

/**
 * Derives a complete, contrast-checked Material 3 accent family from one hue.
 *
 * ## Color model
 * The user picks a hue on the familiar HSV rainbow (0..359, 0 = red, 60 = yellow,
 * 180 = cyan, 270 = purple). That hue is converted once into the perceptual
 * [OKLCH](https://bottosson.github.io/posts/oklab/) hue of the fully saturated sRGB
 * color, so the generated palette looks like the color under the slider thumb.
 * All tones are then built in OKLCH at that fixed hue: lightness `L` (0..1) plays
 * the role of a Material tone, chroma is capped per role and always reduced to the
 * largest value that still fits the sRGB gamut at that `L` (binary search), so the hue
 * never shifts while a tone is clipped.
 *
 * ## Contrast correction
 * Lightness alone does not guarantee WCAG contrast (yellow at `L = 0.6` is far lighter
 * than blue at `L = 0.6`). Every role therefore starts at a target lightness and walks
 * darker or lighter in small steps until the WCAG 2 contrast ratio against its
 * counterpart reaches the theme contract ([TEXT_CONTRAST] for text, [GRAPHIC_CONTRAST]
 * for boundaries), measured on the final 8-bit color:
 * - light mode: `primary` is the darkest-needed "ink" that reads on white and carries
 *   white `onPrimary`; `primaryContainer` is the vivid fill of the hue (near its chroma
 *   peak) with a near-black `onPrimaryContainer`;
 * - dark mode: `primary` is a light tone around `L = 0.8` with a dark `onPrimary`;
 *   containers are dark, low-chroma tints with light content;
 * - `secondary` is the same hue with less chroma, `tertiary` the hue turned by
 *   [TERTIARY_ROTATION] degrees;
 * - fixed roles do not depend on the mode (Material 3 contract).
 *
 * `ThemeAccentPaletteTest` sweeps every hue in both modes against the same thresholds
 * as the shipped presets.
 */
internal fun accentRoles(
    hue: Int,
    dark: Boolean,
    neutrals: AccentNeutrals,
): AccentRoles {
    val h = oklchHueOf(hue)
    val ht = (h + TERTIARY_ROTATION) % 360.0
    val fixed = fixedRoles(h, ht)
    return if (dark) darkRoles(h, ht, neutrals, fixed) else lightRoles(h, ht, neutrals, fixed)
}

/** The fully saturated sRGB color of an HSV hue, e.g. for the rainbow slider and its thumb. */
fun hueSwatch(hue: Int): Color = Color.hsv(normalizeHue(hue).toFloat(), 1f, 1f)

/** Wraps any integer onto the hue circle 0..359. */
fun normalizeHue(hue: Int): Int = hue.mod(360)

internal const val TEXT_CONTRAST = 4.5f
internal const val GRAPHIC_CONTRAST = 3f
private const val MARGIN = 0.1f
private const val TERTIARY_ROTATION = 60.0
private const val STEP = 0.005

private fun lightRoles(
    h: Double,
    ht: Double,
    n: AccentNeutrals,
    fixed: FixedRoles,
): AccentRoles {
    val white = n.surface
    val primary = walk(h, 0.70, 0.30, -STEP) { it.contrastWith(white) >= TEXT_CONTRAST + MARGIN }
    val onPrimary = white
    val onPrimaryContainer = tone(h, 0.20, 0.05)
    val primaryContainer = vividFill(h, onPrimaryContainer)
    val secondary = walk(h, 0.62, 0.08, -STEP) { it.contrastWith(white) >= TEXT_CONTRAST + MARGIN }
    val onSecondaryContainer = tone(h, 0.24, 0.04)
    val secondaryContainer =
        walk(h, 0.94, 0.035, STEP) {
            it.contrastWith(primary) >= GRAPHIC_CONTRAST + MARGIN &&
                it.contrastWith(n.outline) >= GRAPHIC_CONTRAST + MARGIN &&
                it.contrastWith(onSecondaryContainer) >= TEXT_CONTRAST + MARGIN
        }
    val tertiary = walk(ht, 0.66, 0.14, -STEP) { it.contrastWith(white) >= TEXT_CONTRAST + MARGIN }
    val onTertiaryContainer = tone(ht, 0.24, 0.05)
    val tertiaryContainer =
        walk(ht, 0.93, 0.05, STEP) { it.contrastWith(onTertiaryContainer) >= TEXT_CONTRAST + MARGIN }
    val inversePrimary = walk(h, 0.80, 0.16, STEP) { it.contrastWith(n.inverseSurface) >= TEXT_CONTRAST + MARGIN }
    return AccentRoles(
        primary = primary,
        onPrimary = onPrimary,
        primaryContainer = primaryContainer,
        onPrimaryContainer = onPrimaryContainer,
        secondary = secondary,
        onSecondary = white,
        secondaryContainer = secondaryContainer,
        onSecondaryContainer = onSecondaryContainer,
        tertiary = tertiary,
        onTertiary = white,
        tertiaryContainer = tertiaryContainer,
        onTertiaryContainer = onTertiaryContainer,
        primaryFixed = fixed.primaryFixed,
        primaryFixedDim = fixed.primaryFixedDim,
        onPrimaryFixed = fixed.onPrimaryFixed,
        onPrimaryFixedVariant = fixed.onPrimaryFixedVariant,
        secondaryFixed = fixed.secondaryFixed,
        secondaryFixedDim = fixed.secondaryFixedDim,
        onSecondaryFixed = fixed.onSecondaryFixed,
        onSecondaryFixedVariant = fixed.onSecondaryFixedVariant,
        tertiaryFixed = fixed.tertiaryFixed,
        tertiaryFixedDim = fixed.tertiaryFixedDim,
        onTertiaryFixed = fixed.onTertiaryFixed,
        onTertiaryFixedVariant = fixed.onTertiaryFixedVariant,
        inversePrimary = inversePrimary,
    )
}

private fun darkRoles(
    h: Double,
    ht: Double,
    n: AccentNeutrals,
    fixed: FixedRoles,
): AccentRoles {
    val black = n.surface
    val primary = walk(h, 0.80, 0.16, STEP) { it.contrastWith(black) >= TEXT_CONTRAST + MARGIN }
    val onPrimary = walk(h, 0.24, 0.06, -STEP) { it.contrastWith(primary) >= TEXT_CONTRAST + MARGIN }
    val onPrimaryContainer = tone(h, 0.93, 0.05)
    val primaryContainer =
        walk(h, 0.32, 0.08, -STEP) { it.contrastWith(onPrimaryContainer) >= TEXT_CONTRAST + MARGIN }
    val secondary = walk(h, 0.80, 0.07, STEP) { it.contrastWith(black) >= TEXT_CONTRAST + MARGIN }
    val onSecondary = walk(h, 0.24, 0.04, -STEP) { it.contrastWith(secondary) >= TEXT_CONTRAST + MARGIN }
    val onSecondaryContainer = tone(h, 0.92, 0.04)
    val secondaryContainer =
        walk(h, 0.28, 0.045, -STEP) {
            it.contrastWith(primary) >= GRAPHIC_CONTRAST + MARGIN &&
                it.contrastWith(n.outline) >= GRAPHIC_CONTRAST + MARGIN &&
                it.contrastWith(onSecondaryContainer) >= TEXT_CONTRAST + MARGIN
        }
    val tertiary = walk(ht, 0.80, 0.12, STEP) { it.contrastWith(black) >= TEXT_CONTRAST + MARGIN }
    val onTertiary = walk(ht, 0.24, 0.05, -STEP) { it.contrastWith(tertiary) >= TEXT_CONTRAST + MARGIN }
    val onTertiaryContainer = tone(ht, 0.92, 0.05)
    val tertiaryContainer =
        walk(ht, 0.30, 0.06, -STEP) { it.contrastWith(onTertiaryContainer) >= TEXT_CONTRAST + MARGIN }
    val inversePrimary = walk(h, 0.70, 0.30, -STEP) { it.contrastWith(n.inverseSurface) >= TEXT_CONTRAST + MARGIN }
    return AccentRoles(
        primary = primary,
        onPrimary = onPrimary,
        primaryContainer = primaryContainer,
        onPrimaryContainer = onPrimaryContainer,
        secondary = secondary,
        onSecondary = onSecondary,
        secondaryContainer = secondaryContainer,
        onSecondaryContainer = onSecondaryContainer,
        tertiary = tertiary,
        onTertiary = onTertiary,
        tertiaryContainer = tertiaryContainer,
        onTertiaryContainer = onTertiaryContainer,
        primaryFixed = fixed.primaryFixed,
        primaryFixedDim = fixed.primaryFixedDim,
        onPrimaryFixed = fixed.onPrimaryFixed,
        onPrimaryFixedVariant = fixed.onPrimaryFixedVariant,
        secondaryFixed = fixed.secondaryFixed,
        secondaryFixedDim = fixed.secondaryFixedDim,
        onSecondaryFixed = fixed.onSecondaryFixed,
        onSecondaryFixedVariant = fixed.onSecondaryFixedVariant,
        tertiaryFixed = fixed.tertiaryFixed,
        tertiaryFixedDim = fixed.tertiaryFixedDim,
        onTertiaryFixed = fixed.onTertiaryFixed,
        onTertiaryFixedVariant = fixed.onTertiaryFixedVariant,
        inversePrimary = inversePrimary,
    )
}

private class FixedRoles(
    val primaryFixed: Color,
    val primaryFixedDim: Color,
    val onPrimaryFixed: Color,
    val onPrimaryFixedVariant: Color,
    val secondaryFixed: Color,
    val secondaryFixedDim: Color,
    val onSecondaryFixed: Color,
    val onSecondaryFixedVariant: Color,
    val tertiaryFixed: Color,
    val tertiaryFixedDim: Color,
    val onTertiaryFixed: Color,
    val onTertiaryFixedVariant: Color,
)

private fun fixedRoles(
    h: Double,
    ht: Double,
): FixedRoles {
    fun family(
        hue: Double,
        chroma: Double,
    ): List<Color> {
        val fixed = tone(hue, 0.93, chroma * 0.5)
        val dim = tone(hue, 0.84, chroma)
        val onFixed = walk(hue, 0.24, chroma * 0.5, -STEP) { it.contrastWith(dim) >= TEXT_CONTRAST + MARGIN }
        val onFixedVariant =
            walk(hue, 0.42, chroma, -STEP) {
                it.contrastWith(dim) >= TEXT_CONTRAST + MARGIN && it.contrastWith(fixed) >= TEXT_CONTRAST + MARGIN
            }
        return listOf(fixed, dim, onFixed, onFixedVariant)
    }
    val p = family(h, 0.12)
    val s = family(h, 0.05)
    val t = family(ht, 0.10)
    return FixedRoles(p[0], p[1], p[2], p[3], s[0], s[1], s[2], s[3], t[0], t[1], t[2], t[3])
}

/**
 * The vivid fill of a hue: the most saturated in-gamut tone (chroma capped at 0.22 so
 * green and magenta do not turn neon), lightened only as far as [onFill] needs for AA.
 */
private fun vividFill(
    h: Double,
    onFill: Color,
): Color = walk(h, cuspLightness(h), 0.22, STEP) { it.contrastWith(onFill) >= TEXT_CONTRAST + MARGIN }

/** The rainbow accent: gradient stops from red to violet and the one dark content color that reads on all of them. */
internal class RainbowAccent(
    val stops: List<Color>,
    val onFill: Color,
)

/** HSV hues of the rainbow stops: red, orange, yellow, green, cyan, blue, violet. */
private val RainbowHues = listOf(0, 30, 60, 120, 180, 240, 275)

private const val RAINBOW_CHROMA_CAP = 0.26

/**
 * The Iris rainbow for highlighted surfaces. Every stop is the most saturated in-gamut tone of its hue
 * (so yellow stays a real yellow and green a bright green), lightened only as far as the dark [RainbowAccent.onFill]
 * needs for AA: blue and violet end up lighter than their cusp, the others keep it. The same stops serve both modes.
 */
internal fun rainbowAccent(): RainbowAccent {
    val onFill = tone(oklchHueOf(DEFAULT_ACCENT_HUE), 0.18, 0.03)
    val stops =
        RainbowHues.map { hue ->
            val h = oklchHueOf(hue)
            walk(h, cuspLightness(h), RAINBOW_CHROMA_CAP, STEP) { it.contrastWith(onFill) >= TEXT_CONTRAST + MARGIN }
        }
    return RainbowAccent(stops, onFill)
}

/**
 * The same roles in grey: every color becomes the neutral of equal luminance. WCAG contrast depends on luminance
 * only, so each contrast ratio the generated roles hold is kept (up to 8-bit rounding, covered by [MARGIN]).
 */
internal fun AccentRoles.greyed(): AccentRoles =
    AccentRoles(
        primary = primary.grey(),
        onPrimary = onPrimary.grey(),
        primaryContainer = primaryContainer.grey(),
        onPrimaryContainer = onPrimaryContainer.grey(),
        secondary = secondary.grey(),
        onSecondary = onSecondary.grey(),
        secondaryContainer = secondaryContainer.grey(),
        onSecondaryContainer = onSecondaryContainer.grey(),
        tertiary = tertiary.grey(),
        onTertiary = onTertiary.grey(),
        tertiaryContainer = tertiaryContainer.grey(),
        onTertiaryContainer = onTertiaryContainer.grey(),
        primaryFixed = primaryFixed.grey(),
        primaryFixedDim = primaryFixedDim.grey(),
        onPrimaryFixed = onPrimaryFixed.grey(),
        onPrimaryFixedVariant = onPrimaryFixedVariant.grey(),
        secondaryFixed = secondaryFixed.grey(),
        secondaryFixedDim = secondaryFixedDim.grey(),
        onSecondaryFixed = onSecondaryFixed.grey(),
        onSecondaryFixedVariant = onSecondaryFixedVariant.grey(),
        tertiaryFixed = tertiaryFixed.grey(),
        tertiaryFixedDim = tertiaryFixedDim.grey(),
        onTertiaryFixed = onTertiaryFixed.grey(),
        onTertiaryFixedVariant = onTertiaryFixedVariant.grey(),
        inversePrimary = inversePrimary.grey(),
    )

private fun Color.grey(): Color {
    val level = encodeSrgb(luminance().toDouble()).toFloat().coerceIn(0f, 1f)
    return Color(level, level, level)
}

private fun Color.contrastWith(other: Color): Float {
    val a = luminance()
    val b = other.luminance()
    return (maxOf(a, b) + 0.05f) / (minOf(a, b) + 0.05f)
}

/** Steps the lightness from [startL] by [step] until [accept] holds; the end of the range is the fallback. */
private inline fun walk(
    h: Double,
    startL: Double,
    chromaCap: Double,
    step: Double,
    accept: (Color) -> Boolean,
): Color {
    var l = startL
    while (l in 0.0..1.0) {
        val candidate = tone(h, l, chromaCap)
        if (accept(candidate)) return candidate
        l += step
    }
    return tone(h, if (step < 0) 0.0 else 1.0, 0.0)
}

/** An OKLCH color at lightness [l] and hue [h], with as much chroma as the gamut allows up to [chromaCap]. */
private fun tone(
    h: Double,
    l: Double,
    chromaCap: Double,
): Color {
    val c = minOf(chromaCap, maxInGamutChroma(l, h))
    val (r, g, b) = oklchToLinearSrgb(l, c, h)
    return Color(
        red = encodeSrgb(r).toFloat().coerceIn(0f, 1f),
        green = encodeSrgb(g).toFloat().coerceIn(0f, 1f),
        blue = encodeSrgb(b).toFloat().coerceIn(0f, 1f),
    )
}

private fun cuspLightness(h: Double): Double = (20..98).maxBy { maxInGamutChroma(it / 100.0, h) } / 100.0

private fun maxInGamutChroma(
    l: Double,
    h: Double,
): Double {
    var lo = 0.0
    var hi = 0.4
    repeat(24) {
        val mid = (lo + hi) / 2
        if (oklchToLinearSrgb(l, mid, h).all { it in -GAMUT_EPSILON..1 + GAMUT_EPSILON }) lo = mid else hi = mid
    }
    return lo
}

private const val GAMUT_EPSILON = 1e-4

/** OKLCH hue (degrees) of the fully saturated sRGB color at HSV [hue]. */
internal fun oklchHueOf(hue: Int): Double {
    val swatch = hueSwatch(hue)
    val lab =
        linearSrgbToOklab(
            decodeSrgb(swatch.red.toDouble()),
            decodeSrgb(swatch.green.toDouble()),
            decodeSrgb(swatch.blue.toDouble()),
        )
    return (Math.toDegrees(atan2(lab[2], lab[1])) + 360.0) % 360.0
}

// OKLab <-> linear sRGB, Björn Ottosson's reference matrices.
private fun oklchToLinearSrgb(
    l: Double,
    c: Double,
    hDeg: Double,
): List<Double> {
    val hr = Math.toRadians(hDeg)
    val a = c * cos(hr)
    val b = c * sin(hr)
    val l1 = (l + 0.3963377774 * a + 0.2158037573 * b).pow(3)
    val m1 = (l - 0.1055613458 * a - 0.0638541728 * b).pow(3)
    val s1 = (l - 0.0894841775 * a - 1.2914855480 * b).pow(3)
    return listOf(
        4.0767416621 * l1 - 3.3077115913 * m1 + 0.2309699292 * s1,
        -1.2684380046 * l1 + 2.6097574011 * m1 - 0.3413193965 * s1,
        -0.0041960863 * l1 - 0.7034186147 * m1 + 1.7076147010 * s1,
    )
}

private fun linearSrgbToOklab(
    r: Double,
    g: Double,
    b: Double,
): DoubleArray {
    val l = cbrt(0.4122214708 * r + 0.5363325363 * g + 0.0514459929 * b)
    val m = cbrt(0.2119034982 * r + 0.6806995451 * g + 0.1073969566 * b)
    val s = cbrt(0.0883024619 * r + 0.2817188376 * g + 0.6299787005 * b)
    return doubleArrayOf(
        0.2104542553 * l + 0.7936177850 * m - 0.0040720468 * s,
        1.9779984951 * l - 2.4285922050 * m + 0.4505937099 * s,
        0.0259040371 * l + 0.7827717662 * m - 0.8086757660 * s,
    )
}

private fun encodeSrgb(linear: Double): Double =
    if (linear <= 0.0031308) 12.92 * linear else 1.055 * linear.coerceAtLeast(0.0).pow(1 / 2.4) - 0.055

private fun decodeSrgb(encoded: Double): Double =
    if (encoded <= 0.04045) encoded / 12.92 else ((encoded + 0.055) / 1.055).pow(2.4)
