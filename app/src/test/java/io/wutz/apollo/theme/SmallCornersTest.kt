package io.wutz.apollo.theme

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/** Corners stay nearly square everywhere (owner request 2026-12-24). */
class SmallCornersTest {
    private val sources =
        File("src/main/java").walkTopDown().filter { it.extension == "kt" && it.name != "BotAvatar.kt" }

    @Test
    fun noCornerIsLargerThanSixDp() {
        val radius = Regex("""RoundedCornerShape\(.*?(\d+)(\.dp|\))""")
        val offenders =
            sources.flatMap { file ->
                file.readLines().filter { line ->
                    val value =
                        radius
                            .find(line)
                            ?.groupValues
                            ?.get(1)
                            ?.toInt()
                    value != null && value > 6
                }
            }
        assertEquals(emptyList<String>(), offenders.toList())
    }

    @Test
    fun screensUseTheAppButtonsInsteadOfMaterialPills() {
        val pill =
            Regex("""import androidx\.compose\.material3\.(Button|FilledTonalButton|OutlinedButton|TextButton)$""")
        val offenders = sources.filter { file -> file.readLines().any(pill::matches) }.map { it.name }
        assertEquals(emptyList<String>(), offenders.toList())
    }
}
