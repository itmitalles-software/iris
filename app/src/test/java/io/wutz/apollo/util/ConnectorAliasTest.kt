package io.wutz.apollo.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The gateway only accepts `^[a-z0-9][a-z0-9-]{0,31}$` (connectors.accounts.rename, Hermes v0.22.0). */
class ConnectorAliasTest {
    @Test
    fun `accepts lowercase letters digits and inner hyphens up to 32 characters`() {
        listOf("work", "a", "7", "work-2", "work-", "my-gmail-account", "a".repeat(32), "0-0").forEach {
            assertTrue("'$it'", ConnectorAlias.isValid(it))
        }
    }

    @Test
    fun `rejects everything else`() {
        listOf("", " ", "-work", "Work", "work space", "work_1", "wörk", "work.1", "a".repeat(33), "work\n").forEach {
            assertFalse("'$it'", ConnectorAlias.isValid(it))
        }
    }

    @Test
    fun `normalize trims and lowercases`() {
        assertEquals("work-1", ConnectorAlias.normalize("  Work-1 \n"))
        assertEquals("", ConnectorAlias.normalize("   "))
        assertFalse(ConnectorAlias.isValid(ConnectorAlias.normalize("Work Space")))
        assertTrue(ConnectorAlias.isValid(ConnectorAlias.normalize("WORK")))
    }

    @Test
    fun `normalize is locale independent`() {
        // Turkish dotted/dotless i must not change the result.
        val previous = java.util.Locale.getDefault()
        try {
            java.util.Locale.setDefault(java.util.Locale.forLanguageTag("tr-TR"))
            assertEquals("info", ConnectorAlias.normalize("INFO"))
        } finally {
            java.util.Locale.setDefault(previous)
        }
    }
}
