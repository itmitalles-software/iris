package io.wutz.apollo.ui.git

import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkAll
import io.wutz.apollo.R
import io.wutz.apollo.data.model.GitCommitRequest
import io.wutz.apollo.data.model.GitFileRequest
import io.wutz.apollo.data.model.GitPathRequest
import io.wutz.apollo.data.model.SessionInfo
import io.wutz.apollo.data.remote.ApiClient
import io.wutz.apollo.data.remote.HermesApiService
import io.wutz.apollo.data.remote.OkHttpProvider
import io.wutz.apollo.data.remote.mapHttpError
import io.wutz.apollo.ui.common.UiText
import io.wutz.apollo.ui.common.toUiText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.JsonElement
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import retrofit2.Response

/**
 * Issue #35. Shapes follow what an isolated Hermes v0.21.6 answered on 2026-12-21:
 * GET /api/sessions/{id} -> {cwd, git_repo_root, ...}; GET /api/git/worktrees -> {worktrees:[{path}]};
 * GET /api/git/status -> camelCase status or `null` outside a repo; GET /api/git/review/list ->
 * {files:[{path, added, removed, status, staged}]}; GET /api/git/file-diff -> {diff};
 * POST stage/unstage/revert/commit/push -> {ok:true} or 400 {detail}; a missing route -> 404.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class GitReviewViewModelTest {
    private val testDispatcher = StandardTestDispatcher()
    private lateinit var api: HermesApiService

    private val root = "/var/tmp/repo/work"

    private fun json(text: String): JsonElement = OkHttpProvider.json.parseToJsonElement(text)

    private fun <T> error(
        code: Int,
        body: String = "{}",
    ): Response<T> = Response.error(code, body.toResponseBody(null))

    private val dirtyStatus =
        """{"branch":"feat/x","defaultBranch":"main","detached":false,"ahead":0,"behind":0,"staged":1,""" +
            """"unstaged":1,"untracked":1,"conflicted":0,"changed":3,"added":2,"removed":1,"files":[""" +
            """{"path":"a.txt","staged":false,"unstaged":true,"untracked":false,"conflicted":false},""" +
            """{"path":"b.txt","staged":true,"unstaged":false,"untracked":false,"conflicted":false},""" +
            """{"path":"c.txt","staged":false,"unstaged":true,"untracked":true,"conflicted":false}]}"""
    private val dirtyList =
        """{"files":[{"path":"a.txt","added":1,"removed":0,"status":"M","staged":false},""" +
            """{"path":"b.txt","added":0,"removed":1,"status":"D","staged":true},""" +
            """{"path":"c.txt","added":1,"removed":0,"status":"?","staged":false}],"base":null}"""

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        mockkObject(ApiClient)
        api = mockk(relaxed = true)
        every { ApiClient.hermesApi } returns api
        GitReviewSupport.reset()
        coEvery { api.getSessionInfo("s1", any()) } returns
            Response.success(SessionInfo(id = "s1", cwd = "$root/sub", git_repo_root = "/var/tmp/repo/main"))
        coEvery { api.getGitWorktrees("$root/sub") } returns
            Response.success(json("""{"worktrees":[{"path":"/var/tmp/repo/main"},{"path":"$root"}]}"""))
        coEvery { api.getGitStatus(root) } returns Response.success(json(dirtyStatus))
        coEvery { api.getGitReviewList(root) } returns Response.success(json(dirtyList))
        coEvery { api.getGitFileDiff(root, "a.txt") } returns
            Response.success(json("""{"diff":"diff --git a/a.txt b/a.txt\n@@ -1 +1,2 @@\n x\n+y\n"}"""))
        coEvery { api.stageGitFile(any()) } returns Response.success(Unit)
        coEvery { api.unstageGitFile(any()) } returns Response.success(Unit)
        coEvery { api.revertGitFile(any()) } returns Response.success(Unit)
        coEvery { api.commitGitChanges(any()) } returns Response.success(Unit)
        coEvery { api.pushGitBranch(any()) } returns Response.success(Unit)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
        GitReviewSupport.reset()
        unmockkAll()
    }

    private fun loaded(): GitReviewViewModel {
        val vm = GitReviewViewModel()
        vm.setSession("s1")
        vm.load()
        testDispatcher.scheduler.advanceUntilIdle()
        return vm
    }

    private fun GitReviewViewModel.run(block: GitReviewViewModel.() -> Unit): GitReviewUiState {
        block()
        testDispatcher.scheduler.advanceUntilIdle()
        return uiState.value
    }

    // ── Stage 1: read-only ──────────────────────────────────────────────

    @Test
    fun `load resolves the worktree root from the cwd, not the session's main repo root`() {
        val state = loaded().uiState.value

        assertEquals(GitReviewPhase.Ready, state.phase)
        assertEquals("$root/sub", state.cwd)
        assertEquals(root, state.repoPath)
        assertEquals("feat/x", state.status?.branch)
        assertEquals(listOf("a.txt", "b.txt", "c.txt"), state.files.map { it.path })
        assertEquals(GitStageState.STAGED, state.files[1].stage)
        coVerify(exactly = 0) { api.getGitStatus("/var/tmp/repo/main") }
    }

    @Test
    fun `a session without a cwd shows the no-working-directory state`() {
        coEvery { api.getSessionInfo("s1", any()) } returns Response.success(SessionInfo(id = "s1"))

        val state = loaded().uiState.value

        assertEquals(GitReviewPhase.NoWorkingDirectory, state.phase)
        coVerify(exactly = 0) { api.getGitStatus(any()) }
    }

    @Test
    fun `a null status means the cwd is not a repository`() {
        coEvery { api.getGitWorktrees(any()) } returns Response.success(json("""{"worktrees":[]}"""))
        coEvery { api.getGitStatus("$root/sub") } returns Response.success(json("null"))

        val state = loaded().uiState.value

        assertEquals(GitReviewPhase.NotARepository("$root/sub"), state.phase)
    }

    @Test
    fun `a 404 from the git routes marks the server unsupported`() {
        coEvery { api.getGitWorktrees(any()) } returns error(404, """{"error":"web UI disabled"}""")

        val state = loaded().uiState.value

        assertEquals(GitReviewPhase.Unsupported, state.phase)
    }

    @Test
    fun `a 404 for the session itself is an error, not a missing route`() {
        coEvery { api.getSessionInfo("s1", any()) } returns error(404, """{"detail":"Session not found"}""")

        val state = loaded().uiState.value

        assertTrue(state.phase is GitReviewPhase.Failed)
    }

    @Test
    fun `expanding a file loads its diff once and collapsing keeps it`() {
        val vm = loaded()

        val open = vm.run { toggleFile("a.txt") }
        val closed = vm.run { toggleFile("a.txt") }
        val reopened = vm.run { toggleFile("a.txt") }

        assertTrue(open.diffs["a.txt"] is GitDiffState.Loaded)
        assertTrue("a.txt" !in closed.expanded)
        assertTrue("a.txt" in reopened.expanded)
        coVerify(exactly = 1) { api.getGitFileDiff(root, "a.txt") }
    }

    @Test
    fun `show more raises the line limit of a loaded diff`() {
        val vm = loaded()
        vm.run { toggleFile("a.txt") }

        val state = vm.run { showMoreDiff("a.txt") }

        assertEquals(DIFF_LINE_STEP * 2, (state.diffs["a.txt"] as GitDiffState.Loaded).lineLimit)
    }

    @Test
    fun `a failed diff shows its error`() {
        coEvery { api.getGitFileDiff(root, "a.txt") } returns error(400, """{"detail":"Expected a single file"}""")
        val vm = loaded()

        val state = vm.run { toggleFile("a.txt") }

        assertEquals(
            GitDiffState.Failed(
                UiText.res(
                    R.string.git_review_diff_failed,
                    mapHttpError(400, """{"detail":"Expected a single file"}""").toUiText(),
                ),
            ),
            state.diffs["a.txt"],
        )
    }

    @Test
    fun `a folder row never asks for a diff`() {
        coEvery { api.getGitReviewList(root) } returns
            Response.success(
                json("""{"files":[{"path":"build/","added":0,"removed":0,"status":"?","staged":false}]}"""),
            )
        val vm = loaded()

        vm.run { toggleFile("build/") }

        coVerify(exactly = 0) { api.getGitFileDiff(any(), any()) }
    }

    // ── Stage 2: stage and unstage ──────────────────────────────────────

    @Test
    fun `stage sends exactly one file and refreshes the status`() {
        val vm = loaded()

        val state = vm.run { stage("a.txt") }

        coVerify(exactly = 1) { api.stageGitFile(GitFileRequest(path = root, file = "a.txt")) }
        coVerify(exactly = 2) { api.getGitStatus(root) }
        assertEquals(UiText.res(R.string.git_review_msg_staged, "a.txt"), state.toastMessage)
        assertNull(state.busy)
    }

    @Test
    fun `unstage failure shows the server detail and still refreshes`() {
        coEvery { api.unstageGitFile(any()) } returns error(400, """{"detail":"fatal: bad path"}""")
        val vm = loaded()

        val state = vm.run { unstage("b.txt") }

        assertEquals(
            UiText.failure(
                R.string.git_review_msg_unstage_failed,
                "b.txt",
                mapHttpError(400, """{"detail":"fatal: bad path"}""").toUiText(),
            ),
            state.toastMessage,
        )
        coVerify(exactly = 2) { api.getGitStatus(root) }
    }

    @Test
    fun `a second mutation is ignored while one is running`() {
        val vm = loaded()

        vm.stage("a.txt")
        vm.unstage("b.txt")
        vm.discard("c.txt")
        testDispatcher.scheduler.advanceUntilIdle()

        coVerify(exactly = 1) { api.stageGitFile(any()) }
        coVerify(exactly = 0) { api.unstageGitFile(any()) }
        coVerify(exactly = 0) { api.revertGitFile(any()) }
    }

    @Test
    fun `mutations are refused before the review is ready`() {
        coEvery { api.getSessionInfo("s1", any()) } returns Response.success(SessionInfo(id = "s1"))
        val vm = loaded()

        vm.run { stage("a.txt") }

        coVerify(exactly = 0) { api.stageGitFile(any()) }
    }

    // ── Stage 3: commit and push ────────────────────────────────────────

    @Test
    fun `commit sends the trimmed message without push and names the branch`() {
        val vm = loaded()
        vm.run { toggleFile("a.txt") }

        val state = vm.run { commit("  Fix the parser \n") }

        coVerify(
            exactly = 1,
        ) { api.commitGitChanges(GitCommitRequest(path = root, message = "Fix the parser", push = false)) }
        coVerify(exactly = 0) { api.pushGitBranch(any()) }
        assertEquals(UiText.res(R.string.git_review_msg_committed, "feat/x"), state.toastMessage)
        assertTrue(state.expanded.isEmpty())
    }

    @Test
    fun `a blank commit message is never sent`() {
        val vm = loaded()

        vm.run { commit("   \n ") }

        coVerify(exactly = 0) { api.commitGitChanges(any()) }
    }

    @Test
    fun `push sends the repository path and reports the branch`() {
        val vm = loaded()

        val state = vm.run { push() }

        coVerify(exactly = 1) { api.pushGitBranch(GitPathRequest(path = root)) }
        assertEquals(UiText.res(R.string.git_review_msg_pushed, "feat/x"), state.toastMessage)
    }

    @Test
    fun `push is refused on a detached HEAD`() {
        coEvery { api.getGitStatus(root) } returns
            Response.success(
                json(
                    dirtyStatus
                        .replace(
                            """"branch":"feat/x"""",
                            """"branch":null""",
                        ).replace(""""detached":false""", """"detached":true"""),
                ),
            )
        val vm = loaded()

        vm.run { push() }

        coVerify(exactly = 0) { api.pushGitBranch(any()) }
    }

    @Test
    fun `a rejected push shows git's reason`() {
        val body = """{"detail":"! [rejected] feat/x -> feat/x (fetch first)"}"""
        coEvery { api.pushGitBranch(any()) } returns error(400, body)
        val vm = loaded()

        val state = vm.run { push() }

        assertEquals(
            UiText.failure(R.string.git_review_msg_push_failed, mapHttpError(400, body).toUiText()),
            state.toastMessage,
        )
    }

    // ── Stage 4: discard ────────────────────────────────────────────────

    @Test
    fun `discard sends one file and confirms when the file is gone`() {
        val vm = loaded()
        coEvery { api.getGitReviewList(root) } returns
            Response.success(json("""{"files":[{"path":"a.txt","added":1,"removed":0,"status":"M","staged":false}]}"""))

        val state = vm.run { discard("c.txt") }

        coVerify(exactly = 1) { api.revertGitFile(GitFileRequest(path = root, file = "c.txt")) }
        assertEquals(UiText.res(R.string.git_review_msg_discarded, "c.txt"), state.toastMessage)
    }

    @Test
    fun `discard warns when hermes said ok but the file still has changes`() {
        val vm = loaded()

        val state = vm.run { discard("c.txt") }

        assertEquals(UiText.failure(R.string.git_review_msg_discard_unconfirmed, "c.txt"), state.toastMessage)
    }

    @Test
    fun `discard is refused for a staged new file that hermes cannot discard`() {
        coEvery { api.getGitReviewList(root) } returns
            Response.success(json("""{"files":[{"path":"n.txt","added":1,"removed":0,"status":"A","staged":true}]}"""))
        val vm = loaded()

        vm.run { discard("n.txt") }

        coVerify(exactly = 0) { api.revertGitFile(any()) }
    }

    // ── Session switching ───────────────────────────────────────────────

    @Test
    fun `switching the session drops the previous session's state`() {
        val vm = loaded()
        vm.run { toggleFile("a.txt") }

        vm.setSession("s2")

        val state = vm.uiState.value
        assertEquals("s2", state.sessionId)
        assertEquals(GitReviewPhase.Loading, state.phase)
        assertTrue(state.files.isEmpty())
        assertTrue(state.diffs.isEmpty())
    }
}
