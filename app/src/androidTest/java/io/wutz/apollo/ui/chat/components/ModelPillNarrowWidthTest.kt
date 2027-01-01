package io.wutz.apollo.ui.chat.components

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.MediumTest
import io.wutz.apollo.data.ws.CommandCatalog
import io.wutz.apollo.theme.HermesControlTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Ensures the model selector stays visible and tappable on a 320 dp narrow phone (#205). */
@RunWith(AndroidJUnit4::class)
@MediumTest
@OptIn(ExperimentalFoundationApi::class)
class ModelPillNarrowWidthTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun modelButtonKeepsMinimumWidthOnNarrowPhone() {
        compose.setContent {
            HermesControlTheme {
                Box(Modifier.width(320.dp)) {
                    ChatInputBar(
                        inputState = rememberTextFieldState(),
                        onSend = {},
                        onMicTap = {},
                        isListening = false,
                        isAgentTyping = false,
                        isConnected = true,
                        commandCatalog = CommandCatalog(),
                        isSessionReady = true,
                        currentSessionModel = "anthropic/claude-opus-4-6-very-long-model-name",
                        reasoningLevel = "High",
                        supportsReasoning = true,
                    )
                }
            }
        }

        val node = compose.onNodeWithTag("model_chip")
        node.assertIsDisplayed().assertHasClickAction()
        val clippedModel = node.fetchSemanticsNode().boundsInRoot
        val minWidthPx = with(compose.density) { 47.5.dp.toPx() }
        assertTrue(
            "Expected model_chip visible width >= $minWidthPx px (47.5.dp), got ${clippedModel.width} px",
            clippedModel.width >= minWidthPx,
        )
    }

    @Test
    fun longModelNameInRtlShowsStartOfModelId() {
        val modelId = "stub-long-model-name-for-narrow-phone-check"
        compose.setContent {
            HermesControlTheme {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                    Box(Modifier.width(320.dp)) {
                        ChatInputBar(
                            inputState = rememberTextFieldState(),
                            onSend = {},
                            onMicTap = {},
                            isListening = false,
                            isAgentTyping = false,
                            isConnected = true,
                            commandCatalog = CommandCatalog(),
                            isSessionReady = true,
                            currentSessionModel = modelId,
                            reasoningLevel = null,
                            supportsReasoning = true,
                        )
                    }
                }
            }
        }

        val modelNode = compose.onNodeWithTag("model_chip")
        modelNode.assertIsDisplayed().assertHasClickAction()
        val clippedModel = modelNode.fetchSemanticsNode().boundsInRoot
        val clippedReasoning = compose.onNodeWithTag("reasoning_chip").fetchSemanticsNode().boundsInRoot
        val minWidthPx = with(compose.density) { 47.5.dp.toPx() }
        assertTrue(
            "Expected model_chip visible width >= $minWidthPx px (47.5.dp), got ${clippedModel.width} px",
            clippedModel.width >= minWidthPx,
        )
        assertTrue(
            "Expected model_chip (${clippedModel.left}) to sit right of reasoning_chip (${clippedReasoning.right})",
            clippedModel.left >= clippedReasoning.right - 2f,
        )

        val textNode = compose.onNodeWithText(modelId, useUnmergedTree = true).fetchSemanticsNode()
        val textLeft = textNode.positionInRoot.x
        val textRight = textLeft + textNode.size.width
        assertTrue(
            "Expected LTR model text start ($textLeft) at start of model_chip (${clippedModel.left})",
            textLeft >= clippedModel.left - 2f,
        )
        assertTrue(
            "Expected long model text right ($textRight) to overflow past model_chip right (${clippedModel.right})",
            textRight > clippedModel.right,
        )
    }
}
