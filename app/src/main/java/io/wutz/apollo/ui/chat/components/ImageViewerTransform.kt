package io.wutz.apollo.ui.chat.components

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset

/**
 * Zoom and position of the image in [ImageViewerContent]. Zoomed in, the image pans freely. At its normal size it only
 * follows a downward one-finger drag, which closes the viewer after [DISMISS_DISTANCE_PX] and otherwise springs back.
 */
internal class ImageViewerTransform {
    var scale by mutableFloatStateOf(1f)
        private set
    var offsetX by mutableFloatStateOf(0f)
        private set
    var offsetY by mutableFloatStateOf(0f)
        private set

    /** True once the current gesture has zoomed or panned a zoomed image; it can no longer close the viewer. */
    private var isZoomGesture = false

    /** Applies one gesture step and returns true when it closes the viewer. */
    fun onGesture(
        pan: Offset,
        zoom: Float,
    ): Boolean {
        if (zoom != 1f || scale > 1f) isZoomGesture = true
        scale = (scale * zoom).coerceIn(1f, MAX_SCALE)
        if (scale > 1f) {
            offsetX += pan.x
            offsetY += pan.y
            return false
        }
        offsetX = 0f
        offsetY = if (isZoomGesture) 0f else (offsetY + pan.y).coerceAtLeast(0f)
        return offsetY > DISMISS_DISTANCE_PX
    }

    /** All fingers are up: a drag that did not close the viewer puts the image back. */
    fun onGestureEnd() {
        isZoomGesture = false
        if (scale <= 1f) offsetY = 0f
    }

    private companion object {
        const val MAX_SCALE = 5f
        const val DISMISS_DISTANCE_PX = 120f
    }
}
