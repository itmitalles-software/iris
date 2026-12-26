package io.wutz.apollo.ui.billing

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.MediumTest
import io.wutz.apollo.R
import io.wutz.apollo.data.model.SubscriptionCurrent
import io.wutz.apollo.data.model.SubscriptionStateResponse
import io.wutz.apollo.theme.HermesControlTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The subscription must not change without a confirmation, and a scheduled cancellation can be taken back. */
@RunWith(AndroidJUnit4::class)
@MediumTest
class BillingContentTest {
    @get:Rule
    val composeTestRule = createAndroidComposeRule<ComponentActivity>()

    private val changes = mutableListOf<Pair<String?, Boolean?>>()
    private var resumed = 0

    private fun setContent(current: SubscriptionCurrent) {
        val subscription =
            SubscriptionStateResponse(ok = true, logged_in = true, can_change_plan = true, current = current)
        composeTestRule.setContent {
            HermesControlTheme {
                BillingContent(
                    state = BillingUiState(subscription = subscription),
                    onUpgrade = {},
                    onChange = { tier, cancel -> changes += tier to cancel },
                    onResume = { resumed++ },
                    onPreview = {},
                )
            }
        }
    }

    private fun text(id: Int): String = composeTestRule.activity.getString(id)

    @Test
    fun cancellingAsksFirst() {
        setContent(SubscriptionCurrent(tier_name = "Plus", cycle_ends_at = "2027-01-01"))

        composeTestRule.onNodeWithText(text(R.string.billing_cancel_subscription)).performClick()
        composeTestRule.onNodeWithText(text(R.string.billing_keep_subscription)).performClick()
        assertEquals(emptyList<Pair<String?, Boolean?>>(), changes)

        composeTestRule.onNodeWithText(text(R.string.billing_cancel_subscription)).performClick()
        composeTestRule.onAllNodesWithText(text(R.string.billing_cancel_subscription)).onLast().performClick()
        assertEquals(listOf<Pair<String?, Boolean?>>(null to true), changes)
    }

    @Test
    fun scheduledCancellationCanBeResumed() {
        setContent(
            SubscriptionCurrent(
                tier_name = "Plus",
                cancel_at_period_end = true,
                cancellation_effective_display = "1 Jan 2027",
            ),
        )

        val ends = composeTestRule.activity.getString(R.string.billing_cancelled_ends, "1 Jan 2027")
        composeTestRule.onNodeWithText(ends).assertExists()
        composeTestRule.onNodeWithText(text(R.string.billing_cancel_subscription)).assertDoesNotExist()
        composeTestRule.onNodeWithText(text(R.string.billing_resume_subscription)).performClick()
        assertEquals(1, resumed)
    }
}
