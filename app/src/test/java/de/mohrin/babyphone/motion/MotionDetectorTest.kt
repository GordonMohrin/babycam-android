package de.mohrin.babyphone.motion

import de.mohrin.babyphone.motion.MotionFrameResult.Kind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

class MotionDetectorTest {
    private val base = Scene.background()
    private val rng = TestRandom(42)
    private var t = 10_000L

    /** Static frames 200 ms apart until the grace period is over (returns the frames used). */
    private fun settle(d: MotionDetector, base: LumaImage = this.base, sigma: Double = 2.0, rotation: Int = 0): Int {
        var frames = 0
        while (true) {
            val r = d.process(Scene.frame(base, rng, sigma), rotation, t)
            t += 200
            frames++
            if (r.kind != Kind.GRACE) return frames
            if (frames > 100) fail("grace never ended")
        }
    }

    private fun step(
        d: MotionDetector,
        obj: Pair<Int, Int>? = null,
        sigma: Double = 2.0,
        offset: Float = 0f,
        gain: Float = 1f,
    ): MotionFrameResult {
        val r = d.process(Scene.frame(base, rng, sigma, obj, offset = offset, gain = gain), atMs = t)
        t += 200
        return r
    }

    @Test
    fun graceLastsThreeSecondsAndFiveFrames() {
        val d = MotionDetector()
        assertTrue(d.isInGrace)
        // Frames at 0, 200, ..., 3000 ms: the 16th frame is the first one analysed.
        assertEquals(16, settle(d))
        assertFalse(d.isInGrace)
    }

    @Test
    fun staticNoiseNeverTriggers() {
        for (s in MotionSensitivity.entries) {
            val d = MotionDetector(s)
            settle(d, sigma = 4.0)
            var triggered = 0
            var motion = 0
            repeat(300) {
                val r = step(d, sigma = 4.0)
                if (r.kind == Kind.TRIGGERED) triggered++
                if (r.kind == Kind.MOTION) motion++
            }
            assertEquals("$s", 0, triggered)
            assertEquals("$s", 0, motion)
        }
    }

    @Test
    fun lightJumpsAreIgnored() {
        for (s in MotionSensitivity.entries) {
            val d = MotionDetector(s)
            settle(d)
            // +40: a whole-picture shift.
            assertEquals("$s", Kind.GLOBAL_CHANGE, step(d, offset = 40f).kind)
            repeat(20) { assertNotEquals("$s", Kind.TRIGGERED, step(d, offset = 40f).kind) }
            // Back to normal: another global change, never motion.
            assertEquals("$s", Kind.GLOBAL_CHANGE, step(d).kind)
            repeat(20) { assertNotEquals("$s", Kind.TRIGGERED, step(d).kind) }
            // x1.8 (light switched on).
            assertEquals("$s", Kind.GLOBAL_CHANGE, step(d, gain = 1.8f).kind)
            repeat(20) { assertFalse("$s", step(d, gain = 1.8f).isMotionFrame) }
        }
    }

    @Test
    fun slowLightRampIsFollowed() {
        val d = MotionDetector(MotionSensitivity.HIGH)
        settle(d)
        for (i in 1..100) {
            val r = step(d, offset = i.toFloat())
            assertNotEquals(Kind.TRIGGERED, r.kind)
            assertNotEquals(Kind.GLOBAL_CHANGE, r.kind)
        }
    }

    /**
     * A dark room with a bright part (lamp, IR-lit sheet: 10 / 30 / 40 % of the picture) and the
     * camera's exposure stepping or ramping by about 15 %: the bright part changes far more than
     * the rest, which an additive light compensation alone reports as motion there.
     */
    @Test
    fun exposureGainOnPictureWithBrightPartIsNotMotion() {
        for (share in listOf(0.1, 0.3, 0.4)) {
            val bright = FloatArray(4_800)
            for (y in 0 until 60) {
                for (x in 0 until 80) {
                    bright[y * 80 + x] = (if (x < 80 * share) 200f else 60f) + 8f * sin((x + y) * 0.5).toFloat()
                }
            }
            val scene = LumaImage(80, 60, bright)
            for (s in MotionSensitivity.entries) {
                val ramps = listOf(
                    List(30) { 1.15f },
                    List(30) { 0.85f },
                    (1..30).map { 1.02.pow(min(it, 10).toDouble()).toFloat() },
                )
                for (gains in ramps) {
                    val d = MotionDetector(s)
                    settle(d, base = scene)
                    for (g in gains) {
                        val r = d.process(Scene.frame(scene, rng, 2.0, gain = g), atMs = t)
                        t += 200
                        assertFalse("share $share $s gain $g", r.isMotionFrame)
                    }
                    // A real object after the exposure change is still found.
                    val kinds = (0 until 3).map { i ->
                        val k = d.process(Scene.frame(scene, rng, 2.0, 50 + i to 25, size = 12, gain = gains.last()), atMs = t).kind
                        t += 200
                        k
                    }
                    assertTrue("share $share $s: $kinds", Kind.TRIGGERED in kinds)
                }
            }
        }
    }

