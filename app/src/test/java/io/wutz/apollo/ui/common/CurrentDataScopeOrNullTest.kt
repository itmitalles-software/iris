package io.wutz.apollo.ui.common

import io.mockk.every
import io.mockk.mockkObject
import io.mockk.unmockkObject
import io.wutz.apollo.data.local.AuthManager
import io.wutz.apollo.data.local.DataScope
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

class CurrentDataScopeOrNullTest {
    @Before
    fun setUp() {
        mockkObject(AuthManager)
    }

    @After
    fun tearDown() {
        unmockkObject(AuthManager)
    }

    @Test
    fun `returns the scope reported by AuthManager`() {
        val scope = DataScope("default", "http://server", "main", 0L)
        every { AuthManager.currentDataScope() } returns scope

        assertEquals(scope, currentDataScopeOrNull())
    }

    @Test
    fun `returns null when AuthManager has no scope`() {
        every { AuthManager.currentDataScope() } returns null

        assertNull(currentDataScopeOrNull())
    }

    @Test
    fun `returns null instead of throwing when scope resolution fails`() {
        every { AuthManager.currentDataScope() } throws IllegalStateException("not initialised")

        assertNull(currentDataScopeOrNull())
    }
}
