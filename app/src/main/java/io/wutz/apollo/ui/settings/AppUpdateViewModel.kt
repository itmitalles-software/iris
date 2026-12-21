package io.wutz.apollo.ui.settings

import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.core.content.FileProvider
import androidx.core.content.pm.PackageInfoCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.wutz.apollo.BuildConfig
import io.wutz.apollo.R
import io.wutz.apollo.data.local.AuthManager
import io.wutz.apollo.data.update.AppUpdateCache
import io.wutz.apollo.data.update.AppUpdateChecker
import io.wutz.apollo.data.update.AppUpdateState
import io.wutz.apollo.data.update.UpdateNoticeManager
import io.wutz.apollo.data.update.isReleaseCandidateVersion
import io.wutz.apollo.data.update.releaseTag
import io.wutz.apollo.ui.common.UiText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import java.io.File
import java.security.MessageDigest
import java.util.UUID

/**
 * Drives the in-app self-update flow (issue #867): check the GitHub
 * releases API, download the release APK, and hand it to the system package
 * installer. The installer launch uses the application context
 * (FLAG_ACTIVITY_NEW_TASK), so no Activity is required.
 *
 * The ViewModel adopts the process-shared launch/foreground check result, while
 * manual checks, downloads, and system-installer handoff stay screen-owned.
 */
