package io.wutz.apollo.data.remote

import android.content.Context
import coil3.intercept.Interceptor
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.ImageResult
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class CertificateImageInterceptorTest {
    @Test
    fun `HTTPS image memory and disk keys change together while network URL stays intact`() =
        runTest {
            val context = mockk<Context>(relaxed = true)
            val url = "https://example.com/image.png"
            val request = ImageRequest.Builder(context).data(url).build()
            val chain = mockk<Interceptor.Chain>()
            val result = mockk<ImageResult>()
            var updated = request
            every { chain.request } returns request
            every { chain.withRequest(any()) } answers {
                updated = firstArg()
                chain
            }
            coEvery { chain.proceed() } returns result
            var revision = 1
            val interceptor = CertificateImageInterceptor { "$it#mtls=$revision" }
            interceptor.intercept(chain)
            val first = updated.memoryCacheKey
            assertEquals("$url#mtls=1", first)
            assertEquals(first, updated.diskCacheKey)
            assertEquals(url, updated.data)
            revision++
            interceptor.intercept(chain)
            assertNotEquals(first, updated.memoryCacheKey)
            assertEquals(updated.memoryCacheKey, updated.diskCacheKey)
            assertEquals(url, updated.data)
        }

    @Test
    fun `local files keep their existing cache behavior`() =
        runTest {
            val context = mockk<Context>(relaxed = true)
            listOf("/tmp/image.png", "content://media/image/1").forEach { data ->
                val chain = mockk<Interceptor.Chain>()
                val request = ImageRequest.Builder(context).data(data).build()
                val result = mockk<ImageResult>()
                every { chain.request } returns request
                coEvery { chain.proceed() } returns result
                assertEquals(
                    result,
                    CertificateImageInterceptor { error("Local images have no network cache epoch") }.intercept(chain),
                )
            }
        }

    @Test
    fun `different cache scopes for the same URL get distinct memory and disk keys`() =
        runTest {
            val context = mockk<Context>(relaxed = true)
            val url = "https://example.com/api/files/download?path=%2Ftmp%2Fout.png"
            var revision = 1
            val interceptor = CertificateImageInterceptor { "$it#mtls=$revision" }

            suspend fun runIntercept(request: ImageRequest): ImageRequest {
                val chain = mockk<Interceptor.Chain>()
                var updated = request
                every { chain.request } returns request
                every { chain.withRequest(any()) } answers {
                    updated = firstArg()
                    chain
                }
                coEvery { chain.proceed() } returns mockk<ImageResult>()
                interceptor.intercept(chain)
                return updated
            }

            val first =
                runIntercept(
                    buildScopedImageRequest(context, url, "msg-1") as ImageRequest,
                )
            val second =
                runIntercept(
                    buildScopedImageRequest(context, url, "msg-2") as ImageRequest,
                )
            assertNotEquals(first.memoryCacheKey, second.memoryCacheKey)
            assertEquals(first.memoryCacheKey, first.diskCacheKey)
            assertEquals(second.memoryCacheKey, second.diskCacheKey)
            assertEquals(url, first.data)
            assertEquals(url, second.data)

            revision++
            val rotated =
                runIntercept(
                    buildScopedImageRequest(context, url, "msg-1") as ImageRequest,
                )
            assertNotEquals(first.memoryCacheKey, rotated.memoryCacheKey)
            assertEquals(rotated.memoryCacheKey, rotated.diskCacheKey)
        }

    @Test
    fun `buildScopedImageRequest leaves local URIs alone and bypasses reads on retry`() {
        val context = mockk<Context>(relaxed = true)
        assertEquals("file:///tmp/a.png", buildScopedImageRequest(context, "file:///tmp/a.png", "msg-1", true))
        assertEquals("content://media/1", buildScopedImageRequest(context, "content://media/1", "msg-1", true))
        val url = "https://example.com/a.png"
        assertEquals(url, buildScopedImageRequest(context, url, null, bypassCacheRead = false))
        val retryRequest = buildScopedImageRequest(context, url, "msg-1", bypassCacheRead = true) as ImageRequest
        assertEquals(CachePolicy.WRITE_ONLY, retryRequest.memoryCachePolicy)
        assertEquals(CachePolicy.WRITE_ONLY, retryRequest.diskCachePolicy)
    }
}
