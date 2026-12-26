package io.wutz.apollo.ui.kanban

import android.content.res.Configuration
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.width
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.MediumTest
import io.wutz.apollo.R
import io.wutz.apollo.data.model.TaskLinks
import io.wutz.apollo.theme.HermesControlTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Locale

/** Issue #151: the parent-ID field keeps (nearly) the full card width whatever the language or font scale. */
@RunWith(AndroidJUnit4::class)
@MediumTest
class KanbanDependenciesCardTest {
    @get:Rule
    val composeTestRule = createAndroidComposeRule<ComponentActivity>()

    private fun setCard(
        language: String,
        fontScale: Float,
    ) {
        composeTestRule.setContent {
            val base = LocalContext.current
            val configuration = Configuration(LocalConfiguration.current)
            configuration.setLocale(Locale.forLanguageTag(language))
            configuration.fontScale = fontScale
            val localized = base.createConfigurationContext(configuration)
            CompositionLocalProvider(
                LocalContext provides localized,
                LocalDensity provides Density(localized.resources.displayMetrics.density, fontScale),
            ) {
                HermesControlTheme {
                    Box(Modifier.width(360.dp).testTag("host")) {
                        TaskDependenciesCard(
                            links = TaskLinks(),
                            isLinking = false,
                            onAddParent = {},
                            onNavigateToTask = {},
                        )
                    }
                }
            }
        }
    }

    private fun assertFieldIsWideAndButtonBelow(
        language: String,
        fontScale: Float,
    ) {
        setCard(language, fontScale)
        val host = composeTestRule.onNodeWithTag("host").getUnclippedBoundsInRoot()
        val field = composeTestRule.onNode(hasSetTextAction())
        val fieldBounds = field.getUnclippedBoundsInRoot()
        val addParent = composeTestRule.activity.localizedAddParent(language)
        val button = composeTestRule.onNodeWithText(addParent)
        val buttonBounds = button.getUnclippedBoundsInRoot()
        assertTrue(
            "field is only ${fieldBounds.width} of ${host.width} ($language, x$fontScale)",
            fieldBounds.width.value >= 0.6f * host.width.value,
        )
        assertTrue("button must sit below the field ($language, x$fontScale)", buttonBounds.top >= fieldBounds.bottom)
        // Material buttons draw 40 dp but keep a 48 dp touch target: check the touch bounds.
        val touchHeight = button.fetchSemanticsNode().touchBoundsInRoot.height
        assertTrue(
            "touch target below 48 dp ($language, x$fontScale)",
            touchHeight >= with(composeTestRule.density) { 48.dp.toPx() } - 1f,
        )
    }

    private fun android.content.Context.localizedAddParent(language: String): String {
        val configuration = Configuration(resources.configuration)
        configuration.setLocale(Locale.forLanguageTag(language))
        return createConfigurationContext(configuration).getString(R.string.kanban_add_parent)
    }

    @Test
    fun englishDefaultScale() = assertFieldIsWideAndButtonBelow("en", 1f)

    @Test
    fun germanDefaultScale() = assertFieldIsWideAndButtonBelow("de", 1f)

    @Test
    fun germanLargeFontScale() = assertFieldIsWideAndButtonBelow("de", 1.3f)
}