class AppUpdateViewModel(
    application: Application,
    private val checker: AppUpdateChecker = AppUpdateChecker.withReleaseCache(),
    private val currentVersion: String = BuildConfig.VERSION_NAME,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val installIntentFactory: (Uri) -> Intent = ::buildInstallIntent,
    private val apkVerifier: (File) -> Boolean = { verifyDownloadedApk(application, it) },
) : AndroidViewModel(application) {
    private val _state = MutableStateFlow<AppUpdateState>(AppUpdateState.Idle)
    val state: StateFlow<AppUpdateState> = _state.asStateFlow()

    private val _checkReleaseCandidateUpdates =
        MutableStateFlow(AuthManager.isCheckingReleaseCandidateUpdates())

    /** Whether the RC update channel is enabled (issue: RC update toggle). */
    val checkReleaseCandidateUpdates: StateFlow<Boolean> = _checkReleaseCandidateUpdates.asStateFlow()

    private var downloadJob: kotlinx.coroutines.Job? = null
    private var lastAvailable: AppUpdateState.UpdateAvailable? = null
    private var downloadGeneration = 0
    private var downloadPartialFile: File? = null
    private var installerReturnPending = false

    init {
        val cached = AppUpdateCache.state.value
        // An RC offer cached while the RC channel was on must not be adopted
        // after the user switched back to stable-only.
        val blocked =
            !_checkReleaseCandidateUpdates.value &&
                cached.releaseTag()?.let(::isReleaseCandidateVersion) == true
        if (blocked) AppUpdateCache.reset()
        viewModelScope.launch {
            AppUpdateCache.state.collect { sharedState ->
                if (_state.value !is AppUpdateState.Downloading &&
                    _state.value !is AppUpdateState.Installing &&
                    _state.value !is AppUpdateState.NeedsUnknownSourcesPermission
                ) {
                    _state.value = sharedState
                    if (sharedState is AppUpdateState.UpdateAvailable) lastAvailable = sharedState
                }
            }
        }
        if (cached is AppUpdateState.UpdateAvailable && !blocked) {
            lastAvailable = cached
            _state.value = cached
        } else if (cached is AppUpdateState.UpToDate && !blocked) {
            _state.value = cached
        } else {
            _state.value = cached
            UpdateNoticeManager.checkOnLaunch(checker, currentVersion, ioDispatcher)
        }
    }

    /** Manual check from the About row or dialog. */
    fun checkForUpdate() {
        if (_state.value is AppUpdateState.Checking) return
        runCheck()
    }

    /**
     * Opt in/out of release-candidate updates and immediately re-check on the
     * newly selected channel. Switching back to stable drops any cached RC
     * offer, and [updateAvailableForInstall] refuses an RC on the stable channel,
     * so a stale offer can never be installed.
     */
    fun setCheckReleaseCandidateUpdates(enabled: Boolean) {
        if (_checkReleaseCandidateUpdates.value == enabled) return
        UpdateNoticeManager.channelChanged(enabled)
        _checkReleaseCandidateUpdates.value = enabled
        if (!enabled) {
            if (lastAvailable?.latestTag?.let(::isReleaseCandidateVersion) == true) cancelDownload()
            lastAvailable = null
            AppUpdateCache.reset()
        }
        runCheck()
    }

    private fun runCheck() {
        UpdateNoticeManager.checkNow(checker, currentVersion, ioDispatcher)
    }

    /** A release-candidate tag may only be used while the RC channel is on. */
    private fun isAdmissibleOnCurrentChannel(tag: String?): Boolean =
        tag == null || !isReleaseCandidateVersion(tag) || _checkReleaseCandidateUpdates.value

    /**
     * The update this ViewModel may install right now, or null.
     *
     * Fails closed: a release-candidate offer is refused while the RC channel is
     * off, however it reached held state. A refusal drops the stale offer and
     * re-checks on the current channel instead of dead-ending.
     */
    private fun updateAvailableForInstall(): AppUpdateState.UpdateAvailable? {
        val available =
            (_state.value as? AppUpdateState.UpdateAvailable)
                ?: lastAvailable
                ?: (AppUpdateCache.state.value as? AppUpdateState.UpdateAvailable)
                ?: return null
        if (!isAdmissibleOnCurrentChannel(available.latestTag)) {
            lastAvailable = null
            AppUpdateCache.reset()
            checkForUpdate()
            return null
        }
        return available
    }

    /** Download the release APK and launch the system installer. */
    fun startUpdate() {
        if (!UpdateNoticeManager.selfUpdateAvailable) return
        if (_state.value is AppUpdateState.Downloading || _state.value is AppUpdateState.Installing) return
        val available = updateAvailableForInstall() ?: return
        lastAvailable = available
        if (!canInstallReleaseApk()) return
        if (!canRequestInstalls()) {
            _state.value = AppUpdateState.NeedsUnknownSourcesPermission
            return
        }
        val dest = updateApkFile(available.latestTag)
        val generation = ++downloadGeneration
        val partial = File(dest.parentFile, "${dest.name}.${UUID.randomUUID()}.$generation.part")
        downloadPartialFile = partial
        try {
            partial.delete()
            _state.value = AppUpdateState.Downloading(0f)
            downloadJob?.cancel()
            downloadJob =
                viewModelScope.launch(ioDispatcher) {
                    try {
                        val downloaded =
                            checker.downloadApk(available.apkUrl, partial) { progress ->
                                if (generation ==
                                    downloadGeneration
                                ) {
                                    _state.value = AppUpdateState.Downloading(progress)
                                }
                            }
                        if (generation != downloadGeneration) return@launch
                        if (!downloaded || !partial.exists() || partial.length() == 0L) {
                            _state.value = AppUpdateState.Error(DOWNLOAD_ERROR)
                            return@launch
                        }
                        if ((dest.exists() && !dest.delete()) || !partial.renameTo(dest)) {
                            _state.value = AppUpdateState.Error(DOWNLOAD_ERROR)
                            return@launch
                        }
                        if (!apkVerifier(dest)) {
                            dest.delete()
                            _state.value = AppUpdateState.Error(VERIFICATION_ERROR)
                            return@launch
                        }
                        _state.value = AppUpdateState.Installing(available.latestTag)
                        launchInstaller(dest)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        if (generation == downloadGeneration) _state.value = AppUpdateState.Error(DOWNLOAD_ERROR)
                    } finally {
                        if (generation == downloadGeneration) {
                            partial.delete()
                            downloadPartialFile = null
                        }
                    }
                }
        } catch (_: Exception) {
            if (generation == downloadGeneration) {
                partial.delete()
                downloadPartialFile = null
                _state.value = AppUpdateState.Error(DOWNLOAD_ERROR)
            }
        }
    }

    /** Cancel in-flight download and return to UpdateAvailable. */
    fun cancelDownload() {
        downloadGeneration++
        downloadJob?.cancel()
        downloadJob = null
        downloadPartialFile?.delete()
        downloadPartialFile = null
        val available =
            lastAvailable
                ?: (AppUpdateCache.state.value as? AppUpdateState.UpdateAvailable)
        if (available != null) {
            _state.value = available
        } else {
            _state.value = AppUpdateState.Idle
        }
    }

    /** Dismiss the current update tag so it stops nagging. */
    fun dismissCurrentUpdate() {
        val tag =
            _state.value.releaseTag()
                ?: lastAvailable?.latestTag
                ?: AppUpdateCache.state.value.releaseTag()
        if (tag != null) {
            AuthManager.setDismissedUpdateTag(tag)
        }
        AppUpdateCache.hideDialog()
    }

    /**
     * Resume install when returning from Unknown Sources permission screen. An APK that is
     * already downloaded is verified on [ioDispatcher] (it parses and hashes the whole APK).
     */
    fun resumeInstallAfterPermission() {
        if (!canRequestInstalls()) return
        if (downloadJob?.isActive == true) return
        val available = updateAvailableForInstall()
        val dest = available?.let { updateApkFile(it.latestTag) }
        if (available == null || dest == null || !dest.exists() || dest.length() == 0L) {
            startUpdate()
            return
        }
        if (!canInstallReleaseApk()) return
        val generation = ++downloadGeneration
        downloadJob =
            viewModelScope.launch(ioDispatcher) {
                val verified = apkVerifier(dest)
                if (generation != downloadGeneration) return@launch
                if (!verified) {
                    dest.delete()
                    _state.value = AppUpdateState.Error(VERIFICATION_ERROR)
                    return@launch
                }
                _state.value = AppUpdateState.Installing(available.latestTag)
                launchInstaller(dest)
            }
    }

    /**
     * Release APKs carry the release package id; a debug build (`.dev` suffix) would reject every
     * one after the download, so it says so up front instead of reporting a failed download.
     */
    private fun canInstallReleaseApk(): Boolean {
        if (getApplication<Application>().packageName == RELEASE_APPLICATION_ID) return true
        _state.value = AppUpdateState.Error(DEBUG_BUILD_ERROR)
        return false
    }

    /** Returning from the external installer is not proof that installation succeeded. */
    fun reconcileInstallerReturn() {
        if (_state.value !is AppUpdateState.Installing || !installerReturnPending) return
        installerReturnPending = false
        _state.value = lastAvailable ?: AppUpdateCache.state.value
    }

    private fun updateApkFile(tag: String): File {
        val safeTag = tag.replace(Regex("[^A-Za-z0-9._-]"), "_")
        val updatesDir = File(getApplication<Application>().cacheDir, UPDATES_CACHE_DIR).also { it.mkdirs() }
        return File(updatesDir, "hermes-update-$safeTag.apk")
    }

    private fun canRequestInstalls(): Boolean =
        try {
            getApplication<Application>().packageManager.canRequestPackageInstalls()
        } catch (e: Exception) {
            false
        }

    private fun launchInstaller(apkFile: File) {
        try {
            val context = getApplication<Application>()
            val uri =
                FileProvider.getUriForFile(
                    context,
                    "${context.packageName}.fileprovider",
                    apkFile,
                )
            context.startActivity(installIntentFactory(uri))
            installerReturnPending = true
        } catch (e: Exception) {
            installerReturnPending = false
            _state.value = AppUpdateState.Error(INSTALLER_ERROR)
        }
    }

    internal companion object {
        const val UPDATES_CACHE_DIR = "updates"
        val DOWNLOAD_ERROR = UiText.res(R.string.update_msg_download_failed)
        val INSTALLER_ERROR = UiText.res(R.string.update_msg_installer_failed)
        val VERIFICATION_ERROR = UiText.res(R.string.update_msg_verification_failed)
        val DEBUG_BUILD_ERROR = UiText.res(R.string.update_msg_debug_build)
    }
}

