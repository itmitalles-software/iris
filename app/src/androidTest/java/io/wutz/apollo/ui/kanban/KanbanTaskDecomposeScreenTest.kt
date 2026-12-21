package io.wutz.apollo.ui.kanban

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.MediumTest
import androidx.test.platform.app.InstrumentationRegistry
import io.wutz.apollo.R
import io.wutz.apollo.data.model.KanbanHomeChannel
import io.wutz.apollo.data.model.KanbanTaskFull
import io.wutz.apollo.data.model.TaskLinks
import io.wutz.apollo.theme.HermesControlTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Issue #40: decompose confirmation and progress, and the home-channel switches on the task overview. */
@RunWith(AndroidJUnit4::class)
@MediumTest
class KanbanTaskDecomposeScreenTest {
    @get:Rule
    val composeTestRule = createComposeRule()

    private val channels =
        listOf(
            KanbanHomeChannel(platform = "telegram", name = "Home", subscribed = true),
            KanbanHomeChannel(platform = "discord", name = "Ops", subscribed = false),
        )

    private fun setOverview(
        status: String = "triage",
        isDecomposing: Boolean = false,
        homeChannels: List<KanbanHomeChannel> = emptyList(),
        onDecompose: () -> Unit = {},
        onToggle: (String, Boolean) -> Unit = { _, _ -> },
    ) {
        composeTestRule.setContent {
            HermesControlTheme {
                TaskOverviewTab(
                    task = KanbanTaskFull(id = "t_1", title = "Big job", status = status),
                    links = TaskLinks(),
                    profiles = emptyList(),
                    modelProviders = emptyList(),
                    pinnedModels = emptyList(),
                    estimate = null,
                    isEstimating = false,
                    onReassign = {},
                    onUpdateModel = {},
                    onEstimate = {},
                    onNavigateToTask = {},
                    onSaveDescription = {},
                    onReclaim = {},
                    isSpecifying = false,
                    isDecomposing = isDecomposing,
                    homeChannels = homeChannels,
                    homeChannelBusy = emptySet(),
                    isLinking = false,
                    onSpecify = {},
                    onDecompose = onDecompose,
                    onToggleHomeChannel = onToggle,
                    onAddParent = {},
                )
            }
        }
    }

    private fun text(id: Int) = InstrumentationRegistry.getInstrumentation().targetContext.getString(id)

    @Test
    fun decomposeAsksForConfirmationAndOnlyThenRuns() {
        var runs = 0
        setOverview(onDecompose = { runs++ })

        composeTestRule.onNodeWithTag("kanban_decompose_button").performScrollTo().performClick()
        composeTestRule.onNodeWithText(text(R.string.kanban_decompose_confirm_title)).assertIsDisplayed()
        assertEquals(0, runs)

        composeTestRule.onNodeWithText(text(R.string.action_cancel)).performClick()
        assertEquals(0, runs)

        composeTestRule.onNodeWithTag("kanban_decompose_button").performClick()
        composeTestRule.onNodeWithText(text(R.string.kanban_decompose_confirm_action)).performClick()
        assertEquals(1, runs)
    }

    @Test
    fun progressShowsWhileDecomposingAndDisablesTheButton() {
        setOverview(isDecomposing = true)

        composeTestRule.onNodeWithTag("kanban_decompose_progress").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("kanban_decompose_button").assertIsNotEnabled()
    }

    @Test
    fun onlyTriageTasksOfferDecompose() {
        setOverview(status = "todo")

        composeTestRule.onNodeWithTag("kanban_decompose_button").assertDoesNotExist()
    }

    @Test
    fun homeChannelSwitchReportsThePlatformAndTheNewState() {
        var toggled: Pair<String, Boolean>? = null
        setOverview(homeChannels = channels, onToggle = { platform, on -> toggled = platform to on })

        composeTestRule.onNodeWithTag("kanban_notifications_card").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("kanban_home_channel_discord").performScrollTo().performClick()

        assertEquals("discord" to true, toggled)
    }

    @Test
    fun withoutHomeChannelsTheNotificationsCardIsHidden() {
        setOverview(homeChannels = emptyList())

        composeTestRule.onNodeWithTag("kanban_notifications_card").assertDoesNotExist()
    }
}
