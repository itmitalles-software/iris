package io.wutz.apollo.ui.git

import io.wutz.apollo.data.model.GitRepoStatus
import io.wutz.apollo.data.model.GitReviewFile
import io.wutz.apollo.data.model.GitStatusFile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GitReviewTextTest {
    @Test
    fun `diffWindow keeps a short diff whole`() {
        val window = diffWindow("a\nb\nc\n", lineLimit = 10)

        assertEquals("a\nb\nc", window.text)
        assertEquals(3, window.shownLines)
        assertEquals(3, window.totalLines)
        assertFalse(window.hasMore)
    }

    @Test
    fun `diffWindow cuts a long diff to the line limit and counts the rest`() {
        val diff = (1..1000).joinToString("\n") { "+line $it" }

        val window = diffWindow(diff, lineLimit = 300)

        assertEquals(300, window.shownLines)
        assertEquals(1000, window.totalLines)
        assertTrue(window.hasMore)
        assertEquals(700, window.remainingLines)
        assertTrue(window.text.endsWith("+line 300"))
        assertFalse(window.text.contains("+line 301"))
    }

    @Test
    fun `diffWindow cuts an overlong line instead of rendering it`() {
        val minified = "+" + "x".repeat(5_000_000)

        val window = diffWindow("@@ -0,0 +1 @@\n$minified", lineLimit = 300, maxLineChars = 400)

        assertEquals(2, window.shownLines)
        assertTrue(window.text.length < 500)
        assertTrue(window.text.endsWith(" …"))
    }

    @Test
    fun `diffWindow of an empty diff has no lines`() {
        val window = diffWindow("", lineLimit = 300)

        assertEquals(0, window.totalLines)
        assertEquals("", window.text)
    }

    @Test
    fun `relativizeDiffHeaders rewrites the absolute paths of an untracked file diff`() {
        // Captured from Hermes v0.21.6: GET /api/git/file-diff for an untracked c.txt.
        val diff =
            "diff --git a/var/tmp/repo/work/c.txt b/var/tmp/repo/work/c.txt\n" +
                "new file mode 100644\nindex 0000000..3e75765\n--- /dev/null\n" +
                "+++ b/var/tmp/repo/work/c.txt\n@@ -0,0 +1 @@\n+a/var/tmp/repo/work/ stays\n"

        val fixed = relativizeDiffHeaders(diff, "/var/tmp/repo/work")

        assertEquals(
            "diff --git a/c.txt b/c.txt\nnew file mode 100644\nindex 0000000..3e75765\n--- /dev/null\n" +
                "+++ b/c.txt\n@@ -0,0 +1 @@\n+a/var/tmp/repo/work/ stays\n",
            fixed,
        )
    }

    @Test
    fun `relativizeDiffHeaders leaves an ordinary diff alone`() {
        val diff = "diff --git a/a.txt b/a.txt\n--- a/a.txt\n+++ b/a.txt\n@@ -1 +1,2 @@\n x\n+y\n"

        assertEquals(diff, relativizeDiffHeaders(diff, "/var/tmp/repo/work"))
    }

    @Test
    fun `repoRootFor picks the deepest worktree that contains the cwd`() {
        val worktrees = listOf("/srv/app", "/srv/app/.worktrees/feature", "/srv/application")

        assertEquals("/srv/app", repoRootFor("/srv/app/sub/dir", worktrees))
        assertEquals("/srv/app/.worktrees/feature", repoRootFor("/srv/app/.worktrees/feature/src", worktrees))
        assertEquals("/srv/app", repoRootFor("/srv/app/", worktrees))
        assertNull(repoRootFor("/srv/other", worktrees))
        assertNull(repoRootFor("/srv/app2", listOf("/srv/app")))
    }

    @Test
    fun `mergeChangedFiles combines counts with the stage flags`() {
        val status =
            GitRepoStatus(
                files =
                    listOf(
                        GitStatusFile("a.txt", staged = false, unstaged = true),
                        GitStatusFile("b.txt", staged = true, unstaged = false),
                        GitStatusFile("c.txt", unstaged = true, untracked = true),
                        GitStatusFile("d.txt", staged = true, unstaged = true),
                        GitStatusFile("e.txt", conflicted = true),
                    ),
            )
        val review =
            listOf(
                GitReviewFile("a.txt", added = 1, status = "M"),
                GitReviewFile("b.txt", removed = 1, status = "D", staged = true),
                GitReviewFile("c.txt", added = 1, status = "?"),
                GitReviewFile("d.txt", added = 2, removed = 1, status = "M", staged = true),
                GitReviewFile("e.txt", status = "U"),
                // Beyond the 200-row status cap: falls back to the review row.
                GitReviewFile("z.txt", added = 3, status = "A", staged = true),
            )

        val files = mergeChangedFiles(review, status).associateBy { it.path }

        assertEquals(GitStageState.UNSTAGED, files.getValue("a.txt").stage)
        assertEquals(GitStageState.STAGED, files.getValue("b.txt").stage)
        assertEquals(GitStageState.UNSTAGED, files.getValue("c.txt").stage)
        assertTrue(files.getValue("c.txt").untracked)
        assertEquals(GitStageState.PARTIAL, files.getValue("d.txt").stage)
        assertTrue(files.getValue("e.txt").conflicted)
        assertEquals(GitStageState.STAGED, files.getValue("z.txt").stage)
        assertEquals(3, files.getValue("z.txt").added)
    }

    @Test
    fun `an untracked folder row is recognised as a folder`() {
        val files =
            mergeChangedFiles(
                listOf(GitReviewFile("build/", status = "?")),
                GitRepoStatus(files = listOf(GitStatusFile("build/", unstaged = true, untracked = true))),
            )

        assertTrue(files.single().isFolder)
    }

    @Test
    fun `staged new and renamed files cannot be discarded directly`() {
        fun file(
            status: String,
            untracked: Boolean = false,
        ) = GitChangedFile("f", status, 0, 0, GitStageState.STAGED, untracked, false)

        assertFalse(file("A").canDiscard)
        assertFalse(file("R").canDiscard)
        assertFalse(file("C").canDiscard)
        assertTrue(file("M").canDiscard)
        assertTrue(file("D").canDiscard)
        assertTrue(file("?", untracked = true).canDiscard)
    }
}
