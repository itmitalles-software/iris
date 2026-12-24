package io.wutz.apollo.ui.settings.components

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import io.wutz.apollo.theme.AccentMode
import io.wutz.apollo.theme.DEFAULT_ACCENT_HUE
import io.wutz.apollo.theme.DEFAULT_ACCENT_MODE
import io.wutz.apollo.theme.HermesControlTheme
import io.wutz.apollo.theme.ThemePreference
import io.wutz.apollo.theme.ThemePreset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** Settings > Appearance: the hue slider picks a custom accent, the chips return to rainbow or colorful. */
class AccentPickerTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun sliderSwitchesToCustomAndTheChipsRestoreRainbowAndColorful() {
        var mode by mutableStateOf(DEFAULT_ACCENT_MODE)
        var hue by mutableIntStateOf(DEFAULT_ACCENT_HUE)
        composeRule.setContent {
            HermesControlTheme(
                themePreference = ThemePreference.LIGHT,
                themePreset = ThemePreset.APOLLO,
                accentMode = mode,
                accentHue = hue,
            ) {
                Column {
                    AccentPicker(
                        accentMode = mode,
                        accentHue = hue,
                        onNeutralSelected = { mode = AccentMode.NEUTRAL },
                        onColorfulSelected = { mode = AccentMode.COLORFUL },
                        onHueChange = {
                            mode = AccentMode.CUSTOM
                            hue = it
                        },
                    )
                }
            }
        }

        assertEquals("neutral is the default", AccentMode.NEUTRAL, mode)
        composeRule.onNodeWithTag("accent_neutral").assertIsSelected()
        composeRule.onNodeWithTag("accent_colorful").assertIsNotSelected()
        composeRule
            .onNodeWithTag("accent_hue_slider")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Hue 275 degrees"))

        // TalkBack and keyboards drive the slider through its setProgress action.
        composeRule.onNodeWithTag("accent_hue_slider").performSemanticsAction(SemanticsActions.SetProgress) { it(48f) }
        composeRule.waitForIdle()
        assertEquals(AccentMode.CUSTOM, mode)
        assertEquals(48, hue)
        composeRule.onNodeWithTag("accent_neutral").assertIsNotSelected()
        composeRule.onNodeWithTag("accent_colorful").assertIsNotSelected()
        composeRule.onNodeWithTag("accent_preview").assertIsDisplayed()
        composeRule
            .onNodeWithTag("accent_hue_slider")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Hue 48 degrees"))

        composeRule.onNodeWithTag("accent_colorful").performClick()
        composeRule.waitForIdle()
        assertEquals(AccentMode.COLORFUL, mode)
        assertEquals("the custom hue is kept", 48, hue)
        composeRule.onNodeWithTag("accent_colorful").assertIsSelected()
        composeRule.onNodeWithTag("accent_neutral").assertIsNotSelected()

        composeRule.onNodeWithTag("accent_neutral").performClick()
        composeRule.waitForIdle()
        assertEquals(AccentMode.NEUTRAL, mode)
        assertEquals("the custom hue is kept", 48, hue)
        composeRule.onNodeWithTag("accent_neutral").assertIsSelected()
        composeRule.onNodeWithTag("accent_colorful").assertIsNotSelected()
    }

    @Test
    fun draggingTheSliderCommitsTheNewHueWhenTheGestureEnds() {
        var committed = -1
        composeRule.setContent {
            HermesControlTheme(
                themePreference = ThemePreference.LIGHT,
                themePreset = ThemePreset.APOLLO,
                accentMode = DEFAULT_ACCENT_MODE,
                accentHue = DEFAULT_ACCENT_HUE,
            ) {
                AccentPicker(
                    accentMode = DEFAULT_ACCENT_MODE,
                    accentHue = DEFAULT_ACCENT_HUE,
                    onNeutralSelected = {},
                    onColorfulSelected = {},
                    onHueChange = { committed = it },
                )
            }
        }

        composeRule.onNodeWithTag("accent_hue_slider").performTouchInput { swipeLeft() }
        composeRule.waitForIdle()
        assertTrue("a drag to the left commits a lower hue (got $committed)", committed in 0 until DEFAULT_ACCENT_HUE)
    }
}
