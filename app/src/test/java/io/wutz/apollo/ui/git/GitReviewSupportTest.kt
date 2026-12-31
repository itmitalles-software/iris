package io.wutz.apollo.ui.git

import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkAll
import io.wutz.apollo.data.remote.ApiClient
import io.wutz.apollo.data.remote.HermesApiService
import io.wutz.apollo.data.remote.OkHttpProvider
import kotlinx.coroutines.test.runTest
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import retrofit2.Response

/** The chat menu shows "Changes" only once the server is known to have the git routes. */
class GitReviewSupportTest {
    private lateinit var api: HermesApiService

    @Before
    fun setUp() {
        mockkObject(ApiClient)
        api = mockk(relaxed = true)
        every { ApiClient.hermesApi } returns api
        GitReviewSupport.reset()
    }

    @After
    fun tearDown() {
        GitReviewSupport.reset()
        unmockkAll()
    }

    @Test
    fun `a status answer marks the server supported and is not probed again`() =
        runTest {
            coEvery { api.getGitStatus("/") } returns Response.success(OkHttpProvider.json.parseToJsonElement("null"))

            GitReviewSupport.probe("https://hermes.example/")
            GitReviewSupport.probe("https://hermes.example")

            assertEquals(true, GitReviewSupport.supported.value["https://hermes.example"])
            coVerify(exactly = 1) { api.getGitStatus(any()) }
        }

    @Test
    fun `404 and 405 mark the server unsupported`() =
        runTest {
            coEvery { api.getGitStatus("/") } returns Response.error(404, "{}".toResponseBody(null))
            GitReviewSupport.probe("https://old.example")
            coEvery { api.getGitStatus("/") } returns Response.error(405, "{}".toResponseBody(null))
            GitReviewSupport.probe("https://other.example")

            assertEquals(false, GitReviewSupport.supported.value["https://old.example"])
            assertEquals(false, GitReviewSupport.supported.value["https://other.example"])
        }

    @Test
    fun `other failures leave the answer open for the next probe`() =
        runTest {
            coEvery { api.getGitStatus("/") } returns Response.error(401, "{}".toResponseBody(null))

            GitReviewSupport.probe("https://hermes.example")

            assertNull(GitReviewSupport.supported.value["https://hermes.example"])
        }
}
