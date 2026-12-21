package io.wutz.apollo.applock

import android.app.KeyguardManager
import android.hardware.biometrics.BiometricManager
import androidx.activity.ComponentActivity
import androidx.activity.result.ActivityResultLauncher
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import io.wutz.apollo.data.config.ServerStore
import io.wutz.apollo.data.config.ServerStoreState
import io.wutz.apollo.data.local.AuthManager
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class AppLockPromptTest {
    private lateinit var activity: ComponentActivity
    private lateinit var keyguard: KeyguardManager
    private lateinit var store: ServerStore

    @Before
    fun setUp() {
        AppLock.resetForTest()
        store = mockk(relaxed = true)
        every { store.getLatestState() } returns ServerStoreState(appLockEnabled = true, appLockTimeoutSeconds = 60)
        mockkObject(AuthManager)
        every { AuthManager.serverStore } returns store

        activity = mockk(relaxed = true)
        every {
            activity.registerForActivityResult<android.content.Intent, androidx.activity.result.ActivityResult>(
                any(),
                any(),
            )
        } returns
            mockk<ActivityResultLauncher<android.content.Intent>>(relaxed = true)
        keyguard = mockk(relaxed = true)
        every { activity.getSystemService(KeyguardManager::class.java) } returns keyguard
    }

    @After
    fun tearDown() {
        AppLock.resetForTest()
        unmockkObject(AuthManager)
    }

    @Test
    fun authenticate_unlocksWhenDeviceHasNoSecureLockScreen() {
        AppLock.initializeFromSettings()
        assertTrue(AppLock.locked.value)
        every { keyguard.isDeviceSecure } returns false

        val prompt = AppLockPrompt(activity)
        prompt.authenticate()

        assertFalse(AppLock.locked.value)
    }

    @Test
    fun allowedAuthenticatorsForApi30_requiresStrongBiometricOrDeviceCredential() {
        val authenticators = AppLockPrompt.allowedAuthenticatorsForApi30()
        val expected =
            BiometricManager.Authenticators.BIOMETRIC_STRONG or
                BiometricManager.Authenticators.DEVICE_CREDENTIAL
        assertEquals(expected, authenticators)
        assertEquals(
            BiometricManager.Authenticators.BIOMETRIC_STRONG,
            authenticators and BiometricManager.Authenticators.BIOMETRIC_STRONG,
        )
        assertTrue(
            authenticators !=
                (BiometricManager.Authenticators.BIOMETRIC_WEAK or BiometricManager.Authenticators.DEVICE_CREDENTIAL),
        )
    }
}
