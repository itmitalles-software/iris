package io.wutz.apollo

import android.content.Context
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkAll
import io.mockk.verify
import io.wutz.apollo.applock.AppLock
import io.wutz.apollo.notification.NotificationHelper
import org.junit.After
import org.junit.Test

class MainActivityLifecycleTest {
    @After
    fun tearDown() {
        unmockkAll()
        ExternalActivityLifecycleGuard.resetForTest()
    }

    @Test
    fun `pause prepares notifications without declaring the app backgrounded`() {
        mockkObject(NotificationHelper)
        every { NotificationHelper.start(any()) } returns Unit
        every { NotificationHelper.setAppForeground(any(), any()) } returns Unit
        val context = mockk<Context>(relaxed = true)

        MainActivity.handleHostPause(context)

        verify(exactly = 1) { NotificationHelper.start(context) }
        verify(exactly = 0) { NotificationHelper.setAppForeground(context, false) }
    }

    @Test
    fun `configuration stop keeps the shared connection foregrounded`() {
        mockkObject(NotificationHelper)
        mockkObject(AppLock)
        every { NotificationHelper.setAppForeground(any(), any()) } returns Unit
        every { AppLock.onBackground() } returns Unit
        val context = mockk<Context>(relaxed = true)

        MainActivity.handleHostStop(context, isChangingConfigurations = true)

        verify(exactly = 0) { NotificationHelper.setAppForeground(context, false) }
        verify(exactly = 0) { AppLock.onBackground() }
    }

    @Test
    fun `real background stop still enables idle socket cleanup`() {
        mockkObject(NotificationHelper)
        mockkObject(AppLock)
        every { NotificationHelper.setAppForeground(any(), any()) } returns Unit
        every { AppLock.onBackground() } returns Unit
        val context = mockk<Context>(relaxed = true)

        MainActivity.handleHostStop(context, isChangingConfigurations = false)

        verify(exactly = 1) { NotificationHelper.setAppForeground(context, false) }
        verify(exactly = 1) { AppLock.onBackground() }
    }
}
