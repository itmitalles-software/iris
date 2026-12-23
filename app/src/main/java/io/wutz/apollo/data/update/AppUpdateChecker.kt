package io.wutz.apollo.data.update

import io.wutz.apollo.data.remote.OkHttpProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.io.IOException

/**
 * Latest release metadata from the GitHub releases API (issue #867) — the
 * in-app self-update source. Fields map to the JSON via the app's shared
 * snake_case [OkHttpProvider.json].
 */
@Serializable
data class UpdateInfo(
    val tagName: String = "",
    val body: String = "",
    /** GitHub release flags: a draft is unpublished, a prerelease is pre-stable. */
    val draft: Boolean = false,
    val prerelease: Boolean = false,
    val assets: List<Asset> = emptyList(),
) {
    @Serializable
    data class Asset(
        val name: String = "",
        val size: Long = 0L,
        val browserDownloadUrl: String = "",
    )

    /**
     * The release APK asset. release.yml ships `iris-<tag>.apk`; releases published before the
     * rename to Iris carry `apollo-<tag>.apk`. Any `.apk` asset is accepted, so both layouts match.
     */
    val apkAsset: Asset?
        get() = assets.firstOrNull { it.name.endsWith(".apk", ignoreCase = true) }
}

/** Strip a leading 'v' from a release tag ("v1.21.0" → "1.21.0"). */
fun normalizedVersion(tag: String): String = tag.trim().removePrefix("v")

/**
 * True when [latest] is strictly newer than [current] (issue #867).
 * Compare the numeric core first, padding missing parts with zero, then
 * prerelease identifiers. Stable outranks prerelease for the same core.
 * Accept both "1.25.0-rc.1" and legacy "1.25.rc.1"; ignore build metadata.
 * Invalid versions never claim an update exists.
 */
fun isNewerVersion(
    latest: String,
    current: String,
): Boolean {
    val a = parseVersion(latest) ?: return false
    val b = parseVersion(current) ?: return false
    for (i in 0 until maxOf(a.core.size, b.core.size)) {
        val comparison = a.core.getOrElse(i) { 0 }.compareTo(b.core.getOrElse(i) { 0 })
        if (comparison != 0) return comparison > 0
    }
    if (a.prerelease.isEmpty()) return b.prerelease.isNotEmpty()
    if (b.prerelease.isEmpty()) return false
    for (i in 0 until minOf(a.prerelease.size, b.prerelease.size)) {
        val comparison = comparePrereleaseIdentifier(a.prerelease[i], b.prerelease[i])
        if (comparison != 0) return comparison > 0
    }
    return a.prerelease.size > b.prerelease.size
}

/**
 * Pick the newest installable release out of a GitHub `releases` list payload.
 *
 * Drafts and releases without an APK asset are always ignored. Pre-releases are
 * only eligible when [includeReleaseCandidates] is set *and* the tag is a
 * release candidate — alpha/beta/dev pre-releases stay out of the RC channel.
 *
 * Selection uses [isNewerVersion] rather than list order because the API orders
 * releases by publication date, which is not a version oracle.
 */
fun selectLatestUpdate(
    releases: List<UpdateInfo>,
    includeReleaseCandidates: Boolean = false,
    isTrustedDownloadUrl: (HttpUrl) -> Boolean = ::isTrustedApkDownloadUrl,
): UpdateInfo? =
    releases
        .filter { hasUsableApk(it, isTrustedDownloadUrl) }
        .filter { isEligibleRelease(it, includeReleaseCandidates) }
        .reduceOrNull { best, candidate ->
            if (isNewerVersion(candidate.tagName, best.tagName)) candidate else best
        }

internal val TRUSTED_APK_DOWNLOAD_HOSTS: Set<String> =
    setOf(
        "github.com",
        "objects.githubusercontent.com",
        "release-assets.githubusercontent.com",
    )

internal fun isTrustedApkDownloadUrl(url: HttpUrl): Boolean =
    url.scheme == "https" && url.host.lowercase() in TRUSTED_APK_DOWNLOAD_HOSTS

