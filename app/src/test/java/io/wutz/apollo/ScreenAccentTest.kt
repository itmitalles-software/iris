package io.wutz.apollo

import io.wutz.apollo.theme.BASE_ACCENT_SLOT
import io.wutz.apollo.theme.ColorfulAccentHues
import io.wutz.apollo.theme.NEUTRAL_ACCENT_SLOT
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Colorful Iris (owner request 2026-12-21): the five accents spread evenly over the drawer
 * destinations; Chat is grey and the screens outside the drawer keep the base accent.
 */
class ScreenAccentTest {
    @Test
    fun drawerOrderFollowsTheSections() {
        val sections = ScreenRegistry.DRAWER_SCREENS.map { requireNotNull(it.drawerSection) }
        assertEquals(sections.sortedBy { it.ordinal }, sections)
        assertEquals(ScreenRegistry.ALL_SCREENS.count { it.drawerSection != null }, sections.size)
        assertEquals(ChatScreen, ScreenRegistry.DRAWER_SCREENS.first().key)
    }

    @Test
    fun accentsAreAssignedRoundRobinInDrawerOrderAndChatIsGrey() {
        ScreenRegistry.DRAWER_SCREENS.forEachIndexed { index, screen ->
            val expected = if (screen.key == ChatScreen) NEUTRAL_ACCENT_SLOT else index % ColorfulAccentHues.size
            assertEquals(screen.key.toString(), expected, ScreenRegistry.accentSlotFor(screen.key))
        }
        assertEquals("Chat is grey", NEUTRAL_ACCENT_SLOT, ScreenRegistry.accentSlotFor(ChatScreen))
        // Chat still takes its place in the rotation, so the others keep their colors: History yellow, Cron cyan.
        assertEquals(1, ScreenRegistry.accentSlotFor(HistoryScreen))
        assertEquals(0, ScreenRegistry.accentSlotFor(CronJobsScreen))
    }

    @Test
    fun everyAccentIsUsedEquallyOften() {
        val counts =
            ScreenRegistry.DRAWER_SCREENS
                .filter { it.key != ChatScreen }
                .groupingBy { ScreenRegistry.accentSlotFor(it.key) }
                .eachCount()
        assertEquals(ColorfulAccentHues.indices.toSet(), counts.keys)
        assertTrue("counts $counts must differ by at most one", counts.values.max() - counts.values.min() <= 1)
    }

    @Test
    fun assignmentIsStable() {
        val first = ScreenRegistry.DRAWER_SCREENS.map { ScreenRegistry.accentSlotFor(it.key) }
        val second = ScreenRegistry.DRAWER_SCREENS.map { ScreenRegistry.accentSlotFor(it.key) }
        assertEquals(first, second)
    }

    @Test
    fun drillDownsShareTheirOwnersAccentAndOtherScreensKeepTheBase() {
        val settings = ScreenRegistry.accentSlotFor(SettingsScreen)
        listOf(
            SettingsConnection,
            SettingsAppearance,
            SettingsLanguage,
            SettingsChat,
            SettingsBehavior,
            SettingsVault,
            SettingsAbout,
            OpenSourceLicensesScreen,
            ClientCertificatesScreen,
            AccountConnectorsScreen,
        ).forEach { assertEquals(it.toString(), settings, ScreenRegistry.accentSlotFor(it)) }
        assertEquals(
            ScreenRegistry.accentSlotFor(ToolsetsScreen),
            ScreenRegistry.accentSlotFor(ToolsetDetailKey(name = "web")),
        )
        assertEquals(
            ScreenRegistry.accentSlotFor(MemoryScreen),
            ScreenRegistry.accentSlotFor(MemoryProviderDetailKey(name = "honcho")),
        )
        assertEquals(ScreenRegistry.accentSlotFor(BotsScreen), ScreenRegistry.accentSlotFor(GroupChatKey("Team")))
        assertEquals(
            ScreenRegistry.accentSlotFor(KanbanScreen),
            ScreenRegistry.accentSlotFor(KanbanTaskDetailKey(boardSlug = "default", taskId = "t_1")),
        )
        listOf(LandingScreen, AuthLoginScreen, ConnectionsScreen).forEach {
            assertEquals(it.toString(), BASE_ACCENT_SLOT, ScreenRegistry.accentSlotFor(it))
        }
    }
}
