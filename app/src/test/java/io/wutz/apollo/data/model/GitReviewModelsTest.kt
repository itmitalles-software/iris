package io.wutz.apollo.data.model

import io.wutz.apollo.data.remote.OkHttpProvider
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Payloads captured from an isolated Hermes v0.21.6 (`hermes serve`) on 2026-12-21. */
class GitReviewModelsTest {
    private fun parse(json: String) = OkHttpProvider.json.parseToJsonElement(json)

    @Test
    fun `status decodes the camelCase payload`() {
        val status =
            parse(
                """{"branch":"feat/x","defaultBranch":"main","detached":false,"ahead":1,"behind":0,""" +
                    """"staged":1,"unstaged":2,"untracked":1,"conflicted":0,"changed":3,"added":2,"removed":1,""" +
                    """"files":[""" +
                    """{"path":"a.txt","staged":false,"unstaged":true,"untracked":false,"conflicted":false},""" +
                    """{"path":"c.txt","staged":false,"unstaged":true,"untracked":true,"conflicted":false}]}""",
            ).toGitRepoStatus()!!

        assertEquals("feat/x", status.branch)
        assertEquals("main", status.defaultBranch)
        assertEquals(1, status.ahead)
        assertEquals(3, status.changed)
        assertTrue(status.files[1].untracked)
    }

    @Test
    fun `status null means not a repository`() {
        assertNull(parse("null").toGitRepoStatus())
        assertNull(JsonNull.toGitRepoStatus())
    }

    @Test
    fun `review list, worktrees and diff decode`() {
        val list =
            parse(
                """{"files":[{"path":"b.txt","added":0,"removed":1,"status":"D","staged":true}],"base":null}""",
            ).toGitReviewList()
        val worktrees =
            parse(
                """{"worktrees":[{"path":"/var/tmp/r/work","branch":"feat/x","isMain":true,""" +
                    """"detached":false,"locked":false}]}""",
            ).toGitWorktrees()
        val diff = parse("""{"diff":"diff --git a/a.txt b/a.txt\n"}""").toGitFileDiff()

        assertEquals("D", list.files.single().status)
        assertTrue(list.files.single().staged)
        assertTrue(worktrees.worktrees.single().isMain)
        assertEquals("diff --git a/a.txt b/a.txt\n", diff.diff)
    }

    @Test
    fun `request bodies keep the field names the server expects`() {
        val json = OkHttpProvider.json
        val file = json.encodeToJsonElement(GitFileRequest.serializer(), GitFileRequest("/r", "a.txt")).jsonObject
        val commit = json.encodeToJsonElement(GitCommitRequest.serializer(), GitCommitRequest("/r", "msg")).jsonObject

        assertEquals(setOf("path", "file"), file.keys)
        assertEquals("a.txt", file.getValue("file").jsonPrimitive.content)
        assertEquals("msg", commit.getValue("message").jsonPrimitive.content)
        // push defaults to false and is not sent; the server default is false as well.
        assertFalse(commit.containsKey("push") && commit.getValue("push").jsonPrimitive.content == "true")
    }
}
