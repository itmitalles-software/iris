package io.wutz.apollo.data.update

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import okhttp3.Cache
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.io.path.createTempDirectory

/**
 * Endpoint contract for the opt-in release-candidate channel: the stable path
 * must keep using `releases/latest` (GitHub excludes pre-releases there), and
 * only the opt-in path may scan the releases list.
 */
class AppUpdateCheckerNetworkTest {
    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun checker(
        isTrustedDownloadUrl: (okhttp3.HttpUrl) -> Boolean = ::isTrustedApkDownloadUrl,
    ): AppUpdateChecker =
        AppUpdateChecker(
            client = OkHttpClient(),
            apiBaseUrl = server.url("/repos/Hy4ri/hermes-mobile").toString(),
            isTrustedDownloadUrl = isTrustedDownloadUrl,
        )

    private fun enqueue(
        body: String,
        code: Int = 200,
        headers: Map<String, String> = emptyMap(),
    ) {
        val response = MockResponse().setResponseCode(code).setBody(body)
        headers.forEach(response::addHeader)
        server.enqueue(response)
    }

    @Test
    fun fetchLatestRelease_defaultUsesStableLatestEndpoint() =
        runTest {
            enqueue(STABLE_BODY)

            val info = checker().fetchLatestRelease()

            assertEquals("v1.24.2", info?.tagName)
            assertEquals("/repos/Hy4ri/hermes-mobile/releases/latest", server.takeRequest().path)
        }

    @Test
    fun fetchLatestRelease_releaseCandidatesScanTheReleasesList() =
        runTest {
            enqueue(STABLE_BODY)
            enqueue(RELEASES_BODY)

            val info = checker().fetchLatestRelease(includeReleaseCandidates = true)

            assertEquals("v1.25.0-rc.3", info?.tagName)
            assertEquals("/repos/Hy4ri/hermes-mobile/releases/latest", server.takeRequest().path)
            assertEquals("/repos/Hy4ri/hermes-mobile/releases?per_page=100&page=1", server.takeRequest().path)
        }

    @Test
    fun fetchLatestRelease_stableFallsBackToReleasesWhenLatestIsNotUsable() =
        runTest {
            enqueue("{}")
            enqueue(RELEASES_BODY)

            val info = checker().fetchLatestRelease()

            assertEquals("v1.24.2", info?.tagName)
            assertEquals("/repos/Hy4ri/hermes-mobile/releases/latest", server.takeRequest().path)
            assertEquals("/repos/Hy4ri/hermes-mobile/releases?per_page=100&page=1", server.takeRequest().path)
        }

    @Test
    fun fetchLatestRelease_rcScanFollowsGithubPagination() =
        runTest {
            enqueue(STABLE_BODY)
            val nextPage = server.url("/repos/Hy4ri/hermes-mobile/releases?per_page=100&page=2")
            enqueue(RELEASES_BODY, headers = mapOf("Link" to "<$nextPage>; rel=\"next\""))
            enqueue(
                """[{"tag_name":"v1.26.0-rc.1","prerelease":true,"assets":[{"name":"release.apk","size":5,"browser_download_url":"https://github.com/itmitalles-software/iris/releases/download/v1.26.0-rc.1/new.apk"}]}]""",
            )

            val info = checker().fetchLatestRelease(includeReleaseCandidates = true)

            assertEquals("v1.26.0-rc.1", info?.tagName)
            assertEquals("/repos/Hy4ri/hermes-mobile/releases/latest", server.takeRequest().path)
            assertEquals("/repos/Hy4ri/hermes-mobile/releases?per_page=100&page=1", server.takeRequest().path)
            assertEquals("/repos/Hy4ri/hermes-mobile/releases?per_page=100&page=2", server.takeRequest().path)
        }

