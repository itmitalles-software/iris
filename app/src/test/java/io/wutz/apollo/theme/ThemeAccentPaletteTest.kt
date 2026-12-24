package io.wutz.apollo.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color
import io.wutz.apollo.theme.presets.IrisTheme
import io.wutz.apollo.theme.presets.irisNeutralPalette
import io.wutz.apollo.theme.presets.irisPalette
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Modifier

/**
 * The Iris accent system (owner request 2026-12-21): every generated palette, custom
 * hues, the five colorful accents and the grey one, keeps the same contrast contract as
 * the shipped presets, the rainbow reads with its dark content, and light mode stays pure white.
 */
class ThemeAccentPaletteTest {
    private val sweep = (0 until 360 step 5).toList()

    @Test
    fun customHuePalettesMeetTheTextContractInBothModes() {
        forEachScheme(sweep) { hue, dark, c ->
            textContrastPairs(c).forEach { (name, pair) -> check(hue, dark, name, pair, 4.5f) }
        }
    }

    @Test
    fun customHuePalettesMeetTheComponentContractInBothModes() {
        forEachScheme(sweep) { hue, dark, c ->
            componentGraphicPairs(c).forEach { (name, pair) -> check(hue, dark, name, pair, 3f) }
            componentTextPairs(c).forEach { (name, pair) -> check(hue, dark, name, pair, 4.5f) }
            check(hue, dark, "onSurface/background (full-bleed)", c.onSurface to c.background, 4.5f)
            check(hue, dark, "onSurfaceVariant/background (header)", c.onSurfaceVariant to c.background, 3f)
            check(hue, dark, "inversePrimary/inverseSurface", c.inversePrimary to c.inverseSurface, 4.5f)
        }
    }

    @Test
    fun colorfulAccentsHaveAccessibleFillsAndInks() {
        assertEquals(listOf(180, 60, 275, 120, 30), ColorfulAccentHues)
        forEachScheme(ColorfulAccentHues) { hue, dark, c ->
            // Fill + its content color, ink on the page (white in light, black in dark).
            check(
                hue,
                dark,
                "fill onPrimaryContainer/primaryContainer",
                c.onPrimaryContainer to c.primaryContainer,
                4.5f,
            )
            check(hue, dark, "ink primary/surface", c.primary to c.surface, 4.5f)
            check(hue, dark, "ink primary/background", c.primary to c.background, 4.5f)
            check(hue, dark, "onPrimary/primary", c.onPrimary to c.primary, 4.5f)
            textContrastPairs(c).forEach { (name, pair) -> check(hue, dark, name, pair, 4.5f) }
            componentGraphicPairs(c).forEach { (name, pair) -> check(hue, dark, name, pair, 3f) }
        }
    }

    @Test
    fun colorfulAccentsAreDistinctHues() {
        val inks = ColorfulAccentHues.map { requireNotNull(irisPalette(it).lightScheme).primary }
        assertEquals("five different accent inks", 5, inks.toSet().size)
    }

    @Test
    fun lightIrisPageAndPanelsArePureWhiteForEveryHue() {
        sweep.forEach { hue ->
            val c = requireNotNull(irisPalette(hue).lightScheme)
            listOf(
                "background" to c.background,
                "surface" to c.surface,
                "surfaceBright" to c.surfaceBright,
                "surfaceDim" to c.surfaceDim,
                "surfaceContainerLowest" to c.surfaceContainerLowest,
                "surfaceContainerLow" to c.surfaceContainerLow,
                "surfaceContainer" to c.surfaceContainer,
                "surfaceContainerHigh" to c.surfaceContainerHigh,
            ).forEach { (role, color) -> assertEquals("hue $hue light $role", WHITE, color) }
            // The documented exception: faint neutral grey for default cards, fields and tracks.
            listOf(
                "surfaceVariant" to c.surfaceVariant,
                "surfaceContainerHighest" to c.surfaceContainerHighest,
            ).forEach { (role, color) ->
                assertTrue(
                    "hue $hue light $role must be neutral",
                    color.red == color.green && color.green == color.blue,
                )
                assertTrue("hue $hue light $role must stay near white", color.red >= 0.93f)
            }
        }
    }

    @Test
    fun darkIrisKeepsItsTrueBlackBase() {
        sweep.forEach { hue ->
            val c = requireNotNull(irisPalette(hue).darkScheme)
            assertEquals("hue $hue dark background", BLACK, c.background)
            assertEquals("hue $hue dark surface", BLACK, c.surface)
        }
    }

    @Test
    fun fixedRolesAreModeIndependentForEveryHue() {
        sweep.forEach { hue ->
            val palette = irisPalette(hue)
            val dark = fixedRoles(requireNotNull(palette.darkScheme))
            val light = fixedRoles(requireNotNull(palette.lightScheme))
            assertEquals("hue $hue fixed roles must be mode-independent", dark, light)
        }
    }

    @Test
    fun statusColorsDoNotDependOnTheAccent() {
        sweep.forEach { hue ->
            assertEquals(IrisTheme.lightStatus, irisPalette(hue).lightStatus)
            assertEquals(IrisTheme.darkStatus, irisPalette(hue).darkStatus)
        }
    }

