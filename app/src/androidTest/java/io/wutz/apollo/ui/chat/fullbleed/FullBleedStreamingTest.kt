package io.wutz.apollo.ui.chat.fullbleed

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.MediumTest
import io.wutz.apollo.ui.chat.ChatMessage
import io.wutz.apollo.ui.chat.MessageRole
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@MediumTest
class FullBleedStreamingTest {
    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun typingEffect_doesNotStartOverWhenTheReplyScrollsBackIntoView() {
        val listState = LazyListState()
        val reply =
            ChatMessage(id = "a1", role = MessageRole.ASSISTANT, content = "first second lastword", isStreaming = true)
        composeTestRule.setContent {
            LazyColumn(state = listState) {
                item(key = "prose-a1") {
                    // So slow that only the first word is typed during the test.
                    StreamingFullBleedWithTypingEffect(streaming = reply, typingDelayMs = 600_000)
                }
                items(count = 30) { Spacer(Modifier.height(400.dp)) }
            }
        }
        composeTestRule.onNodeWithText("lastword", substring = true).assertDoesNotExist()

        composeTestRule.runOnIdle { listState.requestScrollToItem(20) }
        composeTestRule.waitForIdle()
        composeTestRule.runOnIdle { listState.requestScrollToItem(0) }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText("lastword", substring = true).assertExists()
    }
}
