package de.mohrin.babyphone.light

import de.mohrin.babyphone.protocol.CameraLight
import de.mohrin.babyphone.rtc.OwnCapturerPolicy
import de.mohrin.babyphone.rtc.SYNTHETIC_CAPS
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Fixes after the review of the brightness control (0.2.3). */
class BrightnessReviewFixesTest {
    // --- control only when the camera can change something ---

    @Test
    fun aCameraWithoutCompensationLowerFpsOrNightModeIsNotAdjustable() {
        // LEGACY-like: compensation 0..0, only fixed ranges, no night scene.
        val legacy = LightCaps(0, 0, 0.0, listOf(FpsRange(15, 15), FpsRange(30, 30)), nightScene = false)
        assertFalse(legacy.adjustable)
        assertFalse(LightCaps.NONE.adjustable)
        // Any one of the three is enough.
        assertTrue(LightCaps(-6, 6, 1.0 / 3, listOf(FpsRange(15, 15)), false).adjustable)
        assertTrue(LightCaps(0, 0, 0.0, listOf(FpsRange(15, 15), FpsRange(5, 30)), false).adjustable)
        // WebRTC itself already picks the low-minimum range (5-15) normally: nothing lower to offer.
        assertFalse(LightCaps(0, 0, 0.0, listOf(FpsRange(15, 15), FpsRange(5, 15)), false).adjustable)
        assertTrue(LightCaps(0, 0, 0.0, listOf(FpsRange(15, 15)), nightScene = true).adjustable)
        assertTrue(SYNTHETIC_CAPS.adjustable)
        // Negative compensation only does not brighten.
        assertFalse(LightCaps(-6, 0, 1.0 / 3, listOf(FpsRange(15, 15)), false).adjustable)
    }

    @Test
    fun withoutControlTheWholeSliderIsDigital() {
        // What the parent does with control=false (now also for a non-adjustable camera).
        assertEquals(1.8, Brightness.displayGain(4, cameraControl = false), 1e-9)
        assertEquals(1.0, Brightness.displayGain(4, cameraControl = true), 1e-9)
    }

    // --- exact fps ranges on x1000 devices ---

    @Test
    fun fpsRangesOfX1000DevicesAreRequestedExactlyAsListed() {
        val r = FpsRange.ofCamera(7500, 30000, 1000)
        assertEquals(7, r.min)
        assertEquals(30, r.max)
        assertEquals(7500 to 30000, r.cameraUnits(1000))
        assertEquals(29970 to 29970, FpsRange.ofCamera(29970, 29970, 1000).cameraUnits(1000))
        // Factor 1 is lossless both ways.
        assertEquals(5 to 30, FpsRange.ofCamera(5, 30, 1).cameraUnits(1))
        assertEquals(FpsRange(5, 30), FpsRange.ofCamera(5, 30, 1))
        // A minimum below 1 fps is not lost (it was 0 and filtered out before).
        val sub = FpsRange.ofCamera(500, 30000, 1000)
        assertEquals(1, sub.min)
        assertEquals(500 to 30000, sub.cameraUnits(1000))
        val ranges = listOf(FpsRange.ofCamera(15000, 15000, 1000), sub)
        assertEquals(sub, Brightness.lowLightFps(6, ranges, FpsRange(15, 15)))
    }

    @Test
    fun selectionUsesTheExactValues() {
        // 7.5 fps is above 5 and below the normal 15: the low-light choice, requested as 7500.
        val ranges = listOf(FpsRange.ofCamera(15000, 15000, 1000), FpsRange.ofCamera(7500, 30000, 1000), FpsRange.ofCamera(30000, 30000, 1000))
        val t = Brightness.tuning(5, LightCaps(0, 0, 0.0, ranges, false))
        assertTrue(t.lowLight)
        assertEquals(7500 to 30000, t.fps!!.cameraUnits(1000))
        // WebRTC's penalty in exact 1/1000 fps.
        assertEquals(7500 + 2 * 0, Brightness.webrtcPenalty(FpsRange.ofCamera(7500, 15000, 1000), 15))
    }

    // --- a rejoining parent does not overwrite another parent's change ---

    @Test
    fun syncAfterHello() {
        // Same level: nothing to do.
        assertEquals(Brightness.LightSync.IN_SYNC, Brightness.syncAfterHello(6, false, 6, 12))
        assertEquals(Brightness.LightSync.IN_SYNC, Brightness.syncAfterHello(9, false, 6, 12)) // slider 9 = camera 6
        // Fresh install / never touched (0) while another parent set 6: take it over.
        assertEquals(Brightness.LightSync.ADOPT, Brightness.syncAfterHello(0, false, 6, 3))
        // Reconnect after a Wi-Fi blip, someone changed it meanwhile: take it over.
        assertEquals(Brightness.LightSync.ADOPT, Brightness.syncAfterHello(4, false, 2, 5))
        // The baby restarted (no request since): re-send ours.
        assertEquals(Brightness.LightSync.SEND_OWN, Brightness.syncAfterHello(4, false, 0, 0))
        // Changed on this phone while away: ours is the newest.
        assertEquals(Brightness.LightSync.SEND_OWN, Brightness.syncAfterHello(4, true, 2, 5))
        // Older baby without seq: as before (send ours).
        assertEquals(Brightness.LightSync.SEND_OWN, Brightness.syncAfterHello(4, false, 2, -1))
    }