    @Test
    fun gainEstimate() {
        val bg = Scene.background().pixels
        assertEquals(1.2f, MotionDetector.gainEstimate(FloatArray(bg.size) { bg[it] * 1.2f }, bg)!!, 0.001f)
        assertEquals(2f, MotionDetector.gainEstimate(FloatArray(bg.size) { bg[it] * 3f }, bg)!!, 0f)
        // A nearly black picture: no estimate (only the additive model is used).
        val dark = FloatArray(4_800) { 10f }
        assertNull(MotionDetector.gainEstimate(dark, dark))
    }

    @Test
    fun largeGainStepIsAGlobalChange() {
        val d = MotionDetector(MotionSensitivity.HIGH)
        settle(d)
        assertEquals(Kind.GLOBAL_CHANGE, step(d, gain = 1.4f).kind)
    }

    @Test
    fun objectInAreaTriggersAfterPersistence() {
        val area = MotionArea(0.25, 0.25, 0.5, 0.5)
        for (s in MotionSensitivity.entries) {
            val d = MotionDetector(s, area)
            settle(d)
            val kinds = (0 until s.persistence).map { step(d, 30 + 2 * it to 25).kind }
            val expected = List(s.persistence - 1) { Kind.MOTION } + Kind.TRIGGERED
            assertEquals("$s", expected, kinds)
            // Continuing motion stays triggered.
            assertEquals("$s", Kind.TRIGGERED, step(d, 40 to 25).kind)
        }
    }

    @Test
    fun changedAndNeededCellsAreReported() {
        val d = MotionDetector(MotionSensitivity.MEDIUM, MotionArea(0.25, 0.25, 0.5, 0.5))
        settle(d)
        val r = step(d, 30 to 25)
        // 40x30 cells in the area -> max(8, ceil(1 % of 1200)) = 12.
        assertEquals(12, r.neededCells)
        assertEquals(36, r.changedCells)
        assertEquals(1_200, d.currentAreaCells)
    }

    @Test
    fun singleFrameBlipDoesNotTrigger() {
        val d = MotionDetector(area = MotionArea(0.25, 0.25, 0.5, 0.5))
        settle(d)
        assertEquals(Kind.MOTION, step(d, 30 to 25).kind)
        assertEquals(Kind.QUIET, step(d).kind)
        assertEquals(Kind.MOTION, step(d, 34 to 25).kind)
        assertEquals(Kind.QUIET, step(d).kind)
    }

    @Test
    fun wholePictureNeedsMoreCells() {
        // Whole 80x60 picture, medium: 1 % of 4800 = 48 cells; a 6x6 object is too small,
        // an 8x8 one is enough.
        val d = MotionDetector()
        settle(d)
        assertEquals(Kind.QUIET, step(d, 30 to 25).kind)
        assertEquals(Kind.QUIET, step(d, 32 to 25).kind)
        val d2 = MotionDetector()
        settle(d2)
        val a = d2.process(Scene.frame(base, rng, 2.0, 30 to 25, size = 8), atMs = t)
        t += 200
        val b = d2.process(Scene.frame(base, rng, 2.0, 32 to 25, size = 8), atMs = t)
        t += 200
        assertEquals(Kind.MOTION, a.kind)
        assertEquals(Kind.TRIGGERED, b.kind)
        assertEquals(48, b.neededCells)
    }

    @Test
    fun objectOutsideAreaDoesNotTrigger() {
        val d = MotionDetector(area = MotionArea(0.0, 0.0, 0.5, 1.0))
        settle(d)
        for (i in 0 until 20) assertEquals(Kind.QUIET, step(d, 55 + i % 10 to 20).kind)
        // The same object in the left half triggers.
        step(d, 10 to 20)
        assertEquals(Kind.TRIGGERED, step(d, 12 to 20).kind)
    }

    @Test
    fun isolatedNoiseCellsDoNotCount() {
        val d = MotionDetector(MotionSensitivity.HIGH)
        settle(d)
        // A grid of single bright cells: none has a changed 4-neighbour.
        val img = Scene.frame(base, rng)
        for (y in 0 until 60 step 4) for (x in 0 until 80 step 4) img[x, y] = 250f
        val r = d.process(img, atMs = t)
        t += 200
        assertEquals(0, r.changedCells)
        assertEquals(Kind.QUIET, r.kind)
    }

    @Test
    fun motionDuringGraceIsIgnored() {
        val d = MotionDetector(area = MotionArea(0.25, 0.25, 0.5, 0.5))
        // From the very first frame on, an object moves: nothing during grace.
        for (i in 0 until 15) assertEquals(Kind.GRACE, step(d, 25 + i to 25).kind)
        // After grace, motion triggers.
        step(d, 30 to 20)
        assertEquals(Kind.TRIGGERED, step(d, 34 to 20).kind)
    }

