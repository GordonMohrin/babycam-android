package de.mohrin.babyphone.parent

import de.mohrin.babyphone.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Drives the supervision with a fake clock. [Sim] models a parent: a connection (hello at
 * [Sim.helloAt]), audio packets arriving while [Sim.audio] is true, frames while [Sim.video].
 */
class SupervisorTest {
    private class Sim(start: Long = 0) {
        var now = start
        val sup = Supervisor(start)
        var network = true
        var signaling = true
        var helloAt = start
        var audio = true
        var video = true
        var ice = IceHealth.CONNECTED
        var pongAge = 500L
        var lastAudio = -1L
        var lastFrame = -1L
        var volumeOff = false
        var playbackFailed = false
        var zeroSince = -1L
        var videoExpected = true
        /** When the current PeerConnection was created, -1 = not tracked (old behaviour). */
        var pcCreatedAt = -1L
        /** Stale-picture threshold (longer in the baby's low-light mode). */
        var videoStaleMs = Supervisor.VIDEO_STALE_MS
        var babyCameraFailed = false
        val actions = mutableListOf<Pair<Long, SupervisionAction>>()
        val levels = mutableListOf<SupervisionLevel>()

        fun tick(): SupervisionStatus {
            if (audio) lastAudio = now
            if (video) lastFrame = now
            val st = sup.update(
                SupervisionInput(
                    nowMs = now,
                    networkAvailable = network,
                    signalingUp = signaling,
                    connectionAgeMs = if (signaling) now - helloAt else -1,
                    pongAgeMs = if (signaling) pongAge else -1,
                    lastAudioAtMs = lastAudio,
                    lastFrameAtMs = if (signaling) lastFrame else -1,
                    ice = if (signaling) ice else IceHealth.NONE,
                    videoExpected = videoExpected,
                    localPlaybackFailed = playbackFailed,
                    mediaVolumeOff = volumeOff,
                    zeroSignalSinceMs = zeroSince,
                    peerAgeMs = if (pcCreatedAt >= 0) now - pcCreatedAt else -1,
                    videoStaleMs = videoStaleMs,
                    babyCameraFailed = babyCameraFailed,
                ),
            )
            if (st.action != SupervisionAction.NONE) actions += now to st.action
            levels += st.level
            return st
        }

        /** Advances in 500 ms ticks for [ms]; returns the last status. */
        fun run(ms: Long): SupervisionStatus {
            var st = sup.status
            val end = now + ms
            while (now < end) {
                now += 500
                st = tick()
            }
            return st
        }

        fun reconnect() {
            signaling = true
            helloAt = now
            lastFrame = -1
        }
    }

    @Test
    fun startsInStartingAndBecomesOkWhenAudioArrives() {
        val s = Sim()
        s.audio = false
        assertEquals(SupervisionLevel.STARTING, s.run(1_000).level)
        s.audio = true
        val st = s.run(500)
        assertEquals(SupervisionLevel.OK, st.level)
        assertEquals(AlarmState.OFF, st.alarm)
        assertEquals(OutageCause.NONE, st.cause)
        assertTrue(st.everHadAudio)
    }

    @Test
    fun audioLossEscalatesWarningRecoveringAlarm() {
        val s = Sim()
        s.run(5_000)
        s.audio = false
        // lastAudio = 5000
        assertEquals(SupervisionLevel.OK, s.run(2_500).level) // 2.5 s silent
        assertEquals(SupervisionLevel.WARNING, s.run(500).level) // 3.0 s
        assertEquals(SupervisionLevel.WARNING, s.run(1_500).level) // 4.5 s
        assertEquals(SupervisionLevel.RECOVERING, s.run(500).level) // 5.0 s
        assertEquals(SupervisionLevel.RECOVERING, s.run(4_500).level) // 9.5 s
        val st = s.run(500) // 10 s
        assertEquals(SupervisionLevel.ALARM, st.level)
        assertEquals(AlarmState.ON, st.alarm)
        assertEquals(10_000L, st.silenceMs)
        assertEquals(OutageCause.NO_AUDIO, st.cause)
    }

