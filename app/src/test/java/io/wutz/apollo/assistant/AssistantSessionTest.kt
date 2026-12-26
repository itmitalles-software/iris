package io.wutz.apollo.assistant

import org.junit.Assert.assertEquals
import org.junit.Test

class AssistantSessionTest {
    @Test
    fun `launch guard launches then finishes exactly once across repeated callbacks`() {
        val guard = AssistantLaunchGuard()
        val steps = mutableListOf<String>()

        guard.runOnce(launch = { steps += "launch" }, finish = { steps += "finish" })
        guard.runOnce(launch = { steps += "launch" }, finish = { steps += "finish" })
        guard.runOnce(launch = { steps += "launch" }, finish = { steps += "finish" })

        assertEquals(listOf("launch", "finish"), steps)
    }
}
