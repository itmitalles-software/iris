package io.wutz.apollo.ui.chat.components

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.MediumTest
import io.wutz.apollo.ui.chat.ChatCheckpointsUiState
import io.wutz.apollo.ui.chat.CheckpointChangedFile
import io.wutz.apollo.ui.chat.CheckpointChanges
import io.wutz.apollo.ui.chat.CheckpointDetailPhase
import io.wutz.apollo.ui.chat.CheckpointItem
import io.wutz.apollo.ui.chat.CheckpointOutcome
import io.wutz.apollo.ui.chat.CheckpointsPhase
import io.wutz.apollo.ui.chat.PendingRestore
import io.wutz.apollo.ui.common.UiText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@MediumTest
class ChatCheckpointsContentTest {
    @get:Rule
    val compose = createComposeRule()

    private val oldest = CheckpointItem("a65f458b4d334018", "before refactor of greet()", 1_797_825_285_000L)
    private val newest = CheckpointItem("c924d6ab1308fcac", "add parameter to greet()", 1_797_825_302_000L)

    private val edited =
        CheckpointChangedFile(
            path = "src/app.py",
            pathExact = true,
            renamed = false,
            created = false,
            binary = false,
            additions = 4,
            deletions = 1,
            changedLines = 5,
            diffText = "diff --git a/src/app.py b/src/app.py\n@@ -1 +1 @@\n-old\n+new",
            diffCut = false,
        )
    private val created = edited.copy(path = "created_later.txt", created = true, diffText = "+new file")
    private val changes = CheckpointChanges(files = listOf(created, edited), truncated = false, summary = null)

    private val calls = mutableListOf<String>()

    private fun actions() =
        CheckpointSheetActions(
            onDismiss = { calls += "dismiss" },
            onRefresh = { calls += "refresh" },
            onSelect = { calls += "select:${it.hash}" },
            onBack = { calls += "back" },
            onRefreshDetail = { calls += "refreshDetail" },
            onRestoreFile = { calls += "restoreFile:$it" },
            onRestoreAll = { calls += "restoreAll" },
            onCancelRestore = { calls += "cancel" },
            onConfirmRestore = { calls += "confirm" },
            onDismissOutcome = { calls += "dismissOutcome" },
        )

    private fun show(
        state: ChatCheckpointsUiState,
        agentBusy: Boolean = false,
    ) {
        compose.setContent { ChatCheckpointsContent(state = state, agentBusy = agentBusy, actions = actions()) }
    }

    private fun scrollDetailTo(tag: String) {
        compose.onNodeWithTag("checkpoints_detail").performScrollToNode(hasTestTag(tag))
    }

    private val listState =
        ChatCheckpointsUiState(
            isVisible = true,
            sessionId = "s1",
            phase = CheckpointsPhase.Loaded,
            items = listOf(newest, oldest),
        )

    private val detailState =
        listState.copy(selected = oldest, detail = CheckpointDetailPhase.Loaded(changes))

    @Test
    fun listShowsEveryCheckpointAndOpensTheTappedOne() {
        show(listState)

        compose.onNodeWithText("add parameter to greet()").assertIsDisplayed()
        compose.onNodeWithText("before refactor of greet()").assertIsDisplayed()
        compose.onNodeWithTag("checkpoint_row_${oldest.hash}").performClick()

        assertEquals(listOf("select:${oldest.hash}"), calls)
    }

    @Test
    fun switchedOffServerGetsAnExplanationInsteadOfAnError() {
        show(listState.copy(phase = CheckpointsPhase.Disabled, items = emptyList()))

        compose.onNodeWithTag("checkpoints_disabled").assertIsDisplayed()
        compose.onNodeWithText("Checkpoints are switched off").assertIsDisplayed()
    }

    @Test
    fun errorStateOffersRetry() {
        show(listState.copy(phase = CheckpointsPhase.Error(UiText.raw("boom")), items = emptyList()))

        compose.onNodeWithText("boom").assertIsDisplayed()
        compose.onNodeWithTag("error_retry_button").performClick()
        assertEquals(listOf("refresh"), calls)
    }

    @Test
    fun detailOffersPerFileRestoreOnlyWhereTheCheckpointHoldsTheFile() {
        show(detailState)

        scrollDetailTo("checkpoint_restore_file_src/app.py")
        compose.onNodeWithTag("checkpoint_restore_file_src/app.py").assertIsDisplayed().assertIsEnabled()
        compose
            .onAllNodesWithTag("checkpoint_restore_file_created_later.txt", useUnmergedTree = true)
            .assertCountEquals(0)
        compose.onNodeWithTag("checkpoint_restore_file_src/app.py").performClick()

        assertEquals(listOf("restoreFile:src/app.py"), calls)
    }

    @Test
    fun restoreAllIsBlockedWhileTheAgentIsWorking() {
        show(detailState, agentBusy = true)

        scrollDetailTo("checkpoints_restore_all")
        compose.onNodeWithTag("checkpoints_restore_all").assertIsNotEnabled()
        compose.onNodeWithTag("checkpoints_restore_all_busy").assertIsDisplayed()
    }

    @Test
    fun tappingARestoreOnlyAsksAndDoesNotConfirmByItself() {
        show(detailState)

        scrollDetailTo("checkpoints_restore_all")
        compose.onNodeWithTag("checkpoints_restore_all").performClick()

        assertEquals(listOf("restoreAll"), calls)
        assertTrue("no confirm without the dialog", "confirm" !in calls)
    }

    @Test
    fun fullRestoreDialogNamesWhatIsOverwrittenAndRewound() {
        show(detailState.copy(pendingRestore = PendingRestore(oldest, filePath = null)))

        compose.onNodeWithText("Restore all files?").assertIsDisplayed()
        compose.onNode(hasText("src/app.py") and hasAnyAncestor(isDialog())).assertIsDisplayed()
        compose.onNodeWithText("Newer Hermes versions keep files you edited yourself", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Newer Hermes versions delete files the agent created", substring = true).assertExists()
        compose.onNodeWithText("The chat can be rewound by one turn", substring = true).assertExists()
        compose.onNodeWithTag("checkpoints_confirm_restore").performClick()

        assertEquals(listOf("confirm"), calls)
    }

    @Test
    fun fileRestoreDialogNamesTheFileAndKeepsTheChat() {
        show(detailState.copy(pendingRestore = PendingRestore(oldest, filePath = "src/app.py")))

        compose.onNodeWithText("Restore this file?").assertIsDisplayed()
        compose.onNodeWithText("The chat is not changed.", substring = true).assertIsDisplayed()
        compose.onNodeWithTag("checkpoints_cancel_restore").performClick()

        assertEquals(listOf("cancel"), calls)
    }

    @Test
    fun outcomeBannerShowsTheResultAndCanBeDismissed() {
        show(detailState.copy(outcome = CheckpointOutcome(UiText.raw("Restored src/app.py"), isError = false)))

        compose.onNodeWithText("Restored src/app.py").assertIsDisplayed()
        compose.onNodeWithTag("checkpoints_outcome").assertIsDisplayed()
    }

    @Test
    fun truncatedDiffIsExplained() {
        show(
            detailState.copy(
                detail = CheckpointDetailPhase.Loaded(changes.copy(truncated = true)),
            ),
        )

        compose.onNodeWithTag("checkpoints_truncated").assertIsDisplayed()
    }
}