/** Package id of the GitHub release build; debug builds (`.dev` suffix) cannot install its APKs. */
internal const val RELEASE_APPLICATION_ID = "io.wutz.apollo"

/**
 * Verifies a downloaded update APK before handing it to the system installer:
 * matching package name, a versionCode that is not lower (release candidates of one
 * version share their versionCode; the tag comparison decides what is newer), and a
 * trusted signer ([isTrustedUpdate]). Prevents fresh-install bypass with a spoofed package ID.
 */
internal fun verifyDownloadedApk(
    context: Context,
    apkFile: File,
): Boolean =
    runCatching {
        val pm = context.packageManager
        val installed = packageInfo(pm, context.packageName, archivePath = null) ?: return false
        val archive = packageInfo(pm, context.packageName, archivePath = apkFile.path) ?: return false
        isTrustedUpdate(
            installedPackageName = context.packageName,
            installedVersionCode = PackageInfoCompat.getLongVersionCode(installed),
            installed = signingIdentityOf(installed),
            archivePackageName = archive.packageName,
            archiveVersionCode = PackageInfoCompat.getLongVersionCode(archive),
            archive = signingIdentityOf(archive),
        )
    }.getOrDefault(false)

/** Installed package info ([archivePath] null) or the archive's, with its signing certificates. */
@Suppress("DEPRECATION")
private fun packageInfo(
    pm: PackageManager,
    packageName: String,
    archivePath: String?,
): PackageInfo? {
    val flags =
        when {
            // Android 9 collects archive certificates only for GET_SIGNATURES; ask for both there.
            Build.VERSION.SDK_INT == Build.VERSION_CODES.P && archivePath != null -> {
                PackageManager.GET_SIGNING_CERTIFICATES or PackageManager.GET_SIGNATURES
            }

            Build.VERSION.SDK_INT >= Build.VERSION_CODES.P -> {
                PackageManager.GET_SIGNING_CERTIFICATES
            }

            else -> {
                PackageManager.GET_SIGNATURES
            }
        }
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        val of = PackageManager.PackageInfoFlags.of(flags.toLong())
        if (archivePath == null) pm.getPackageInfo(packageName, of) else pm.getPackageArchiveInfo(archivePath, of)
    } else {
        if (archivePath == null) pm.getPackageInfo(packageName, flags) else pm.getPackageArchiveInfo(archivePath, flags)
    }
}

