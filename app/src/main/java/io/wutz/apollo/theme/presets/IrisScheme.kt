package io.wutz.apollo.theme.presets

import androidx.compose.ui.graphics.Color
import io.wutz.apollo.theme.AccentNeutrals
import io.wutz.apollo.theme.AccentRoles
import io.wutz.apollo.theme.HermesStatusColors
import io.wutz.apollo.theme.PaletteColors
import io.wutz.apollo.theme.ThemePalette
import io.wutz.apollo.theme.accentRoles
import io.wutz.apollo.theme.buildTheme
import io.wutz.apollo.theme.greyed
import io.wutz.apollo.theme.normalizeHue
import java.util.concurrent.ConcurrentHashMap

// ---------------------------------------------------------------------
// Iris — the app's default identity (see docs/BRANDING.md).
//
// Unlike the other presets, Iris fixes only its neutrals and status
// colors; the accent families come from a hue (AccentPalette.kt):
// - Dark: true-black AMOLED floor, anthracite/graphite containers
//   (#0B0B0D, #17171B, #25252B) and marble-white text.
// - Light: white page, bars, panels and sheets (owner request 2026-12-21);
//   separation comes from neutral hairlines (outlineVariant). Only the
//   highest container tier and surfaceVariant keep a faint neutral grey.
// The accent is neutral by default (white-grey in dark mode, granite in light
// mode, owner request 2026-12-24) with a pastel purple highlight, colorful (cyan,
// yellow, purple, green and orange spread over the screens, Chat grey) or
// one custom hue (IrisAccents.kt).
// Every text/surface pair is >= 4.5:1, enforced by ThemePaletteTest
// and ThemeAccentPaletteTest.
// ---------------------------------------------------------------------

private val IrisWhite = Color(0xFFFFFFFF)

// The faint neutral fill of the highest container tier and surfaceVariant is the one
// exception to "all white": Material uses it as the only boundary of default cards
// (about 50 call sites), filled text fields and the unchecked switch track, which
// otherwise vanish on the white page (render review 2026-12-21). Dialogs
// (surfaceContainerHigh) stay white.
private val IrisLightContainerHighest = Color(0xFFF0F0F0)
private val IrisInk = Color(0xFF1B1B1B)
private val IrisLightOutline = Color(0xFF737373)
private val IrisLightInverseSurface = Color(0xFF2F2F2F)

private val IrisDarkOnSurface = Color(0xFFECE8E1)
private val IrisDarkOutline = Color(0xFF7D7972)

private val IrisDarkStatus =
    HermesStatusColors(
        success = Color(0xFF93C493),
        successContainer = Color(0xFF15261A),
        onSuccess = Color(0xFF0B1A0E),
        warning = Color(0xFFDDAA5E),
        warningContainer = Color(0xFF2E2412),
        onWarning = Color(0xFF211503),
        error = Color(0xFFE5857A),
        errorContainer = Color(0xFF3A1714),
        onError = Color(0xFF2A0907),
        onErrorContainer = Color(0xFFF6C9C2),
        info = Color(0xFF94B9DE),
        infoContainer = Color(0xFF15233A),
        onInfo = Color(0xFF0B1726),
    )

private val IrisLightStatus =
    HermesStatusColors(
        success = Color(0xFF2D6A39),
        successContainer = Color(0xFFD2EBD3),
        onSuccess = Color(0xFFFFFFFF),
        warning = Color(0xFF805300),
        warningContainer = Color(0xFFF8E0B6),
        onWarning = Color(0xFFFFFFFF),
        error = Color(0xFFB3261E),
        errorContainer = Color(0xFFF9DAD5),
        onError = Color(0xFFFFFFFF),
        onErrorContainer = Color(0xFF410E0B),
        info = Color(0xFF2B5C8C),
        infoContainer = Color(0xFFD6E4F5),
        onInfo = Color(0xFFFFFFFF),
    )

