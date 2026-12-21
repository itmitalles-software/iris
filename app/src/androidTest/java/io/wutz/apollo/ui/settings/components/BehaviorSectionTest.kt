package io.wutz.apollo.ui.settings.components

import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.MediumTest
import androidx.test.platform.app.InstrumentationRegistry
import io.wutz.apollo.R
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@MediumTest
class BehaviorSectionTest {
    @get:Rule
    val composeTestRule = createComposeRule()

    private fun string(id: Int) = InstrumentationRegistry.getInstrumentation().targetContext.getString(id)

    private fun show(
        keepConnected: Boolean,
        notifyCompletions: Boolean,
        onKeepConnectedChange: (Boolean) -> Unit = {},
    ) {
        composeTestRule.setContent {
            BehaviorSection(
                autoReconnect = true,
                onAutoReconnectChange = {},
                keepConnectedInBackground = keepConnected,
                onKeepConnectedInBackgroundChange = onKeepConnectedChange,
                notifySessionCompletions = notifyCompletions,
                onNotifySessionCompletionsChange = {},
                restoreLastSession = true,
                onRestoreLastSessionChange = {},
            )
        }
    }

    @Test
    fun hintExplainsApprovalsWhileNothingKeepsTheConnection() {
        show(keepConnected = false, notifyCompletions = false)

        composeTestRule
            .onNodeWithTag("settings_keep_connected_hint")
            .assertTextEquals(string(R.string.settings_keep_connected_in_background_hint))
    }

    @Test
    fun hintIsHiddenWhileTheSwitchKeepsTheConnection() {
        show(keepConnected = true, notifyCompletions = false)

        composeTestRule.onNodeWithTag("settings_keep_connected_hint").assertDoesNotExist()
    }

    @Test
    fun hintIsHiddenWhileSessionCompletionAlertsKeepTheConnection() {
        show(keepConnected = false, notifyCompletions = true)

        composeTestRule.onNodeWithTag("settings_keep_connected_hint").assertDoesNotExist()
    }

    @Test
    fun switchStillTogglesWithTheHintShown() {
        var requested: Boolean? = null
        show(keepConnected = false, notifyCompletions = false) { requested = it }

        composeTestRule
            .onNode(hasText(string(R.string.settings_keep_connected_in_background_title)) and isToggleable())
            .assertIsOff()
            .performClick()

        assertEquals(true, requested)
    }
}
