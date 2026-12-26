package io.wutz.apollo.ui.system.components

import io.wutz.apollo.data.model.HookEntry
import org.junit.Assert.assertEquals
import org.junit.Test

class ShellHooksSectionTest {
    private val hooks =
        listOf(
            HookEntry(event = "pre_tool", matcher = "bash", command = "/opt/check.sh"),
            HookEntry(event = "pre_tool", matcher = "edit", command = "/opt/check.sh"),
            HookEntry(event = "post_tool", matcher = "bash", command = "/opt/check.sh"),
        )

    @Test
    fun `hooks that differ only in their matcher get different list keys`() {
        assertEquals(hooks.size, hooks.mapIndexed(::shellHookKey).toSet().size)
    }

    @Test
    fun `the confirmation counts every entry the server removes`() {
        assertEquals(2, hooks.countRemovedWith(hooks[0]))
        assertEquals(1, hooks.countRemovedWith(hooks[2]))
    }
}