    @Test
    fun theDefaultAccentIsWhiteGreyInDarkAndGraniteInLight() {
        assertEquals(AccentMode.RAINBOW, DEFAULT_ACCENT_MODE)
        assertEquals("the slider still starts at purple", 275, DEFAULT_ACCENT_HUE)
        listOf(false, true).forEach { dark ->
            val c = irisBaseScheme(dark)
            listOf(c.primary, c.primaryContainer, c.secondary, c.secondaryContainer, c.tertiary, c.tertiaryContainer)
                .forEach { color ->
                    val chroma = maxOf(color.red, color.green, color.blue) - minOf(color.red, color.green, color.blue)
                    assertTrue("dark=$dark $color must stay a neutral stone tone", chroma <= 0.09f)
                }
            textContrastPairs(c).forEach { (name, pair) -> check(-2, dark, name, pair, 4.5f) }
            componentGraphicPairs(c).forEach { (name, pair) -> check(-2, dark, name, pair, 3f) }
            componentTextPairs(c).forEach { (name, pair) -> check(-2, dark, name, pair, 4.5f) }
            check(-2, dark, "inversePrimary/inverseSurface", c.inversePrimary to c.inverseSurface, 4.5f)
        }
        assertTrue("dark: light grey", irisBaseScheme(true).primary.red > 0.8f)
        assertTrue("light: dark stone", irisBaseScheme(false).primary.red < 0.35f)
        assertEquals("fixed roles", fixedRoles(irisBaseScheme(true)), fixedRoles(irisBaseScheme(false)))
    }

    @Test
    fun palettesAreCached() {
        assertSame(irisPalette(10), irisPalette(370))
        assertSame(irisPalette(350), irisPalette(-10))
        assertEquals(0, colorfulAccentHue(5).let { ColorfulAccentHues.indexOf(it) })
        assertSame(irisNeutralPalette(), irisNeutralPalette())
    }

    @Test
    fun neutralAccentIsGreyAndMeetsTheContractInBothModes() {
        listOf(false, true).forEach { dark ->
            val c = requireNotNull(irisNeutralPalette().schemeFor(dark))
            listOf(
                "primary" to c.primary,
                "onPrimary" to c.onPrimary,
                "primaryContainer" to c.primaryContainer,
                "onPrimaryContainer" to c.onPrimaryContainer,
                "secondary" to c.secondary,
                "onSecondary" to c.onSecondary,
                "secondaryContainer" to c.secondaryContainer,
                "onSecondaryContainer" to c.onSecondaryContainer,
                "tertiary" to c.tertiary,
                "tertiaryContainer" to c.tertiaryContainer,
                "inversePrimary" to c.inversePrimary,
                "primaryFixed" to c.primaryFixed,
                "onPrimaryFixed" to c.onPrimaryFixed,
            ).forEach { (role, color) ->
                assertTrue(
                    "neutral dark=$dark $role must be grey",
                    color.red == color.green && color.green == color.blue,
                )
            }
            textContrastPairs(c).forEach { (name, pair) -> check(-1, dark, name, pair, 4.5f) }
            componentGraphicPairs(c).forEach { (name, pair) -> check(-1, dark, name, pair, 3f) }
            componentTextPairs(c).forEach { (name, pair) -> check(-1, dark, name, pair, 4.5f) }
            check(-1, dark, "inversePrimary/inverseSurface", c.inversePrimary to c.inverseSurface, 4.5f)
        }
    }

    @Test
    fun rainbowIsSevenVividSpectrumStopsThatReadWithTheDarkContent() {
        val rainbow = rainbowAccent()
        val stops = rainbow.stops
        assertEquals(7, stops.size)
        assertEquals("every stop is its own color", 7, stops.toSet().size)
        stops.forEachIndexed { i, stop ->
            val ratio = contrastRatio(rainbow.onFill, stop)
            assertTrue("rainbow stop $i has $ratio with its content color, expected >= 4.5", ratio >= 4.5f)
            val chroma = maxOf(stop.red, stop.green, stop.blue) - minOf(stop.red, stop.green, stop.blue)
            assertTrue("rainbow stop $i must stay vivid, chroma $chroma", chroma >= 0.5f)
        }
        val (red, yellow, green, cyan) = listOf(stops[0], stops[2], stops[3], stops[4])
        assertTrue("red", red.red > 0.9f && red.green < 0.3f && red.blue < 0.3f)
        assertTrue("a real yellow, not gold", yellow.red > 0.9f && yellow.green > 0.9f && yellow.blue < 0.2f)
        assertTrue("a bright green", green.green > 0.9f && green.red < 0.5f && green.blue < 0.5f)
        assertTrue("cyan", cyan.green > 0.9f && cyan.blue > 0.9f && cyan.red < 0.2f)
        assertTrue("blue", stops[5].blue > 0.9f && stops[5].red < 0.5f)
        assertTrue("violet", stops[6].blue > 0.9f && stops[6].red > stops[6].green)
    }

    private fun forEachScheme(
        hues: List<Int>,
        block: (Int, Boolean, ColorScheme) -> Unit,
    ) {
        hues.forEach { hue ->
            listOf(false, true).forEach { dark ->
                block(hue, dark, requireNotNull(irisPalette(hue).schemeFor(dark)))
            }
        }
    }

    private fun check(
        hue: Int,
        dark: Boolean,
        name: String,
        pair: Pair<Color, Color>,
        minimum: Float,
    ) {
        val ratio = contrastRatio(pair.first, pair.second)
        assertTrue("hue $hue dark=$dark $name is $ratio, expected >= $minimum", ratio >= minimum)
    }

    private fun fixedRoles(scheme: ColorScheme): Map<String, Long> =
        scheme.javaClass.declaredFields
            .filter { it.type == java.lang.Long.TYPE && !Modifier.isStatic(it.modifiers) && "Fixed" in it.name }
            .associate { field ->
                field.isAccessible = true
                field.name to field.getLong(scheme)
            }

    private companion object {
        val WHITE = Color(1f, 1f, 1f)
        val BLACK = Color(0f, 0f, 0f)
    }
}
