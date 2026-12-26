package io.wutz.apollo.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.platform.LocalContext
import io.wutz.apollo.theme.presets.DefaultTheme
import kotlinx.serialization.Serializable

@Serializable
enum class ThemePreference { SYSTEM, LIGHT, DARK }

@Serializable
enum class ThemePreset { APOLLO, DEFAULT, MONOCHROME, GRUVBOX, CATPPUCCIN, AMOLED, NORD, GARNET }

val LocalThemePreference = compositionLocalOf { ThemePreference.DARK }
val LocalThemePreset = compositionLocalOf { ThemePreset.APOLLO }
val LocalChatFontScale = compositionLocalOf { 1.0f }

/**
 * Resolve the Material 3 [ColorScheme] for a preset + dark flag.
 *
 * A preset that doesn't ship the requested mode (DARK_ONLY / LIGHT_ONLY —
 * e.g. AMOLED has no light palette) falls back to the default theme's
 * palette for that mode.
 */
internal fun resolveColorScheme(
    preset: ThemePreset,
    darkTheme: Boolean,
): ColorScheme {
    val theme = preset.palette()
    // DefaultTheme is FULL — its scheme is never null for either mode.
    return theme.schemeFor(darkTheme) ?: requireNotNull(DefaultTheme.schemeFor(darkTheme))
}

/**
 * Resolve the semantic status colors for a preset + dark flag.
 * Same fallback rule as the scheme.
 */
internal fun resolveStatusColors(
    preset: ThemePreset,
    darkTheme: Boolean,
): HermesStatusColors {
    val theme = preset.palette()
    // DefaultTheme is FULL — its status colors are never null for either mode.
    return theme.statusFor(darkTheme) ?: requireNotNull(DefaultTheme.statusFor(darkTheme))
}

@Composable
fun HermesControlTheme(
    themePreference: ThemePreference = LocalThemePreference.current,
    useDynamicColors: Boolean = false,
    themePreset: ThemePreset = ThemePreset.APOLLO,
    chatFontScale: Float = LocalChatFontScale.current,
    accentMode: AccentMode = DEFAULT_ACCENT_MODE,
    accentHue: Int = DEFAULT_ACCENT_HUE,
    content: @Composable () -> Unit,
) {
    val darkTheme = themePreference.resolvesToDark()

    val context = LocalContext.current
    val dynamicAvailable =
        useDynamicColors && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    // Iris derives its accent from a hue (IrisAccents.kt); Material You and other presets do not.
    val irisAccent =
        if (themePreset == ThemePreset.APOLLO && !dynamicAvailable) {
            IrisAccentState(accentMode, normalizeHue(accentHue), darkTheme)
        } else {
            null
        }
    val colorScheme =
        if (dynamicAvailable) {
            if (darkTheme) {
                dynamicDarkColorScheme(context)
            } else {
                dynamicLightColorScheme(context)
            }
        } else if (irisAccent != null) {
            // Neutral and colorful share the neutral base (also everything outside an AccentScope,
            // e.g. the IRIS wordmark); only a custom accent replaces it.
            if (accentMode == AccentMode.CUSTOM) {
                irisScheme(irisAccent.hue, darkTheme)
            } else {
                irisBaseScheme(darkTheme)
            }
        } else {
            resolveColorScheme(themePreset, darkTheme)
        }

    val statusColors = resolveStatusColors(themePreset, darkTheme)

    CompositionLocalProvider(
        LocalThemePreference provides themePreference,
        LocalThemePreset provides themePreset,
        LocalChatFontScale provides chatFontScale,
        LocalIrisAccent provides irisAccent,
        LocalHermesStatusColors provides statusColors,
        LocalSpacing provides SpacingDefaults,
        LocalMotion provides MotionDefaults,
    ) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = if (themePreset == ThemePreset.APOLLO) IrisTypography else Typography,
            shapes = HermesShapes,
            content = content,
        )
    }
}

/** Whether this preference renders the dark scheme right now (SYSTEM follows the device). */
@Composable
fun ThemePreference.resolvesToDark(): Boolean =
    when (this) {
        ThemePreference.SYSTEM -> isSystemInDarkTheme()
        ThemePreference.LIGHT -> false
        ThemePreference.DARK -> true
    }
