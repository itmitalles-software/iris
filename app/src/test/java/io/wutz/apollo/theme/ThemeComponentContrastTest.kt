package io.wutz.apollo.theme

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertTrue
import org.junit.Test

/** Enabled-state contract for the pinned Material 3 defaults, verified again by the device gallery. */
class ThemeComponentContrastTest {
    @Test
    fun everyResolvedPresetSupportsEnabledComponentStates() {
        ThemeRegistry.forEach { (preset, _) ->
            listOf(true, false).forEach { dark ->
                val c = resolveColorScheme(preset, dark)
                // PR #1417: these are component-state combinations, not just on-color pairs.
                val graphics = componentGraphicPairs(c)
                val text = componentTextPairs(c)
                graphics.forEach { (name, pair) -> checkPair(preset, dark, name, pair, 3f) }
                text.forEach { (name, pair) -> checkPair(preset, dark, name, pair, 4.5f) }
            }
        }
    }

    private fun checkPair(
        preset: ThemePreset,
        dark: Boolean,
        name: String,
        pair: Pair<Color, Color>,
        minimum: Float,
    ) {
        val ratio = contrastRatio(pair.first, pair.second)
        assertTrue("$preset dark=$dark $name is $ratio, expected >= $minimum", ratio >= minimum)
    }
}
