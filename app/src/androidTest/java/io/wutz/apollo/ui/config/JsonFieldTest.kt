package io.wutz.apollo.ui.config

import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.MediumTest
import io.wutz.apollo.theme.HermesControlTheme
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Going back to the first value is a change too: what the field shows is what gets saved. */
@RunWith(AndroidJUnit4::class)
@MediumTest
class JsonFieldTest {
    @get:Rule
    val composeTestRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun returningToTheInitialValueIsReported() {
        var value by mutableStateOf<JsonElement>(Json.parseToJsonElement("[1]"))
        composeTestRule.setContent {
            HermesControlTheme {
                JsonField(key = "k", label = "Json", value = value, onChange = { value = it })
            }
        }

        composeTestRule.onNode(hasSetTextAction()).performTextReplacement("[1,2]")
        composeTestRule.waitUntil { value == Json.parseToJsonElement("[1,2]") }
        composeTestRule.onNode(hasSetTextAction()).performTextReplacement("[1]")
        composeTestRule.waitUntil { value == Json.parseToJsonElement("[1]") }
        assertEquals(Json.parseToJsonElement("[1]"), value)
    }
}
