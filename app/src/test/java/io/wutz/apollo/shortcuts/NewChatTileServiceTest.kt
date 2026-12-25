package io.wutz.apollo.shortcuts

import android.service.quicksettings.Tile
import io.mockk.mockk
import io.mockk.verify
import org.junit.Assert.assertEquals
import org.junit.Test

class NewChatTileServiceTest {
    @Test
    fun `updateActionTile sets inactive state and updates tile when present`() {
        val tile = mockk<Tile>(relaxed = true)

        updateActionTile(tile)
        updateActionTile(null)

        verify(exactly = 1) { tile.state = Tile.STATE_INACTIVE }
        verify(exactly = 1) { tile.updateTile() }
    }

    @Test
    fun `dispatchTileClick opens immediately when unlocked and defers via unlockAndRun when locked`() {
        var opened = 0
        val pending = mutableListOf<Runnable>()

        dispatchTileClick(
            isLocked = false,
            unlockAndRun = { pending += it },
            openNewChat = { opened++ },
        )
        assertEquals(1, opened)
        assertEquals(0, pending.size)

        dispatchTileClick(
            isLocked = true,
            unlockAndRun = { pending += it },
            openNewChat = { opened++ },
        )
        assertEquals(1, opened)
        assertEquals(1, pending.size)

        pending.single().run()
        assertEquals(2, opened)
    }
}