private fun irisDark(a: AccentRoles): PaletteColors =
    PaletteColors(
        primary = a.primary,
        onPrimary = a.onPrimary,
        primaryContainer = a.primaryContainer,
        onPrimaryContainer = a.onPrimaryContainer,
        secondary = a.secondary,
        onSecondary = a.onSecondary,
        secondaryContainer = a.secondaryContainer,
        onSecondaryContainer = a.onSecondaryContainer,
        tertiary = a.tertiary,
        onTertiary = a.onTertiary,
        tertiaryContainer = a.tertiaryContainer,
        onTertiaryContainer = a.onTertiaryContainer,
        background = Color(0xFF000000),
        onBackground = IrisDarkOnSurface,
        surface = Color(0xFF000000),
        onSurface = IrisDarkOnSurface,
        surfaceVariant = Color(0xFF25252B),
        onSurfaceVariant = Color(0xFFA8A49C),
        surfaceDim = Color(0xFF000000),
        surfaceBright = Color(0xFF2C2C33),
        primaryFixed = a.primaryFixed,
        primaryFixedDim = a.primaryFixedDim,
        onPrimaryFixed = a.onPrimaryFixed,
        onPrimaryFixedVariant = a.onPrimaryFixedVariant,
        secondaryFixed = a.secondaryFixed,
        secondaryFixedDim = a.secondaryFixedDim,
        onSecondaryFixed = a.onSecondaryFixed,
        onSecondaryFixedVariant = a.onSecondaryFixedVariant,
        tertiaryFixed = a.tertiaryFixed,
        tertiaryFixedDim = a.tertiaryFixedDim,
        onTertiaryFixed = a.onTertiaryFixed,
        onTertiaryFixedVariant = a.onTertiaryFixedVariant,
        surfaceContainerLowest = Color(0xFF000000),
        surfaceContainerLow = Color(0xFF0B0B0D),
        surfaceContainer = Color(0xFF17171B),
        surfaceContainerHigh = Color(0xFF1E1E23),
        surfaceContainerHighest = Color(0xFF25252B),
        inverseSurface = IrisDarkOnSurface,
        inverseOnSurface = Color(0xFF17171B),
        inversePrimary = a.inversePrimary,
        outline = IrisDarkOutline,
        outlineVariant = Color(0xFF34343B),
        scrim = Color.Black,
        status = IrisDarkStatus,
    )

private fun irisLight(a: AccentRoles): PaletteColors =
    PaletteColors(
        primary = a.primary,
        onPrimary = a.onPrimary,
        primaryContainer = a.primaryContainer,
        onPrimaryContainer = a.onPrimaryContainer,
        secondary = a.secondary,
        onSecondary = a.onSecondary,
        secondaryContainer = a.secondaryContainer,
        onSecondaryContainer = a.onSecondaryContainer,
        tertiary = a.tertiary,
        onTertiary = a.onTertiary,
        tertiaryContainer = a.tertiaryContainer,
        onTertiaryContainer = a.onTertiaryContainer,
        background = IrisWhite,
        onBackground = IrisInk,
        surface = IrisWhite,
        onSurface = IrisInk,
        surfaceVariant = IrisLightContainerHighest,
        onSurfaceVariant = Color(0xFF5E5E5E),
        surfaceDim = IrisWhite,
        surfaceBright = IrisWhite,
        primaryFixed = a.primaryFixed,
        primaryFixedDim = a.primaryFixedDim,
        onPrimaryFixed = a.onPrimaryFixed,
        onPrimaryFixedVariant = a.onPrimaryFixedVariant,
        secondaryFixed = a.secondaryFixed,
        secondaryFixedDim = a.secondaryFixedDim,
        onSecondaryFixed = a.onSecondaryFixed,
        onSecondaryFixedVariant = a.onSecondaryFixedVariant,
        tertiaryFixed = a.tertiaryFixed,
        tertiaryFixedDim = a.tertiaryFixedDim,
        onTertiaryFixed = a.onTertiaryFixed,
        onTertiaryFixedVariant = a.onTertiaryFixedVariant,
        surfaceContainerLowest = IrisWhite,
        surfaceContainerLow = IrisWhite,
        surfaceContainer = IrisWhite,
        surfaceContainerHigh = IrisWhite,
        surfaceContainerHighest = IrisLightContainerHighest,
        inverseSurface = IrisLightInverseSurface,
        inverseOnSurface = Color(0xFFF2F2F2),
        inversePrimary = a.inversePrimary,
        outline = IrisLightOutline,
        outlineVariant = Color(0xFFE3E3E3),
        scrim = Color.Black,
        status = IrisLightStatus,
    )

