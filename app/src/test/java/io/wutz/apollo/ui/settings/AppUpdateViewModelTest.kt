package io.wutz.apollo.ui.settings

import android.app.Application
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import androidx.core.content.FileProvider
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.mockkStatic
import io.mockk.slot
import io.mockk.unmockkAll
import io.mockk.verify
import io.wutz.apollo.BuildConfig
import io.wutz.apollo.R
import io.wutz.apollo.data.local.AuthManager
import io.wutz.apollo.data.update.AppUpdateCache
import io.wutz.apollo.data.update.AppUpdateChecker
import io.wutz.apollo.data.update.AppUpdateState
import io.wutz.apollo.data.update.UpdateInfo
import io.wutz.apollo.data.update.UpdateNoticeManager
import io.wutz.apollo.ui.common.UiText
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.IOException

/**
 * AppUpdateViewModel state machine (issue #867): silent first-launch check,
 * check/update flows, the unknown-sources gate, and the installer launch.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AppUpdateViewModelTest {
    private val testDispatcher = StandardTestDispatcher()
    private lateinit var app: Application
    private lateinit var packageManager: PackageManager
    private lateinit var checker: AppUpdateChecker
    private var rcUpdatesEnabled = false

    private val currentVersion = "1.21.0"
    private var apkVerifierResult = true

    private fun updateInfo(
        tag: String = "v1.22.0",
        apkName: String = "hermes-mobile-v1.22.0.apk",
    ): UpdateInfo =
        UpdateInfo(
            tagName = tag,
            assets =
                listOf(
                    UpdateInfo.Asset(
                        name = apkName,
                        size = 12345678L,
                        browserDownloadUrl = "https://example.com/$apkName",
                    ),
                ),
        )

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        UpdateNoticeManager.resetForTests()
        UpdateNoticeManager.enabled = true
        AppUpdateCache.reset()
        mockkObject(AuthManager)
        every { AuthManager.getUpdateCheckDoneForVersion() } returns null
        every { AuthManager.setUpdateCheckDoneForVersion(any()) } returns Unit
        every { AuthManager.setLastKnownLatestTag(any()) } returns Unit
        every { AuthManager.getLastUpdateCheckTimestamp() } returns 0L
        every { AuthManager.setLastUpdateCheckTimestamp(any()) } returns Unit
        every { AuthManager.getDismissedUpdateTag() } returns null
        every { AuthManager.setDismissedUpdateTag(any()) } returns Unit
        rcUpdatesEnabled = false
        every { AuthManager.isCheckingReleaseCandidateUpdates() } answers { rcUpdatesEnabled }
        every { AuthManager.setCheckReleaseCandidateUpdates(any()) } answers {
            rcUpdatesEnabled = firstArg()
            Unit
        }

        app = mockk(relaxed = true)
        every { app.cacheDir } returns File(System.getProperty("java.io.tmpdir"))
        every { app.packageName } returns "io.wutz.apollo"
        apkVerifierResult = true
        packageManager = mockk(relaxed = true)
        every { app.packageManager } returns packageManager
        every { packageManager.canRequestPackageInstalls() } returns true

        checker = mockk()
        coEvery { checker.fetchLatestRelease() } returns updateInfo()
        val downloadDestination = slot<File>()
        coEvery { checker.downloadApk(any(), capture(downloadDestination), any()) } coAnswers {
            downloadDestination.captured.writeBytes(byteArrayOf(1))
            true
        }
    }

    @After
    fun tearDown() {
        UpdateNoticeManager.resetForTests()
        UpdateNoticeManager.enabled = false
        UpdateNoticeManager.selfUpdateAvailable = BuildConfig.SELF_UPDATE_ENABLED
        unmockkAll()
        Dispatchers.resetMain()
    }

    private fun createViewModel(): AppUpdateViewModel =
        AppUpdateViewModel(
            application = app,
            checker = checker,
            currentVersion = currentVersion,
            ioDispatcher = testDispatcher,
            apkVerifier = { apkVerifierResult },
        )

    // ── Silent first-launch check ───────────────────────────────────────

    @Test
    fun init_runsSilentCheckWhenNeverChecked() =
        runTest {
            val vm = createViewModel()
            advanceUntilIdle()

            coVerify(exactly = 1) { checker.fetchLatestRelease() }
            assertEquals(
                AppUpdateState.UpdateAvailable("v1.22.0", "https://example.com/hermes-mobile-v1.22.0.apk", 12345678L),
                vm.state.value,
            )
            coVerify(exactly = 1) { AuthManager.setUpdateCheckDoneForVersion(currentVersion) }
        }

    @Test
    fun init_adoptsCachedResultWhenPresent() =
        runTest {
            AppUpdateCache.update(
                AppUpdateState.UpdateAvailable("v1.22.0", "https://example.com/apk", 123L),
            )

            val vm = createViewModel()
            advanceUntilIdle()

            coVerify(exactly = 0) { checker.fetchLatestRelease() }
            assertEquals(
                AppUpdateState.UpdateAvailable("v1.22.0", "https://example.com/apk", 123L),
                vm.state.value,
            )
        }

    @Test
    fun init_rechecksOnVersionBump() =
        runTest {
            every { AuthManager.getUpdateCheckDoneForVersion() } returns "1.20.0"

            val vm = createViewModel()
            advanceUntilIdle()

            coVerify(exactly = 1) { checker.fetchLatestRelease() }
        }

    @Test
    fun init_adoptsLaunchCheckResultWithoutNetwork() =
        runTest {
            // Issue #890: the launch check already ran for this version and
            // found an update — the About tab must adopt it, not ping GitHub.
            every { AuthManager.getUpdateCheckDoneForVersion() } returns currentVersion
            AppUpdateCache.update(
                AppUpdateState.UpdateAvailable(
                    latestTag = "v1.22.0",
                    apkUrl = "https://example.com/hermes-mobile-v1.22.0.apk",
                    sizeBytes = 12345678L,
                ),
            )

            val vm = createViewModel()
            advanceUntilIdle()

            coVerify(exactly = 0) { checker.fetchLatestRelease() }
            assertEquals(
                AppUpdateState.UpdateAvailable("v1.22.0", "https://example.com/hermes-mobile-v1.22.0.apk", 12345678L),
                vm.state.value,
            )
        }

    // ── Manual check ────────────────────────────────────────────────────

    @Test
    fun checkForUpdate_stableReleasePromptsInstalledRc() =
        runTest {
            coEvery { checker.fetchLatestRelease() } returns updateInfo(tag = "v1.25")
            val vm =
                AppUpdateViewModel(
                    application = app,
                    checker = checker,
                    currentVersion = "1.25.rc.1",
                    ioDispatcher = testDispatcher,
                    apkVerifier = { apkVerifierResult },
                )
            advanceUntilIdle()

            vm.checkForUpdate()
            advanceUntilIdle()

            assertTrue(vm.state.value is AppUpdateState.UpdateAvailable)
            assertEquals("v1.25", (vm.state.value as AppUpdateState.UpdateAvailable).latestTag)
            assertEquals(vm.state.value, AppUpdateCache.state.value)
        }

    @Test
    fun checkForUpdate_upToDateWhenSameVersion() =
        runTest {
            coEvery { checker.fetchLatestRelease() } returns updateInfo(tag = "v1.21.0")

            val vm = createViewModel()
            advanceUntilIdle()
            assertEquals(AppUpdateState.UpToDate("v1.21.0"), vm.state.value)
        }

    @Test
    fun checkForUpdate_networkFailure_surfacesError() =
        runTest {
            coEvery { checker.fetchLatestRelease() } throws IOException("boom")

            val vm = createViewModel()
            advanceUntilIdle()

            val state = vm.state.value
            assertTrue(state is AppUpdateState.Error)
            assertEquals(UiText.res(R.string.update_msg_network_error), (state as AppUpdateState.Error).message)
        }

    @Test
    fun checkForUpdate_noReleaseYet_surfacesError() =
        runTest {
            coEvery { checker.fetchLatestRelease() } returns null

            val vm = createViewModel()
            advanceUntilIdle()

            val state = vm.state.value
            assertTrue(state is AppUpdateState.Error)
            assertEquals(UiText.res(R.string.update_msg_no_release), (state as AppUpdateState.Error).message)
        }

    @Test
    fun checkForUpdate_releaseWithoutApk_surfacesError() =
        runTest {
            coEvery { checker.fetchLatestRelease() } returns UpdateInfo(tagName = "v1.22.0")

            val vm = createViewModel()
            advanceUntilIdle()

            val state = vm.state.value
            assertTrue(state is AppUpdateState.Error)
            assertEquals(UiText.res(R.string.update_msg_no_apk), (state as AppUpdateState.Error).message)
        }

    @Test
    fun checkForUpdate_marksDoneOnlyAfterSuccessfulDiscovery() =
        runTest {
            coEvery { checker.fetchLatestRelease() } throws IOException("boom")

            val vm = createViewModel()
            advanceUntilIdle()

            coVerify(exactly = 0) { AuthManager.setUpdateCheckDoneForVersion(currentVersion) }
        }

    // ── Update flow ─────────────────────────────────────────────────────

    @Test
    fun startUpdate_downloadsAndLaunchesInstaller() =
        runTest {
            val uri = mockk<Uri>()
            mockkStatic(FileProvider::class)
            every { FileProvider.getUriForFile(any(), any(), any()) } returns uri

            // android.content.Intent can't be constructed in a plain JVM test,
            // so the intent factory is injected; assert the VM launches
            // exactly the intent the factory built for the APK URI.
            val intentMock = mockk<Intent>()
            val capturedIntents = mutableListOf<Intent>()
            every { app.startActivity(capture(capturedIntents)) } returns Unit

            val vm =
                AppUpdateViewModel(
                    application = app,
                    checker = checker,
                    currentVersion = currentVersion,
                    ioDispatcher = testDispatcher,
                    installIntentFactory = { intentMock },
                    apkVerifier = { apkVerifierResult },
                )
            advanceUntilIdle()
            assertTrue(vm.state.value is AppUpdateState.UpdateAvailable)

            vm.startUpdate()
            advanceUntilIdle()

            coVerify(exactly = 1) {
                checker.downloadApk("https://example.com/hermes-mobile-v1.22.0.apk", any(), any())
            }
            assertEquals(AppUpdateState.Installing("v1.22.0"), vm.state.value)
            assertTrue("installer must be launched", capturedIntents.isNotEmpty())
            assertTrue("launched intent must be the factory's", capturedIntents[0] === intentMock)
            verify { FileProvider.getUriForFile(any(), "io.wutz.apollo.fileprovider", any()) }
        }

    @Test
    fun startUpdate_withoutUnknownSourcesPermission_opensGate() =
        runTest {
            every { packageManager.canRequestPackageInstalls() } returns false

            val vm = createViewModel()
            advanceUntilIdle()

            vm.startUpdate()
            advanceUntilIdle()

            assertEquals(AppUpdateState.NeedsUnknownSourcesPermission, vm.state.value)
            coVerify(exactly = 0) { checker.downloadApk(any(), any(), any()) }
        }

    @Test
    fun startUpdate_downloadFailure_surfacesErrorAndRetries() =
        runTest {
            coEvery { checker.downloadApk(any(), any(), any()) } returns false

            val vm = createViewModel()
            advanceUntilIdle()

            vm.startUpdate()
            advanceUntilIdle()

            val state = vm.state.value
            assertTrue(state is AppUpdateState.Error)
            assertEquals(UiText.res(R.string.update_msg_download_failed), (state as AppUpdateState.Error).message)
            // Retry path: tapping the row re-runs the check, which recovers.
            vm.checkForUpdate()
            advanceUntilIdle()
            assertTrue(vm.state.value is AppUpdateState.UpdateAvailable)
        }

    @Test
    fun cancelDownload_cancelsJobAndRestoresAvailableState() =
        runTest {
            val vm = createViewModel()
            advanceUntilIdle()

            // In-flight download
            coEvery { checker.downloadApk(any(), any(), any()) } coAnswers {
                kotlinx.coroutines.delay(10000)
                true
            }

            vm.startUpdate()
            testDispatcher.scheduler.advanceTimeBy(100)

            assertTrue(vm.state.value is AppUpdateState.Downloading)

            vm.cancelDownload()
            advanceUntilIdle()

            assertTrue(vm.state.value is AppUpdateState.UpdateAvailable)
        }

    @Test
    fun dismissCurrentUpdate_persistsDismissedTagAndHidesDialog() =
        runTest {
            val vm = createViewModel()
            advanceUntilIdle()

            AppUpdateCache.showDialog()
            assertTrue(AppUpdateCache.isDialogVisible)

            vm.dismissCurrentUpdate()
            advanceUntilIdle()

            verify(exactly = 1) { AuthManager.setDismissedUpdateTag("v1.22.0") }
            assertFalse(AppUpdateCache.isDismissed("v1.22.0"))
            assertFalse(AppUpdateCache.isDialogVisible)
        }

    // ── Release candidate channel (opt-in) ──────────────────────────────

    @Test
    fun init_checkUsesStableChannelByDefault() =
        runTest {
            val vm = createViewModel()
            advanceUntilIdle()

            coVerify(exactly = 1) { checker.fetchLatestRelease(false) }
            coVerify(exactly = 0) { checker.fetchLatestRelease(true) }
            assertFalse(vm.checkReleaseCandidateUpdates.value)
        }

    @Test
    fun init_doesNotAdoptCachedRcOfferOnStableChannel() =
        runTest {
            AppUpdateCache.update(
                AppUpdateState.UpdateAvailable("v1.25.0-rc.3", "https://example.com/rc.apk", 1L),
            )

            val vm = createViewModel()
            advanceUntilIdle()

            coVerify(exactly = 1) { checker.fetchLatestRelease(false) }
            assertEquals(
                AppUpdateState.UpdateAvailable(
                    "v1.22.0",
                    "https://example.com/hermes-mobile-v1.22.0.apk",
                    12345678L,
                ),
                vm.state.value,
            )
        }

    @Test
    fun init_adoptsCachedRcOfferWhenOptedIn() =
        runTest {
            rcUpdatesEnabled = true
            AppUpdateCache.update(
                AppUpdateState.UpdateAvailable("v1.25.0-rc.3", "https://example.com/rc.apk", 1L),
            )

            val vm = createViewModel()
            advanceUntilIdle()

            coVerify(exactly = 0) { checker.fetchLatestRelease(any()) }
            assertEquals(
                AppUpdateState.UpdateAvailable("v1.25.0-rc.3", "https://example.com/rc.apk", 1L),
                vm.state.value,
            )
            assertTrue(vm.checkReleaseCandidateUpdates.value)
        }

    @Test
    fun setCheckReleaseCandidateUpdates_persistsAndRechecksOnRcChannel() =
        runTest {
            val vm = createViewModel()
            advanceUntilIdle()
            coEvery { checker.fetchLatestRelease(true) } returns updateInfo(tag = "v1.25.0-rc.3")

            vm.setCheckReleaseCandidateUpdates(true)
            advanceUntilIdle()

            assertTrue(vm.checkReleaseCandidateUpdates.value)
            verify(exactly = 1) { UpdateNoticeManager.channelChanged(true) }
            verify(exactly = 1) { AuthManager.setCheckReleaseCandidateUpdates(true) }
            coVerify(exactly = 1) { checker.fetchLatestRelease(true) }
            assertEquals("v1.25.0-rc.3", (vm.state.value as AppUpdateState.UpdateAvailable).latestTag)
            assertEquals(vm.state.value, AppUpdateCache.state.value)
        }

    @Test
    fun setCheckReleaseCandidateUpdates_sameValueDoesNotRecheckOrPersist() =
        runTest {
            val vm = createViewModel()
            advanceUntilIdle()

            vm.setCheckReleaseCandidateUpdates(false)
            advanceUntilIdle()

            verify(exactly = 0) { AuthManager.setCheckReleaseCandidateUpdates(any()) }
            verify(exactly = 0) { UpdateNoticeManager.channelChanged(any()) }
            coVerify(exactly = 1) { checker.fetchLatestRelease(false) }
        }

    @Test
    fun setCheckReleaseCandidateUpdates_offDropsStaleRcBeforeCheckingStable() =
        runTest {
            rcUpdatesEnabled = true
            coEvery { checker.fetchLatestRelease(true) } returns updateInfo(tag = "v1.25.0-rc.3")

            val vm = createViewModel()
            advanceUntilIdle()
            assertEquals("v1.25.0-rc.3", (vm.state.value as AppUpdateState.UpdateAvailable).latestTag)

            // Back on the stable channel the installed version is current.
            coEvery { checker.fetchLatestRelease(false) } returns updateInfo(tag = "1.21.0")
            vm.setCheckReleaseCandidateUpdates(false)
            advanceUntilIdle()

            assertFalse(vm.checkReleaseCandidateUpdates.value)
            assertEquals(AppUpdateState.UpToDate("1.21.0"), vm.state.value)
            assertEquals(AppUpdateState.UpToDate("1.21.0"), AppUpdateCache.state.value)
            // The RC offer must be gone everywhere, so startUpdate() is a no-op.
            vm.startUpdate()
            advanceUntilIdle()
            coVerify(exactly = 0) { checker.downloadApk(any(), any(), any()) }
        }

    @Test
    fun checkForUpdate_afterOptInUsesRcChannel() =
        runTest {
            val vm = createViewModel()
            advanceUntilIdle()
            coEvery { checker.fetchLatestRelease(true) } returns updateInfo(tag = "v1.25.0-rc.3")

            vm.setCheckReleaseCandidateUpdates(true)
            advanceUntilIdle()
            vm.checkForUpdate()
            advanceUntilIdle()

            coVerify(exactly = 2) { checker.fetchLatestRelease(true) }
        }

    // ── Channel-switch races ────────────────────────────────────────────
    //
    // The real fetch bottoms out in a blocking OkHttp `execute()`, which cannot
    // be interrupted by coroutine cancellation. `withContext(NonCancellable)`
    // models that faithfully: the job is cancelled, the call still finishes, and
    // its result must not be published.

    @Test
    fun lateRcResultAfterOptOut_neverPublishesRcOrInstalls() =
        runTest {
            rcUpdatesEnabled = true
            val rcGate = CompletableDeferred<Unit>()
            coEvery { checker.fetchLatestRelease(true) } coAnswers {
                withContext(NonCancellable) { rcGate.await() }
                updateInfo(tag = "v1.25.0-rc.3")
            }
            coEvery { checker.fetchLatestRelease(false) } returns updateInfo(tag = "1.21.0")

            val vm = createViewModel()
            advanceUntilIdle()
            assertTrue("RC check must start in flight", vm.state.value is AppUpdateState.Checking)

            // User opts out while the RC check is still mid-request.
            vm.setCheckReleaseCandidateUpdates(false)
            // Let the un-interruptible RC request finish AFTER the channel switch.
            rcGate.complete(Unit)
            advanceUntilIdle()

            assertFalse(vm.checkReleaseCandidateUpdates.value)
            assertEquals(AppUpdateState.UpToDate("1.21.0"), vm.state.value)
            assertEquals(AppUpdateState.UpToDate("1.21.0"), AppUpdateCache.state.value)
            verify(exactly = 1) { AuthManager.setLastKnownLatestTag("1.21.0") }
            verify(exactly = 0) { AuthManager.setLastKnownLatestTag("v1.25.0-rc.3") }

            // And the stale RC offer must not be installable.
            vm.startUpdate()
            advanceUntilIdle()
            coVerify(exactly = 0) { checker.downloadApk(any(), any(), any()) }
        }

    @Test
    fun cancelledCheck_neverSurfacesAnErrorState() =
        runTest {
            val gate = CompletableDeferred<Unit>()
            coEvery { checker.fetchLatestRelease(false) } coAnswers {
                gate.await()
                updateInfo()
            }
            coEvery { checker.fetchLatestRelease(true) } returns updateInfo()

            val vm = createViewModel()
            val seen = mutableListOf<AppUpdateState>()
            backgroundScope.launch { vm.state.collect { seen += it } }
            advanceUntilIdle()
            assertTrue(vm.state.value is AppUpdateState.Checking)

            // Switching channels cancels the in-flight stable check.
            vm.setCheckReleaseCandidateUpdates(true)
            advanceUntilIdle()

            // A cancelled check must never be reported as a failed one — not even
            // momentarily, because the next legitimate result would mask it.
            assertTrue(
                "cancellation must not emit an error state: $seen",
                seen.none { it is AppUpdateState.Error },
            )
            assertEquals(
                AppUpdateState.UpdateAvailable(
                    "v1.22.0",
                    "https://example.com/hermes-mobile-v1.22.0.apk",
                    12345678L,
                ),
                vm.state.value,
            )
            coVerify(exactly = 1) { checker.fetchLatestRelease(true) }
        }

    @Test
    fun startUpdate_refusesCachedRcOfferOnStableChannel() =
        runTest {
            coEvery { checker.fetchLatestRelease(false) } returns updateInfo(tag = "1.21.0")
            val vm = createViewModel()
            advanceUntilIdle()
            assertEquals(AppUpdateState.UpToDate("1.21.0"), vm.state.value)

            // A late RC result lands in the shared cache behind this ViewModel's
            // back while the user is on the stable channel.
            AppUpdateCache.update(
                AppUpdateState.UpdateAvailable("v1.25.0-rc.3", "https://example.com/rc.apk", 1L),
            )

            vm.startUpdate()
            advanceUntilIdle()

            coVerify(exactly = 0) { checker.downloadApk(any(), any(), any()) }
            // Refusal clears the stale offer and re-checks instead of dead-ending.
            assertEquals(AppUpdateState.UpToDate("1.21.0"), vm.state.value)
            assertEquals(AppUpdateState.UpToDate("1.21.0"), AppUpdateCache.state.value)
        }

    @Test
    fun resumeInstallAfterPermission_refusesStaleRcOffer() =
        runTest {
            coEvery { checker.fetchLatestRelease(false) } returns updateInfo(tag = "1.21.0")
            val vm = createViewModel()
            advanceUntilIdle()

            AppUpdateCache.update(
                AppUpdateState.UpdateAvailable("v1.25.0-rc.3", "https://example.com/rc.apk", 1L),
            )

            vm.resumeInstallAfterPermission()
            advanceUntilIdle()

            coVerify(exactly = 0) { checker.downloadApk(any(), any(), any()) }
            verify(exactly = 0) { app.startActivity(any()) }
        }

    @Test
    fun startUpdate_verificationFailureDeletesApkAndDoesNotLaunchInstaller() =
        runTest {
            apkVerifierResult = false
            val vm = createViewModel()
            advanceUntilIdle()

            vm.startUpdate()
            advanceUntilIdle()

            val state = vm.state.value
            assertTrue(state is AppUpdateState.Error)
            assertEquals(UiText.res(R.string.update_msg_verification_failed), (state as AppUpdateState.Error).message)
            verify(exactly = 0) { app.startActivity(any()) }
            val expectedApk =
                File(File(app.cacheDir, AppUpdateViewModel.UPDATES_CACHE_DIR), "hermes-update-v1.22.0.apk")
            assertFalse(expectedApk.exists())
        }

    @Test
    fun startUpdate_debugBuildExplainsInsteadOfDownloading() =
        runTest {
            every { app.packageName } returns "io.wutz.apollo.dev"
            val vm = createViewModel()
            advanceUntilIdle()
            assertTrue(vm.state.value is AppUpdateState.UpdateAvailable)

            vm.startUpdate()
            advanceUntilIdle()

            assertEquals(AppUpdateState.Error(UiText.res(R.string.update_msg_debug_build)), vm.state.value)
            coVerify(exactly = 0) { checker.downloadApk(any(), any(), any()) }
            verify(exactly = 0) { app.startActivity(any()) }
        }

    @Test
    fun resumeInstallAfterPermission_verifiesDownloadedApkOnIoDispatcher() =
        runTest {
            mockkStatic(FileProvider::class)
            every { FileProvider.getUriForFile(any(), any(), any()) } returns mockk<Uri>()
            every { app.startActivity(any()) } returns Unit
            var verifierCalls = 0
            val vm =
                AppUpdateViewModel(
                    application = app,
                    checker = checker,
                    currentVersion = currentVersion,
                    ioDispatcher = testDispatcher,
                    installIntentFactory = { mockk() },
                    apkVerifier = {
                        verifierCalls++
                        true
                    },
                )
            advanceUntilIdle()
            val apk =
                File(File(app.cacheDir, AppUpdateViewModel.UPDATES_CACHE_DIR), "hermes-update-v1.22.0.apk")
            apk.parentFile!!.mkdirs()
            apk.writeBytes(byteArrayOf(1, 2, 3))
            try {
                vm.resumeInstallAfterPermission()
                // Nothing ran on the caller (main) thread: the check waits for the IO dispatcher.
                assertEquals(0, verifierCalls)

                advanceUntilIdle()

                assertEquals(1, verifierCalls)
                assertEquals(AppUpdateState.Installing("v1.22.0"), vm.state.value)
                verify(exactly = 1) { app.startActivity(any()) }
                coVerify(exactly = 0) { checker.downloadApk(any(), any(), any()) }
            } finally {
                apk.delete()
            }
        }

    // ── Play build without the self-updater (issue #7) ──────────────────

    @Test
    fun selfUpdateUnavailable_neitherChecksNorDownloads() =
        runTest {
            UpdateNoticeManager.selfUpdateAvailable = false

            val vm = createViewModel()
            advanceUntilIdle()
            vm.checkForUpdate()
            advanceUntilIdle()
            // Even a stale offer in the shared cache must not start a download.
            AppUpdateCache.update(AppUpdateState.UpdateAvailable("v1.22.0", "https://example.com/apk", 1L))
            advanceUntilIdle()
            vm.startUpdate()
            advanceUntilIdle()

            coVerify(exactly = 0) { checker.fetchLatestRelease(any()) }
            coVerify(exactly = 0) { checker.downloadApk(any(), any(), any()) }
            verify(exactly = 0) { app.startActivity(any()) }
        }
}
