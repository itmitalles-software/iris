package io.wutz.apollo.ui.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CheckpointDiffTest {
    @Test
    fun `two file diff from a live gateway yields exact paths previews and counts`() {
        val changes =
            parseCheckpointChanges(
                CheckpointFixtures.stat("diff_two_files"),
                CheckpointFixtures.diff("diff_two_files"),
            )

        assertEquals(listOf("created_later.txt", "src/app.py"), changes.files.map { it.path })
        assertFalse(changes.truncated)
        assertEquals("2 files changed, 5 insertions(+), 1 deletion(-)", changes.summary)

        val created = changes.files[0]
        assertTrue(created.created)
        assertFalse("a file the checkpoint never had cannot be restored alone", created.canRestoreAlone)
        assertEquals(1, created.additions)
        assertEquals(0, created.deletions)

        val edited = changes.files[1]
        assertTrue(edited.pathExact)
        assertTrue(edited.canRestoreAlone)
        assertEquals(4, edited.additions)
        assertEquals(1, edited.deletions)
        assertEquals(5, edited.changedLines)
        assertFalse(edited.diffCut)
        assertTrue(edited.diffText!!.startsWith("diff --git a/src/app.py b/src/app.py"))
        assertFalse("the preview of one file must not carry the next file", edited.diffText!!.contains("created_later"))
    }

    @Test
    fun `a diff the gateway cut at 4000 characters marks the last preview and lists the rest from the stat`() {
        val diff = CheckpointFixtures.diff("diff_truncated")
        assertEquals(GATEWAY_DIFF_LIMIT, diff.length)

        val changes = parseCheckpointChanges(CheckpointFixtures.stat("diff_truncated"), diff)

        assertTrue(changes.truncated)
        assertEquals(
            listOf("blob.bin", "created_later.txt", "notes_renamed.md", "src/big.py", "src/zz_after.txt"),
            changes.files.map { it.path },
        )
        val big = changes.files.first { it.path == "src/big.py" }
        assertTrue("the cut file keeps the part that arrived", big.diffText!!.contains("+line_62 = 62"))
        assertTrue(big.diffCut)
        assertNull("counts of a cut diff would be wrong", big.additions)
        assertEquals(200, big.changedLines)

        val after = changes.files.first { it.path == "src/zz_after.txt" }
        assertNull("no diff text arrived for this file", after.diffText)
        assertTrue(after.pathExact)
        assertTrue(after.canRestoreAlone)
        assertEquals(1, after.changedLines)
    }

    @Test
    fun `binary and renamed files are recognised and cannot be restored alone when renamed`() {
        val changes =
            parseCheckpointChanges(
                CheckpointFixtures.stat("diff_truncated"),
                CheckpointFixtures.diff("diff_truncated"),
            )

        val binary = changes.files.first { it.path == "blob.bin" }
        assertTrue(binary.binary)
        assertNull(binary.changedLines)

        val renamed = changes.files.first { it.path == "notes_renamed.md" }
        assertTrue(renamed.renamed)
        assertFalse(renamed.canRestoreAlone)
        val renamedCount = changes.files.count { it.renamed }
        assertEquals("the stat line `notes.md => notes_renamed.md` must not list the file twice", 1, renamedCount)
    }

    @Test
    fun `a stat only name shortened by git is never offered for single file restore`() {
        val stat = " .../deeply/nested/dir/file.kt | 3 ++-\n 1 file changed, 2 insertions(+), 1 deletion(-)"

        val changes = parseCheckpointChanges(stat, diff = "")

        val file = changes.files.single()
        assertEquals(".../deeply/nested/dir/file.kt", file.path)
        assertFalse(file.pathExact)
        assertFalse(file.canRestoreAlone)
        assertEquals(3, file.changedLines)
    }

    @Test
    fun `a shortened stat name is matched to the full path from the diff`() {
        val stat = " .../nested/dir/file.kt | 2 +-"
        val diff =
            "diff --git a/very/deeply/nested/dir/file.kt b/very/deeply/nested/dir/file.kt\n" +
                "--- a/very/deeply/nested/dir/file.kt\n+++ b/very/deeply/nested/dir/file.kt\n@@ -1 +1 @@\n-a\n+b"

        val changes = parseCheckpointChanges(stat, diff)

        val file = changes.files.single()
        assertEquals("very/deeply/nested/dir/file.kt", file.path)
        assertTrue(file.canRestoreAlone)
    }

    @Test
    fun `a path with spaces is read from the plus header`() {
        val diff =
            "diff --git a/my notes/todo list.md b/my notes/todo list.md\n--- a/my notes/todo list.md\t\n" +
                "+++ b/my notes/todo list.md\t\n@@ -1 +1 @@\n-x\n+y"

        val file = parseCheckpointChanges("", diff).files.single()

        assertEquals("my notes/todo list.md", file.path)
        assertTrue(file.canRestoreAlone)
    }

    @Test
    fun `a path git quoted is not exact`() {
        val name = "caf\\303\\251.txt"
        val diff =
            "diff --git \"a/$name\" \"b/$name\"\n--- \"a/$name\"\n+++ \"b/$name\"\n@@ -1 +1 @@\n-x\n+y"

        val file = parseCheckpointChanges("", diff).files.single()

        assertFalse(file.pathExact)
        assertFalse(file.canRestoreAlone)
    }

    @Test
    fun `empty and garbage input produce no files and no crash`() {
        assertTrue(parseCheckpointChanges("", "").files.isEmpty())
        assertNull(parseCheckpointChanges("", "").summary)
        assertTrue(parseCheckpointChanges("not a stat line", "random text\nwithout headers").files.isEmpty())
        assertFalse(parseCheckpointChanges("", "short").truncated)
    }

    @Test
    fun `one huge file is capped before it reaches the renderer`() {
        val body = (1..5000).joinToString("\n") { "+line number $it of a very long generated file" }
        val header = "diff --git a/huge.txt b/huge.txt\nnew file mode 100644\n--- /dev/null\n+++ b/huge.txt"
        val diff = "$header\n@@ -0,0 +1,5000 @@\n$body"

        val file = parseCheckpointChanges("", diff, gatewayLimit = Int.MAX_VALUE).files.single()

        assertNotNull(file.diffText)
        assertEquals(PREVIEW_CHARS_PER_FILE, file.diffText!!.length)
        assertTrue(file.diffCut)
        assertNull(file.additions)
    }
}
