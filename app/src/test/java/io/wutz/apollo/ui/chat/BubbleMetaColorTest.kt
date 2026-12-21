package io.wutz.apollo.ui.chat

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import io.wutz.apollo.theme.presets.irisPalette
import io.wutz.apollo.ui.sessions.components.contrastRatio
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Time, copy icon and token count on the user bubble keep 4.5:1 (found on the emulator: 2.6:1 on the light bubble). */
class BubbleMetaColorTest {
    private fun ratio(
        meta: Color,
        container: Color,
    ) = contrastRatio(meta.compositeOver(container), container)

    @Test
    fun keepsThePreferredDimmingWhenThereIsPlentyOfContrast() {
        val meta = secondaryOnBubble(Color.White, Color.Black, 0.6f)
        assertEquals(0.6f, meta.alpha, 0.001f)
    }

    @Test
    fun raisesTheAlphaOnlyAsFarAsNeeded() {
        val content = Color.Black
        val container = Color(0xFFA259F5)
        val meta = secondaryOnBubble(content, container, 0.6f)
        assertTrue("alpha ${meta.alpha} should be above the preferred 0.6", meta.alpha > 0.6f)
        assertTrue("alpha ${meta.alpha} must reach 4.5:1", ratio(meta, container) >= BUBBLE_META_MIN_CONTRAST)
        val oneStepDimmer = content.copy(alpha = meta.alpha - 0.05f)
        assertTrue("one step dimmer must fall below 4.5:1", ratio(oneStepDimmer, container) < BUBBLE_META_MIN_CONTRAST)
    }

    @Test
    fun usesFullStrengthWhenOnlyFullStrengthPasses() {
        // The Iris light bubble (fill A05CF5, text 1A1029): the text is 4.65:1, so any dimming drops below 4.5:1.
        val container = Color(0xFFA05CF5)
        val content = Color(0xFF1A1029)
        assertTrue("fixture: the content itself passes", ratio(content, container) >= BUBBLE_META_MIN_CONTRAST)
        assertTrue(
            "fixture: 5 % dimming already fails",
            ratio(content.copy(alpha = 0.95f), container) < BUBBLE_META_MIN_CONTRAST,
        )
        assertEquals(1f, secondaryOnBubble(content, container, 0.6f).alpha, 0.001f)
    }

    @Test
    fun fallsBackToTheContentColorWhenEvenFullStrengthFails() {
        val meta = secondaryOnBubble(Color(0xFF808080), Color(0xFF909090), 0.6f)
        assertEquals(1f, meta.alpha, 0.001f)
    }

    @Test
    fun irisBubblesKeepTheContrastForEveryHueInBothModes() {
        (0 until 360 step 5).forEach { hue ->
            listOf(false, true).forEach { dark ->
                val scheme = requireNotNull(irisPalette(hue).schemeFor(dark))
                val fill = scheme.primaryContainer
                listOf(0.6f, 0.7f).forEach { preferred ->
                    val meta = secondaryOnBubble(scheme.onPrimaryContainer, fill, preferred)
                    val value = ratio(meta, fill)
                    assertTrue(
                        "hue $hue dark=$dark preferred=$preferred: ${"%.2f".format(value)}:1",
                        value >= BUBBLE_META_MIN_CONTRAST,
                    )
                }
            }
        }
    }
}
