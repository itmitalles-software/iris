package io.wutz.apollo.ui.common

import androidx.compose.runtime.saveable.SaverScope
import io.wutz.apollo.ui.kanban.KanbanModelOverride
import io.wutz.apollo.ui.kanban.KanbanModelOverrideSaver
import org.junit.Assert.assertEquals
import org.junit.Test

class SaveableSaversTest {
    private val saverScope = SaverScope { true }

    @Test
    fun `StringSetSaver round-trips empty and populated sets`() {
        for (value in listOf(emptySet(), setOf("a"), setOf("task-1", "task-2", "task-3"))) {
            val saved = with(StringSetSaver) { saverScope.save(value) }!!
            assertEquals(value, StringSetSaver.restore(saved))
        }
    }

    @Test
    fun `KanbanModelOverrideSaver round-trips empty and populated overrides`() {
        for (value in listOf(
            KanbanModelOverride.EMPTY,
            KanbanModelOverride(model = "gemini-2.5-pro", provider = "google", effort = "high"),
            KanbanModelOverride(effort = "low"),
        )) {
            val saved = with(KanbanModelOverrideSaver) { saverScope.save(value) }!!
            assertEquals(value, KanbanModelOverrideSaver.restore(saved))
        }
    }
}
