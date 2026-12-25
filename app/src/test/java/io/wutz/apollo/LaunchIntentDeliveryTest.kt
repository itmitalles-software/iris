package io.wutz.apollo

import android.content.Context
import android.content.Intent
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkAll
import io.wutz.apollo.data.local.AuthManager
import io.wutz.apollo.share.ShareInbox
import io.wutz.apollo.share.SharedContent
import io.wutz.apollo.shortcuts.ShortcutRequest
import io.wutz.apollo.testutil.MainDispatcherRule
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LaunchIntentDeliveryTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()
    private val dispatcher = mainDispatcherRule.dispatcher
    private val initialization = MutableStateFlow(AuthManager.InitializationState.Loading)
    private val context = mockk<Context>(relaxed = true)
    private val shared = mockk<Intent>(relaxed = true)
    private val content = SharedContent(text = "shared", attachments = emptyList())

    @Before
    fun setUp() {
        mockkObject(AuthManager)
        every { AuthManager.initializationState } returns initialization
        every { AuthManager.isGatedMode() } returns true
        every { shared.getStringExtra(any()) } returns null
        reset()
    }

    @After
    fun tearDown() {
        reset()
        unmockkAll()
    }

    private fun reset() {
        ShareInbox.clear()
        NavigationController.consumePendingNewChatNavigation()
    }

    @Test
    fun `a share waits for its content and the settings without any activity`() =
        runTest(dispatcher) {
            val parsed = CompletableDeferred<SharedContent?>()
            LaunchIntentDelivery.deliverShare(context, shared) { parsed.await() }
            testScheduler.runCurrent()

            parsed.complete(content)
            testScheduler.runCurrent()
            assertNull(NavigationController.pendingNewChatNavigation)

            initialization.value = AuthManager.InitializationState.Ready
            testScheduler.runCurrent()

            assertNotNull(NavigationController.consumePendingNewChatNavigation())
            assertEquals(content, ShareInbox.consume())
            // Delivered once: nothing is left for a recreated activity.
            assertNull(ShareInbox.consume())
        }

    @Test
    fun `a shortcut waits for the settings without any activity`() =
        runTest(dispatcher) {
            LaunchIntentDelivery.deliverShortcut(context, ShortcutRequest.NewChat)
            testScheduler.runCurrent()
            assertNull(NavigationController.pendingNewChatNavigation)

            initialization.value = AuthManager.InitializationState.Ready
            testScheduler.runCurrent()

            assertNotNull(NavigationController.consumePendingNewChatNavigation())
        }
}
