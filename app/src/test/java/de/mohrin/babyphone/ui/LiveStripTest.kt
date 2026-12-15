package de.mohrin.babyphone.ui

import de.mohrin.babyphone.parent.AlarmState
import de.mohrin.babyphone.parent.BabyWarning
import de.mohrin.babyphone.parent.ParentState
import de.mohrin.babyphone.parent.SupervisionLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveStripTest {
    private val ok = ParentState(running = true, level = SupervisionLevel.OK, alarm = AlarmState.OFF, frameAgeMs = 80)

    @Test
    fun allGoodShowsNothing() {
        assertFalse(LiveStrip.of(ok).visible)
    }

    @Test
    fun staleLivePictureIsShownEvenAtLevelOk() {
        // The supervisor keeps a video-only stall at OK while the sound flows.
        val s = LiveStrip.of(ok.copy(videoStale = true, frameAgeMs = 4_200))
        assertTrue(s.visible)
        assertTrue(s.videoStale)
        assertFalse(s.supervision)
        assertEquals(4_200L, s.frameAgeMs)
    }

    @Test
    fun audioOnlyIsNoStall() {
        val s = LiveStrip.of(ok.copy(videoStale = true, audioOnly = true, babyVideoControl = true))
        assertFalse(s.visible)
        // An old baby that cannot switch video off keeps sending: then a stall counts.
        assertTrue(LiveStrip.of(ok.copy(videoStale = true, audioOnly = true, babyVideoControl = false)).videoStale)
    }

    @Test
    fun cameraFailureIsShown() {
        val s = LiveStrip.of(ok.copy(babyWarnings = setOf(BabyWarning.CAMERA_FAILED)))
        assertTrue(s.visible)
        assertTrue(s.cameraFailed)
        assertFalse(LiveStrip.of(ok.copy(babyWarnings = setOf(BabyWarning.LOW_BATTERY))).visible)
    }

    @Test
    fun supervisionAndEmergencyAsBefore() {
        val warn = LiveStrip.of(ok.copy(level = SupervisionLevel.WARNING))
        assertTrue(warn.supervision)
        assertFalse(warn.bad)
        val alarm = LiveStrip.of(ok.copy(level = SupervisionLevel.ALARM, alarm = AlarmState.ON, fallbackActive = true))
        assertTrue(alarm.supervision)
        assertFalse(alarm.emergency) // the alarm wins over the emergency channel
        assertTrue(alarm.bad)
        val emergency = LiveStrip.of(ok.copy(level = SupervisionLevel.WARNING, fallbackActive = true))
        assertTrue(emergency.emergency)
        assertFalse(emergency.supervision)
        // Stall and alarm together: both lines.
        val both = LiveStrip.of(ok.copy(level = SupervisionLevel.ALARM, alarm = AlarmState.ON, videoStale = true))
        assertTrue(both.supervision && both.videoStale)
    }

    @Test
    fun replayFooterSaysTheSoundIsLiveOnlyWhileItIsOk() {
        assertFalse(LiveStrip.of(ok).soundProblem)
        // A stale picture or failed camera is no sound problem.
        assertFalse(LiveStrip.of(ok.copy(videoStale = true, frameAgeMs = 4_000)).soundProblem)
        assertTrue(LiveStrip.of(ok.copy(level = SupervisionLevel.WARNING)).soundProblem)
        assertTrue(LiveStrip.of(ok.copy(level = SupervisionLevel.ALARM, alarm = AlarmState.ON)).soundProblem)
        assertTrue(LiveStrip.of(ok.copy(level = SupervisionLevel.WARNING, fallbackActive = true)).soundProblem)
        // A muted alarm is still no sound.
        assertTrue(LiveStrip.of(ok.copy(level = SupervisionLevel.ALARM, alarm = AlarmState.MUTED)).soundProblem)
    }
}
