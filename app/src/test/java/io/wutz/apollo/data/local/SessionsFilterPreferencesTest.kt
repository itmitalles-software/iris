package io.wutz.apollo.data.local

import android.content.SharedPreferences
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionsFilterPreferencesTest {
    @After
    fun tearDown() {
        SessionsFilterPreferencesStore.resetForTesting(null)
    }

    @Test
    fun `before init the switch is off and writing is a no-op`() {
        SessionsFilterPreferencesStore.resetForTesting(null)
        assertFalse(SessionsFilterPreferencesStore.getAllProfiles())
        SessionsFilterPreferencesStore.setAllProfiles(true)
        assertFalse(SessionsFilterPreferencesStore.getAllProfiles())
    }

    @Test
    fun `the switch is read from and written to the preferences`() {
        val editor = mockk<SharedPreferences.Editor>(relaxed = true)
        every { editor.putBoolean(any(), any()) } returns editor
        val prefs = mockk<SharedPreferences>()
        every { prefs.getBoolean("all_profiles", false) } returns true
        every { prefs.edit() } returns editor
        SessionsFilterPreferencesStore.resetForTesting(prefs)

        assertTrue(SessionsFilterPreferencesStore.getAllProfiles())
        SessionsFilterPreferencesStore.setAllProfiles(false)

        verify { editor.putBoolean("all_profiles", false) }
        verify { editor.apply() }
    }

    @Test
    fun `the in-memory store keeps the last choice`() {
        val store = InMemorySessionsFilterPreferences()
        assertFalse(store.getAllProfiles())
        store.setAllProfiles(true)
        assertTrue(store.getAllProfiles())
    }
}