    // --- the own capturer is not given up for transient trouble ---

    @Test
    fun onlyFailuresThatSpeakAgainstTheOwnCapturerCount() {
        val p = OwnCapturerPolicy
        // Camera in use / disconnected while opening / device error before the session: transient.
        assertFalse(p.countsAsFailure(ownCapturer = true, gotFrame = false, incompatible = false, sessionStarted = false, noFrameTimeout = false))
        // Watchdog before the session ever started (slow open, camera busy): transient.
        assertFalse(p.countsAsFailure(true, false, false, sessionStarted = false, noFrameTimeout = true))
        // Session refused / request refused: counts.
        assertTrue(p.countsAsFailure(true, false, incompatible = true, sessionStarted = false, noFrameTimeout = false))
        // Session runs, request accepted, but no frame within the timeout: counts.
        assertTrue(p.countsAsFailure(true, false, false, sessionStarted = true, noFrameTimeout = true))
        // An error after the session started that is not the watchdog (e.g. evicted): transient.
        assertFalse(p.countsAsFailure(true, false, false, sessionStarted = true, noFrameTimeout = false))
        // A frame came, or WebRTC's capturer: never.
        assertFalse(p.countsAsFailure(true, gotFrame = true, incompatible = true, sessionStarted = true, noFrameTimeout = true))
        assertFalse(p.countsAsFailure(false, false, true, true, true))
    }

    @Test
    fun theFallbackIsRetriedAtMostOncePerInterval() {
        val p = OwnCapturerPolicy
        assertFalse(p.retryOwn(fallbackActive = false, now = 1_000_000, lastRetryAt = 0))
        assertTrue(p.retryOwn(true, 5_000, 0))
        assertFalse(p.retryOwn(true, 5_000 + p.RETRY_MIN_INTERVAL_MS - 1, 5_000))
        assertTrue(p.retryOwn(true, 5_000 + p.RETRY_MIN_INTERVAL_MS, 5_000))
    }

    // --- the summary does not show stale or not-yet-applied values as a limit ---

    private fun light(level: Int, ev: Double = 0.0, lowLight: Boolean = false, applied: Boolean = true) =
        CameraLight(level = level, control = true, ev = ev, evMax = 2.0, lowLight = lowLight, minFps = if (lowLight) 3 else 15, maxFps = 30, applied = applied)

    @Test
    fun levelNotYetAppliedIsWaitingNotAtTheLimit() {
        // 0 -> 6: the first status carries the new level with the old settings (applied=false).
        val s = BrightnessSummaries.summarize(6, true, light(6, applied = false), 1.0)
        assertTrue(s.waiting)
        assertFalse(s.cameraAtLimit)
        assertFalse(s.cameraOff)
        // Then the camera confirms.
        val ok = BrightnessSummaries.summarize(6, true, light(6, ev = 2.0, lowLight = true), 1.0)
        assertFalse(ok.waiting)
        assertFalse(ok.cameraAtLimit)
        assertTrue(ok.lowLight)
    }

    @Test
    fun cameraOffSaysSoInsteadOfLimitOrAuto() {
        val s = BrightnessSummaries.summarize(6, true, light(6, applied = false), 1.0, cameraOff = true)
        assertTrue(s.cameraOff)
        assertFalse(s.cameraAtLimit)
        assertFalse(s.waiting)
        assertFalse(s.auto)
        // Slider at 0 with the camera off: just Auto.
        assertTrue(BrightnessSummaries.summarize(0, true, light(0, applied = false), 1.0, cameraOff = true).auto)
    }

    @Test
    fun aRefusedOrImpossibleCompensationIsShownAsTheLimit() {
        // Level 3 confirmed, but the camera applies no compensation (refused, or it has none).
        val s = BrightnessSummaries.summarize(3, true, light(3, ev = 0.0), 1.0)
        assertTrue(s.cameraAtLimit)
        assertFalse(s.auto)
        assertFalse(BrightnessSummaries.summarize(3, true, light(3, ev = 1.0), 1.0).cameraAtLimit)
        assertFalse(BrightnessSummaries.summarize(0, true, light(0), 1.0).cameraAtLimit)
    }
}
