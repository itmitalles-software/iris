package io.wutz.apollo.ui.chat.components

import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.LayoutDirection
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.MediumTest
import io.wutz.apollo.theme.HermesControlTheme
import io.wutz.apollo.ui.chat.ContextBreakdown
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Regression coverage for backend-reported context occupancy.
 *
 * Cumulative REST input-token accounting must never masquerade as the live
 * context-window numerator when the backend has not reported context_used.
 */
@RunWith(AndroidJUnit4::class)
@MediumTest
class ContextUsageComponentsTest {
    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun chip_missingBackendOccupancy_doesNotShowFakeZeroPercent() {
        composeTestRule.setContent {
            HermesControlTheme {
                ContextUsageChip(
                    usedTokens = null,
                    fullTokens = 128_000L,
                )
            }
        }

        composeTestRule
            .onNodeWithText("— / 128k context")
            .assertIsDisplayed()

        composeTestRule
            .onNodeWithText("0%")
            .assertDoesNotExist()
    }

    @Test
    fun chip_backendOccupancyAvailable_showsDeterminateUsage() {
        composeTestRule.setContent {
            HermesControlTheme {
                ContextUsageChip(
                    usedTokens = 64_000L,
                    fullTokens = 128_000L,
                )
            }
        }

        composeTestRule
            .onNodeWithText("64k / 128k context")
            .assertIsDisplayed()

        composeTestRule
            .onNodeWithText("50%")
            .assertIsDisplayed()
    }

    @OptIn(ExperimentalMaterial3Api::class)
    @Test
    fun detailSheet_missingBackendOccupancy_doesNotUseCumulativeInputTokensAsNumerator() {
        composeTestRule.setContent {
            HermesControlTheme {
                ContextDetailSheet(
                    breakdown =
                        ContextBreakdown(
                            inputTokens = 12_300L,
                            outputTokens = 2_000L,
                            cacheReadTokens = 500L,
                            cacheWriteTokens = 250L,
                            reasoningTokens = 100L,
                            messageCount = 4,
                        ),
                    usedTokens = null,
                    fullTokens = 128_000L,
                    onDismiss = {},
                )
            }
        }

        // The live numerator is unavailable, even though cumulative REST
        // input-token accounting exists below in the detail breakdown.
        composeTestRule
            .onNodeWithText("—")
            .assertIsDisplayed()

        composeTestRule
            .onNodeWithText("Context window usage unavailable")
            .assertIsDisplayed()

        // Cumulative accounting is still preserved as informational detail.
        composeTestRule
            .onNodeWithText("12.3k")
            .assertIsDisplayed()

        // Most important regression guard: null occupancy is not rendered as
        // a determinate zero-percent context state.
        composeTestRule
            .onNodeWithText("0% of context window used")
            .assertDoesNotExist()
    }

    @Test
    fun chip_inRtlLayout_keepsUsedBeforeFullOrder() {
        val label = "60 / 64k context"
        composeTestRule.setContent {
            HermesControlTheme {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                    ContextUsageChip(
                        usedTokens = 60L,
                        fullTokens = 64_000L,
                    )
                }
            }
        }

        val node = composeTestRule.onNodeWithText(label).assertIsDisplayed()
        val layouts = mutableListOf<TextLayoutResult>()
        val gotLayout =
            node
                .fetchSemanticsNode()
                .config[SemanticsActions.GetTextLayoutResult]
                .action
                ?.invoke(layouts)
        assertTrue("Expected TextLayoutResult for '$label'", gotLayout == true && layouts.isNotEmpty())
        val layout = layouts.first()
        val usedLeft = layout.getBoundingBox(0).left
        val fullLeft = layout.getBoundingBox(label.indexOf("64k")).left
        assertTrue("Expected '$label' to render used ($usedLeft) left of full ($fullLeft)", usedLeft < fullLeft)
    }
}
