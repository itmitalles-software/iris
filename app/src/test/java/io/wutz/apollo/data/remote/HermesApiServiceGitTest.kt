package io.wutz.apollo.data.remote

import io.wutz.apollo.data.model.GitCommitRequest
import io.wutz.apollo.data.model.GitFileRequest
import io.wutz.apollo.data.model.GitPathRequest
import io.wutz.apollo.data.model.toGitFileDiff
import io.wutz.apollo.data.model.toGitRepoStatus
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory

/**
 * Issue #35: the git review routes through the real Retrofit converter, with the bodies Hermes
 * v0.21.6 answered on 2026-12-21 (including the bare JSON `null` of a status outside a repo).
 */
class HermesApiServiceGitTest {
    private lateinit var server: MockWebServer
    private lateinit var api: HermesApiService

    @Before
    fun setUp() {
        server = MockWebServer().also { it.start() }
        api =
            Retrofit
                .Builder()
                .baseUrl(server.url("/"))
                .addConverterFactory(OkHttpProvider.json.asConverterFactory("application/json".toMediaType()))
                .build()
                .create(HermesApiService::class.java)
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun answer(body: String) =
        server.enqueue(MockResponse().setHeader("Content-Type", "application/json").setBody(body))

    @Test
    fun statusOutsideARepositoryIsJsonNull() =
        runBlocking {
            answer("null")

            val response = api.getGitStatus("/var/tmp")

            assertTrue(response.isSuccessful)
            assertNull(response.body()!!.toGitRepoStatus())
            assertEquals("/api/git/status?path=%2Fvar%2Ftmp", server.takeRequest().path)
        }

    @Test
    fun statusKeepsCamelCaseFields() =
        runBlocking {
            answer("""{"branch":"feat/x","defaultBranch":"main","ahead":2,"changed":1,"files":[]}""")

            val status = api.getGitStatus("/r").body()!!.toGitRepoStatus()!!

            assertEquals("main", status.defaultBranch)
            assertEquals(2, status.ahead)
        }

    @Test
    fun fileDiffSendsRepositoryAndFile() =
        runBlocking {
            answer("""{"diff":"diff --git a/a b/a\n"}""")

            val diff = api.getGitFileDiff("/r", "src/a b.kt").body()!!.toGitFileDiff()

            assertEquals("diff --git a/a b/a\n", diff.diff)
            assertEquals("/api/git/file-diff?path=%2Fr&file=src%2Fa%20b.kt", server.takeRequest().path)
        }

    @Test
    fun mutationsPostTheExpectedBodies() =
        runBlocking {
            repeat(5) { answer("""{"ok":true}""") }

            assertTrue(api.stageGitFile(GitFileRequest("/r", "a.txt")).isSuccessful)
            assertTrue(api.unstageGitFile(GitFileRequest("/r", "a.txt")).isSuccessful)
            assertTrue(api.revertGitFile(GitFileRequest("/r", "a.txt")).isSuccessful)
            assertTrue(api.commitGitChanges(GitCommitRequest("/r", "Fix it")).isSuccessful)
            assertTrue(api.pushGitBranch(GitPathRequest("/r")).isSuccessful)

            val requests = List(5) { server.takeRequest() }
            assertEquals(
                listOf(
                    "/api/git/review/stage",
                    "/api/git/review/unstage",
                    "/api/git/review/revert",
                    "/api/git/review/commit",
                    "/api/git/review/push",
                ),
                requests.map { it.path },
            )
            assertTrue(requests.all { it.method == "POST" })
            assertEquals("""{"path":"/r","file":"a.txt"}""", requests[0].body.readUtf8())
            assertEquals("""{"path":"/r","file":"a.txt"}""", requests[2].body.readUtf8())
            assertEquals("""{"path":"/r","message":"Fix it"}""", requests[3].body.readUtf8())
            assertEquals("""{"path":"/r"}""", requests[4].body.readUtf8())
        }
}