/** Raw signing certificates of [info], handed to the pure [signingIdentity]. */
@Suppress("DEPRECATION")
private fun signingIdentityOf(info: PackageInfo): SigningIdentity {
    val legacySignatures = info.signatures?.map { it.toByteArray() }
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
        return signingIdentity(null, null, legacySignatures, multipleSigners = false)
    }
    val signingInfo = info.signingInfo
    val multipleSigners = signingInfo?.hasMultipleSigners() == true
    return signingIdentity(
        contentsSigners = signingInfo?.apkContentsSigners?.map { it.toByteArray() },
        history = if (multipleSigners) null else signingInfo?.signingCertificateHistory?.map { it.toByteArray() },
        legacySignatures = legacySignatures,
        multipleSigners = multipleSigners,
    )
}

/**
 * SHA-256 digests of a package's signing certificates.
 *
 * [current] is the signer set the APK is signed with now; [history] is the key-rotation lineage
 * (APK Signature Scheme v3, oldest first, current last) and is empty for multiple signers or
 * before Android 9.
 */
internal data class SigningIdentity(
    val current: Set<String>,
    val history: Set<String>,
    val multipleSigners: Boolean,
)

/**
 * Pure digest extraction. Uses the API 28+ [contentsSigners] and [history]; when they are null or
 * empty (Android 8, or an Android 9 archive read that left `signingInfo` empty) it falls back to the
 * deprecated [legacySignatures], which on a rotated package hold the original certificate.
 */
internal fun signingIdentity(
    contentsSigners: List<ByteArray>?,
    history: List<ByteArray>?,
    legacySignatures: List<ByteArray>?,
    multipleSigners: Boolean,
): SigningIdentity {
    val current = contentsSigners?.takeIf { it.isNotEmpty() } ?: legacySignatures.orEmpty()
    return SigningIdentity(
        current = current.map(::sha256Hex).toSet(),
        history = if (multipleSigners) emptySet() else history.orEmpty().map(::sha256Hex).toSet(),
        multipleSigners = multipleSigners,
    )
}

/**
 * Whether the archive may replace the installed app: same package, versionCode not lower (an equal
 * code is a release candidate or the final of the same version; Android's installer accepts it),
 * and the same signer set, or (single signer only) a rotated key whose lineage contains the
 * installed certificate. A different signer is always rejected.
 */
internal fun isTrustedUpdate(
    installedPackageName: String,
    installedVersionCode: Long,
    installed: SigningIdentity,
    archivePackageName: String?,
    archiveVersionCode: Long,
    archive: SigningIdentity,
): Boolean {
    if (archivePackageName != installedPackageName) return false
    if (archiveVersionCode < installedVersionCode) return false
    if (installed.current.isEmpty() || archive.current.isEmpty()) return false
    if (archive.current == installed.current) return true
    if (installed.multipleSigners || archive.multipleSigners) return false
    if (installed.current.size != 1) return false
    return installed.current.single() in archive.history
}

private fun sha256Hex(bytes: ByteArray): String =
    MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

/** MIME type of an installable APK (issue #867). */
internal const val APK_MIME = "application/vnd.android.package-archive"

/**
 * The system-installer intent for a downloaded APK: ACTION_VIEW with the
 * package-archive mime, a read grant for the FileProvider URI, and
 * NEW_TASK (launched from the application context).
 */
internal fun buildInstallIntent(uri: Uri): Intent =
    Intent(Intent.ACTION_VIEW).apply {
        setDataAndType(uri, APK_MIME)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
    }
