package io.wutz.apollo.theme

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.dp

/** Width of the hairline that keeps a flat white card visible on the white Iris light page. */
internal val FlatCardBorderWidth = 1.dp

/**
 * Whether a card filled with [fill] needs a hairline: only in the Iris light scheme ([irisLight]), where
 * every panel tier is the page white, and only when the card really is that white. Dark mode, other
 * presets and Material You keep their own tonal separation; a tinted or grey fill needs no border.
 */
internal fun needsFlatCardBorder(
    irisLight: Boolean,
    fill: Color,
    page: Color,
): Boolean = irisLight && fill == page

/**
 * The one hairline for flat cards: pass the card's fill (e.g. `containerColor`) and use the result as the
 * `border` of a `Card`/`Surface`. Null (no border) outside the Iris light scheme and for non-white fills.
 * A `BorderStroke` is drawn inside the card bounds, so it never moves content.
 */
@Composable
fun flatCardBorder(fill: Color): BorderStroke? {
    val irisLight = LocalIrisAccent.current?.dark == false
    val colors = MaterialTheme.colorScheme
    if (!needsFlatCardBorder(irisLight, fill, colors.background)) return null
    return remember(colors.outlineVariant) { BorderStroke(FlatCardBorderWidth, colors.outlineVariant) }
}

/** [flatCardBorder] as a modifier for cards built from `background` + `clip` instead of `Card`/`Surface`. */
@Composable
fun Modifier.flatCardBorder(
    fill: Color,
    shape: Shape,
): Modifier = flatCardBorder(fill)?.let { border(it, shape) } ?: this
