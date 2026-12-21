package io.wutz.apollo.applock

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

class AppLockTest {
    private var nowMs = 1_000L
    private lateinit var store: ServerStore
    private var storedState = ServerStoreState()

    @Before
    fun setUp() {
        nowMs = 1_000L
        storedState = ServerStoreState()
        AppLock.resetForTest { nowMs }
        store = mockk(relaxed = true)
        every { store.getLatestState() } answers { storedState }
        every { store.update(any()) } answers {
            val transform = firstArg<(ServerStoreState) -> ServerStoreState>()
            storedState = transform(storedState)
            storedState
        }
        mockkObject(AuthManager)
        every { AuthManager.serverStore } returns store
    }

    @After
    fun tearDown() {
        AppLock.resetForTest()
        unmockkObject(AuthManager)
    }

    @Test
    fun initializeFromSettings_loadsEnabledAndLocks() {
        storedState = ServerStoreState(appLockEnabled = true, appLockTimeoutSeconds = 30)

        assertTrue(AppLock.isEnabled())
        assertTrue(AppLock.isEnforced())

        AppLock.initializeFromSettings()

        assertEquals(AppLockSettings(enabled = true, timeoutSeconds = 30), AppLock.settings.value)
        assertTrue(AppLock.locked.value)
        assertTrue(AppLock.isEnforced())
    }

    @Test
    fun lifecycle_unlockBackgroundForegroundAndAutoPrompt() {
        storedState = ServerStoreState(appLockEnabled = true, appLockTimeoutSeconds = 60)
        AppLock.initializeFromSettings()

        assertTrue(AppLock.consumeAutoPrompt())
        assertFalse(AppLock.consumeAutoPrompt())

        AppLock.onUnlocked()
        assertFalse(AppLock.locked.value)
        // Still enforced for background/notification surfaces when enabled in settings.
        assertTrue(AppLock.isEnforced())

        AppLock.onBackground()
        nowMs += 30_000L
        AppLock.onForeground()
        assertFalse(AppLock.locked.value)

        AppLock.onBackground()
        nowMs += 60_000L
        AppLock.onForeground()
        assertTrue(AppLock.locked.value)
        assertTrue(AppLock.consumeAutoPrompt())
    }

    @Test
    fun setEnabled_persistsAndDisablesEnforcement() {
        AppLock.initializeFromSettings()
        assertFalse(AppLock.isEnabled())
        assertFalse(AppLock.isEnforced())

        AppLock.setEnabled(true)
        assertTrue(storedState.appLockEnabled)
        assertTrue(AppLock.isEnforced())

        AppLock.setEnabled(false)
        assertFalse(storedState.appLockEnabled)
        assertFalse(AppLock.isEnforced())
        assertFalse(AppLock.locked.value)
    }
}
