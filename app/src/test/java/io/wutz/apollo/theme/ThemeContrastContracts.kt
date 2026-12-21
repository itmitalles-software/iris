package io.wutz.apollo.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance

/**
 * The theme contrast contract shared by the preset tests and the generated Iris accent
 * palettes (THEMES.md): text pairs >= 4.5:1, component graphics/boundaries >= 3:1.
 */
internal fun contrastRatio(
    a: Color,
    b: Color,
): Float {
    val lighter = maxOf(a.luminance(), b.luminance())
    val darker = minOf(a.luminance(), b.luminance())
    return (lighter + 0.05f) / (darker + 0.05f)
}

/** Normal-text foreground/background pairs, each >= 4.5:1. */
internal fun textContrastPairs(c: ColorScheme): List<Pair<String, Pair<Color, Color>>> =
    listOf(
        "onPrimary/primary" to (c.onPrimary to c.primary),
        "onPrimaryContainer/primaryContainer" to (c.onPrimaryContainer to c.primaryContainer),
        "onSecondary/secondary" to (c.onSecondary to c.secondary),
        "onSecondaryContainer/secondaryContainer" to (c.onSecondaryContainer to c.secondaryContainer),
        "onTertiary/tertiary" to (c.onTertiary to c.tertiary),
        "onTertiaryContainer/tertiaryContainer" to (c.onTertiaryContainer to c.tertiaryContainer),
        "onBackground/background" to (c.onBackground to c.background),
        "onSurface/surface" to (c.onSurface to c.surface),
        "onSurfaceVariant/surfaceVariant" to (c.onSurfaceVariant to c.surfaceVariant),
        "onSurface/surfaceDim" to (c.onSurface to c.surfaceDim),
        "onSurface/surfaceBright" to (c.onSurface to c.surfaceBright),
        "onSurface/surfaceContainerLowest" to (c.onSurface to c.surfaceContainerLowest),
        "onSurface/surfaceContainerLow" to (c.onSurface to c.surfaceContainerLow),
        "onSurface/surfaceContainer" to (c.onSurface to c.surfaceContainer),
        "onSurface/surfaceContainerHigh" to (c.onSurface to c.surfaceContainerHigh),
        "onSurface/surfaceContainerHighest" to (c.onSurface to c.surfaceContainerHighest),
        "inverseOnSurface/inverseSurface" to (c.inverseOnSurface to c.inverseSurface),
        "onError/error" to (c.onError to c.error),
        "onErrorContainer/errorContainer" to (c.onErrorContainer to c.errorContainer),
        "onPrimaryFixed/primaryFixed" to (c.onPrimaryFixed to c.primaryFixed),
        "onPrimaryFixedVariant/primaryFixed" to (c.onPrimaryFixedVariant to c.primaryFixed),
        "onPrimaryFixed/primaryFixedDim" to (c.onPrimaryFixed to c.primaryFixedDim),
        "onPrimaryFixedVariant/primaryFixedDim" to (c.onPrimaryFixedVariant to c.primaryFixedDim),
        "onSecondaryFixed/secondaryFixed" to (c.onSecondaryFixed to c.secondaryFixed),
        "onSecondaryFixedVariant/secondaryFixed" to (c.onSecondaryFixedVariant to c.secondaryFixed),
        "onSecondaryFixed/secondaryFixedDim" to (c.onSecondaryFixed to c.secondaryFixedDim),
        "onSecondaryFixedVariant/secondaryFixedDim" to
            (c.onSecondaryFixedVariant to c.secondaryFixedDim),
        "onTertiaryFixed/tertiaryFixed" to (c.onTertiaryFixed to c.tertiaryFixed),
        "onTertiaryFixedVariant/tertiaryFixed" to (c.onTertiaryFixedVariant to c.tertiaryFixed),
        "onTertiaryFixed/tertiaryFixedDim" to (c.onTertiaryFixed to c.tertiaryFixedDim),
        "onTertiaryFixedVariant/tertiaryFixedDim" to (c.onTertiaryFixedVariant to c.tertiaryFixedDim),
    )

/** Enabled component graphics and boundaries, each >= 3:1 (pinned Material 3 defaults). */
internal fun componentGraphicPairs(c: ColorScheme): List<Pair<String, Pair<Color, Color>>> =
    listOf(
        "switch on thumb/track" to (c.onPrimary to c.primary),
        "switch on track/surface" to (c.primary to c.surface),
        "switch off thumb/track" to (c.outline to c.surfaceContainerHighest),
        "switch off border/surface" to (c.outline to c.surface),
        "radio selected/surface" to (c.primary to c.surface),
        "radio unselected/surface" to (c.onSurfaceVariant to c.surface),
        "checkbox selected/surface" to (c.primary to c.surface),
        "checkbox checkmark/box" to (c.onPrimary to c.primary),
        "checkbox unselected/surface" to (c.onSurfaceVariant to c.surface),
        "slider active/inactive" to (c.primary to c.secondaryContainer),
        "field normal border/surface" to (c.outline to c.surface),
        "field focused border/surface" to (c.primary to c.surface),
        "field error border/surface" to (c.error to c.surface),
        "segment selected border/container" to (c.outline to c.secondaryContainer),
        "segment unselected border/surface" to (c.outline to c.surface),
    )

/** Component text on its container, each >= 4.5:1. */
internal fun componentTextPairs(c: ColorScheme): List<Pair<String, Pair<Color, Color>>> =
    listOf(
        "primary foreground/surface" to (c.primary to c.surface),
        "primary foreground/background" to (c.primary to c.background),
        "error foreground/surface" to (c.error to c.surface),
        "error foreground/background" to (c.error to c.background),
        "field normal label/surface" to (c.onSurfaceVariant to c.surface),
        "field focused label/surface" to (c.primary to c.surface),
        "field error label/surface" to (c.error to c.surface),
        "segment selected content/container" to (c.onSecondaryContainer to c.secondaryContainer),
        "segment unselected content/surface" to (c.onSurface to c.surface),
    )
