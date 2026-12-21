package io.wutz.apollo.ui.chat.markdown

import io.wutz.apollo.data.local.AuthManager
import io.wutz.apollo.data.remote.GatewayFileClient
import java.net.URI

object MarkdownMediaResolver {
    /**
     * Host of an absolute http(s) image URL that does not point at the configured server, or
     * null when the image may load automatically (server-relative, data:image, same origin).
     * Auto-loading third-party URLs from agent output would leak data in the query string and
     * the device IP (prompt-injection exfiltration), so the UI asks for a tap first.
     */
    fun externalImageHost(uri: String): String? =
        externalImageHost(uri, runCatching { AuthManager.getBaseUrl() }.getOrDefault(""))

    internal fun externalImageHost(
        uri: String,
        baseUrl: String,
    ): String? {
        val trimmed = uri.trim()
        if (!trimmed.startsWith("http://", ignoreCase = true) && !trimmed.startsWith("https://", ignoreCase = true)) {
            return null
        }
        val image = runCatching { URI(trimmed) }.getOrNull()
        val imageHost = image?.host?.lowercase()
        if (image == null || imageHost.isNullOrBlank()) return trimmed.substringAfter("://").substringBefore('/')
        val server = runCatching { URI(baseUrl.trim()) }.getOrNull()
        val sameOrigin =
            server?.host != null &&
                server.host.equals(imageHost, ignoreCase = true) &&
                server.scheme.equals(image.scheme, ignoreCase = true) &&
                effectivePort(server) == effectivePort(image)
        return if (sameOrigin) null else imageHost
    }

    private fun effectivePort(uri: URI): Int =
        when {
            uri.port != -1 -> uri.port
            uri.scheme.equals("https", ignoreCase = true) -> 443
            else -> 80
        }

    fun resolveImageUrl(uri: String): String =
        resolveImageUrl(
            uri = uri,
            baseUrl = runCatching { AuthManager.getBaseUrl() }.getOrDefault(""),
            token = runCatching { AuthManager.getToken() }.getOrNull().orEmpty(),
            isGatedMode = runCatching { AuthManager.isGatedMode() }.getOrDefault(false),
        )

    internal fun resolveImageUrl(
        uri: String,
        baseUrl: String,
        token: String,
        isGatedMode: Boolean,
    ): String {
        val trimmed = uri.trim()
        if (trimmed.isBlank()) return ""
        if (trimmed.startsWith("http://", ignoreCase = true) ||
            trimmed.startsWith("https://", ignoreCase = true) ||
            trimmed.startsWith("data:image/", ignoreCase = true)
        ) {
            return trimmed
        }
        // Reject explicit non-HTTP(S) schemes before calling GatewayFileClient.
        if (trimmed.startsWith("file:", ignoreCase = true) ||
            trimmed.startsWith("content:", ignoreCase = true) ||
            trimmed.startsWith("javascript:", ignoreCase = true)
        ) {
            return ""
        }
        // Handle server-relative API paths before GatewayFileClient so traversal payloads
        // (e.g. /api/%2e%2e/secret.png) are rejected instead of wrapped in ?path=.
        if (trimmed.startsWith("/api/") || trimmed.startsWith("api/")) {
            if (baseUrl.isBlank()) return ""
            val cleanPath = if (trimmed.startsWith("/")) trimmed else "/$trimmed"
            if (!isSafeRelativeApiPath(cleanPath)) return ""
            val sep = if (cleanPath.contains("?")) "&" else "?"
            return if (token.isNotBlank() && !isGatedMode && !cleanPath.contains("token=")) {
                "${baseUrl.trimEnd('/')}$cleanPath${sep}token=$token"
            } else {
                "${baseUrl.trimEnd('/')}$cleanPath"
            }
        }
        val mediaUrl = GatewayFileClient.buildMediaUrl(baseUrl, token, trimmed)
        if (mediaUrl != null) return mediaUrl

        // Reject unknown schemes and unmapped local paths.
        return ""
    }

    private fun isSafeRelativeApiPath(pathWithQuery: String): Boolean {
        val rawPath = pathWithQuery.substringBefore('?').substringBefore('#')
        val decoded =
            runCatching { java.net.URLDecoder.decode(rawPath, "UTF-8") }
                .getOrNull() ?: return false
        for (candidate in listOf(rawPath, decoded)) {
            if (candidate.contains('\\') || candidate.contains('\u0000')) return false
            if (candidate.split('/').any { it == ".." }) return false
        }
        return true
    }
}
