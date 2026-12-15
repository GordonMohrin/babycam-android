package de.mohrin.babyphone.light

import de.mohrin.babyphone.rtc.SYNTHETIC_CAPS
import de.mohrin.babyphone.rtc.SyntheticLight
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BrightnessTest {
    private val eps = 1e-9

    @Test
    fun cameraLevelIsTheSliderCappedAtSix() {
        assertEquals(listOf(0, 1, 2, 3, 4, 5, 6, 6, 6, 6, 6), (0..10).map { Brightness.cameraLevel(it) })
        assertEquals(0, Brightness.cameraLevel(-3))
        assertEquals(6, Brightness.cameraLevel(99))
    }

    @Test
    fun displayGainOnlyAboveTheCameraRangeWhenTheCameraFollows() {
        val g = (0..10).map { Brightness.displayGain(it, cameraControl = true) }
        assertEquals(listOf(1.0, 1.0, 1.0, 1.0, 1.0, 1.0, 1.0, 1.5, 2.0, 2.5, 3.0), g)
    }

    @Test
    fun displayGainOverTheWholeSliderWithoutCameraControl() {
        val g = (0..10).map { Brightness.displayGain(it, cameraControl = false) }
        assertEquals(1.0, g[0], eps)
        assertEquals(1.2, g[1], eps)
        assertEquals(2.0, g[5], eps)
        assertEquals(3.0, g[10], eps)
        assertTrue(g.zipWithNext().all { (a, b) -> b > a })
        assertEquals(Brightness.MAX_DISPLAY_GAIN, Brightness.displayGain(42, false), eps)
    }

    @Test
    fun adoptSliderFollowsAnotherParentButKeepsTheOwnDigitalPart() {
        assertEquals(3, Brightness.adoptSlider(0, 3))
        assertEquals(0, Brightness.adoptSlider(8, 0))
        assertEquals(5, Brightness.adoptSlider(9, 5))
        // camera at the top level on both: our display gain (slider 9) stays
        assertEquals(9, Brightness.adoptSlider(9, 6))
        assertEquals(6, Brightness.adoptSlider(2, 6))
        // same camera level: unchanged
        assertEquals(10, Brightness.adoptSlider(10, 6))
        assertEquals(4, Brightness.adoptSlider(4, 4))
        assertEquals(6, Brightness.adoptSlider(1, 99))
    }

    @Test
    fun normalFpsIsWebRtcsChoice() {
        // [15,15] beats [7,30] (penalty 36000 vs 42000), as in CameraEnumerationAndroid.
        assertEquals(FpsRange(15, 15), Brightness.normalFps(SYNTHETIC_CAPS.fpsRanges))
        assertEquals(36_000, Brightness.webrtcPenalty(FpsRange(15, 15), 15))
        assertEquals(42_000, Brightness.webrtcPenalty(FpsRange(7, 30), 15))
        // A low minimum with max 15 is WebRTC's favourite (it already allows long exposures).
        assertEquals(FpsRange(7, 15), Brightness.normalFps(listOf(FpsRange(15, 15), FpsRange(7, 15), FpsRange(30, 30))))
        assertNull(Brightness.normalFps(emptyList()))
    }

    @Test
    fun lowLightFpsPrefersAtLeastFiveThenTheLowest() {
        val ranges = SYNTHETIC_CAPS.fpsRanges
        val normal = Brightness.normalFps(ranges)
        assertEquals(FpsRange(5, 30), Brightness.lowLightFps(5, ranges, normal))
        assertEquals(FpsRange(3, 30), Brightness.lowLightFps(6, ranges, normal))
        // Only ranges below 5: level 5 takes the gentlest of them.
        val low = listOf(FpsRange(15, 15), FpsRange(2, 15), FpsRange(4, 15))
        assertEquals(FpsRange(4, 15), Brightness.lowLightFps(5, low, FpsRange(15, 15)))
        assertEquals(FpsRange(2, 15), Brightness.lowLightFps(6, low, FpsRange(15, 15)))
        // Tie on the minimum: the maximum closest to 15.
        val tie = listOf(FpsRange(15, 15), FpsRange(5, 30), FpsRange(5, 15))
        assertEquals(FpsRange(5, 15), Brightness.lowLightFps(5, tie, FpsRange(15, 15)))
    }

    @Test
    fun lowLightIsNullWhenTheCameraIsAtItsLimit() {
        // Normal already uses the lowest minimum: nothing to gain.
        val ranges = listOf(FpsRange(15, 15), FpsRange(7, 15), FpsRange(30, 30))
        assertNull(Brightness.lowLightFps(6, ranges, Brightness.normalFps(ranges)))
        val t = Brightness.tuning(6, LightCaps(-6, 6, 1.0 / 3, ranges, nightScene = false))
        assertFalse(t.lowLight)
        assertEquals(FpsRange(7, 15), t.fps)
        assertEquals(2.0, t.ev, eps)
    }

    @Test
    fun tuningOfAllLevelsOnTheSyntheticCamera() {
        val t = (0..6).map { Brightness.tuning(it, SYNTHETIC_CAPS) }
        // +2 EV in 1/3 steps: levels 1..4 = 0.5 / 1 / 1.5 / 2 EV -> rounded to whole steps
        assertEquals(listOf(0, 2, 3, 5, 6, 6, 6), t.map { it.compSteps })
        assertEquals(2.0, t[4].ev, eps)
        assertEquals(listOf(false, false, false, false, false, true, true), t.map { it.lowLight })
        assertEquals(List(5) { FpsRange(15, 15) } + listOf(FpsRange(5, 30), FpsRange(3, 30)), t.map { it.fps })
        assertEquals(listOf(false, false, false, false, false, false, true), t.map { it.night })
        assertEquals((0..6).toList(), t.map { it.level })
        assertEquals(Brightness.tuning(6, SYNTHETIC_CAPS), Brightness.tuning(99, SYNTHETIC_CAPS))
        assertEquals(Brightness.tuning(0, SYNTHETIC_CAPS), Brightness.tuning(-1, SYNTHETIC_CAPS))
    }

    @Test
    fun compensationIsCappedAtThreeEvAndFollowsTheStep() {
        // +4 EV in 1/6 steps (24 steps): capped at +3 EV = 18 steps
        val big = LightCaps(-24, 24, 1.0 / 6, listOf(FpsRange(15, 30)), false)
        assertEquals(listOf(0, 5, 9, 14, 18, 18, 18), (0..6).map { Brightness.tuning(it, big).compSteps })
        // +2 EV in 1/6 steps
        val pixel = LightCaps(-12, 12, 1.0 / 6, listOf(FpsRange(15, 30)), false)
        assertEquals(6, Brightness.tuning(2, pixel).compSteps)
        assertEquals(1.0, Brightness.tuning(2, pixel).ev, eps)
        // No compensation at all: steps stay 0
        val none = LightCaps(0, 0, 0.0, listOf(FpsRange(15, 30)), false)
        assertEquals(0, Brightness.tuning(4, none).compSteps)
        assertEquals(0.0, Brightness.tuning(4, none).ev, eps)
        // No fps ranges (unknown camera): fps left alone
        assertNull(Brightness.tuning(5, LightCaps.NONE).fps)
        assertFalse(Brightness.tuning(5, LightCaps.NONE).lowLight)
    }

    @Test
    fun nightSceneOnlyAtTheTopLevelAndCountsAsLowLight() {
        val caps = LightCaps(-6, 6, 1.0 / 3, listOf(FpsRange(15, 15)), nightScene = true)
        assertFalse(Brightness.tuning(5, caps).night)
        val top = Brightness.tuning(6, caps)
        assertTrue(top.night)
        assertTrue(top.lowLight)
        assertEquals(FpsRange(15, 15), top.fps)
    }

    @Test
    fun videoStaleThresholdFollowsTheLowLightFrameRate() {
        assertEquals(2_000L, Brightness.videoStaleMs(false, 3))
        assertEquals(2_000L, Brightness.videoStaleMs(true, 15))
        assertEquals(2_200L, Brightness.videoStaleMs(true, 5))
        assertEquals(3_000L, Brightness.videoStaleMs(true, 3))
        assertEquals(7_000L, Brightness.videoStaleMs(true, 1))
        assertEquals(4_000L, Brightness.videoStaleMs(true, -1))
    }

    @Test
    fun closestSizeAndFpsUnitFactorLikeWebRtc() {
        val sizes = listOf(1920 to 1080, 1280 to 720, 640 to 480, 320 to 240, 720 to 480)
        assertEquals(640 to 480, Brightness.closestSize(sizes, 640, 480))
        assertEquals(720 to 480, Brightness.closestSize(listOf(1280 to 720, 720 to 480), 640, 480))
        assertNull(Brightness.closestSize(emptyList(), 640, 480))
        assertEquals(1, Brightness.fpsUnitFactor(listOf(15, 30)))
        assertEquals(1000, Brightness.fpsUnitFactor(listOf(15_000, 30_000)))
    }

    @Test
    fun displayBoostCurve() {
        assertEquals(0.0, DisplayBoost.curve(0.0, 2.0), eps)
        assertEquals(1.0, DisplayBoost.curve(1.0, 3.0), eps)
        assertEquals(0.19, DisplayBoost.curve(0.1, 2.0), 1e-9) // dark parts about x gain
        assertEquals(0.75, DisplayBoost.curve(0.5, 2.0), 1e-9)
        assertEquals(0.3, DisplayBoost.curve(0.3, 1.0), eps) // gain 1 = unchanged
        assertEquals(0.3, DisplayBoost.curve(0.3, 0.5), eps) // never darker
        val lut = DisplayBoost.lut(1.5)
        assertEquals(0, lut[0])
        assertEquals(255, lut[255])
        assertTrue((1..255).all { lut[it] >= lut[it - 1] && lut[it] >= it })
        assertArrayEquals(IntArray(256) { it }, DisplayBoost.lut(1.0))
    }

    @Test
    fun displayBoostOnArgbPixelsKeepsAlpha() {
        val lut = DisplayBoost.lut(2.0)
        val px = intArrayOf(0x80102030.toInt(), 0xFF000000.toInt(), 0xFFFFFFFF.toInt())
        DisplayBoost.applyArgb(px, lut)
        assertEquals(0x80, px[0] ushr 24)
        assertEquals(lut[0x10], (px[0] shr 16) and 0xff)
        assertEquals(lut[0x20], (px[0] shr 8) and 0xff)
        assertEquals(lut[0x30], px[0] and 0xff)
        assertEquals(0xFF000000.toInt(), px[1])
        assertEquals(0xFFFFFFFF.toInt(), px[2])
    }

    @Test
    fun syntheticSourceSimulatesExposureAndFrameRate() {
        val t = (0..6).map { Brightness.tuning(it, SYNTHETIC_CAPS) }
        assertEquals(1.0, SyntheticLight.factor(t[0]), eps)
        assertEquals(4.0, SyntheticLight.factor(t[4]), eps) // +2 EV
        assertEquals(12.0, SyntheticLight.factor(t[5]), eps) // +2 EV, 15/5 longer exposure
        assertEquals(30.0, SyntheticLight.factor(t[6]), eps) // +2 EV, 15/3, night x1.5
        assertEquals(listOf(15, 15, 15, 15, 15, 5, 3), t.map { SyntheticLight.deliveredFps(it) })
        assertTrue(t.zipWithNext().all { (a, b) -> SyntheticLight.factor(b) >= SyntheticLight.factor(a) })
    }
}
