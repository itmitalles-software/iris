package io.wutz.apollo.ui.chat.components

import androidx.compose.ui.geometry.Offset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ImageViewerTransformTest {
    private val transform = ImageViewerTransform()

    @Test
    fun `a downward drag at normal size closes the viewer`() {
        assertFalse(transform.onGesture(Offset(0f, 100f), 1f))
        assertEquals(100f, transform.offsetY)
        assertTrue(transform.onGesture(Offset(0f, 30f), 1f))
    }

    @Test
    fun `a short drag springs back and does not add up with the next one`() {
        assertFalse(transform.onGesture(Offset(0f, 100f), 1f))
        transform.onGestureEnd()
        assertEquals(0f, transform.offsetY)
        assertFalse(transform.onGesture(Offset(0f, 100f), 1f))
    }

    @Test
    fun `an upward or sideways swipe at normal size leaves the image in place`() {
        assertFalse(transform.onGesture(Offset(40f, -300f), 1f))
        assertEquals(0f, transform.offsetX)
        assertEquals(0f, transform.offsetY)
    }

    @Test
    fun `zooming out after panning down recenters the image without closing`() {
        transform.onGesture(Offset.Zero, 3f)
        assertFalse(transform.onGesture(Offset(20f, 400f), 1f))
        assertEquals(400f, transform.offsetY)
        transform.onGestureEnd()
        assertEquals("a zoomed image stays where it was panned to", 400f, transform.offsetY)

        assertFalse(transform.onGesture(Offset(0f, 10f), 0.1f))
        assertEquals(1f, transform.scale)
        assertEquals(0f, transform.offsetX)
        assertEquals(0f, transform.offsetY)
        // The remaining finger moves on: still the same gesture.
        assertFalse(transform.onGesture(Offset(0f, 200f), 1f))

        transform.onGestureEnd()
        assertTrue(transform.onGesture(Offset(0f, 130f), 1f))
    }

    @Test
    fun `pinching at normal size never closes the viewer`() {
        assertFalse(transform.onGesture(Offset(0f, 200f), 0.9f))
        assertEquals(0f, transform.offsetY)
    }
}
