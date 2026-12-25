package io.wutz.apollo.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color

/**
 * Content color on [ColorScheme.scrim]. Some presets keep a black scrim in light mode and others a light one, so the
 * scrim does not follow `surface`: take whichever of the two surface content colors stands out from it.
 */
internal val ColorScheme.onScrim: Color
    get() =
        if (onSurface.contrastWith(scrim) >= inverseOnSurface.contrastWith(scrim)) onSurface else inverseOnSurface