    @Test
    fun recoveringRequestsReconnectOnceAndAgainOnTheNewConnection() {
        val s = Sim()
        s.run(5_000)
        s.audio = false
        s.run(5_000)
        assertEquals(listOf(10_000L to SupervisionAction.RECONNECT), s.actions)
        // The caller tears down and reconnects: TCP up again quickly, but still no audio.
        s.signaling = false
        s.run(1_000)
        s.reconnect()
        s.run(4_500)
        assertEquals(1, s.actions.size) // new connection is only 4.5 s old
        s.run(500)
        assertEquals(2, s.actions.size)
        assertEquals(SupervisionAction.RECONNECT, s.actions[1].second)
    }

    @Test
    fun noReconnectRequestWhileSignalingIsDown() {
        val s = Sim()
        s.run(5_000)
        s.audio = false
        s.signaling = false
        s.run(20_000)
        assertTrue(s.actions.isEmpty())
        assertEquals(SupervisionLevel.ALARM, s.sup.status.level)
        assertEquals(OutageCause.BABY_UNREACHABLE, s.sup.status.cause)
    }

    @Test
    fun tcpReconnectAloneDoesNotClearTheAlarm() {
        val s = Sim()
        s.run(5_000)
        s.audio = false
        s.signaling = false
        s.run(12_000)
        assertEquals(AlarmState.ON, s.sup.status.alarm)
        s.reconnect() // TCP + hello back, ICE connected, but no audio yet
        val st = s.run(3_000)
        assertEquals(SupervisionLevel.ALARM, st.level)
        assertEquals(AlarmState.ON, st.alarm)
    }

    @Test
    fun alarmClearsOnlyAfterAudioArrivesForTwoSeconds() {
        val s = Sim()
        s.run(5_000)
        s.audio = false
        s.run(11_000)
        assertEquals(AlarmState.ON, s.sup.status.alarm)
        s.audio = true
        assertEquals(SupervisionLevel.ALARM, s.run(500).level) // resumed at this tick
        assertEquals(SupervisionLevel.ALARM, s.run(1_000).level) // 1.0 s of audio
        val st = s.run(1_000) // 2.0 s of audio
        assertEquals(SupervisionLevel.OK, st.level)
        assertEquals(AlarmState.OFF, st.alarm)
    }

    @Test
    fun shortAudioBlipDuringAlarmKeepsAlarm() {
        val s = Sim()
        s.run(5_000)
        s.audio = false
        s.run(11_000)
        s.audio = true
        s.run(500)
        s.audio = false
        // last audio at the blip; the blip must not clear the alarm, and silence counts anew
        val st = s.run(5_000)
        assertEquals(SupervisionLevel.ALARM, st.level)
        assertEquals(AlarmState.ON, st.alarm)
    }

    @Test
    fun muteSilencesOnlyTheCurrentOutage() {
        val s = Sim()
        s.run(5_000)
        s.audio = false
        s.run(10_000)
        assertEquals(AlarmState.ON, s.sup.status.alarm)
        assertTrue(s.sup.mute())
        assertFalse(s.sup.mute()) // already muted
        assertEquals(AlarmState.MUTED, s.run(5_000).alarm)
        assertEquals(SupervisionLevel.ALARM, s.sup.status.level)
        // Outage ends
        s.audio = true
        assertEquals(AlarmState.OFF, s.run(3_000).alarm)
        // Next outage alarms again (not muted)
        s.audio = false
        val st = s.run(10_000)
        assertEquals(AlarmState.ON, st.alarm)
    }

    @Test
    fun muteWithoutAlarmDoesNothing() {
        val s = Sim()
        s.run(2_000)
        assertFalse(s.sup.mute())
        assertEquals(AlarmState.OFF, s.sup.status.alarm)
    }