private fun hasUsableApk(
    release: UpdateInfo,
    isTrustedDownloadUrl: (HttpUrl) -> Boolean,
): Boolean =
    !release.draft && release.apkAsset
        ?.browserDownloadUrl
        ?.toHttpUrlOrNull()
        ?.let(isTrustedDownloadUrl) == true

private fun isEligibleRelease(
    release: UpdateInfo,
    includeReleaseCandidates: Boolean,
): Boolean {
    val version = parseVersion(release.tagName) ?: return false
    val isRc = version.prerelease.firstOrNull()?.let(RC_IDENTIFIER::matches) == true
    val isStable = version.prerelease.isEmpty() && !release.prerelease
    if (isStable) return true
    return includeReleaseCandidates && isRc
}

private data class ParsedVersion(
    val core: List<Int>,
    val prerelease: List<String>,
)

private val VERSION_PATTERN =
    Regex(
        """^([0-9]+(?:\.[0-9]+)*)(?:(?:-|\.(?=[a-zA-Z]))([a-zA-Z0-9-]+(?:\.[a-zA-Z0-9-]+)*))?(?:\+[a-zA-Z0-9-]+(?:\.[a-zA-Z0-9-]+)*)?$""",
    )

private fun parseVersion(version: String): ParsedVersion? {
    val match = VERSION_PATTERN.matchEntire(normalizedVersion(version)) ?: return null
    val core = match.groupValues[1].split('.').map { it.toIntOrNull() ?: return null }
    val prerelease =
        match.groupValues[2]
            .takeIf { it.isNotEmpty() }
            ?.split('.')
            .orEmpty()
    return ParsedVersion(core, prerelease)
}

private fun comparePrereleaseIdentifier(
    a: String,
    b: String,
): Int {
    val aNumeric = a.all { it in '0'..'9' }
    val bNumeric = b.all { it in '0'..'9' }
    if (aNumeric != bNumeric) return if (aNumeric) -1 else 1
    if (!aNumeric) return a.compareTo(b)
    // Compare arbitrarily large RC numbers without integer overflow.
    val x = a.trimStart('0')
    val y = b.trimStart('0')
    return x.length.compareTo(y.length).takeIf { it != 0 } ?: x.compareTo(y)
}

/** `rc`, `rc1`, `RC2` — but never alpha/beta/dev. */
private val RC_IDENTIFIER = Regex("^rc[0-9]*$", RegexOption.IGNORE_CASE)

/**
 * True when [tag] is a release-candidate version such as "v1.25.0-rc.1",
 * "v1.25-rc1", or the legacy dot form "v1.25.rc.1".
 *
 * Only the first pre-release identifier is inspected, so alpha/beta builds are
 * never treated as release candidates.
 */
fun isReleaseCandidateVersion(tag: String): Boolean =
    parseVersion(tag)?.prerelease?.firstOrNull()?.let(RC_IDENTIFIER::matches) == true

/** GitHub answered the release check with an HTTP error, so the connection itself works. */
class GitHubHttpException(
    val code: Int,
) : IOException("GitHub releases request failed ($code)") {
    /** GitHub signals its hourly request limit with either code. */
    val isRateLimit: Boolean get() = code == 403 || code == 429
}

/** GitHub answered the release check with something that is not usable release metadata. */
class GitHubResponseException(
    message: String,
) : IOException(message)

/**
 * Talks to the GitHub releases API and downloads the release APK (issue
 * #867). Network methods are `open` so tests can fake them; the pure logic
 * ([isNewerVersion], [parseUpdateInfo]) lives top-level for direct unit
 * tests.
 */
