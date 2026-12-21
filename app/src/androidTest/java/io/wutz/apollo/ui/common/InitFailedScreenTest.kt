package io.wutz.apollo.ui.common

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.MediumTest
import io.wutz.apollo.data.local.CredentialFailureKind
import io.wutz.apollo.data.local.DataEraser
import io.wutz.apollo.data.local.InitializationFailure
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The start-failure screen offers the data reset only when the failure says it can help, and the reset
 * runs only after a confirmation.
 */
@RunWith(AndroidJUnit4::class)
@MediumTest
class InitFailedScreenTest {
    @get:Rule
    val composeTestRule = createComposeRule()

    private var retries = 0
    private var erasures = 0

    private val eraser =
        DataEraser {
            erasures++
            true
        }

    private fun show(failure: InitializationFailure?) {
        composeTestRule.setContent {
            InitFailedScreen(failure = failure, onRetry = { retries++ }, dataEraser = eraser)
        }
    }

    @Test
    fun unknownFailure_showsRetryOnly() {
        show(failure = null)

        composeTestRule.onNodeWithTag("error_retry_button").assertIsDisplayed()
        composeTestRule.onNodeWithTag("init_reset_button").assertDoesNotExist()
    }

    @Test
    fun firstKeystoreError_showsRetryOnly() {
        show(InitializationFailure(CredentialFailureKind.KEYSTORE, attempts = 1))

        composeTestRule.onNodeWithTag("init_reset_button").assertDoesNotExist()
    }

    @Test
    fun retry_runsTheCallback() {
        show(InitializationFailure(CredentialFailureKind.TAG_MISMATCH, attempts = 1))

        composeTestRule.onNodeWithTag("error_retry_button").performClick()

        assertEquals(1, retries)
        assertEquals(0, erasures)
    }

    @Test
    fun unreadableCredentials_resetNeedsAConfirmation() {
        show(InitializationFailure(CredentialFailureKind.TAG_MISMATCH, attempts = 1))

        composeTestRule.onNodeWithTag("init_reset_button").assertIsDisplayed().performClick()
        // The dialog is up, nothing was erased yet.
        composeTestRule.onNodeWithText("Reset Iris data?").assertIsDisplayed()
        assertEquals(0, erasures)

        composeTestRule.onNodeWithText("Cancel").performClick()
        composeTestRule.onNodeWithText("Reset Iris data?").assertDoesNotExist()
        assertEquals(0, erasures)

        composeTestRule.onNodeWithTag("init_reset_button").performClick()
        composeTestRule.onNodeWithText("Reset").performClick()
        assertEquals(1, erasures)
    }

    @Test
    fun repeatedKeystoreError_offersTheReset() {
        show(InitializationFailure(CredentialFailureKind.KEYSTORE, attempts = 2))

        composeTestRule.onNodeWithTag("init_reset_button").assertIsDisplayed()
    }
}
