package io.wutz.apollo.ui.chat.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.MediumTest
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@MediumTest
class CodeBlockDirectionTest {
    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun longCodeLine_opensAtItsStartInARightToLeftLayout() {
        val code = "val start = " + "someLongIdentifier + ".repeat(12) + "end"
        composeTestRule.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                Box(Modifier.width(240.dp)) {
                    CodeBlockCard(code = code, language = "kotlin", onCopy = {})
                }
            }
        }

        val card = composeTestRule.onNodeWithTag("code_block").getUnclippedBoundsInRoot()
        val text = composeTestRule.onNodeWithText(code).getUnclippedBoundsInRoot()
        check(text.left >= card.left) { "code starts at ${text.left}, left of the card at ${card.left}" }
    }
}
