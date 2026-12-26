package io.wutz.apollo.shortcuts

import android.content.Context
import android.content.Intent
import android.os.PersistableBundle
import android.util.Log
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkConstructor
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import io.mockk.verify
import io.wutz.apollo.R
import io.wutz.apollo.data.local.DataScope
import io.wutz.apollo.data.model.SessionInfo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SessionShortcutsTest {
    private val scopeA = DataScope("conn-a", "https://a.example", "default")
    private val scopeB = DataScope("conn-b", "https://b.example", "default")
    private lateinit var context: Context

    @Before
    fun setUp() {
        SessionShortcuts.resetForTest()
        context = mockk(relaxed = true)
        every { context.applicationContext } returns context
        every { context.getString(R.string.history_untitled) } returns "Untitled"

        mockkStatic(Log::class)
        every { Log.w(any<String>(), any<String>(), any()) } answers {
            throw AssertionError("Unexpected SessionShortcuts warning: ${secondArg<String>()}", thirdArg<Throwable>())
        }
        mockkStatic(ShortcutManagerCompat::class)
        every { ShortcutManagerCompat.getMaxShortcutCountPerActivity(any()) } returns 7
        every { ShortcutManagerCompat.setDynamicShortcuts(any(), any()) } returns true
        every { ShortcutManagerCompat.removeDynamicShortcuts(any(), any()) } returns Unit
        every { ShortcutManagerCompat.getDynamicShortcuts(any()) } returns emptyList()

        mockkStatic(IconCompat::class)
        every { IconCompat.createWithResource(any<Context>(), any<Int>()) } returns mockk(relaxed = true)

        mockkConstructor(Intent::class)
        every { anyConstructed<Intent>().setClassName(any<Context>(), any<String>()) } answers { self as Intent }
        every { anyConstructed<Intent>().addFlags(any()) } answers { self as Intent }
        every { anyConstructed<Intent>().putExtra(any<String>(), any<String>()) } answers { self as Intent }

        mockkConstructor(PersistableBundle::class)
        every { anyConstructed<PersistableBundle>().putString(any(), any()) } returns Unit

        mockkConstructor(ShortcutInfoCompat.Builder::class)
        every { anyConstructed<ShortcutInfoCompat.Builder>().setShortLabel(any()) } answers {
            self as ShortcutInfoCompat.Builder
        }
        every { anyConstructed<ShortcutInfoCompat.Builder>().setLongLabel(any()) } answers {
            self as ShortcutInfoCompat.Builder
        }
        every { anyConstructed<ShortcutInfoCompat.Builder>().setIcon(any()) } answers {
            self as ShortcutInfoCompat.Builder
        }
        every { anyConstructed<ShortcutInfoCompat.Builder>().setIntent(any()) } answers {
            self as ShortcutInfoCompat.Builder
        }
        every { anyConstructed<ShortcutInfoCompat.Builder>().setRank(any()) } answers {
            self as ShortcutInfoCompat.Builder
        }
        every { anyConstructed<ShortcutInfoCompat.Builder>().setLongLived(any()) } answers {
            self as ShortcutInfoCompat.Builder
        }
        every { anyConstructed<ShortcutInfoCompat.Builder>().setCategories(any()) } answers {
            self as ShortcutInfoCompat.Builder
        }
        every { anyConstructed<ShortcutInfoCompat.Builder>().setExtras(any()) } answers {
            self as ShortcutInfoCompat.Builder
        }
        every { anyConstructed<ShortcutInfoCompat.Builder>().build() } returns mockk(relaxed = true)
    }

    @After
    fun tearDown() {
        SessionShortcuts.resetForTest()
        unmockkAll()
    }

    private fun shortcutWithScope(
        id: String,
        scopeKey: String?,
    ): ShortcutInfoCompat {
        val extras = mockk<PersistableBundle>()
        every { extras.getString(AppShortcuts.EXTRA_SCOPE_KEY) } returns scopeKey
        return mockk {
            every { this@mockk.id } returns id
            every { this@mockk.extras } returns extras
        }
    }

    @Test
    fun `attach prunes stale shortcuts on scope change sign out and applock`() =
        runTest {
            val shortcutScope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
            try {
                val keyA = AppShortcuts.scopeKey(scopeA)!!
                val keyB = AppShortcuts.scopeKey(scopeB)!!
                val sA = shortcutWithScope("session:a", keyA)
                val sB = shortcutWithScope("session:b", keyB)
                every { ShortcutManagerCompat.getDynamicShortcuts(context) } returns listOf(sA, sB)

                val scopes = MutableStateFlow<DataScope?>(scopeA)
                val locked = MutableStateFlow(false)
                SessionShortcuts.scopeOverride = shortcutScope
                SessionShortcuts.attach(context, scopes, locked)
                runCurrent()

                verify(exactly = 1) { ShortcutManagerCompat.removeDynamicShortcuts(context, listOf("session:b")) }

                // AppLock enabled prunes everything.
                locked.value = true
                runCurrent()
                verify(exactly = 1) {
                    ShortcutManagerCompat.removeDynamicShortcuts(context, listOf("session:a", "session:b"))
                }

                // Unlock then sign out prunes everything again.
                locked.value = false
                runCurrent()
                scopes.value = null
                runCurrent()
                verify(exactly = 2) {
                    ShortcutManagerCompat.removeDynamicShortcuts(context, listOf("session:a", "session:b"))
                }
            } finally {
                shortcutScope.cancel()
            }
        }

    @Test
    fun `publish is no-op when unattached and prunes when applock is enabled`() =
        runTest {
            val shortcutScope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
            try {
                val sessions = listOf(SessionInfo(id = "s1", title = "One", last_active = 10.0))
                SessionShortcuts.scopeOverride = shortcutScope
                SessionShortcuts.publish(scopeA, sessions) { false }
                runCurrent()
                verify(exactly = 0) { ShortcutManagerCompat.setDynamicShortcuts(any(), any()) }

                val keyA = AppShortcuts.scopeKey(scopeA)!!
                every { ShortcutManagerCompat.getDynamicShortcuts(context) } returns
                    listOf(shortcutWithScope("session:s1", keyA))
                SessionShortcuts.attach(context, MutableStateFlow(scopeA))
                runCurrent()

                SessionShortcuts.publish(scopeA, sessions) { true }
                runCurrent()
                verify(exactly = 1) { ShortcutManagerCompat.removeDynamicShortcuts(context, listOf("session:s1")) }
                verify(exactly = 0) { ShortcutManagerCompat.setDynamicShortcuts(any(), any()) }
            } finally {
                shortcutScope.cancel()
            }
        }

    @Test
    fun `publish caps count skips duplicate lists and isCurrent checks scope and exceptions`() =
        runTest {
            val shortcutScope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
            try {
                every { ShortcutManagerCompat.getMaxShortcutCountPerActivity(context) } returns 5 // room = 2
                SessionShortcuts.scopeOverride = shortcutScope
                SessionShortcuts.attach(context, MutableStateFlow(scopeA))
                runCurrent()

                val sessions =
                    listOf(
                        SessionInfo(id = "s1", title = "One", last_active = 30.0),
                        SessionInfo(id = "s2", title = "Two", last_active = 20.0),
                        SessionInfo(id = "s3", title = "Three", last_active = 10.0),
                    )
                SessionShortcuts.publish(scopeA, sessions) { false }
                runCurrent()
                verify(exactly = 1) {
                    ShortcutManagerCompat.setDynamicShortcuts(context, match { it.size == 2 })
                }

                // Identical list is skipped.
                SessionShortcuts.publish(scopeA, sessions) { false }
                advanceUntilIdle()
                verify(exactly = 1) { ShortcutManagerCompat.setDynamicShortcuts(any(), any()) }

                val keyA = AppShortcuts.scopeKey(scopeA)!!
                every { ShortcutManagerCompat.getDynamicShortcuts(context) } returns
                    listOf(shortcutWithScope("session:s1", keyA))
                assertTrue(SessionShortcuts.isCurrent(context, "s1", scopeA))
                assertFalse(SessionShortcuts.isCurrent(context, "s1", scopeB))
                assertFalse(SessionShortcuts.isCurrent(context, "missing", scopeA))

                every { ShortcutManagerCompat.getDynamicShortcuts(context) } throws IllegalStateException("boom")
                assertFalse(SessionShortcuts.isCurrent(context, "s1", scopeA))
            } finally {
                shortcutScope.cancel()
            }
        }
}
