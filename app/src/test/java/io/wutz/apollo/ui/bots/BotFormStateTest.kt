package io.wutz.apollo.ui.bots

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BotFormStateTest {
    @Test
    fun sanitizeBotNameRemovesUnsupportedCharacters() {
        assertEquals("alpha_bot-1", BotFormDefaults.sanitizeBotName("alpha!_bot-1@"))
        assertEquals("myagent_2", BotFormDefaults.sanitizeBotName("my agent_2"))
        assertEquals("Helper_01-x", BotFormDefaults.sanitizeBotName("Helper_01-x!@#$ "))
    }

    @Test
    fun isValidBotNameAcceptsAlphanumericUnderscoreAndHyphenOnly() {
        assertTrue(BotFormDefaults.isValidBotName("helper_1-a"))
        assertTrue(BotFormDefaults.isValidBotName("  bot  "))
        assertFalse(BotFormDefaults.isValidBotName(""))
        assertFalse(BotFormDefaults.isValidBotName("   "))
        assertFalse(BotFormDefaults.isValidBotName("bot name"))
        assertFalse(BotFormDefaults.isValidBotName("bot.name"))
    }

    @Test
    fun defaultsExposeExpectedShapesAndTenDistinctPaletteColors() {
        assertEquals(listOf("circle", "square", "rounded", "hexagon"), BotFormDefaults.AVAILABLE_SHAPES)
        assertEquals(10, BotFormDefaults.PALETTE_COLORS.size)
        assertEquals(10, BotFormDefaults.PALETTE_COLORS.distinct().size)
    }
}