    @Test
    fun neverConnectedWarnsAfterThreeAndAlarmsAfterTenSeconds() {
        val s = Sim()
        s.audio = false
        s.signaling = false
        assertEquals(SupervisionLevel.STARTING, s.run(2_500).level)
        val warn = s.run(500)
        assertEquals(SupervisionLevel.WARNING, warn.level) // 3 s
        assertEquals(OutageCause.NEVER_CONNECTED, warn.cause)
        assertEquals(SupervisionLevel.WARNING, s.run(6_500).level) // 9.5 s
        val st = s.run(500) // 10 s
        assertEquals(SupervisionLevel.ALARM, st.level)
        assertEquals(AlarmState.ON, st.alarm)
        assertEquals(OutageCause.NEVER_CONNECTED, st.cause)
        assertFalse(st.everHadAudio)
        assertEquals(10_000L, st.silenceMs)
    }

    @Test
    fun noNetworkIsReportedAsCause() {
        val s = Sim()
        s.run(3_000)
        s.audio = false
        s.signaling = false
        s.network = false
        val st = s.run(4_000)
        assertEquals(SupervisionLevel.WARNING, st.level)
        assertEquals(OutageCause.NO_NETWORK, st.cause)
    }

    @Test
    fun lateHeartbeatWarnsButDoesNotAlarmWhileAudioFlows() {
        val s = Sim()
        s.run(3_000)
        s.pongAge = 3_500
        val st = s.run(20_000)
        assertEquals(SupervisionLevel.WARNING, st.level)
        assertEquals(OutageCause.HEARTBEAT_LATE, st.cause)
        assertEquals(AlarmState.OFF, st.alarm)
        assertTrue(s.actions.isEmpty())
        s.pongAge = 400
        assertEquals(SupervisionLevel.OK, s.run(500).level)
    }

    @Test
    fun iceDisconnectedWarns() {
        val s = Sim()
        s.run(3_000)
        s.ice = IceHealth.DISCONNECTED
        val st = s.run(500)
        assertEquals(SupervisionLevel.WARNING, st.level)
        assertEquals(OutageCause.MEDIA_PATH, st.cause)
    }

    @Test
    fun signalingDownWithAudioStillTricklingWarns() {
        val s = Sim()
        s.run(3_000)
        s.signaling = false
        val st = s.run(500)
        assertEquals(SupervisionLevel.WARNING, st.level)
        assertEquals(OutageCause.BABY_UNREACHABLE, st.cause)
    }

    @Test
    fun newPeerConnectionOnOldTcpConnectionGetsItsFullVideoGracePeriod() {
        // Seen on the emulators: the baby rebuilt its media stack (new PeerConnection on the
        // same TCP connection, no frame yet) and the parent asked for another restart at once,
        // because the stall was counted from the 70 s old hello.
        val s = Sim()
        s.run(70_000)
        s.video = false
        s.lastFrame = -1 // the new PeerConnection has not delivered a frame yet
        s.pcCreatedAt = s.now
        s.run(7_500)
        assertTrue(s.actions.isEmpty())
        s.video = true // the first frame arrives after 8 s ...
        s.run(2_000)
        assertTrue(s.actions.isEmpty())
        // ... and if it never comes, the restart follows 8 s after the new PeerConnection.
        val t = s.now
        s.video = false
        s.lastFrame = -1
        s.pcCreatedAt = t
        s.run(10_000)
        assertEquals(listOf(t + 8_000 to SupervisionAction.RESTART_FOR_VIDEO), s.actions)
    }

    @Test
    fun videoOnlyStallNeverAlarmsButRestartsWithBackoff() {
        val s = Sim()
        s.run(5_000)
        s.video = false // last frame at 5000
        val stale = s.run(2_000)
        assertTrue(stale.videoStale)
        assertEquals(2_000L, stale.frameAgeMs)
        assertEquals(SupervisionLevel.OK, stale.level)
        assertTrue(s.actions.isEmpty())
        s.run(6_000) // 8 s without a frame
        assertEquals(listOf(13_000L to SupervisionAction.RESTART_FOR_VIDEO), s.actions)
        // Restart done: new connection, audio fine, still no video
        s.reconnect()
        s.run(60_000)
        // second restart only after the 15 s backoff (at 28 s), third after 30 s more (58 s)
        assertEquals(
            listOf(13_000L, 28_000L, 58_000L),
            s.actions.map { it.first },
        )
        assertTrue(s.actions.all { it.second == SupervisionAction.RESTART_FOR_VIDEO })
        assertEquals(AlarmState.OFF, s.sup.status.alarm)
        assertTrue(s.levels.none { it == SupervisionLevel.ALARM || it == SupervisionLevel.WARNING })
    }

