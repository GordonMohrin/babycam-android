package de.mohrin.babyphone.parent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Phase 2 cross-cutting supervision: emergency audio channel and the baby's microphone status. */
class FallbackSupervisorTest {
    private class Sim {
        var now = 0L
        val sup = Supervisor(0)
        var rtcAudio = true
        var fallbackAudio = false
        var micFailed = false
        var lastRtc = -1L
        var lastFb = -1L
        var lastFrame = -1L
        val actions = mutableListOf<Pair<Long, SupervisionAction>>()

        fun tick(): SupervisionStatus {
            if (rtcAudio) {
                lastRtc = now
                lastFrame = now
            }
            if (fallbackAudio) lastFb = now
            val st = sup.update(
                SupervisionInput(
                    nowMs = now,
                    signalingUp = true,
                    connectionAgeMs = now,
                    pongAgeMs = 400,
                    lastAudioAtMs = lastRtc,
                    lastFrameAtMs = lastFrame,
                    ice = IceHealth.CONNECTED,
                    lastFallbackAudioAtMs = lastFb,
                    babyMicFailed = micFailed,
                ),
            )
            if (st.action != SupervisionAction.NONE) actions += now to st.action
            return st
        }

        fun run(ms: Long): SupervisionStatus {
            var st = sup.status
            val end = now + ms
            while (now < end) {
                now += 500
                st = tick()
            }
            return st
        }
    }

    @Test
    fun fallbackIsRequestedAfterThreeSecondsWithoutWebRtcAudio() {
        val sim = Sim()
        assertEquals(SupervisionLevel.OK, sim.run(10_000).level)
        assertFalse(sim.sup.status.fallbackWanted)
        sim.rtcAudio = false
        assertFalse(sim.run(2_500).fallbackWanted)
        assertTrue(sim.run(500).fallbackWanted)
    }

    @Test
    fun fallbackAudioPreventsTheAlarmButIsNeverOk() {
        val sim = Sim()
        sim.run(10_000)
        sim.rtcAudio = false
        sim.run(3_500) // fallback requested at 3 s
        sim.fallbackAudio = true
        repeat(120) { // one minute on the emergency channel
            val st = sim.run(500)
            assertEquals(SupervisionLevel.WARNING, st.level)
            assertEquals(AlarmState.OFF, st.alarm)
            assertEquals(OutageCause.EMERGENCY_AUDIO, st.cause)
            assertTrue(st.fallbackActive)
            assertTrue(st.fallbackWanted)
        }
    }

    @Test
    fun webRtcRebuildContinuesWithGrowingIntervalWhileOnFallback() {
        val sim = Sim()
        sim.run(10_000)
        sim.rtcAudio = false
        sim.fallbackAudio = true
        sim.run(120_000)
        val reconnects = sim.actions.filter { it.second == SupervisionAction.RECONNECT }.map { it.first }
        assertTrue("expected several rebuild attempts, got $reconnects", reconnects.size >= 4)
        val gaps = reconnects.zipWithNext { a, b -> b - a }
        // 5 s (first, before fallback was active) .. then 10, 20, 30, 30 s
        assertTrue("gaps must not shrink: $gaps", gaps.zipWithNext().all { (a, b) -> b >= a })
        assertTrue("gap capped at 30 s: $gaps", gaps.all { it <= Supervisor.FALLBACK_RECONNECT_MAX_MS })
        assertEquals(Supervisor.FALLBACK_RECONNECT_MAX_MS, gaps.last())
    }

    @Test
    fun fallbackStopsTwoSecondsAfterWebRtcAudioFlowsAgain() {
        val sim = Sim()
        sim.run(10_000)
        sim.rtcAudio = false
        sim.fallbackAudio = true
        sim.run(10_000)
        sim.rtcAudio = true
        val st = sim.run(500)
        assertEquals(SupervisionLevel.OK, st.level)
        assertTrue("still wanted right after WebRTC is back", st.fallbackWanted)
        assertFalse(sim.run(2_000).fallbackWanted)
    }

    @Test
    fun losingBothPathsStillAlarms() {
        val sim = Sim()
        sim.run(10_000)
        sim.rtcAudio = false
        sim.fallbackAudio = true
        sim.run(20_000)
        sim.fallbackAudio = false
        assertEquals(AlarmState.OFF, sim.run(9_000).alarm)
        val st = sim.run(1_500)
        assertEquals(SupervisionLevel.ALARM, st.level)
        assertEquals(AlarmState.ON, st.alarm)
    }

    @Test
    fun failedBabyMicAlarmsAtOnceEvenWhilePacketsArrive() {
        val sim = Sim()
        sim.run(10_000)
        sim.micFailed = true
        val st = sim.run(500)
        assertEquals(SupervisionLevel.ALARM, st.level)
        assertEquals(AlarmState.ON, st.alarm)
        assertEquals(OutageCause.MIC_FAILED, st.cause)
        // Audio packets (silence) keep arriving: the alarm stays while the mic is reported failed.
        assertEquals(AlarmState.ON, sim.run(10_000).alarm)
        // Mic back + audio flowing for 2 s clears it.
        sim.micFailed = false
        assertEquals(AlarmState.ON, sim.run(1_500).alarm)
        assertEquals(AlarmState.OFF, sim.run(1_000).alarm)
    }

    @Test
    fun noReconnectBecauseOfAFailedMic() {
        val sim = Sim()
        sim.run(10_000)
        sim.micFailed = true
        sim.rtcAudio = false
        sim.run(30_000)
        assertTrue(sim.actions.none { it.second == SupervisionAction.RECONNECT })
    }

    @Test
    fun noVideoRestartWhileOnlyFallbackAudioArrives() {
        val sim = Sim()
        sim.run(10_000)
        sim.rtcAudio = false
        sim.fallbackAudio = true
        sim.run(60_000)
        assertTrue(sim.actions.none { it.second == SupervisionAction.RESTART_FOR_VIDEO })
    }
}
