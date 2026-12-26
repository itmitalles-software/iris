package io.wutz.apollo.notification

import android.content.Context
import android.content.Intent
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkAll
import io.mockk.verify
import io.wutz.apollo.data.local.AuthManager
import org.junit.After
import org.junit.Test

class StopKeepConnectedReceiverTest {
    @After
    fun tearDown() {
        unmockkAll()
    }

    @Test
    fun `stop action disables keep-connected and notifies controller`() {
        val controller = mockk<BackgroundConnectionController>(relaxed = true)
        mockkObject(AuthManager)
        mockkObject(BackgroundConnectionController.Companion)
        every { AuthManager.setKeepConnectedInBackground(any()) } returns Unit
        every { BackgroundConnectionController.default } returns controller

        val context = mockk<Context>(relaxed = true)
        val intent = mockk<Intent>()
        every { intent.action } returns StopKeepConnectedReceiver.ACTION_STOP_KEEP_CONNECTED

        StopKeepConnectedReceiver().onReceive(context, intent)

        verify(exactly = 1) { AuthManager.setKeepConnectedInBackground(false) }
        verify(exactly = 1) { controller.onKeepConnectedDisabled() }
    }

    @Test
    fun `mismatched or null action is ignored`() {
        val controller = mockk<BackgroundConnectionController>(relaxed = true)
        mockkObject(AuthManager)
        mockkObject(BackgroundConnectionController.Companion)
        every { AuthManager.setKeepConnectedInBackground(any()) } returns Unit
        every { BackgroundConnectionController.default } returns controller

        val context = mockk<Context>(relaxed = true)
        val wrongIntent = mockk<Intent>()
        every { wrongIntent.action } returns "io.wutz.apollo.OTHER_ACTION"
        val nullIntent = mockk<Intent>()
        every { nullIntent.action } returns null

        val receiver = StopKeepConnectedReceiver()
        receiver.onReceive(context, wrongIntent)
        receiver.onReceive(context, nullIntent)

        verify(exactly = 0) { AuthManager.setKeepConnectedInBackground(any()) }
        verify(exactly = 0) { controller.onKeepConnectedDisabled() }
    }
}
