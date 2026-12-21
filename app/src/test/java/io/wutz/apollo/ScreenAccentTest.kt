package io.wutz.apollo

import io.wutz.apollo.theme.ColorfulAccentHues
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Colorful Iris (owner request 2026-12-21): the five accents spread evenly over the drawer destinations. */
class ScreenAccentTest {
    @Test
    fun drawerOrderFollowsTheSections() {
        val sections = ScreenRegistry.DRAWER_SCREENS.map { requireNotNull(it.drawerSection) }
        assertEquals(sections.sortedBy { it.ordinal }, sections)
        assertEquals(ScreenRegistry.ALL_SCREENS.count { it.drawerSection != null }, sections.size)
        assertEquals(ChatScreen, ScreenRegistry.DRAWER_SCREENS.first().key)
    }

    @Test
    fun accentsAreAssignedRoundRobinInDrawerOrder() {
        ScreenRegistry.DRAWER_SCREENS.forEachIndexed { index, screen ->
            assertEquals(
                screen.key.toString(),
                index % ColorfulAccentHues.size,
                ScreenRegistry.accentSlotFor(screen.key),
            )
        }
        assertEquals("Chat starts with cyan", 0, ScreenRegistry.accentSlotFor(ChatScreen))
    }

    @Test
    fun everyAccentIsUsedEquallyOften() {
        val counts =
            ScreenRegistry.DRAWER_SCREENS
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
    fun drillDownsShareTheirOwnersAccentAndOtherScreensUseTheFirst() {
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
            assertEquals(it.toString(), 0, ScreenRegistry.accentSlotFor(it))
        }
    }
}