    @Test
    fun videoNotExpectedIsNeverRestarted() {
        val s = Sim()
        s.video = false
        var st = SupervisionStatus()
        repeat(60) {
            s.now += 500
            if (s.audio) s.lastAudio = s.now
            st = s.sup.update(
                SupervisionInput(
                    nowMs = s.now, signalingUp = true, connectionAgeMs = s.now, pongAgeMs = 300,
                    lastAudioAtMs = s.lastAudio, lastFrameAtMs = -1, ice = IceHealth.CONNECTED,
                    videoExpected = false,
                ),
            )
            assertEquals(SupervisionAction.NONE, st.action)
        }
        assertEquals(SupervisionLevel.OK, st.level)
    }

    @Test
    fun noVideoRestartWhileAudioIsMissing() {
        val s = Sim()
        s.run(3_000)
        s.audio = false
        s.video = false
        s.run(9_000)
        assertTrue(s.actions.none { it.second == SupervisionAction.RESTART_FOR_VIDEO })
    }

    @Test
    fun resetStartsNeverConnectedGraceAgainAndIgnoresOldAudio() {
        val s = Sim()
        s.run(5_000)
        s.audio = false
        s.run(12_000)
        assertEquals(AlarmState.ON, s.sup.status.alarm)
        s.sup.reset(s.now)
        s.signaling = false
        val st = s.run(2_500)
        assertEquals(SupervisionLevel.STARTING, st.level)
        assertEquals(AlarmState.OFF, st.alarm)
        assertFalse(st.everHadAudio)
        assertEquals(2_500L, st.silenceMs)
    }

    @Test
    fun flappingLinkAlarmsOnTheThirdDropoutWithinAMinute() {
        // 2 s sound, 9 s silence, repeated: no single gap reaches 10 s.
        val s = Sim()
        s.run(2_000)
        var alarmAt = -1L
        repeat(6) {
            s.audio = false
            for (i in 0 until 18) {
                s.run(500)
                if (alarmAt < 0 && s.sup.status.alarm == AlarmState.ON) alarmAt = s.now
            }
            s.audio = true
            for (i in 0 until 4) {
                s.run(500)
                if (alarmAt < 0 && s.sup.status.alarm == AlarmState.ON) alarmAt = s.now
            }
        }
        // Third dropout starts at 2 + 11 + 11 = 24 s, alarm 3 s into it.
        assertEquals(27_000L, alarmAt)
        // Once flapping, 2 s of sound never clears it: it stays on.
        assertEquals(AlarmState.ON, s.sup.status.alarm)
        assertTrue(s.sup.status.recentOutages >= 3)
    }

    @Test
    fun dropoutShortlyAfterAnAlarmAlarmsAgainAtOnce() {
        val s = Sim()
        s.run(5_000)
        s.audio = false
        s.run(10_000)
        assertEquals(AlarmState.ON, s.sup.status.alarm)
        assertTrue(s.sup.mute())
        s.audio = true
        assertEquals(AlarmState.OFF, s.run(3_000).alarm) // single outage: 2 s clear
        s.audio = false
        assertEquals(AlarmState.OFF, s.run(2_500).alarm)
        val st = s.run(500) // 3 s into the new dropout
        assertEquals(AlarmState.ON, st.alarm) // sounds again, the earlier mute does not carry over
    }

