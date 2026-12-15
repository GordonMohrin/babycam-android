package de.mohrin.babyphone.parent

import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoZoomTest {
    private val identity = floatArrayOf(1f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 1f)

    @After
    fun tearDown() = VideoZoom.reset()

    /** Texture coordinate (x, y-up) of quad point (u, v) through a column-major matrix. */
    private fun map(m: FloatArray, u: Float, v: Float) =
        Pair(m[0] * u + m[4] * v + m[12], m[1] * u + m[5] * v + m[13])

    @Test
    fun notZoomedLeavesTheMatrixAlone() {
        assertFalse(Zoom().zoomed)
        assertSame(identity, Zoom().applyTo(identity))
    }

    @Test
    fun pinchKeepsThePointUnderTheFingers() {
        // Pinch ×2 with the fingers at the top-left quarter point of the view.
        val z = Zoom().transform(2f, 0.25f, 0.25f, 0f, 0f)
        assertEquals(2f, z.scale, 1e-5f)
        // Picture point under the focus after zooming: c + (f - 0.5) / s must still be 0.25.
        assertEquals(0.25f, z.cx + (0.25f - 0.5f) / z.scale, 1e-5f)
        assertEquals(0.25f, z.cy + (0.25f - 0.5f) / z.scale, 1e-5f)
    }

    @Test
    fun scaleIsLimitedAndNeverBelowTheWholePicture() {
        assertEquals(Zoom.MAX_SCALE, Zoom().transform(100f, 0.5f, 0.5f, 0f, 0f).scale, 1e-5f)
        assertEquals(1f, Zoom(2f).transform(0.1f, 0.5f, 0.5f, 0f, 0f).scale, 1e-5f)
        assertFalse(Zoom(2f).transform(0.1f, 0.9f, 0.9f, 0f, 0f).zoomed)
        // Back at 1×, the centre is the middle again (nothing outside the picture).
        val back = Zoom(2f, 0.3f, 0.7f).transform(0.5f, 0.1f, 0.1f, 0f, 0f)
        assertEquals(0.5f, back.cx, 1e-5f)
        assertEquals(0.5f, back.cy, 1e-5f)
    }

    @Test
    fun dragMovesThePictureWithTheFingerAndStopsAtTheEdge() {
        val z = Zoom(2f) // shows 0.25 … 0.75
        val moved = z.transform(1f, 0.5f, 0.5f, 0.1f, 0f) // finger 10 % of the view to the right
        assertEquals(0.45f, moved.cx, 1e-5f) // picture follows the finger: we look further left
        val edge = z.transform(1f, 0.5f, 0.5f, 5f, -5f)
        assertEquals(0.25f, edge.cx, 1e-5f) // left edge of the picture at the left edge of the view
        assertEquals(0.75f, edge.cy, 1e-5f) // bottom edge
    }

    @Test
    fun brokenInputDoesNotBreakTheZoom() {
        val z = Zoom(2f).transform(Float.NaN, Float.NaN, Float.POSITIVE_INFINITY, Float.NaN, 0f)
        assertEquals(2f, z.scale, 1e-5f)
        assertEquals(0.5f, z.cx, 1e-5f)
        assertEquals(0.5f, z.cy, 1e-5f)
        assertEquals(1f, Zoom(Float.NaN).clamped().scale, 1e-5f)
        assertEquals(1f, Zoom().transform(0f, 0.5f, 0.5f, 0f, 0f).scale, 1e-5f)
    }

    @Test
    fun doubleTapTogglesBetweenWholePictureAndZoomAtTheTap() {
        val z = Zoom().toggleAt(0.9f, 0.1f)
        assertEquals(Zoom.DOUBLE_TAP_SCALE, z.scale, 1e-5f)
        assertEquals(0.75f, z.cx, 1e-5f) // clamped: right edge
        assertEquals(0.25f, z.cy, 1e-5f) // top edge
        assertEquals(Zoom(), z.toggleAt(0.5f, 0.5f))
    }

    @Test
    fun matrixShowsTheVisiblePartWithYUp() {
        // 2× on the top-left quarter: centre (0.25, 0.25) in screen coordinates (y down).
        val m = Zoom(2f, 0.25f, 0.25f).applyTo(identity)
        // Quad bottom-left (0, 0) → picture x 0, y-up 0.5 (= screen y 0.5).
        val (x0, y0) = map(m, 0f, 0f)
        assertEquals(0f, x0, 1e-5f)
        assertEquals(0.5f, y0, 1e-5f)
        // Quad top-right (1, 1) → picture x 0.5, y-up 1 (= top of the picture).
        val (x1, y1) = map(m, 1f, 1f)
        assertEquals(0.5f, x1, 1e-5f)
        assertEquals(1f, y1, 1e-5f)
    }

    @Test
    fun zoomComesBeforeTheFrameTransform() {
        // A frame transform that flips y (like many OES textures): tex = (x, 1 - y).
        val flip = floatArrayOf(1f, 0f, 0f, 0f, 0f, -1f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 1f, 0f, 1f)
        val m = Zoom(2f, 0.25f, 0.25f).applyTo(flip)
        val (x, y) = map(m, 1f, 1f) // top-right of the view
        assertEquals(0.5f, x, 1e-5f)
        assertEquals(0f, y, 1e-5f) // 1 - 1: the flip applies after the zoom
    }

    @Test
    fun multiplyMatchesTheColumnMajorLayout() {
        val a = FloatArray(16) { it.toFloat() }
        assertArrayEquals(a, Zoom.multiply(a, identity), 1e-6f)
        assertArrayEquals(a, Zoom.multiply(identity, a), 1e-6f)
    }

    @Test
    fun sessionHolderUpdatesAndResets() {
        VideoZoom.update { it.transform(3f, 0.5f, 0.5f, 0f, 0f) }
        assertTrue(VideoZoom.current.zoomed)
        assertEquals(VideoZoom.current, VideoZoom.state.value)
        VideoZoom.reset()
        assertEquals(Zoom(), VideoZoom.current)
        assertEquals(Zoom(), VideoZoom.state.value)
    }

    @Test
    fun viewFractionsFollowTheZoom() {
        val z = Zoom()
        assertEquals(0.25f, z.viewX(0.25f), 1e-6f)
        assertEquals(0.75f, z.viewY(0.75f), 1e-6f)
        // 2x on the top-left quarter: its centre (0.25, 0.25) is in the middle of the view.
        val q = Zoom(2f, 0.25f, 0.25f)
        assertEquals(0.5f, q.viewX(0.25f), 1e-6f)
        assertEquals(0.5f, q.viewY(0.25f), 1e-6f)
        assertEquals(0f, q.viewX(0f), 1e-6f)
        assertEquals(1f, q.viewY(0.5f), 1e-6f)
        // The right half of the picture is outside the view.
        assertTrue(q.viewX(0.6f) > 1f)
    }
}