private val IrisLightNeutrals = AccentNeutrals(IrisWhite, IrisLightOutline, IrisLightInverseSurface)
private val IrisDarkNeutrals = AccentNeutrals(Color(0xFF000000), IrisDarkOutline, IrisDarkOnSurface)

private val irisPalettes = ConcurrentHashMap<Int, ThemePalette>()

/** The Iris palette (both modes) for one accent hue; cached, at most 360 entries. */
fun irisPalette(hue: Int): ThemePalette =
    irisPalettes.getOrPut(normalizeHue(hue)) {
        val h = normalizeHue(hue)
        buildTheme(
            dark = irisDark(accentRoles(h, dark = true, neutrals = IrisDarkNeutrals)),
            light = irisLight(accentRoles(h, dark = false, neutrals = IrisLightNeutrals)),
        )
    }

/** HSV hue whose roles are turned grey for the neutral accent: green, whose vivid fill becomes a calm light grey. */
private const val NEUTRAL_SOURCE_HUE = 120

private fun irisNeutralRoles(dark: Boolean): AccentRoles =
    accentRoles(NEUTRAL_SOURCE_HUE, dark, if (dark) IrisDarkNeutrals else IrisLightNeutrals).greyed()

private val irisNeutral: ThemePalette by lazy {
    buildTheme(
        dark = irisDark(irisNeutralRoles(dark = true)),
        light = irisLight(irisNeutralRoles(dark = false)),
    )
}

/** The Iris palette (both modes) with a grey accent, for the neutral slot. */
fun irisNeutralPalette(): ThemePalette = irisNeutral

private fun AccentRoles.withStoneFixedRoles(): AccentRoles =
    copy(
        primaryFixed = Color(0xFFE2E4E7),
        primaryFixedDim = Color(0xFFC5C8CD),
        onPrimaryFixed = Color(0xFF17191C),
        onPrimaryFixedVariant = Color(0xFF45494E),
        secondaryFixed = Color(0xFFE2E4E7),
        secondaryFixedDim = Color(0xFFC5C8CD),
        onSecondaryFixed = Color(0xFF17191C),
        onSecondaryFixedVariant = Color(0xFF45494E),
        tertiaryFixed = Color(0xFFDCE1E7),
        tertiaryFixedDim = Color(0xFFBFC6CE),
        onTertiaryFixed = Color(0xFF171B20),
        onTertiaryFixedVariant = Color(0xFF414952),
    )

/** The base accent of dark mode: a white-grey. */
private val IrisWhiteGrey =
    irisNeutralRoles(dark = true)
        .copy(
            primary = Color(0xFFDADADE),
            onPrimary = Color(0xFF1B1B1E),
            primaryContainer = Color(0xFF36363B),
            onPrimaryContainer = Color(0xFFF0F0F2),
            secondary = Color(0xFFB9B9BF),
            onSecondary = Color(0xFF1B1B1E),
            secondaryContainer = Color(0xFF2A2A2F),
            onSecondaryContainer = Color(0xFFE8E8EB),
            tertiary = Color(0xFFC7CBD1),
            onTertiary = Color(0xFF1B1D20),
            tertiaryContainer = Color(0xFF2E3236),
            onTertiaryContainer = Color(0xFFE6E9ED),
            inversePrimary = Color(0xFF4B4F54),
        ).withStoneFixedRoles()

/** The base accent of light mode: granite. */
private val IrisGranite =
    irisNeutralRoles(dark = false)
        .copy(
            primary = Color(0xFF4B4F54),
            onPrimary = IrisWhite,
            primaryContainer = Color(0xFFD3D6DA),
            onPrimaryContainer = Color(0xFF17191C),
            secondary = Color(0xFF666A70),
            onSecondary = IrisWhite,
            secondaryContainer = Color(0xFFE4E6E9),
            onSecondaryContainer = Color(0xFF202327),
            tertiary = Color(0xFF5B6470),
            onTertiary = IrisWhite,
            tertiaryContainer = Color(0xFFDCE1E7),
            onTertiaryContainer = Color(0xFF1C2127),
            inversePrimary = Color(0xFFD0D3D7),
        ).withStoneFixedRoles()

/** The registry entry: Iris in its default state, the white-grey and granite base accent. */
val IrisTheme: ThemePalette = buildTheme(dark = irisDark(IrisWhiteGrey), light = irisLight(IrisGranite))