    @Test
    fun fetchLatestRelease_rcScanAcceptsRepositoriesPaginationFormat() =
        runTest {
            enqueue(STABLE_BODY)
            val nextPage = server.url("/repositories/1270568813/releases?per_page=100&page=2")
            enqueue(RELEASES_BODY, headers = mapOf("Link" to "<$nextPage>; rel=\"next\""))
            enqueue(
                """[{"tag_name":"v2.0.0-rc.1","prerelease":true,"assets":[{"name":"release.apk","size":5,"browser_download_url":"https://github.com/itmitalles-software/iris/releases/download/v2.0.0-rc.1/new.apk"}]}]""",
            )

            val info = checker().fetchLatestRelease(includeReleaseCandidates = true)

            assertEquals("v2.0.0-rc.1", info?.tagName)
            assertEquals("/repos/Hy4ri/hermes-mobile/releases/latest", server.takeRequest().path)
            assertEquals("/repos/Hy4ri/hermes-mobile/releases?per_page=100&page=1", server.takeRequest().path)
            assertEquals("/repositories/1270568813/releases?per_page=100&page=2", server.takeRequest().path)
        }

    @Test
    fun fetchLatestRelease_releaseCandidatesStillIgnoreAlphaAndBetaButKeepStable() =
        runTest {
            enqueue(STABLE_BODY)
            enqueue(ALPHA_BETA_BODY)

            assertEquals("v1.24.2", checker().fetchLatestRelease(includeReleaseCandidates = true)?.tagName)
        }

    @Test
    fun fetchLatestRelease_nonSuccessYieldsNull() =
        runTest {
            // Each channel checks the stable endpoint and falls back to the list on 404.
            enqueue("", code = 404)
            enqueue("", code = 404)
            enqueue("", code = 404)
            enqueue("", code = 404)

            assertNull(checker().fetchLatestRelease())
            assertNull(checker().fetchLatestRelease(includeReleaseCandidates = true))
        }

    @Test
    fun downloadApk_cancellingCoroutineCancelsNetworkAndDeletesPartialFile() =
        runTest {
            server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
            val destination = File.createTempFile("hermes-update", ".apk")
            destination.writeText("partial")
            val download =
                launch(Dispatchers.IO) {
                    checker(isTrustedDownloadUrl = { true }).downloadApk(
                        server.url("/slow.apk").toString(),
                        destination,
                    ) {}
                }

            assertEquals("/slow.apk", server.takeRequest(5, TimeUnit.SECONDS)?.path)
            download.cancelAndJoin()

            assertFalse(destination.exists())
        }

    @Test
    fun downloadApk_invalidUrlReturnsFailureAndDeletesDestination() =
        runTest {
            val destination = File.createTempFile("hermes-update", ".apk")
            destination.writeText("partial")

            val downloaded = checker().downloadApk("file:///tmp/release.apk", destination) {}

            assertFalse(downloaded)
            assertFalse(destination.exists())
        }

    @Test
    fun downloadApk_rejectsHttpAndUntrustedHostsByDefault() =
        runTest {
            val destination = File.createTempFile("hermes-update", ".apk")
            destination.writeText("partial")

            val httpResult = checker().downloadApk(server.url("/release.apk").toString(), destination) {}
            assertFalse(httpResult)
            assertFalse(destination.exists())
            assertEquals(0, server.requestCount)

            destination.writeText("partial")
            val untrustedResult = checker().downloadApk("https://evil.example/release.apk", destination) {}
            assertFalse(untrustedResult)
            assertFalse(destination.exists())
        }

    @Test
    fun fetchLatestRelease_rejectsPaginationWithDifferentSchemeOrPort() =
        runTest {
            enqueue(STABLE_BODY)
            val badSchemeUrl =
                server
                    .url("/repos/Hy4ri/hermes-mobile/releases?per_page=100&page=2")
                    .toString()
                    .replaceFirst("http://", "https://")
            enqueue(RELEASES_BODY, headers = mapOf("Link" to "<$badSchemeUrl>; rel=\"next\""))

            val failed =
                runCatching {
                    checker().fetchLatestRelease(includeReleaseCandidates = true)
                }.exceptionOrNull()
            assertEquals(true, failed is java.io.IOException)
        }

