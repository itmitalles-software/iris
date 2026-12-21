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
import io.wutz.apollo.theme.AccentMode
import io.wutz.apollo.theme.DEFAULT_ACCENT_HUE
import io.wutz.apollo.theme.HermesControlTheme
import io.wutz.apollo.theme.ThemePreference
import io.wutz.apollo.theme.ThemePreset
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

/** Settings > Appearance: the rainbow slider picks a custom hue, the chip returns to the colorful default. */
class AccentPickerTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun sliderSwitchesToCustomAndColorfulChipRestoresTheDefault() {
        var mode by mutableStateOf(AccentMode.COLORFUL)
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
                        onColorfulSelected = { mode = AccentMode.COLORFUL },
                        onHueChange = {
                            mode = AccentMode.CUSTOM
                            hue = it
                        },
                    )
                }
            }
        }

        composeRule.onNodeWithTag("accent_colorful").assertIsSelected()
        composeRule
            .onNodeWithTag("accent_hue_slider")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Hue 210 degrees"))

        // TalkBack and keyboards drive the slider through its setProgress action.
        composeRule.onNodeWithTag("accent_hue_slider").performSemanticsAction(SemanticsActions.SetProgress) { it(48f) }
        composeRule.waitForIdle()
        assertEquals(AccentMode.CUSTOM, mode)
        assertEquals(48, hue)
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
    }
}
