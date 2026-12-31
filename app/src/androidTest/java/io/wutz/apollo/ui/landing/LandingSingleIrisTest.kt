package io.wutz.apollo.ui.landing

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.MediumTest
import io.wutz.apollo.theme.HermesControlTheme
import io.wutz.apollo.theme.ThemePreset
import io.wutz.apollo.ui.common.IRIS_EMBLEM_TAG
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Owner rule: Iris appears once per screen, so the emblem only stands in for the illustration. */
@RunWith(AndroidJUnit4::class)
@MediumTest
class LandingSingleIrisTest {
    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun irisThemeShowsTheIllustrationWithoutTheEmblem() {
        setLanding(ThemePreset.APOLLO)
        emblems().assertCountEquals(0)
    }

    @Test
    fun otherThemesShowTheEmblemInstead() {
        setLanding(ThemePreset.entries.first { it != ThemePreset.APOLLO })
        emblems().assertCountEquals(1)
    }

    private fun setLanding(preset: ThemePreset) =
        composeTestRule.setContent {
            HermesControlTheme(themePreset = preset) { LandingScreen(onAuthLogin = {}) }
        }

    private fun emblems() = composeTestRule.onAllNodesWithTag(IRIS_EMBLEM_TAG, useUnmergedTree = true)
}