    @Test
    fun singleOutageLongAgoDoesNotMakeTheNextOneAlarmEarly() {
        val s = Sim()
        s.run(5_000)
        s.audio = false
        s.run(4_000) // one short dropout
        s.audio = true
        s.run(120_000)
        s.audio = false
        assertEquals(SupervisionLevel.RECOVERING, s.run(9_500).level)
        assertEquals(AlarmState.OFF, s.sup.status.alarm)
    }

    @Test
    fun mediaVolumeZeroWarnsAtOnceAndAlarmsAfterTenSeconds() {
        val s = Sim()
        s.run(3_000)
        s.volumeOff = true
        val warn = s.run(500)
        assertEquals(SupervisionLevel.WARNING, warn.level)
        assertEquals(OutageCause.VOLUME_OFF, warn.cause)
        assertEquals(AlarmState.OFF, s.run(9_000).alarm)
        val st = s.run(1_000)
        assertEquals(AlarmState.ON, st.alarm)
        assertEquals(OutageCause.VOLUME_OFF, st.cause)
        // Volume up: audio still flows, the alarm clears after it proved itself for 2 s.
        s.volumeOff = false
        assertEquals(AlarmState.ON, s.run(1_500).alarm)
        assertEquals(AlarmState.OFF, s.run(1_000).alarm)
        assertEquals(SupervisionLevel.OK, s.sup.status.level)
    }

    @Test
    fun digitalSilenceWarnsAfterThreeAndAlarmsAfterTenSeconds() {
        val s = Sim()
        s.run(3_000)
        s.zeroSince = s.now
        assertEquals(SupervisionLevel.OK, s.run(2_500).level)
        val warn = s.run(500)
        assertEquals(SupervisionLevel.WARNING, warn.level)
        assertEquals(OutageCause.SILENT_SIGNAL, warn.cause)
        assertEquals(3_000L, warn.zeroSignalMs)
        val st = s.run(7_000)
        assertEquals(AlarmState.ON, st.alarm)
        assertEquals(OutageCause.SILENT_SIGNAL, st.cause)
        s.zeroSince = -1
        assertEquals(AlarmState.OFF, s.run(2_500).alarm)
    }

    @Test
    fun playbackFailureIsTheCauseWhileSoundIsMissing() {
        val s = Sim()
        s.run(3_000)
        // The service stops counting packets while the playout fails.
        s.playbackFailed = true
        s.audio = false
        val st = s.run(4_000)
        assertEquals(SupervisionLevel.WARNING, st.level)
        assertEquals(OutageCause.PLAYBACK_FAILED, st.cause)
        assertEquals(SupervisionAction.RECONNECT, s.run(1_000).let { s.actions.last().second })
    }

    @Test
    fun lateHeartbeatWithSoundDoesNotClaimSilence() {
        val s = Sim()
        s.run(3_000)
        s.pongAge = 4_000
        val st = s.run(500)
        assertEquals(SupervisionLevel.WARNING, st.level)
        assertTrue(st.silenceMs < Supervisor.WARN_MS)
        assertEquals(R.string.status_warning_other, ParentTexts.statusTitle(st.level, st.cause, st.silenceMs))
        assertFalse(ParentTexts.showsSilence(st.silenceMs))
        assertEquals(R.string.status_alarm_mic, ParentTexts.statusTitle(SupervisionLevel.ALARM, OutageCause.MIC_FAILED, 0))
        assertEquals(R.string.status_alarm, ParentTexts.statusTitle(SupervisionLevel.ALARM, OutageCause.NO_AUDIO, 12_000))
    }

    @Test
    fun switchingAudioOnlyOffGivesTheCameraTimeBeforeARestart() {
        val s = Sim()
        s.videoExpected = false
        s.video = false
        s.run(120_000) // audio-only for two minutes, no frames
        assertTrue(s.actions.isEmpty())
        s.videoExpected = true
        s.run(7_500)
        assertTrue("no restart right after switching video on", s.actions.isEmpty())
        s.run(1_000) // first observed one tick after the switch: 8 s later the restart comes
        assertEquals(listOf(SupervisionAction.RESTART_FOR_VIDEO), s.actions.map { it.second })
        // Frames came in time on a second try: no further restart.
        s.actions.clear()
        s.videoExpected = false
        s.run(1_000)
        s.videoExpected = true
        s.run(2_000)
        s.video = true
        s.run(30_000)
        assertTrue(s.actions.isEmpty())
    }

