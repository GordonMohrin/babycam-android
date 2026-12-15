package de.mohrin.babyphone.light

import de.mohrin.babyphone.lookback.Yuv
import de.mohrin.babyphone.protocol.CameraLight
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BrightnessSummaryTest {
    private fun light(level: Int, ev: Double = 0.0, lowLight: Boolean = false, minFps: Int = 15, night: Boolean = false, control: Boolean = true) =
        CameraLight(level, control, ev, 2.0, lowLight, minFps, 30, night)

    @Test
    fun autoWhenNothingIsChanged() {
        val s = BrightnessSummaries.summarize(0, true, light(0), 1.0)
        assertTrue(s.auto)
        assertFalse(s.waiting)
    }

    @Test
    fun cameraLowLightAndDisplayGainTogether() {
        val s = BrightnessSummaries.summarize(7, true, light(6, ev = 2.0, lowLight = true, minFps = 3, night = true), 1.5)
        assertFalse(s.auto)
        assertEquals(2.0, s.cameraEv, 1e-9)
        assertTrue(s.lowLight)
        assertEquals(3, s.minFps)
        assertTrue(s.night)
        assertEquals(1.5, s.displayGain, 1e-9)
        assertFalse(s.waiting)
        assertFalse(s.cameraAtLimit)
    }

    @Test
    fun waitingUntilTheBabyConfirmsTheLevel() {
        val s = BrightnessSummaries.summarize(3, true, light(1, ev = 0.5), 1.0)
        assertTrue(s.waiting)
        assertEquals(0.5, s.cameraEv, 1e-9) // shows what is really in effect
        assertTrue(BrightnessSummaries.summarize(3, true, null, 1.0).waiting)
    }

    @Test
    fun cameraAtItsLimitWhenLowLightIsNotPossible() {
        val s = BrightnessSummaries.summarize(5, true, light(5, ev = 2.0, lowLight = false), 1.0)
        assertTrue(s.cameraAtLimit)
        assertFalse(s.lowLight)
    }

    @Test
    fun oldBabyOrFixedCameraMeansDisplayOnly() {
        val old = BrightnessSummaries.summarize(5, false, null, 2.0)
        assertTrue(old.cameraNotAdjustable)
        assertFalse(old.waiting)
        assertEquals(2.0, old.displayGain, 1e-9)
        val fixed = BrightnessSummaries.summarize(5, true, light(5, control = false), 2.0)
        assertTrue(fixed.cameraNotAdjustable)
        assertTrue(BrightnessSummaries.summarize(0, false, null, 1.0).auto)
    }

    @Test
    fun formatting() {
        assertEquals("+2", BrightnessSummaries.formatEv(2.0))
        assertEquals("+1.5", BrightnessSummaries.formatEv(1.5))
        assertEquals("+0.67", BrightnessSummaries.formatEv(2.0 / 3))
        assertEquals("1.5", BrightnessSummaries.formatGain(1.5))
        assertEquals("3", BrightnessSummaries.formatGain(3.0))
    }

    @Test
    fun meanLumaSamplesTheYPlane() {
        val w = 64
        val h = 48
        val data = ByteArray(Yuv.nv21Size(w, h)) { 0 }
        for (i in 0 until w * h) data[i] = 200.toByte()
        assertEquals(200, Yuv.meanLuma(data, w, h))
        // Chroma does not count
        for (i in w * h until data.size) data[i] = 0
        assertEquals(200, Yuv.meanLuma(data, w, h))
        assertEquals(-1, Yuv.meanLuma(ByteArray(10), w, h))
    }
}