    @Test
    fun fetchLatestRelease_revalidatesCachedMetadataWithETag() =
        runTest {
            val cacheDir = createTempDirectory("release-cache").toFile()
            try {
                val cached = OkHttpClient.Builder().cache(Cache(cacheDir, 1024L * 1024)).build()
                val checker =
                    AppUpdateChecker(
                        client = OkHttpClient(),
                        apiBaseUrl = server.url("/repos/Hy4ri/hermes-mobile").toString(),
                        apiClient = cached,
                    )
                enqueue(STABLE_BODY, headers = mapOf("ETag" to "\"v1\"", "Cache-Control" to "max-age=0"))
                server.enqueue(MockResponse().setResponseCode(304).addHeader("ETag", "\"v1\""))

                val first = checker.fetchLatestRelease()
                val second = checker.fetchLatestRelease()

                assertEquals("v1.24.2", first?.tagName)
                assertEquals("v1.24.2", second?.tagName)
                assertNull(server.takeRequest().getHeader("If-None-Match"))
                assertEquals("\"v1\"", server.takeRequest().getHeader("If-None-Match"))
            } finally {
                cacheDir.deleteRecursively()
            }
        }

    private companion object {
        const val STABLE_BODY = """
{
  "tag_name": "v1.24.2",
  "prerelease": false,
  "draft": false,
  "assets": [
    {
      "name": "hermes-mobile-v1.24.2.apk",
      "size": 12345,
      "browser_download_url": "https://github.com/itmitalles-software/iris/releases/download/v1.24.2/stable.apk"
    }
  ]
}
"""

        const val RELEASES_BODY = """
[
  {
    "tag_name": "v1.25.0-rc.3",
    "prerelease": true,
    "draft": false,
    "assets": [
      {
        "name": "hermes-mobile-v1.25.0-rc.3.apk",
        "size": 999,
        "browser_download_url": "https://github.com/itmitalles-software/iris/releases/download/v1.25.0-rc.3/rc.apk"
      }
    ]
  },
  {
    "tag_name": "v1.24.2",
    "prerelease": false,
    "draft": false,
    "assets": [
      {
        "name": "hermes-mobile-v1.24.2.apk",
        "size": 12345,
        "browser_download_url": "https://github.com/itmitalles-software/iris/releases/download/v1.24.2/stable.apk"
      }
    ]
  }
]
"""

        const val ALPHA_BETA_BODY = """
[
  {
    "tag_name": "v1.30.0-alpha.1",
    "prerelease": true,
    "assets": [
      {
        "name": "hermes-mobile-v1.30.0-alpha.1.apk",
        "size": 1,
        "browser_download_url": "https://github.com/itmitalles-software/iris/releases/download/v1.25.0-alpha.1/alpha.apk"
      }
    ]
  },
  {
    "tag_name": "v1.29.0-beta.4",
    "prerelease": true,
    "assets": [
      {
        "name": "hermes-mobile-v1.29.0-beta.4.apk",
        "size": 1,
        "browser_download_url": "https://github.com/itmitalles-software/iris/releases/download/v1.25.0-beta.1/beta.apk"
      }
    ]
  }
]
"""
    }

    private suspend fun failureOf(includeReleaseCandidates: Boolean = false): Throwable? =
        runCatching { checker().fetchLatestRelease(includeReleaseCandidates) }.exceptionOrNull()

    @Test
    fun fetchLatestRelease_reportsHttpErrorsWithTheirCode() =
        runTest {
            for ((code, isRateLimit) in listOf(403 to true, 429 to true, 500 to false, 503 to false)) {
                enqueue("{}", code = code)
                val failure = failureOf() as GitHubHttpException
                assertEquals(code, failure.code)
                assertEquals(isRateLimit, failure.isRateLimit)
            }
        }

    @Test
    fun fetchLatestRelease_reportsUnreadableAnswersAndDroppedConnectionsDifferently() =
        runTest {
            enqueue(STABLE_BODY)
            enqueue("<html>maintenance</html>")
            assertEquals(GitHubResponseException::class.java, failureOf(includeReleaseCandidates = true)?.javaClass)

            server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AT_START))
            server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AT_START))
            val dropped = failureOf()
            assertEquals(true, dropped is java.io.IOException)
            assertFalse(dropped is GitHubHttpException || dropped is GitHubResponseException)
        }
}
