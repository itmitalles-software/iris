package io.wutz.apollo.data.remote

import android.content.Context
import coil3.intercept.Interceptor
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.ImageResult
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Version both Coil caches before the engine; a Keyer alone does not version network disk entries. */
internal class CertificateImageInterceptor(
    private val cacheKey: (HttpUrl) -> String = ClientCertificates::cacheKey,
) : Interceptor {
    override suspend fun intercept(chain: Interceptor.Chain): ImageResult {
        val url =
            chain.request.data
                .toString()
                .toHttpUrlOrNull()
                ?: return chain.proceed()
        val key = cacheKey(url)
        val memoryKey = scopedKey(key, chain.request.memoryCacheKey)
        val diskKey = scopedKey(key, chain.request.diskCacheKey)
        val request =
            chain.request
                .newBuilder()
                .memoryCacheKey(memoryKey)
                .diskCacheKey(diskKey)
                .build()
        return chain.withRequest(request).proceed()
    }
}

private fun scopedKey(
    base: String,
    existing: String?,
): String =
    when {
        existing.isNullOrBlank() -> base
        existing.startsWith(base) -> existing
        else -> "$base#scope=$existing"
    }

/**
 * Scope HTTP(S) Coil requests per logical caller (for example a message id) so regenerated
 * files served at the same URL load fresh instead of hitting an older message's cache entry.
 */
internal fun buildScopedImageRequest(
    context: Context,
    model: Any,
    cacheScope: String?,
    bypassCacheRead: Boolean = false,
): Any {
    val isHttp =
        model is String &&
            (model.startsWith("http://", ignoreCase = true) || model.startsWith("https://", ignoreCase = true))
    if (!isHttp || (cacheScope.isNullOrBlank() && !bypassCacheRead)) return model
    return ImageRequest
        .Builder(context)
        .data(model)
        .apply {
            if (!cacheScope.isNullOrBlank()) {
                memoryCacheKey(cacheScope)
                diskCacheKey(cacheScope)
            }
            if (bypassCacheRead) {
                memoryCachePolicy(CachePolicy.WRITE_ONLY)
                diskCachePolicy(CachePolicy.WRITE_ONLY)
            }
        }.build()
}
