package io.wutz.apollo.theme

import androidx.compose.foundation.BorderStroke
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SmallTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** `flatCardBorder` reads the real theme: a hairline in Iris light only, never in dark, other presets or Material You. */
@RunWith(AndroidJUnit4::class)
@SmallTest
class FlatCardBorderWiringTest {
    @get:Rule
    val composeTestRule = createComposeRule()

    private fun border(
        preference: ThemePreference,
        preset: ThemePreset = ThemePreset.APOLLO,
        dynamic: Boolean = false,
        fill: (androidx.compose.material3.ColorScheme) -> Color = { it.surfaceContainer },
    ): Pair<BorderStroke?, Color> {
        var result: BorderStroke? = null
        var outline = Color.Unspecified
        composeTestRule.setContent {
            HermesControlTheme(themePreference = preference, themePreset = preset, useDynamicColors = dynamic) {
                result = flatCardBorder(fill(MaterialTheme.colorScheme))
                outline = MaterialTheme.colorScheme.outlineVariant
            }
        }
        composeTestRule.waitForIdle()
        return result to outline
    }

    @Test
    fun irisLightDrawsTheOutlineVariantHairline() {
        val (border, outline) = border(ThemePreference.LIGHT)
        assertNotNull(border)
        assertEquals(1.dp, border!!.width)
        assertEquals(outline, (border.brush as androidx.compose.ui.graphics.SolidColor).value)
    }

    @Test
    fun irisLightGreyFillGetsNone() {
        assertNull(border(ThemePreference.LIGHT) { it.surfaceContainerHighest }.first)
    }

    @Test
    fun irisDarkGetsNone() {
        assertNull(border(ThemePreference.DARK).first)
    }

    @Test
    fun otherPresetsGetNone() {
        val results = mutableMapOf<ThemePreset, BorderStroke?>()
        composeTestRule.setContent {
            ThemePreset.entries.filter { it != ThemePreset.APOLLO }.forEach { preset ->
                HermesControlTheme(themePreference = ThemePreference.LIGHT, themePreset = preset) {
                    results[preset] = flatCardBorder(MaterialTheme.colorScheme.surfaceContainer)
                }
            }
        }
        composeTestRule.waitForIdle()
        assertEquals(ThemePreset.entries.size - 1, results.size)
        results.forEach { (preset, border) -> assertNull("$preset", border) }
    }

    @Test
    fun dynamicColorsGetNone() {
        assertNull(border(ThemePreference.LIGHT, dynamic = true).first)
    }
}
