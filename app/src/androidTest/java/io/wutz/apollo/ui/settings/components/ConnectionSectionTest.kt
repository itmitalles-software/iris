package io.wutz.apollo.ui.settings.components

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.MediumTest
import androidx.test.platform.app.InstrumentationRegistry
import io.wutz.apollo.R
import io.wutz.apollo.ui.common.UiText
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@MediumTest
class ConnectionSectionTest {
    @get:Rule
    val compose = createComposeRule()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun logoutRequiresConfirmationAndCanBeCancelled() {
        var logouts = 0
        val logout = context.getString(R.string.settings_logout)
        val warning = context.getString(R.string.settings_logout_confirm_message)
        compose.setContent { LogoutButton { logouts++ } }

        compose.onNodeWithText(logout).performClick()
        compose.onNodeWithText(warning).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.action_cancel)).performClick()
        compose.onNodeWithText(warning).assertDoesNotExist()
        assertEquals(0, logouts)

        compose.onNodeWithText(logout).performClick()
        compose.onNode(hasText(logout) and hasAnyAncestor(isDialog())).performClick()
        compose.onNodeWithText(warning).assertDoesNotExist()
        assertEquals(1, logouts)
    }

    @Test
    fun connectionFailureShowsLocalizedReason() {
        val reason = context.getString(R.string.network_error_auth_expired)
        compose.setContent {
            TestResultCard(
                UiText.failure(
                    R.string.connect_error_connection_failed,
                    UiText.res(R.string.network_error_auth_expired),
                ),
            )
        }
        compose.onNodeWithText(context.getString(R.string.connect_error_connection_failed, reason)).assertIsDisplayed()
    }
}
