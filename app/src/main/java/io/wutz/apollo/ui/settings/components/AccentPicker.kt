package io.wutz.apollo.ui.settings.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import io.wutz.apollo.R
import io.wutz.apollo.theme.AccentMode
import io.wutz.apollo.theme.ColorfulAccentHues
import io.wutz.apollo.theme.LocalIrisAccent
import io.wutz.apollo.theme.hueRainbow
import io.wutz.apollo.theme.hueSwatch
import io.wutz.apollo.theme.irisPreviewScheme
import io.wutz.apollo.theme.rainbowStops
import kotlin.math.roundToInt

/**
 * Iris accent choice (Settings > Appearance): the rainbow default and the colorful mode as
 * chips, and a rainbow hue slider for one custom accent. Moving the slider switches to the
 * custom accent; the chips return to their mode and keep the stored hue.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun AccentPicker(
    accentMode: AccentMode,
    accentHue: Int,
    onRainbowSelected: () -> Unit,
    onColorfulSelected: () -> Unit,
    onHueChange: (Int) -> Unit,
) {
    Text(
        text = stringResource(R.string.settings_item_accent),
        style = MaterialTheme.typography.bodyLarge,
    )
    Text(
        text = stringResource(R.string.settings_desc_accent),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Spacer(modifier = Modifier.height(8.dp))
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(
            selected = accentMode == AccentMode.RAINBOW,
            onClick = onRainbowSelected,
            label = { Text(stringResource(R.string.accent_rainbow)) },
            leadingIcon = { RainbowSwatch() },
            modifier = Modifier.testTag("accent_rainbow"),
        )
        FilterChip(
            selected = accentMode == AccentMode.COLORFUL,
            onClick = onColorfulSelected,
            label = { Text(stringResource(R.string.accent_colorful)) },
            leadingIcon = { ColorfulDots() },
            modifier = Modifier.testTag("accent_colorful"),
        )
    }

    // The drag stays local so the store and the whole app recolor once, when the gesture ends.
    val sliderState = remember(accentHue) { SliderState(accentHue.toFloat(), 0, 0f..359f) }
    var dragging by remember { mutableStateOf(false) }
    val shownHue = sliderState.value.roundToInt()
    val sliderLabel = stringResource(R.string.accent_hue_slider)
    val sliderStateText = stringResource(R.string.accent_hue_state, shownHue)
    Slider(
        state = sliderState,
        onValueChange = {
            dragging = true
            sliderState.value = it
        },
        onValueChangeFinished = {
            dragging = false
            onHueChange(sliderState.value.roundToInt())
        },
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag("accent_hue_slider")
                .semantics {
                    contentDescription = sliderLabel
                    stateDescription = sliderStateText
                },
        thumb = { HueThumb(it.value.roundToInt()) },
        track = { HueTrack() },
    )

    if (accentMode == AccentMode.CUSTOM || dragging) {
        AccentPreview(hue = shownHue)
    }
}

@Composable
private fun RainbowSwatch() {
    Box(
        modifier =
            Modifier
                .size(width = 24.dp, height = 8.dp)
                .background(Brush.horizontalGradient(rainbowStops()), RoundedCornerShape(4.dp)),
    )
}

@Composable
private fun ColorfulDots() {
    Row(horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.CenterVertically) {
        val dark = LocalIrisAccent.current?.dark ?: false
        ColorfulAccentHues.forEach { hue ->
            // Light: the vivid fills; dark: the light inks (the dark fills are deep tints).
            val scheme = irisPreviewScheme(hue)
            val color = scheme?.let { if (dark) it.primary else it.primaryContainer } ?: hueSwatch(hue)
            Box(modifier = Modifier.size(6.dp).background(color, CircleShape))
        }
    }
}

@Composable
private fun HueTrack() {
    val shape = RoundedCornerShape(7.dp)
    Box(
        modifier =
            Modifier
                .fillMaxWidth()
                .height(14.dp)
                .background(Brush.horizontalGradient(hueRainbow()), shape)
                // The outline keeps the light end of the rainbow (yellow, cyan) visible on white.
                .border(1.dp, MaterialTheme.colorScheme.outline, shape),
    )
}

@Composable
private fun HueThumb(hue: Int) {
    Box(
        modifier =
            Modifier
                .size(28.dp)
                .border(2.dp, MaterialTheme.colorScheme.onSurface, CircleShape)
                .padding(2.dp)
                .border(2.dp, MaterialTheme.colorScheme.surface, CircleShape)
                .padding(2.dp)
                .background(hueSwatch(hue), CircleShape),
    )
}

/** Button, chip and switch in the chosen accent; decorative, so TalkBack reads it as one label. */
@Composable
private fun AccentPreview(hue: Int) {
    val scheme = irisPreviewScheme(hue) ?: return
    val title = stringResource(R.string.accent_preview_title)
    MaterialTheme(colorScheme = scheme, typography = MaterialTheme.typography, shapes = MaterialTheme.shapes) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp)
                    .testTag("accent_preview")
                    .clearAndSetSemantics { contentDescription = title },
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Button(onClick = {}) { Text(stringResource(R.string.accent_preview_button)) }
            FilterChip(selected = true, onClick = {}, label = { Text(stringResource(R.string.accent_preview_chip)) })
            Switch(checked = true, onCheckedChange = {})
        }
    }
}