    @Test
    fun resetFrameGapAndPictureChangesStartGrace() {
        val d = MotionDetector(area = MotionArea(0.25, 0.25, 0.5, 0.5))
        settle(d)
        // reset(reason)
        d.reset(MotionResetReason.CAMERA_SWITCH)
        assertTrue(d.isInGrace)
        assertEquals(Kind.GRACE, step(d, 30 to 25).kind)
        assertEquals(MotionResetReason.CAMERA_SWITCH, d.lastResetReason)
        settle(d)
        assertEquals(Kind.MOTION, step(d, 30 to 25).kind)

        // A frame gap longer than 3 s.
        settle(d)
        t += 3_500
        assertEquals(Kind.GRACE, step(d, 30 to 25).kind)
        assertEquals(MotionResetReason.FRAME_GAP, d.lastResetReason)
        settle(d)

        // Grid size change (16:9 picture).
        val wide = Scene.background(80, 45)
        val r = d.process(Scene.frame(wide, rng), atMs = t)
        t += 200
        assertEquals(Kind.GRACE, r.kind)
        assertEquals(MotionResetReason.PICTURE_CHANGE, d.lastResetReason)
        settle(d, base = wide)

        // Rotation change with the same size (0 -> 180).
        val r2 = d.process(Scene.frame(wide, rng), 180, t)
        t += 200
        assertEquals(Kind.GRACE, r2.kind)
        assertEquals(MotionResetReason.PICTURE_CHANGE, d.lastResetReason)
    }

    @Test
    fun settingChangesStartGrace() {
        val d = MotionDetector()
        settle(d)
        d.setSensitivity(MotionSensitivity.HIGH)
        assertTrue(d.isInGrace)
        assertEquals(MotionResetReason.SENSITIVITY, d.lastResetReason)
        settle(d)
        d.setArea(MotionArea(0.0, 0.0, 0.5, 0.5))
        assertTrue(d.isInGrace)
        assertEquals(MotionResetReason.AREA, d.lastResetReason)
        settle(d)
        // Same values again: no restart.
        d.setArea(MotionArea(0.0, 0.0, 0.5, 0.5))
        d.setSensitivity(MotionSensitivity.HIGH)
        assertFalse(d.isInGrace)
    }

    @Test
    fun stillObjectIsAbsorbed() {
        val d = MotionDetector(area = MotionArea(0.25, 0.25, 0.5, 0.5))
        settle(d)
        // An object appears and stays: motion first, absorbed into the background later.
        var lastMotion = 0
        for (i in 0 until 400) if (step(d, 30 to 25).isMotionFrame) lastMotion = i
        assertTrue("last motion frame $lastMotion", lastMotion < 300)
        assertEquals(Kind.QUIET, step(d, 30 to 25).kind)
    }

    @Test
    fun medianAndQuickSelect() {
        assertEquals(0f, MotionDetector.median(floatArrayOf()), 0f)
        assertEquals(5f, MotionDetector.median(floatArrayOf(5f)), 0f)
        assertEquals(2f, MotionDetector.median(floatArrayOf(3f, 1f, 2f)), 0f)
        assertEquals(3f, MotionDetector.median(floatArrayOf(4f, 1f, 3f, 2f)), 0f)
        val r = TestRandom(7)
        val values = FloatArray(1001) { (r.uniform() * 100).toFloat() }
        val copy = values.copyOf()
        assertEquals(values.sorted()[500], MotionDetector.median(values), 0f)
        // The input is not reordered.
        assertTrue(copy.contentEquals(values))
    }

    @Test
    fun sensitivityTable() {
        assertEquals(MotionSensitivity.MEDIUM, MotionSensitivity.DEFAULT)
        assertEquals(28f, MotionSensitivity.LOW.threshold, 0f)
        assertEquals(18f, MotionSensitivity.MEDIUM.threshold, 0f)
        assertEquals(12f, MotionSensitivity.HIGH.threshold, 0f)
        assertEquals(120, MotionSensitivity.LOW.neededCells(4_800))
        assertEquals(48, MotionSensitivity.MEDIUM.neededCells(4_800))
        assertEquals(20, MotionSensitivity.HIGH.neededCells(4_800))
        assertEquals(4, MotionSensitivity.HIGH.neededCells(48))
        assertEquals(3, MotionSensitivity.LOW.persistence)
        assertEquals(2, MotionSensitivity.MEDIUM.persistence)
        assertEquals(2, MotionSensitivity.HIGH.persistence)
        assertEquals(MotionSensitivity.HIGH, MotionSensitivity.fromKey("high"))
        assertNull(MotionSensitivity.fromKey("extreme"))
    }
}
