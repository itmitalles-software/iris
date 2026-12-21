package io.wutz.apollo.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The flat-card hairline rule: a border only for a white-tier fill in the Iris light scheme, nothing in
 * dark mode, in other presets or with dynamic colors (the composition then has no Iris accent).
 */
class FlatCardBorderTest {
    private val irisLight = resolveColorScheme(ThemePreset.APOLLO, darkTheme = false)
    private val irisDark = resolveColorScheme(ThemePreset.APOLLO, darkTheme = true)

    private fun ColorScheme.whiteTiers() =
        mapOf(
            "background" to background,
            "surface" to surface,
            "surfaceContainerLowest" to surfaceContainerLowest,
            "surfaceContainerLow" to surfaceContainerLow,
            "surfaceContainer" to surfaceContainer,
            "surfaceContainerHigh" to surfaceContainerHigh,
        )

    @Test
    fun everyWhiteTierGetsABorderInIrisLight() {
        irisLight.whiteTiers().forEach { (name, fill) ->
            assertTrue("$name is white in Iris light", fill == Color.White)
            assertTrue(name, needsFlatCardBorder(irisLight = true, fill = fill, page = irisLight.background))
        }
    }

    @Test
    fun theGreyTierAndTintedFillsGetNone() {
        val page = irisLight.background
        assertFalse(needsFlatCardBorder(true, irisLight.surfaceContainerHighest, page))
        assertFalse(needsFlatCardBorder(true, irisLight.surfaceVariant, page))
        assertFalse(needsFlatCardBorder(true, irisLight.primaryContainer, page))
        assertFalse(needsFlatCardBorder(true, irisLight.surface.copy(alpha = 0.95f), page))
    }

    @Test
    fun noBorderInIrisDark() {
        // The composition passes irisLight = false for dark Iris; the dark tiers differ from the black page anyway.
        irisDark.whiteTiers().forEach { (name, fill) ->
            assertFalse(name, needsFlatCardBorder(irisLight = false, fill = fill, page = irisDark.background))
        }
        listOf(
            irisDark.surfaceContainerLow,
            irisDark.surfaceContainer,
            irisDark.surfaceContainerHigh,
        ).forEach { fill ->
            assertFalse(needsFlatCardBorder(irisLight = true, fill = fill, page = irisDark.background))
        }
    }

    @Test
    fun noBorderForOtherPresetsOrDynamicColors() {
        // Other presets and Material You provide no Iris accent, so the composition passes irisLight = false.
        ThemePreset.entries.filter { it != ThemePreset.APOLLO }.forEach { preset ->
            listOf(false, true).forEach { dark ->
                val scheme = resolveColorScheme(preset, dark)
                scheme.whiteTiers().forEach { (name, fill) ->
                    assertFalse(
                        "$preset dark=$dark $name",
                        needsFlatCardBorder(irisLight = false, fill = fill, page = scheme.background),
                    )
                }
            }
        }
    }

    @Test
    fun theHairlineIsInsideTheCardAndFine() {
        assertEquals(1f, FlatCardBorderWidth.value, 0f)
    }
}
