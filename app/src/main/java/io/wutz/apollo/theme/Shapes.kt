package io.wutz.apollo.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Shapes
import androidx.compose.ui.unit.dp

/**
 * Unified shape system: nearly square corners (owner request 2026-12-24).
 *
 * | Token        | Radius | Use case                              |
 * |--------------|--------|---------------------------------------|
 * | extraSmall   | 2 dp   | Chips, badges, text fields            |
 * | small        | 3 dp   | Buttons, small cards                  |
 * | medium       | 4 dp   | Standard cards, list rows, bubbles    |
 * | large        | 4 dp   | Large cards, FAB                      |
 * | extraLarge   | 6 dp   | Dialogs, bottom sheets                |
 *
 * Status dots, avatars, color swatches, switches and slider thumbs stay round.
 */
val HermesShapes =
    Shapes(
        extraSmall = RoundedCornerShape(2.dp),
        small = RoundedCornerShape(3.dp),
        medium = RoundedCornerShape(4.dp),
        large = RoundedCornerShape(4.dp),
        extraLarge = RoundedCornerShape(6.dp),
    )