    @Test
    fun zeroSignalTracking() {
        assertEquals(-1L, ZeroSignal.update(-1, 0.2, 100))
        assertEquals(100L, ZeroSignal.update(-1, 0.0, 100))
        assertEquals(100L, ZeroSignal.update(100, 0.0, 600))
        assertEquals(-1L, ZeroSignal.update(100, 0.0001, 1100))
        assertEquals("unknown level never counts as zero", -1L, ZeroSignal.update(100, -1.0, 1100))
    }

    @Test
    fun progressWatchDetectsIncreasesPerGeneration() {
        val w = ProgressWatch()
        assertFalse(w.update(1, -1))
        assertFalse(w.update(1, 0))
        assertTrue(w.update(1, 50))
        assertFalse(w.update(1, 50))
        assertTrue(w.update(1, 51))
        // new PeerConnection: counter restarts; any packets on it count as arrival
        assertTrue(w.update(2, 10))
        assertFalse(w.update(2, 10))
        assertFalse(w.update(3, 0))
    }

    @Test
    fun lowLightStaleThresholdDoesNotFalseTriggerAndNeverTouchesAudio() {
        val s = Sim()
        // The baby announced low-light mode with 3 fps minimum: picture stale only after 3 s.
        s.videoStaleMs = de.mohrin.babyphone.light.Brightness.videoStaleMs(lowLight = true, minFps = 3)
        assertEquals(3_000L, s.videoStaleMs)
        s.run(5_000)
        s.video = false // a long exposure: last frame at 5000
        val slow = s.run(2_500)
        assertFalse(slow.videoStale)
        assertEquals(SupervisionLevel.OK, slow.level)
        val stale = s.run(500)
        assertTrue(stale.videoStale)
        assertEquals(SupervisionLevel.OK, stale.level)
        assertEquals(AlarmState.OFF, stale.alarm)
        // The restart for the picture waits 3 x the threshold (9 s), not the normal 8 s.
        s.run(6_000)
        assertEquals(listOf(14_000L to SupervisionAction.RESTART_FOR_VIDEO), s.actions)
        // Audio supervision unchanged: 10 s without audio still alarms.
        s.audio = false
        val noAudio = s.run(10_000)
        assertEquals(AlarmState.ON, noAudio.alarm)
    }

    @Test
    fun aThresholdBelowTheNormalOneIsIgnored() {
        val s = Sim()
        s.videoStaleMs = 500L
        s.run(5_000)
        s.video = false
        assertFalse(s.run(1_500).videoStale)
        assertTrue(s.run(500).videoStale)
    }

    @Test
    fun noPeerConnectionRestartWhileTheBabyReportsItsCameraFailed() {
        // Another app holds the baby's camera: the baby restarts it itself; a new PeerConnection
        // would not help and would only interrupt the sound.
        val s = Sim()
        s.run(3_000)
        s.video = false
        s.babyCameraFailed = true
        val st = s.run(30_000)
        assertTrue(st.videoStale)
        assertTrue(s.actions.none { it.second == SupervisionAction.RESTART_FOR_VIDEO })
        assertEquals(SupervisionLevel.OK, st.level)
        // The camera is back (FAILED cleared): its first frame gets the usual 8 s ...
        s.babyCameraFailed = false
        val back = s.now
        s.run(7_500)
        assertTrue(s.actions.isEmpty())
        // ... and if no picture comes, the restart follows as before.
        s.run(1_000)
        // (counted from the first tick that sees the camera back, 500 ms later)
        assertEquals(listOf(back + 8_500 to SupervisionAction.RESTART_FOR_VIDEO), s.actions)
    }
}
