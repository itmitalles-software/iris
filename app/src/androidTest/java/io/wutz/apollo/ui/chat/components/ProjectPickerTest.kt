package io.wutz.apollo.ui.chat.components

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.wutz.apollo.data.model.ProjectInfo
import io.wutz.apollo.theme.HermesControlTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ProjectPickerTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun theLastOfManyProjectsCanBeReachedAndPicked() {
        var picked: ProjectInfo? = null
        compose.setContent {
            HermesControlTheme {
                ProjectPickerChip(
                    projects = List(40) { ProjectInfo(id = "p$it", name = "Project $it") },
                    selected = null,
                    onSelect = { picked = it },
                )
            }
        }

        compose.onNodeWithTag("chat_project_chip").performClick()
        compose
            .onNodeWithText("Project 39")
            .performScrollTo()
            .assertIsDisplayed()
            .performClick()

        compose.runOnIdle { assertEquals("p39", picked?.id) }
    }
}
