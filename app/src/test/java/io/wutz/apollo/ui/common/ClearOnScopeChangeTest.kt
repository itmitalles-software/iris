package io.wutz.apollo.ui.common

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.wutz.apollo.data.local.DataScope
import io.wutz.apollo.testutil.MainDispatcherRule
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

/** Screens call [clearOnScopeChange] again on every Activity recreation and on every visit. */
class ClearOnScopeChangeTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private class TestViewModel : ViewModel()

    private val scopeA = DataScope("home", "https://a.example", "default")
    private val scopeB = scopeA.copy(activeProfileId = "work")
    private val scopes = MutableStateFlow<DataScope?>(scopeA)
    private val viewModel = TestViewModel()
    private var cleared = 0

    private fun settle() = mainDispatcherRule.dispatcher.scheduler.runCurrent()

    private fun enterScreen() {
        viewModel.clearOnScopeChange(scopes.value, scopes) { cleared++ }
        settle()
    }

    @After
    fun tearDown() {
        viewModel.viewModelScope.cancel()
        settle()
    }

    @Test
    fun `recreation in the same scope keeps the state`() {
        enterScreen()
        assertEquals(1, cleared)

        enterScreen()
        enterScreen()

        assertEquals(1, cleared)
    }

    @Test
    fun `a switch clears once, on the screen and away from it`() {
        enterScreen()

        scopes.value = scopeB
        enterScreen()
        assertEquals(2, cleared)

        scopes.value = scopeA
        settle()
        enterScreen()
        enterScreen()
        assertEquals(3, cleared)
    }

    @Test
    fun `switching away and back while the screen is gone still clears`() {
        enterScreen()

        scopes.value = scopeB
        settle()
        scopes.value = scopeA
        settle()
        enterScreen()

        assertEquals(2, cleared)
    }
}
