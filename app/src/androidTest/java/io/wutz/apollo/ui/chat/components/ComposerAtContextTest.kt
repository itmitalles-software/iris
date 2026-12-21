package io.wutz.apollo.ui.chat.components

import androidx.activity.ComponentActivity
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.MediumTest
import io.wutz.apollo.data.ws.CommandCatalog
import io.wutz.apollo.data.ws.contract.CompletionItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The composer's `@` context palette: shown only inside an `@` token, replaces only that token. */
@RunWith(AndroidJUnit4::class)
@MediumTest
class ComposerAtContextTest {
    @get:Rule
    val composeTestRule = createAndroidComposeRule<ComponentActivity>()

    private val words = mutableListOf<String?>()
    private val items =
        listOf(
            CompletionItem(text = "@file:src/a.kt", display = "a.kt", meta = "src"),
            CompletionItem(text = "@folder:src/", display = "src/", meta = "dir"),
            CompletionItem(text = "@diff", display = "@diff", meta = "git diff"),
        )

    @OptIn(ExperimentalFoundationApi::class)
    private fun setComposer(
        input: TextFieldState,
        isConnected: Boolean = true,
        isSessionReady: Boolean = true,
    ) {
        composeTestRule.setContent {
            ChatInputBar(
                inputState = input,
                onSend = {},
                onMicTap = {},
                isListening = false,
                isAgentTyping = false,
                isConnected = isConnected,
                isSessionReady = isSessionReady,
                commandCatalog = CommandCatalog(),
                atSuggestions = items,
                onAtWordChange = { words += it },
            )
        }
    }

    private fun state(
        text: String,
        cursor: Int = text.length,
    ) = TextFieldState(text, TextRange(cursor))

    @Test
    fun paletteShowsInsideAnAtTokenAndReportsTheWord() {
        setComposer(state("see @fi"))

        composeTestRule.onNodeWithTag("chat_at_palette").assertIsDisplayed()
        composeTestRule.onNodeWithText("a.kt").assertIsDisplayed()
        composeTestRule.runOnIdle { assertEquals("@fi", words.last()) }
    }

    @Test
    fun paletteStaysHiddenOutsideAnAtToken() {
        setComposer(state("plain text"))

        composeTestRule.onAllNodesWithTag("chat_at_palette").assertCountEquals(0)
        composeTestRule.runOnIdle { assertEquals(null, words.last()) }
    }

    @Test
    fun paletteStaysHiddenWhileTheSessionIsNotReady() {
        setComposer(state("@fi"), isSessionReady = false)

        composeTestRule.onAllNodesWithTag("chat_at_palette").assertCountEquals(0)
        composeTestRule.runOnIdle { assertEquals(null, words.last()) }
    }

    @Test
    fun pickingAFileReplacesOnlyTheTokenAndKeepsTheRestOfTheDraft() {
        val input = state("compare @fi with the other file", cursor = 11)
        setComposer(input)

        composeTestRule.onNodeWithText("a.kt").performClick()

        composeTestRule.runOnIdle {
            assertEquals("compare @file:src/a.kt with the other file", input.text.toString())
            assertEquals(TextRange(22), input.selection)
        }
    }

    @Test
    fun pickingAFolderKeepsTheCursorInsideTheTokenForTheNextQuery() {
        val input = state("@fo")
        setComposer(input)

        composeTestRule.onNodeWithText("src/").performClick()

        composeTestRule.runOnIdle {
            assertEquals("@folder:src/", input.text.toString())
            assertEquals(TextRange(12), input.selection)
            assertEquals("@folder:src/", words.last())
        }
    }

    @Test
    fun pickingADirectiveAtTheEndAddsOneSpace() {
        val input = state("look at @di")
        setComposer(input)

        composeTestRule.onNodeWithText("@diff").performClick()

        composeTestRule.runOnIdle {
            assertEquals("look at @diff ", input.text.toString())
            assertTrue(input.selection.collapsed)
            assertEquals(14, input.selection.end)
            assertEquals(null, words.last())
        }
    }

    @Test
    fun rowsAreAtLeast48DpTall() {
        setComposer(state("@"))

        composeTestRule.onAllNodesWithTag("chat_at_item")[0].assertHeightIsAtLeast(48.dp)
        composeTestRule.onAllNodesWithTag("chat_at_item")[2].assertHeightIsAtLeast(48.dp)
    }
}