open class AppUpdateChecker(
    private val client: OkHttpClient = OkHttpProvider.external,
    private val apiBaseUrl: String = "https://api.github.com/repos/itmitalles-software/iris",
    /** Client for release metadata requests; the app passes the cached [OkHttpProvider.githubApi]. */
    private val apiClient: OkHttpClient = client,
    /** Download URL allowlist (strict HTTPS + GitHub release hosts in production). */
    private val isTrustedDownloadUrl: (HttpUrl) -> Boolean = ::isTrustedApkDownloadUrl,
) {
    /**
     * Fetch the newest installable release metadata.
     *
     * Stable-only by default: the `releases/latest` endpoint deliberately
     * excludes pre-releases. With [includeReleaseCandidates] the releases list
     * is scanned instead so a newer release-candidate tag becomes eligible.
     *
     * Returns null when there is no usable release (404) or the body can't be
     * parsed. Throws [GitHubHttpException] or [GitHubResponseException] when
     * GitHub answered unusably and any other [IOException] on network failure,
     * so the caller can surface a friendly error.
     */
    open suspend fun fetchLatestRelease(includeReleaseCandidates: Boolean = false): UpdateInfo? =
        withContext(Dispatchers.IO) {
            val latest = get("$apiBaseUrl/releases/latest")?.let(::parseRelease)
            if (!includeReleaseCandidates &&
                latest != null &&
                selectLatestUpdate(listOf(latest), isTrustedDownloadUrl = isTrustedDownloadUrl) != null
            ) {
                return@withContext latest
            }
            val releases = fetchReleasePages() ?: return@withContext null
            selectLatestUpdate(
                releases + listOfNotNull(latest),
                includeReleaseCandidates,
                isTrustedDownloadUrl = isTrustedDownloadUrl,
            )
        }

    /** GET a GitHub URL. 404 means absent; other HTTP/network failures stay visible. */
    private fun get(url: String): ReleasePage? {
        val request =
            Request
                .Builder()
                .url(url)
                .header("Accept", "application/vnd.github+json")
                .build()
        apiClient.newCall(request).execute().use { response ->
            if (response.code == HTTP_NOT_FOUND) return null
            if (!response.isSuccessful) throw GitHubHttpException(response.code)
            return ReleasePage(response.body.string().orEmpty(), response.nextPageUrl())
        }
    }

    private fun fetchReleasePages(): List<UpdateInfo>? {
        var nextUrl: String? = "$apiBaseUrl/releases?per_page=$RELEASE_LIST_PAGE_SIZE&page=1"
        val releases = mutableListOf<UpdateInfo>()
        while (nextUrl != null) {
            val page =
                get(nextUrl)
                    ?: return if (releases.isEmpty()) {
                        null
                    } else {
                        throw GitHubResponseException(
                            "Incomplete GitHub releases list",
                        )
                    }
            val parsed =
                parseReleaseList(page.body)
                    ?: throw GitHubResponseException("GitHub returned malformed release metadata")
            releases += parsed
            nextUrl = page.nextUrl
        }
        return releases
    }

    private fun parseRelease(page: ReleasePage): UpdateInfo =
        parseUpdateInfo(page.body) ?: throw GitHubResponseException("GitHub returned malformed release metadata")

    private fun Response.nextPageUrl(): String? {
        val link = header("Link") ?: return null
        val url = NEXT_LINK.find(link)?.groupValues?.get(1) ?: return null
        val next = url.toHttpUrlOrNull() ?: throw GitHubResponseException("GitHub returned an invalid pagination URL")
        val base = apiBaseUrl.toHttpUrlOrNull() ?: throw IOException("Invalid GitHub API base URL")
        val expectedReposPath = base.encodedPath.trimEnd('/') + "/releases"
        val isReposPath = next.encodedPath == expectedReposPath
        val isRepositoriesPath = REPOSITORIES_RELEASES_PATH.matches(next.encodedPath)
        if (next.scheme != base.scheme ||
            next.host != base.host ||
            next.port != base.port ||
            (!isReposPath && !isRepositoriesPath)
        ) {
            throw GitHubResponseException("GitHub returned an untrusted pagination URL")
        }
        return next.toString()
    }

    private data class ReleasePage(
        val body: String,
        val nextUrl: String?,
    )

    /**
     * Stream a release APK asset to [dest], reporting progress 0..1 via
     * [onProgress]. True on success; false (with the partial file deleted)
     * on any HTTP or I/O failure.
     */
    open suspend fun downloadApk(
        url: String,
        dest: File,
        onProgress: (Float) -> Unit,
    ): Boolean =
        suspendCancellableCoroutine { continuation ->
            val request =
                try {
                    val httpUrl =
                        url.toHttpUrlOrNull()?.takeIf(isTrustedDownloadUrl)
                            ?: run {
                                failDownload(continuation, dest)
                                return@suspendCancellableCoroutine
                            }
                    Request.Builder().url(httpUrl).build()
                } catch (_: IllegalArgumentException) {
                    failDownload(continuation, dest)
                    return@suspendCancellableCoroutine
                }
            val call =
                try {
                    client.newCall(request)
                } catch (_: Exception) {
                    failDownload(continuation, dest)
                    return@suspendCancellableCoroutine
                }
            continuation.invokeOnCancellation {
                call.cancel()
                deletePartial(dest)
            }
            val callback =
                object : Callback {
                    override fun onFailure(
                        call: Call,
                        e: IOException,
                    ) {
                        failDownload(continuation, dest)
                    }

                    override fun onResponse(
                        call: Call,
                        response: Response,
                    ) {
                        var succeeded = false
                        try {
                            response.use {
                                if (response.isSuccessful && isTrustedDownloadUrl(response.request.url)) {
                                    val body = response.body
                                    val total = body.contentLength()
                                    dest.outputStream().use { out ->
                                        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                                        var read = 0L
                                        body.byteStream().use { input ->
                                            while (true) {
                                                val n = input.read(buffer)
                                                if (n == -1) break
                                                out.write(buffer, 0, n)
                                                read += n
                                                if (total > 0) {
                                                    onProgress((read.toFloat() / total.toFloat()).coerceIn(0f, 1f))
                                                }
                                            }
                                        }
                                    }
                                    succeeded = true
                                }
                            }
                        } catch (_: Exception) {
                            // Includes response/body close failures; never report success before close.
                        }
                        if (succeeded) {
                            if (continuation.isActive) continuation.resume(true) { _, _, _ -> }
                        } else {
                            failDownload(continuation, dest)
                        }
                    }
                }
            try {
                call.enqueue(callback)
            } catch (_: Exception) {
                failDownload(continuation, dest)
            }
        }

    private fun failDownload(
        continuation: kotlinx.coroutines.CancellableContinuation<Boolean>,
        dest: File,
    ) {
        deletePartial(dest)
        if (continuation.isActive) continuation.resume(false) { _, _, _ -> }
    }

    private fun deletePartial(dest: File) {
        runCatching { dest.delete() }
    }

    companion object {
        /** The app's checker: release metadata through the conditional-request cache. */
        fun withReleaseCache(): AppUpdateChecker =
            AppUpdateChecker(client = OkHttpProvider.external, apiClient = OkHttpProvider.githubApi)

        private const val DEFAULT_BUFFER_SIZE = 8192
        private const val HTTP_NOT_FOUND = 404

        private const val RELEASE_LIST_PAGE_SIZE = 100
        private val NEXT_LINK = Regex("<([^>]+)>;\\s*rel=\"next\"")
        private val REPOSITORIES_RELEASES_PATH = Regex("^/repositories/[0-9]+/releases$")
    }
}

/** Parse a GitHub `releases/latest` JSON body into [UpdateInfo], or null. */
fun parseUpdateInfo(json: String): UpdateInfo? =
    runCatching {
        OkHttpProvider.json.decodeFromString<UpdateInfo>(json)
    }.getOrNull()

/** Parse a GitHub `releases` list JSON body into [UpdateInfo]s, or null. */
fun parseReleaseList(json: String): List<UpdateInfo>? =
    runCatching {
        OkHttpProvider.json.decodeFromString<List<UpdateInfo>>(json)
    }.getOrNull()
