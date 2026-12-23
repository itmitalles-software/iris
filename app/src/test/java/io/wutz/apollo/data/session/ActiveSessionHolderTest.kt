package io.wutz.apollo.data.session

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ActiveSessionHolderTest {
    @After
    fun tearDown() {
        ActiveSessionHolder.forgetAll()
    }

    @Test
    fun `runtime and stored ids resolve in both directions`() {
        ActiveSessionHolder.set("runtime-session", "stored-session")

        assertEquals("stored-session", ActiveSessionHolder.resolveStoredSessionId("runtime-session"))
        assertEquals("runtime-session", ActiveSessionHolder.resolveRuntimeSessionId("stored-session"))
    }

    @Test
    fun `session switch discards the previous mapping`() {
        ActiveSessionHolder.set("runtime-previous", "stored-previous")
        ActiveSessionHolder.clear()
        ActiveSessionHolder.set("runtime-current", "stored-current")

        assertEquals("runtime-previous", ActiveSessionHolder.resolveStoredSessionId("runtime-previous"))
        assertNull(ActiveSessionHolder.resolveRuntimeSessionId("stored-previous"))
    }

    @Test
    fun `mapping can be rebuilt after reconnect`() {
        ActiveSessionHolder.set("runtime-before", "stored-session")
        ActiveSessionHolder.clear()

        assertNull(ActiveSessionHolder.activeSessionId.value)
        assertNull(ActiveSessionHolder.resolveRuntimeSessionId("stored-session"))

        ActiveSessionHolder.set("runtime-after", "stored-session")
        assertEquals("runtime-after", ActiveSessionHolder.resolveRuntimeSessionId("stored-session"))
    }

    @Test
    fun `stored ids of earlier chats survive a session switch and a dropped socket`() {
        ActiveSessionHolder.set("runtime-1", "stored-1")
        ActiveSessionHolder.set("runtime-2", "stored-2")
        ActiveSessionHolder.clear()

        assertEquals("stored-1", ActiveSessionHolder.knownStoredSessionId("runtime-1"))
        assertEquals("runtime-2", ActiveSessionHolder.lastActiveSessionId)

        ActiveSessionHolder.forgetAll()
        assertNull(ActiveSessionHolder.knownStoredSessionId("runtime-1"))
        assertNull(ActiveSessionHolder.lastActiveSessionId)
    }

    @Test
    fun `only real mappings are remembered and the oldest are dropped`() {
        ActiveSessionHolder.set("runtime-unmapped", "runtime-unmapped")
        assertNull(ActiveSessionHolder.knownStoredSessionId("runtime-unmapped"))

        for (i in 0..64) ActiveSessionHolder.set("runtime-$i", "stored-$i")
        assertNull(ActiveSessionHolder.knownStoredSessionId("runtime-0"))
        assertEquals("stored-64", ActiveSessionHolder.knownStoredSessionId("runtime-64"))
    }
}
