package de.mohrin.babyphone.motion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The pure parts of the parent app's motion integration: frame throttle, area editor drags, debug hooks. */
class MotionAppSideTest {
    private val eps = 1e-6

    // --- frame gate ---

    @Test
    fun gateLetsOneFramePerIntervalThrough() {
        val g = MotionFrameGate(200)
        assertTrue(g.tryAcquire(1_000))
        g.release()
        assertFalse(g.tryAcquire(1_100))
        assertFalse(g.tryAcquire(1_199))
        assertTrue(g.tryAcquire(1_200))
        g.release()
    }

    @Test
    fun gateKeepsAtMostOneAnalysisInFlight() {
        val g = MotionFrameGate(200)
        assertTrue(g.tryAcquire(0))
        assertTrue(g.inFlight)
        // Interval passed, but the previous analysis is still running: dropped and counted.
        assertFalse(g.tryAcquire(500))
        assertEquals(1L, g.droppedBusy)
        g.release()
        assertFalse(g.inFlight)
        assertTrue(g.tryAcquire(600))
    }

    @Test
    fun gateResetTakesTheNextFrameAtOnce() {
        val g = MotionFrameGate(200)
        assertTrue(g.tryAcquire(1_000))
        g.release()
        g.reset()
        assertTrue(g.tryAcquire(1_050))
    }

    // --- area editor drags (picture 400x300 at (50, 100)) ---

    private val pic = MotionRect(50.0, 100.0, 400.0, 300.0)
    private val left = MotionArea(0.0, 0.0, 0.5, 1.0)

    private fun drag(start: MotionArea, x: Double, y: Double) = MotionAreaDrag(pic, start, x, y, handleRadius = 20.0, slop = 8.0)

    private fun assertArea(expected: MotionArea, actual: MotionArea?) {
        assertNotNull(actual)
        assertEquals(expected.x, actual!!.x, eps)
        assertEquals(expected.y, actual.y, eps)
        assertEquals(expected.w, actual.w, eps)
        assertEquals(expected.h, actual.h, eps)
    }

    @Test
    fun aTapOrSmallJitterNeverChangesTheArea() {
        val d = drag(left, 150.0, 250.0)
        assertEquals(MotionAreaDrag.Mode.MOVE, d.mode)
        assertNull(d.moveTo(155.0, 254.0))
        assertNull(d.moveTo(150.0, 250.0))
        // Outside the rectangle (would draw a new one): still nothing within the slop.
        val n = drag(left, 400.0, 250.0)
        assertEquals(MotionAreaDrag.Mode.NEW, n.mode)
        assertNull(n.moveTo(405.0, 245.0))
    }

    @Test
    fun cornerHandleResizesWithTheOppositeCornerFixed() {
        // Bottom-right corner of the left half is at (250, 400).
        val d = drag(left, 245.0, 395.0)
        assertEquals(MotionAreaDrag.Mode.CORNER_BR, d.mode)
        assertArea(MotionArea(0.0, 0.0, 0.25, 0.5), d.moveTo(150.0, 250.0))
        // Top-left corner at (50, 100).
        val t = drag(left, 55.0, 105.0)
        assertEquals(MotionAreaDrag.Mode.CORNER_TL, t.mode)
        assertArea(MotionArea(0.25, 0.5, 0.25, 0.5), t.moveTo(150.0, 250.0))
    }

    @Test
    fun cornerDraggedPastTheOtherSideFlipsAndKeepsTheMinimumSize() {
        val d = drag(left, 250.0, 400.0)
        // Exactly onto the opposite corner: the minimum size remains.
        val a = d.moveTo(50.0, 100.0)!!
        assertEquals(MotionConfig.MIN_REGION_SIDE, a.w, eps)
        assertEquals(MotionConfig.MIN_REGION_SIDE, a.h, eps)
    }

    @Test
    fun dragInsideMovesAndStaysInThePicture() {
        val d = drag(left, 150.0, 250.0)
        assertArea(MotionArea(0.25, 0.0, 0.5, 1.0), d.moveTo(250.0, 250.0))
        // Far to the right: stops at the edge.
        assertArea(MotionArea(0.5, 0.0, 0.5, 1.0), d.moveTo(900.0, 250.0))
        // Up/down: the full-height area cannot move vertically.
        assertArea(MotionArea(0.0, 0.0, 0.5, 1.0), d.moveTo(150.0, 50.0))
    }

    @Test
    fun dragOutsideDrawsANewRectangleClampedToThePicture() {
        val d = drag(left, 350.0, 175.0) // x 0.75, y 0.25
        assertEquals(MotionAreaDrag.Mode.NEW, d.mode)
        assertArea(MotionArea(0.75, 0.25, 0.25, 0.5), d.moveTo(1_000.0, 325.0))
        // Upwards and to the left of the start works too.
        assertArea(MotionArea(0.5, 0.0, 0.25, 0.25), d.moveTo(250.0, 0.0))
    }

    @Test
    fun withTheWholePictureEveryDragDrawsANewRectangle() {
        val d = drag(MotionArea.WHOLE, 52.0, 102.0) // on the whole picture's corner
        assertEquals(MotionAreaDrag.Mode.NEW, d.mode)
        assertArea(MotionArea(0.005, 0.0066666667, 0.495, 0.4933333333), d.moveTo(250.0, 250.0))
    }

    // --- debug hooks ---

    @Test
    fun debugAreaParsing() {
        assertEquals(MotionArea.WHOLE, MotionDebugArgs.parseArea("full"))
        assertEquals(MotionArea(0.0, 0.0, 0.5, 1.0), MotionDebugArgs.parseArea("0,0,0.5,1"))
        assertArea(MotionArea(0.1, 0.2, 0.3, 0.4), MotionDebugArgs.parseArea(" 0.1, 0.2, 0.3, 0.4 "))
        assertNull(MotionDebugArgs.parseArea("0,0,1"))
        assertNull(MotionDebugArgs.parseArea("a,b,c,d"))
        assertNull(MotionDebugArgs.parseArea("0,0,0,1"))
        assertNull(MotionDebugArgs.parseArea(null))
    }

    @Test
    fun debugEditChangesOnlyWhatIsGiven() {
        val base = MotionSettings(enabled = false, sensitivity = MotionSensitivity.MEDIUM, area = MotionArea(0.0, 0.0, 0.5, 1.0))
        val on = MotionDebugArgs.apply(base, true, null, null)
        assertTrue(on.enabled)
        assertEquals(MotionSensitivity.MEDIUM, on.sensitivity)
        assertEquals(base.area, on.area)
        val high = MotionDebugArgs.apply(on, null, "HIGH", "full")
        assertTrue(high.enabled)
        assertEquals(MotionSensitivity.HIGH, high.sensitivity)
        assertNull(high.area)
        // Invalid values change nothing.
        assertEquals(high, MotionDebugArgs.apply(high, null, "loud", "x"))
    }
}
