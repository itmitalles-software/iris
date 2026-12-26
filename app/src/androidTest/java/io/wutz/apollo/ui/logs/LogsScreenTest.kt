package io.wutz.apollo.ui.logs

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.MediumTest
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@MediumTest
class LogsScreenTest {
    @get:Rule
    val composeTestRule = createComposeRule()

    private val viewModel =
        mockk<LogsViewModel>(relaxed = true) {
            // clearOnScopeChange keeps its state here; a relaxed mock would hand back a foreign object.
            every { getCloseable<AutoCloseable>(any()) } returns null
        }
    private val uiState = MutableStateFlow(LogsUiState())

    @Before
    fun setUp() {
        every { viewModel.uiState } returns uiState.asStateFlow()
    }

    @Test
    fun aSecondFilterKeepsTheFirst_andIsHighlighted() {
        uiState.value = LogsUiState(logs = listOf("a line"), filters = LogsFilters(file = "errors"))
        composeTestRule.setContent { LogsScreen(viewModel = viewModel) }

        composeTestRule.onNodeWithText("Errors").assertIsSelected()
        composeTestRule.onNodeWithText("Debug").performClick()

        verify { viewModel.setFilters(LogsFilters(file = "errors", level = "DEBUG")) }
    }

    @Test
    fun filtersStayReachable_whenNothingMatches() {
        uiState.value = LogsUiState(logs = emptyList(), filters = LogsFilters(level = "ERROR"))
        composeTestRule.setContent { LogsScreen(viewModel = viewModel) }

        composeTestRule.onNodeWithText("No logs available").assertExists()
        // The filter row scrolls sideways; on a narrow display this chip starts outside the view.
        composeTestRule
            .onNodeWithText("Error")
            .performScrollTo()
            .assertIsDisplayed()
            .assertIsSelected()
    }
}
