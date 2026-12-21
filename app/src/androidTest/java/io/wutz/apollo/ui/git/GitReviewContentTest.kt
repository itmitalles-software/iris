package io.wutz.apollo.ui.git

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.wutz.apollo.R
import io.wutz.apollo.data.model.GitRepoStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Issue #35: no git mutation runs without its confirmation dialog. */
@RunWith(AndroidJUnit4::class)
class GitReviewContentTest {
    @get:Rule
    val compose = createComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()

    private fun str(
        id: Int,
        vararg args: Any,
    ): String = context.getString(id, *args)

    private val files =
        listOf(
            GitChangedFile("src/a.kt", "M", added = 3, removed = 1, GitStageState.UNSTAGED, false, false),
            GitChangedFile("b.txt", "D", added = 0, removed = 1, GitStageState.STAGED, false, false),
            GitChangedFile("notes/new.md", "?", added = 4, removed = 0, GitStageState.UNSTAGED, true, false),
        )

    private fun state(
        expanded: Set<String> = emptySet(),
        busy: GitReviewAction? = null,
    ) = GitReviewUiState(
        sessionId = "s1",
        phase = GitReviewPhase.Ready,
        cwd = "/srv/app",
        repoPath = "/srv/app",
        status = GitRepoStatus(branch = "feat/x", defaultBranch = "main", ahead = 2, staged = 1, changed = 3),
        files = files,
        expanded = expanded,
        diffs = expanded.associateWith { GitDiffState.Loaded("@@ -1 +1 @@\n-a\n+b") },
        busy = busy,
    )

    private fun inDialog(text: String) = hasText(text) and hasAnyAncestor(isDialog())

    @Test
    fun stageAsksFirstAndSendsTheFileOnlyAfterConfirming() {
        val staged = mutableListOf<String>()
        compose.setContent { GitReviewContent(state(), GitReviewActions(onStage = { staged += it })) }

        compose.onNodeWithTag("git_review_stage_toggle:src/a.kt", useUnmergedTree = true).performClick()
        compose.onNodeWithTag("git_review_confirm_stage").assertIsDisplayed()
        compose.runOnIdle { assertTrue(staged.isEmpty()) }

        compose.onNode(inDialog(str(R.string.git_review_action_stage))).performClick()
        compose.runOnIdle { assertEquals(listOf("src/a.kt"), staged) }
        compose.onNodeWithTag("git_review_confirm_stage").assertDoesNotExist()
    }

    @Test
    fun unstageOfAStagedFileCanBeCancelled() {
        val unstaged = mutableListOf<String>()
        compose.setContent { GitReviewContent(state(), GitReviewActions(onUnstage = { unstaged += it })) }

        compose.onNodeWithTag("git_review_stage_toggle:b.txt", useUnmergedTree = true).performClick()
        compose.onNode(inDialog(str(R.string.action_cancel))).performClick()

        compose.onNodeWithTag("git_review_confirm_unstage").assertDoesNotExist()
        compose.runOnIdle { assertTrue(unstaged.isEmpty()) }
    }

    @Test
    fun discardOfANewFileSaysItIsDeleted() {
        val discarded = mutableListOf<String>()
        compose.setContent {
            GitReviewContent(state(expanded = setOf("notes/new.md")), GitReviewActions(onDiscard = { discarded += it }))
        }

        // The button sits below the expanded diff; bring it into view before tapping it.
        compose
            .onNodeWithTag(
                "git_review_discard:notes/new.md",
                useUnmergedTree = true,
            ).performScrollTo()
            .performClick()
        compose.onNode(inDialog(str(R.string.git_review_discard_untracked, "notes/new.md"))).assertIsDisplayed()
        compose.runOnIdle { assertTrue(discarded.isEmpty()) }

        compose.onNode(inDialog(str(R.string.git_review_discard_confirm))).performClick()
        compose.runOnIdle { assertEquals(listOf("notes/new.md"), discarded) }
    }

    @Test
    fun commitNeedsAMessageAndNamesTheBranch() {
        val commits = mutableListOf<String>()
        compose.setContent { GitReviewContent(state(), GitReviewActions(onCommit = { commits += it })) }

        compose.onNodeWithTag("git_review_commit", useUnmergedTree = true).performClick()
        val confirm = inDialog(str(R.string.git_review_action_commit))
        compose.onNode(confirm).assertIsNotEnabled()
        compose
            .onNode(
                inDialog(
                    context.resources.getQuantityString(R.plurals.git_review_commit_staged, 1, 1, "feat/x") +
                        "\n\n" + str(R.string.git_review_commit_local_note),
                ),
            ).assertIsDisplayed()

        compose.onNodeWithTag("git_review_commit_message").performTextInput("Fix the parser")
        compose.onNode(confirm).assertIsEnabled().performClick()
        compose.runOnIdle { assertEquals(listOf("Fix the parser"), commits) }
    }

    @Test
    fun pushNamesTheBranchAndRunsOnlyAfterConfirming() {
        var pushes = 0
        compose.setContent { GitReviewContent(state(), GitReviewActions(onPush = { pushes++ })) }

        compose.onNodeWithTag("git_review_push", useUnmergedTree = true).performClick()
        compose.onNodeWithTag("git_review_confirm_push").assertIsDisplayed()
        compose.runOnIdle { assertEquals(0, pushes) }

        compose.onNode(inDialog(str(R.string.git_review_action_push))).performClick()
        compose.runOnIdle { assertEquals(1, pushes) }
    }

    @Test
    fun everyMutationControlIsDisabledWhileOneRuns() {
        compose.setContent {
            GitReviewContent(state(expanded = setOf("src/a.kt"), busy = GitReviewAction.Push), GitReviewActions())
        }

        compose.onNodeWithTag("git_review_busy").assertIsDisplayed()
        compose.onNodeWithTag("git_review_stage_toggle:src/a.kt", useUnmergedTree = true).assertIsNotEnabled()
        compose.onNodeWithTag("git_review_discard:src/a.kt", useUnmergedTree = true).assertIsNotEnabled()
        compose.onNodeWithTag("git_review_commit", useUnmergedTree = true).assertIsNotEnabled()
        compose.onNodeWithTag("git_review_push", useUnmergedTree = true).assertIsNotEnabled()
    }
}
