package io.wutz.apollo.theme

import org.junit.Assert.assertTrue
import org.junit.Test

class OnScrimTest {
    @Test
    fun `content on the scrim is readable in every preset and mode`() {
        ThemeRegistry.forEach { (preset, _) ->
            listOf(true, false).forEach { dark ->
                val scheme = resolveColorScheme(preset, dark)
                val ratio = contrastRatio(scheme.onScrim, scheme.scrim)
                assertTrue("$preset dark=$dark is $ratio", ratio >= 4.5f)
            }
        }
    }
}
