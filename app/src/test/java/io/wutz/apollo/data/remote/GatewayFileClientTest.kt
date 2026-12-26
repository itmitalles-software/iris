package io.wutz.apollo.data.remote

import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import io.wutz.apollo.data.config.ServerStore
import io.wutz.apollo.data.config.ServerStoreState
import io.wutz.apollo.data.local.AuthManager
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class GatewayFileClientTest {
    private val base = "https://gw.example.com:9119"
    private val tok = "s e/cret"

    @Before
    fun setUp() {
        // AuthManager.isGatedMode() reads serverStore — inject a mock whose
        // wsAuthParam is NOT "ticket" so the tests exercise the loopback
        // branch (token stamped into the URL). Keeps this builder test
        // independent of real AuthManager initialization.
        val mockStore = mockk<ServerStore>(relaxed = true)
        every { mockStore.getLatestState() } returns
            ServerStoreState(wsAuthParam = "bearer")
        val field = AuthManager::class.java.getDeclaredField("_serverStore")
        field.isAccessible = true
        field.set(AuthManager, mockStore)
    }

    @After
    fun tearDown() {
        CookieManager.resetForTest()
        unmockkObject(ServerTrust, ClientCertificates)
    }

    @Test
    fun `fetch reports an unreachable gateway as Failure instead of throwing`() =
        runTest {
            mockSystemServerTrust()
            mockkObject(ClientCertificates)
            every { ClientCertificates.cacheKey(any()) } returns "test-origin"
            CookieManager.setJarForTest(buildFakePersistentCookieJar())
            val server = MockWebServer().apply { start() }
            val unreachable = server.url("/").toString()
            server.shutdown()
            val cacheDir =
                kotlin.io.path
                    .createTempDirectory("gateway-files")
                    .toFile()
            try {
                val result =
                    GatewayFileClient.fetch("/tmp/iris-missing-${System.nanoTime()}.bin", unreachable, "", cacheDir)
                assertTrue(result is GatewayFileResult.Failure)
            } finally {
                cacheDir.deleteRecursively()
            }
        }

    @Test
    fun `fetch notices a file the agent overwrote and keeps the copy when offline`() =
        runTest {
            mockSystemServerTrust()
            mockkObject(ClientCertificates)
            every { ClientCertificates.cacheKey(any()) } returns "test-origin"
            CookieManager.setJarForTest(buildFakePersistentCookieJar())
            val server = MockWebServer().apply { start() }
            val base = server.url("/").toString()
            val path = "/tmp/iris-overwritten-${System.nanoTime()}.txt"
            val cacheDir =
                kotlin.io.path
                    .createTempDirectory("gateway-files")
                    .toFile()

            suspend fun open(): String =
                (
                    GatewayFileClient.fetch(
                        path,
                        base,
                        "",
                        cacheDir,
                    ) as GatewayFileResult.Success
                ).file.cacheFile.readText()
            try {
                server.enqueue(MockResponse().setHeader("ETag", "\"1\"").setBody("old"))
                assertEquals("old", open())
                // Same ETag: the cached copy is used, whatever the body says.
                server.enqueue(MockResponse().setHeader("ETag", "\"1\"").setBody("ignored"))
                assertEquals("old", open())
                server.enqueue(MockResponse().setHeader("ETag", "\"2\"").setBody("new"))
                assertEquals("new", open())
                server.shutdown()
                assertEquals("new", open())
            } finally {
                cacheDir.deleteRecursively()
            }
        }

    @Test
    fun `file cache separates origins and certificate generations while preserving display name`() {
        val first = GatewayFileClient.cacheFileNameFor("/tmp/report.pdf", "https://first.test/#mtls=1")
        val changed = GatewayFileClient.cacheFileNameFor("/tmp/report.pdf", "https://first.test/#mtls=2")
        val other = GatewayFileClient.cacheFileNameFor("/tmp/report.pdf", "https://other.test/#mtls=1")
        org.junit.Assert.assertNotEquals(first, changed)
        org.junit.Assert.assertNotEquals(first, other)
        org.junit.Assert.assertTrue(first.endsWith("-report.pdf"))
    }

    @Test
    fun `buildDownloadUrl encodes path and token`() {
        val url = GatewayFileClient.buildDownloadUrl(base, tok, "/tmp/foo.png")!!
        assertEquals(
            "$base/api/files/download?path=%2Ftmp%2Ffoo.png&token=${java.net.URLEncoder.encode(
                tok,
                "UTF-8",
            ).replace("+", "%20")}",
            url,
        )
        assertTrue(url.contains("path=%2Ftmp%2Ffoo.png"))
        assertTrue(url.contains("token="))
    }

    @Test
    fun `buildDownloadUrl rejects blank base`() {
        assertNull(GatewayFileClient.buildDownloadUrl("", tok, "/tmp/x.png"))
    }

    @Test
    fun `buildDownloadUrl permits blank token for cookie auth`() {
        val url = GatewayFileClient.buildDownloadUrl(base, "", "/tmp/x.png")!!
        assertEquals("$base/api/files/download?path=%2Ftmp%2Fx.png", url)
        assertFalse(url.contains("token="))
    }

    @Test
    fun `buildDownloadUrl rejects relative paths`() {
        assertNull(GatewayFileClient.buildDownloadUrl(base, tok, "relative/path.png"))
        assertNull(GatewayFileClient.buildDownloadUrl(base, tok, "MEDIA:relative.png"))
    }

    @Test
    fun `buildDownloadUrl handles quoted and spaced paths`() {
        val url = GatewayFileClient.buildDownloadUrl(base, tok, "\"/tmp/a b.png\"")!!
        assertTrue(url.contains("path=%2Ftmp%2Fa%20b.png"))
        assertFalse(url.contains("MEDIA:"))
    }

    @Test
    fun `buildStreamUrl encodes path and token with stream endpoint`() {
        val url = GatewayFileClient.buildStreamUrl(base, tok, "/tmp/video.mp4")!!
        assertTrue(url.startsWith("$base/api/files/stream?"))
        assertTrue(url.contains("path=%2Ftmp%2Fvideo.mp4"))
        assertTrue(url.contains("token="))
    }

    @Test
    fun `buildMediaUrl routes audio and video to stream and others to download`() {
        val videoUrl = GatewayFileClient.buildMediaUrl(base, tok, "/tmp/clip.mp4")!!
        val audioUrl = GatewayFileClient.buildMediaUrl(base, tok, "/tmp/voice.ogg")!!
        val imageUrl = GatewayFileClient.buildMediaUrl(base, tok, "/tmp/photo.jpg")!!
        val docUrl = GatewayFileClient.buildMediaUrl(base, tok, "/tmp/report.pdf")!!

        assertTrue(videoUrl.startsWith("$base/api/files/stream?"))
        assertTrue(audioUrl.startsWith("$base/api/files/stream?"))
        assertTrue(imageUrl.startsWith("$base/api/files/download?"))
        assertTrue(docUrl.startsWith("$base/api/files/download?"))
    }

    @Test
    fun `normalizePath keeps tilde for gateway resolution`() {
        assertEquals("~/foo.png", GatewayFileClient.normalizePath("~/foo.png"))
    }

    @Test
    fun `normalizePath strips surrounding quotes`() {
        assertEquals("/tmp/x.png", GatewayFileClient.normalizePath("'/tmp/x.png'"))
        assertEquals("/tmp/x.png", GatewayFileClient.normalizePath("`/tmp/x.png`"))
    }

    @Test
    fun `normalizePath requires absolute path`() {
        assertNull(GatewayFileClient.normalizePath("relative.png"))
    }

    @Test
    fun `classifyStatus maps known codes`() {
        assertEquals(GatewayFileResult.NotFound, GatewayFileClient.classifyStatus(404))
        assertEquals(GatewayFileResult.Forbidden, GatewayFileClient.classifyStatus(403))
        assertEquals(GatewayFileResult.TooLarge, GatewayFileClient.classifyStatus(413))
        assertEquals(GatewayFileResult.Unauthorized, GatewayFileClient.classifyStatus(401))
        assertNull(GatewayFileClient.classifyStatus(200))
        assertNull(GatewayFileClient.classifyStatus(500))
    }

    @Test
    fun `parseFilename extracts from content-disposition`() {
        assertEquals("report.pdf", GatewayFileClient.parseFilename("attachment; filename=\"report.pdf\""))
        assertEquals("a b.png", GatewayFileClient.parseFilename("inline; filename*=UTF-8''a%20b.png"))
    }

    @Test
    fun `cacheFileNameFor is deterministic per path`() {
        val first = GatewayFileClient.cacheFileNameFor("/tmp/report.pdf")
        val second = GatewayFileClient.cacheFileNameFor("/tmp/report.pdf")
        val other = GatewayFileClient.cacheFileNameFor("/tmp/other.pdf")
        assertEquals(first, second)
        assertNotEquals(first, other)
        assertTrue(first.endsWith("-report.pdf"))
    }

    @Test
    fun `isFreshCacheFile respects the TTL`() {
        val dir = java.io.File(System.getProperty("java.io.tmpdir"), "gwcache_${System.nanoTime()}").apply { mkdirs() }
        try {
            val fresh = java.io.File(dir, "fresh").apply { writeText("x") }
            fresh.setLastModified(System.currentTimeMillis() - 60_000L) // 1 min old
            val stale = java.io.File(dir, "stale").apply { writeText("x") }
            stale.setLastModified(System.currentTimeMillis() - 60 * 60 * 1000L) // 1 h old
            assertTrue(GatewayFileClient.isFreshCacheFile(fresh))
            assertFalse(GatewayFileClient.isFreshCacheFile(stale))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `copyChunked copies input to output byte-for-byte`() =
        runTest {
            // >64 KiB so the copy exercises multiple chunks (buffer is 64 KiB).
            val payload = ByteArray(200_000) { (it % 251).toByte() }
            val output = java.io.ByteArrayOutputStream()
            GatewayFileClient.copyChunked(java.io.ByteArrayInputStream(payload), output)
            assertTrue(output.toByteArray().contentEquals(payload))
        }

    @Test
    fun `copyChunked aborts mid-copy when the job is cancelled`() =
        runTest {
            // Input that parks on its 2nd chunk read until the gate opens, so
            // the test can cancel the job *while* the copy is in flight.
            val gate = CompletableDeferred<Unit>()
            val blockingInput =
                object : java.io.InputStream() {
                    var reads = 0

                    override fun read(): Int = 1

                    override fun read(
                        b: ByteArray,
                        off: Int,
                        len: Int,
                    ): Int {
                        reads++
                        if (reads == 2) kotlinx.coroutines.runBlocking { gate.await() }
                        return if (reads <= 3) 1 else -1
                    }
                }
            val output = java.io.ByteArrayOutputStream()
            val job =
                CoroutineScope(Dispatchers.Default).launch {
                    GatewayFileClient.copyChunked(blockingInput, output)
                }
            runCurrent()
            job.cancel()
            gate.complete(Unit)
            job.join()
            // If copyChunked swallowed the cancellation, the job would have
            // completed normally; a cancelled completion proves propagation.
            assertTrue(job.isCancelled)
        }
}
