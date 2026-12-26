package io.wutz.apollo.ui.achievements

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AchievementsFilterTest {
    @Test
    fun `the All chips clear the filters`() {
        val viewModel = AchievementsViewModel()
        viewModel.setActiveCategory("Tools")
        viewModel.setActiveState("unlocked")
        assertEquals("Tools", viewModel.uiState.value.activeCategory)
        assertEquals("unlocked", viewModel.uiState.value.activeState)

        // What the chips send for "All".
        viewModel.setActiveCategory("")
        viewModel.setActiveState("")

        assertNull(viewModel.uiState.value.activeCategory)
        assertNull(viewModel.uiState.value.activeState)
    }
}
