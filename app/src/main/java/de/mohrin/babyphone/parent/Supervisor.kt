package de.mohrin.babyphone.parent

/**
 * Connection supervision of the parent unit (phase 2). Pure Kotlin, no Android dependencies:
 * the caller feeds one [SupervisionInput] per tick (every ~500 ms) with its own monotonic clock,
 * so the whole state machine is unit-tested with a fake clock.
 *
 * Guiding principle: silence must never look like "all good". The level is derived from the
 * time since audio last ARRIVED AND COULD BE PLAYED (WebRTC inbound packetsReceived increasing
 * while the local playout works, or emergency frames actually written to the speaker), not from
 * the TCP or ICE state. TCP coming back alone never clears an alarm.
 *
 * Levels (thresholds in [Supervisor.Companion]):
 * - [SupervisionLevel.STARTING]: no audio yet since start / since the unit was chosen (< 3 s).
 * - [SupervisionLevel.OK]: audio arrived within the last [Supervisor.WARN_MS] and nothing else
 *   is wrong (heartbeat, signaling, ICE, local playout and volume, signal not digitally silent).
 * - [SupervisionLevel.WARNING]: >= [Supervisor.WARN_MS] without audio, or any of the problems
 *   above while audio still arrives.
 * - [SupervisionLevel.RECOVERING]: >= [Supervisor.RECOVER_MS] without audio; the caller is told
 *   to tear down and rebuild the connection ([SupervisionAction.RECONNECT]).
 * - [SupervisionLevel.ALARM]: latched, see below.
 *
 * The plan's 3 / 5 / 10 s steps also apply right after start: a baby unit that is off or a
 * wrong address warns after 3 s and alarms after 10 s ([Supervisor.NEVER_CONNECTED_ALARM_MS]).
 *
 * Alarm (latched, loud) when any of these holds:
 * - >= [Supervisor.ALARM_MS] without audio;
 * - the baby reports a failed microphone ([SupervisionInput.babyMicFailed]);
 * - the received signal has been exactly zero (digital silence: the baby's mic is taken by a
 *   call or another app) for [Supervisor.ALARM_MS];
 * - this phone's media volume has been 0 for [Supervisor.ALARM_MS] (sound arrives, nobody hears it);
 * - the link flaps: the [Supervisor.OUTAGES_FOR_ALARM]th dropout (>= [Supervisor.WARN_MS]
 *   without audio) within [Supervisor.OUTAGE_WINDOW_MS], or any dropout within
 *   [Supervisor.REALARM_WINDOW_MS] after an alarm ended.
 * It clears only after audio has been arriving again without gaps (> [Supervisor.FLOW_GAP_MS])
 * for [Supervisor.ALARM_CLEAR_MS] with no alarm condition left; while the link is unstable
 * (two or more recent dropouts, or shortly after an alarm) that takes
 * [Supervisor.ALARM_CLEAR_UNSTABLE_MS], so a flapping link keeps the alarm on.
 *
 * A video-only stall (audio fine) never raises the alarm: it sets [SupervisionStatus.videoStale]
 * (UI: "picture is X s old") and, after [Supervisor.VIDEO_RESTART_MS] (counted at most from
 * the moment video became expected again, e.g. audio-only switched off), asks for a peer
 * connection restart ([SupervisionAction.RESTART_FOR_VIDEO]) with an escalating backoff - not while
 * the baby reports its camera as failed (it restarts the camera itself; a new PeerConnection
 * would only interrupt the sound).
 *
 * Audio emergency channel (TCP fallback): [SupervisionInput.lastFallbackAudioAtMs] counts as
 * "sound arriving" for the alarm (max of both sources, see [Supervisor.lastAudioAt]), so no loud
 * alarm while the emergency channel carries sound. It never counts as OK: with only fallback
 * audio the level is WARNING with cause [OutageCause.EMERGENCY_AUDIO], and rebuilding WebRTC
 * continues ([SupervisionAction.RECONNECT], judged on WebRTC audio alone, with a growing
 * interval 5, 10, 20, 30 s while the emergency channel works). [SupervisionStatus.fallbackWanted]
 * tells the caller when to request the channel (3 s without WebRTC audio) and when to stop it
 * (WebRTC audio flowing again for [Supervisor.FALLBACK_STOP_MS]).
 */
enum class SupervisionLevel { STARTING, OK, WARNING, RECOVERING, ALARM }

enum class AlarmState { OFF, ON, MUTED }

/** Most likely reason for the current problem, for the banner text. NONE while OK. */
enum class OutageCause {
    NONE,
    /** This phone has no (Wi-Fi) network at all. */
    NO_NETWORK,
    /** Audio arrived earlier, now the baby unit cannot be reached (TCP down). */
    BABY_UNREACHABLE,
    /** Since start, the baby unit was never reached / never sent audio. */
    NEVER_CONNECTED,
    /** Signaling is up but the heartbeat answers are late. */
    HEARTBEAT_LATE,
    /** Signaling is up but ICE (the media path) is disconnected or failed. */
    MEDIA_PATH,
    /** Signaling and ICE look fine, but no audio packets arrive. */
    NO_AUDIO,
    /** WebRTC audio is missing; sound arrives over the TCP emergency channel (no picture). */
    EMERGENCY_AUDIO,
    /** The baby unit reports that its microphone does not work. */
    MIC_FAILED,
    /** This phone cannot play the sound (its audio output reported an error). */
    PLAYBACK_FAILED,
    /** This phone's media volume is 0: sound arrives but cannot be heard. */
    VOLUME_OFF,
    /** Packets arrive but the signal is exactly zero (baby microphone silenced). */
    SILENT_SIGNAL,
    /** The sound keeps dropping out (alarm still on while sound is back but not yet stable). */
    UNSTABLE,
}

/** Simplified ICE state, so this file needs no WebRTC classes. */
enum class IceHealth { NONE, CHECKING, CONNECTED, DISCONNECTED, FAILED }

enum class SupervisionAction { NONE, RECONNECT, RESTART_FOR_VIDEO }

/** One tick of observations. All times are the caller's monotonic clock in ms; -1 = never/unknown. */
data class SupervisionInput(
    val nowMs: Long,
    /** This phone has a usable (Wi-Fi/Ethernet) network. */
    val networkAvailable: Boolean = true,
    /** TCP signaling connected AND the baby's hello received. */
    val signalingUp: Boolean,
    /** Time since the baby's hello on the current connection, -1 if [signalingUp] is false. */
    val connectionAgeMs: Long,
    /** Time since the last pong (or since connect if none yet), -1 if no connection. */
    val pongAgeMs: Long,
    /**
     * Last time an increase of the inbound audio packet counter was seen while the local
     * playout worked, -1 never.
     */
    val lastAudioAtMs: Long,
    /** Last time a decoded video frame reached the parent on the current connection, -1 never. */
    val lastFrameAtMs: Long,
    val ice: IceHealth,
    /** False in audio-only mode: then video stalls are ignored. */
    val videoExpected: Boolean = true,
    /** Last time an emergency-channel (TCP) audio frame was PLAYED, -1 never. */
    val lastFallbackAudioAtMs: Long = -1L,
    /** The baby unit reported mic=failed in its latest status. */
    val babyMicFailed: Boolean = false,
    /** This phone's audio output (WebRTC playout) reported an error on the current connection. */
    val localPlaybackFailed: Boolean = false,
    /** This phone's media volume is 0 (or the stream is muted). */
    val mediaVolumeOff: Boolean = false,
    /** Since when every received audio level has been exactly 0, -1 if not (or unknown). */
    val zeroSignalSinceMs: Long = -1L,
    /**
     * Time since the current PeerConnection was created (offer received), -1 if none/unknown.
     * A new PeerConnection on an old TCP connection (baby media rebuild, `restart`) has had no
     * time to deliver a frame yet; its video stall is counted from here, not from the hello.
     */
    val peerAgeMs: Long = -1L,
    /**
     * Picture age that counts as stale ([Supervisor.VIDEO_STALE_MS] normally; longer while the baby
     * announces its low-light mode with a low frame rate, see `Brightness.videoStaleMs`). Video only:
     * it never affects the audio supervision or the alarm.
     */
    val videoStaleMs: Long = Supervisor.VIDEO_STALE_MS,
    /**
     * The baby reports its camera as failed (it restarts the camera itself, e.g. while another
     * app holds it). A new PeerConnection cannot bring the picture back then and would only
     * interrupt the sound briefly, so no [SupervisionAction.RESTART_FOR_VIDEO] is asked for.
     */
    val babyCameraFailed: Boolean = false,
)

data class SupervisionStatus(
    val level: SupervisionLevel = SupervisionLevel.STARTING,
    val alarm: AlarmState = AlarmState.OFF,
    val cause: OutageCause = OutageCause.NONE,
    /** ms since audio last arrived; if never, ms since start. */
    val silenceMs: Long = 0,
    /** True if audio arrived at least once since start / [Supervisor.reset]. */
    val everHadAudio: Boolean = false,
    /** ms since the last decoded frame on this connection, -1 if none yet. */
    val frameAgeMs: Long = -1,
    /** The picture is older than [SupervisionInput.videoStaleMs] (show age + red frame). */
    val videoStale: Boolean = false,
    /** What the caller must do now (edge-triggered: reported on one tick only). */
    val action: SupervisionAction = SupervisionAction.NONE,
    /** ms since WebRTC audio last arrived (since start if never). */
    val rtcSilenceMs: Long = 0,
    /** Sound currently arrives only over the emergency channel. */
    val fallbackActive: Boolean = false,
    /** The caller should keep the emergency channel requested (level-triggered, with hysteresis). */
    val fallbackWanted: Boolean = false,
    /** Dropouts (>= [Supervisor.WARN_MS] without audio) within the last [Supervisor.OUTAGE_WINDOW_MS]. */
    val recentOutages: Int = 0,
    /** ms the received signal has been exactly zero, 0 if not. */
    val zeroSignalMs: Long = 0,
)

class Supervisor(startMs: Long) {
    private var startedAt = startMs
    private var everHadAudio = false
    private var audioWasFlowing = false
    private var audioResumedAt = -1L
    private var alarmActive = false
    private var muted = false
    private var lastReconnectAt = Long.MIN_VALUE
    private var videoRestarts = 0
    private var nextVideoRestartAt = Long.MIN_VALUE
    private var videoFreshSince = -1L
    private var fallbackWanted = false
    /** A condition that makes arriving audio worthless held on the previous tick. */
    private var blockedBefore = false
    private var rtcFlowingSince = -1L
    /** Forced reconnects while the emergency channel carried the sound (interval grows). */
    private var fallbackReconnects = 0
    /** When video last became expected (start, or audio-only switched off), -1 while not expected. */
    private var videoExpectedSince = -1L
    private var volumeOffSince = -1L
    /** Start times of recent dropouts (silence >= WARN_MS), oldest first. */
    private val outageStarts = ArrayDeque<Long>()
    private var inOutage = false
    private var lastAlarmClearedAt = Long.MIN_VALUE

    var status = SupervisionStatus()
        private set

    /** Start over (e.g. another baby unit was chosen): "never connected" counts from [nowMs]. */
    fun reset(nowMs: Long) {
        startedAt = nowMs
        everHadAudio = false
        audioWasFlowing = false
        audioResumedAt = -1L
        alarmActive = false
        muted = false
        lastReconnectAt = Long.MIN_VALUE
        videoRestarts = 0
        nextVideoRestartAt = Long.MIN_VALUE
        videoFreshSince = -1L
        fallbackWanted = false
        blockedBefore = false
        rtcFlowingSince = -1L
        fallbackReconnects = 0
        videoExpectedSince = -1L
        volumeOffSince = -1L
        outageStarts.clear()
        inOutage = false
        lastAlarmClearedAt = Long.MIN_VALUE
        status = SupervisionStatus()
    }

    /**
     * Mutes the sounding alarm for the CURRENT outage only; the next outage alarms again.
     * Returns true if something changed.
     */
    fun mute(): Boolean {
        if (!alarmActive || muted) return false
        muted = true
        status = status.copy(alarm = AlarmState.MUTED)
        return true
    }

    /** WebRTC audio only (ignores audio from before [reset]). */
    private fun lastRtcAudioAt(input: SupervisionInput): Long =
        input.lastAudioAtMs.takeIf { it >= startedAt } ?: -1L

    /** The single place that decides which audio counts against the alarm: either source. */
    private fun lastAudioAt(input: SupervisionInput): Long =
        maxOf(lastRtcAudioAt(input), input.lastFallbackAudioAtMs.takeIf { it >= startedAt } ?: -1L)

    fun update(input: SupervisionInput): SupervisionStatus {
        val now = input.nowMs
        val lastAudio = lastAudioAt(input)
        val lastRtc = lastRtcAudioAt(input)
        val rtcSilence = if (lastRtc >= 0) (now - lastRtc).coerceAtLeast(0) else (now - startedAt).coerceAtLeast(0)
        val rtcFresh = lastRtc >= 0 && rtcSilence < WARN_MS
        val rtcFlowing = lastRtc >= 0 && rtcSilence < FLOW_GAP_MS
        val fallbackFresh = input.lastFallbackAudioAtMs >= startedAt && now - input.lastFallbackAudioAtMs < WARN_MS
        val fallbackActive = fallbackFresh && !rtcFresh
        val hasAudio = lastAudio >= 0
        val silence = if (hasAudio) (now - lastAudio).coerceAtLeast(0) else (now - startedAt).coerceAtLeast(0)
        if (hasAudio) everHadAudio = true

        // "Flowing" = packets seen on (nearly) every stats poll. Used to clear an alarm, so a
        // single burst of packets cannot end it.
        val flowing = hasAudio && silence < FLOW_GAP_MS
        if (flowing && !audioWasFlowing) audioResumedAt = now
        audioWasFlowing = flowing

        // --- conditions that make arriving audio worthless ---
        if (input.mediaVolumeOff) {
            if (volumeOffSince < 0) volumeOffSince = now
        } else {
            volumeOffSince = -1L
        }
        val volumeOffMs = if (volumeOffSince >= 0) now - volumeOffSince else 0L
        val zeroMs = if (input.zeroSignalSinceMs >= 0 && hasAudio) (now - input.zeroSignalSinceMs).coerceAtLeast(0) else 0L
        val zeroLong = zeroMs >= WARN_MS
        val blocked = input.babyMicFailed || input.mediaVolumeOff || zeroLong
        // Sound that comes back from such a condition must prove itself like resumed audio.
        if (blockedBefore && !blocked) audioResumedAt = now
        blockedBefore = blocked

        // --- dropouts (flapping links) ---
        val outage = everHadAudio && silence >= WARN_MS
        if (outage && !inOutage) {
            outageStarts.addLast(now - silence)
            inOutage = true
        } else if (!outage) {
            inOutage = false
        }
        while (outageStarts.isNotEmpty() && now - outageStarts.first() > OUTAGE_WINDOW_MS) outageStarts.removeFirst()
        val recentOutages = outageStarts.size
        val afterAlarm = lastAlarmClearedAt != Long.MIN_VALUE && now - lastAlarmClearedAt < REALARM_WINDOW_MS
        val unstable = recentOutages >= 2 || afterAlarm

        // --- alarm (latched) ---
        val alarmDue = input.babyMicFailed ||
            silence >= (if (everHadAudio) ALARM_MS else NEVER_CONNECTED_ALARM_MS) ||
            (outage && (recentOutages >= OUTAGES_FOR_ALARM || afterAlarm)) ||
            volumeOffMs >= ALARM_MS ||
            zeroMs >= ALARM_MS
        if (!alarmActive && alarmDue) {
            alarmActive = true
            muted = false // a new outage always sounds
        }
        val clearAfter = if (unstable) ALARM_CLEAR_UNSTABLE_MS else ALARM_CLEAR_MS
        if (alarmActive && !blocked && flowing && now - audioResumedAt >= clearAfter) {
            alarmActive = false
            muted = false
            lastAlarmClearedAt = now
        }

        val heartbeatLate = input.signalingUp && input.pongAgeMs >= HEARTBEAT_WARN_MS
        val iceBad = input.signalingUp &&
            (input.ice == IceHealth.DISCONNECTED || input.ice == IceHealth.FAILED)
        val degraded = heartbeatLate || iceBad || !input.signalingUp || input.localPlaybackFailed ||
            input.mediaVolumeOff || zeroLong

        val level = when {
            alarmActive -> SupervisionLevel.ALARM
            fallbackActive -> SupervisionLevel.WARNING
            !everHadAudio -> if (silence >= NEVER_CONNECTED_WARN_MS) SupervisionLevel.WARNING else SupervisionLevel.STARTING
            silence >= RECOVER_MS -> SupervisionLevel.RECOVERING
            silence >= WARN_MS -> SupervisionLevel.WARNING
            degraded -> SupervisionLevel.WARNING
            else -> SupervisionLevel.OK
        }

        val cause = when {
            level == SupervisionLevel.OK -> OutageCause.NONE
            input.babyMicFailed -> OutageCause.MIC_FAILED
            !input.networkAvailable -> OutageCause.NO_NETWORK
            input.localPlaybackFailed -> OutageCause.PLAYBACK_FAILED
            fallbackActive -> OutageCause.EMERGENCY_AUDIO
            !input.signalingUp -> if (everHadAudio) OutageCause.BABY_UNREACHABLE else OutageCause.NEVER_CONNECTED
            silence >= WARN_MS || !everHadAudio -> when {
                heartbeatLate -> OutageCause.HEARTBEAT_LATE
                iceBad -> OutageCause.MEDIA_PATH
                else -> OutageCause.NO_AUDIO
            }
            // Sound arrives, but something else is wrong:
            input.mediaVolumeOff -> OutageCause.VOLUME_OFF
            zeroLong -> OutageCause.SILENT_SIGNAL
            heartbeatLate -> OutageCause.HEARTBEAT_LATE
            iceBad -> OutageCause.MEDIA_PATH
            else -> OutageCause.UNSTABLE // latched alarm: sound is back but not yet stable
        }

        // --- video ---
        // While the baby's camera is failed no picture can come; once it works again it gets the
        // same grace as after audio-only is switched off (the first frame needs a moment).
        if (input.videoExpected && !input.babyCameraFailed) {
            if (videoExpectedSince < 0) videoExpectedSince = now
        } else {
            videoExpectedSince = -1L
        }
        val frameAge = if (input.lastFrameAtMs >= 0) (now - input.lastFrameAtMs).coerceAtLeast(0) else -1L
        val staleMs = input.videoStaleMs.coerceAtLeast(VIDEO_STALE_MS)
        val videoFresh = frameAge in 0 until staleMs
        val videoStale = frameAge >= staleMs
        if (videoFresh) {
            if (videoFreshSince < 0) videoFreshSince = now
            if (now - videoFreshSince >= VIDEO_HEALTHY_RESET_MS) videoRestarts = 0
        } else {
            videoFreshSince = -1L
        }

        // --- emergency channel (hysteresis) ---
        if (rtcFlowing) {
            if (rtcFlowingSince < 0) rtcFlowingSince = now
        } else {
            rtcFlowingSince = -1L
        }
        if (rtcFresh) fallbackReconnects = 0
        if (!input.signalingUp) {
            fallbackWanted = false
        } else if (!fallbackWanted && rtcSilence >= WARN_MS) {
            fallbackWanted = true
        } else if (fallbackWanted && rtcFlowingSince >= 0 && now - rtcFlowingSince >= FALLBACK_STOP_MS) {
            fallbackWanted = false
        }

        // --- actions ---
        var action = SupervisionAction.NONE
        // While the emergency channel carries the sound, WebRTC rebuilds are spaced out more.
        val interval = if (fallbackActive) {
            (RECONNECT_MIN_INTERVAL_MS shl fallbackReconnects.coerceAtMost(3)).coerceAtMost(FALLBACK_RECONNECT_MAX_MS)
        } else RECONNECT_MIN_INTERVAL_MS
        val reconnectAllowed = lastReconnectAt == Long.MIN_VALUE || now - lastReconnectAt >= interval
        if (input.signalingUp && !input.babyMicFailed && rtcSilence >= RECOVER_MS &&
            input.connectionAgeMs >= RECOVER_MS && reconnectAllowed
        ) {
            // Connected (TCP) but no WebRTC sound for 5 s on a connection that had time to deliver
            // it. (Without signaling the connect loop is already retrying. A failed baby mic is
            // not fixed by reconnecting; the baby retries its microphone itself.)
            action = SupervisionAction.RECONNECT
            lastReconnectAt = now
            if (fallbackActive) fallbackReconnects++
        } else if (videoExpectedSince >= 0 && rtcFresh && input.signalingUp &&
            input.ice == IceHealth.CONNECTED && now >= nextVideoRestartAt && reconnectAllowed
        ) {
            // Stalled since the last frame, but never longer than video has been expected: after
            // audio-only is switched off the baby needs a moment to start its camera.
            val since = when {
                frameAge >= 0 -> frameAge
                input.peerAgeMs >= 0 -> minOf(input.peerAgeMs, input.connectionAgeMs)
                else -> input.connectionAgeMs
            }
            val stalledFor = minOf(since, now - videoExpectedSince)
            if (stalledFor >= maxOf(VIDEO_RESTART_MS, staleMs * 3)) {
                action = SupervisionAction.RESTART_FOR_VIDEO
                lastReconnectAt = now
                videoRestarts++
                val wait = (VIDEO_RESTART_BACKOFF_MS shl (videoRestarts - 1).coerceAtMost(8))
                    .coerceAtMost(VIDEO_RESTART_BACKOFF_MAX_MS)
                nextVideoRestartAt = now + wait
            }
        }

        val alarm = when {
            !alarmActive -> AlarmState.OFF
            muted -> AlarmState.MUTED
            else -> AlarmState.ON
        }
        status = SupervisionStatus(
            level = level,
            alarm = alarm,
            cause = cause,
            silenceMs = silence,
            everHadAudio = everHadAudio,
            frameAgeMs = frameAge,
            videoStale = videoStale,
            action = action,
            rtcSilenceMs = rtcSilence,
            fallbackActive = fallbackActive,
            fallbackWanted = fallbackWanted,
            recentOutages = recentOutages,
            zeroSignalMs = zeroMs,
        )
        return status
    }

    companion object {
        /** No audio (or heartbeat late) this long: warning. */
        const val WARN_MS = 3_000L
        /** Heartbeat (pong) older than this while connected: warning. Pings go out every 1 s. */
        const val HEARTBEAT_WARN_MS = 3_000L
        /** No audio this long: tear down and rebuild the connection. */
        const val RECOVER_MS = 5_000L
        /** No audio this long (after audio had arrived once): loud alarm. */
        const val ALARM_MS = 10_000L
        /** Never any audio since start: warning after this (the plan's 3 s) ... */
        const val NEVER_CONNECTED_WARN_MS = WARN_MS
        /** ... and loud alarm after this (the plan's 10 s; a LAN connect takes ~1-2 s). */
        const val NEVER_CONNECTED_ALARM_MS = ALARM_MS
        /** Audio must arrive this long without a gap before an alarm clears ... */
        const val ALARM_CLEAR_MS = 2_000L
        /** ... and this long while the link is unstable (flapping). */
        const val ALARM_CLEAR_UNSTABLE_MS = 10_000L
        /** Dropouts are counted within this window ... */
        const val OUTAGE_WINDOW_MS = 60_000L
        /** ... and this many of them alarm even if each is shorter than [ALARM_MS]. */
        const val OUTAGES_FOR_ALARM = 3
        /** A dropout within this time after an alarm ended alarms again at once. */
        const val REALARM_WINDOW_MS = 60_000L
        /** Gap between detected audio packets that still counts as continuous ("flowing"). */
        const val FLOW_GAP_MS = 1_500L
        /** Forced reconnects are at least this far apart. */
        const val RECONNECT_MIN_INTERVAL_MS = 5_000L
        /** Picture older than this: show its age and a red frame. */
        const val VIDEO_STALE_MS = 2_000L
        /**
         * Picture age that counts as stale while the baby announces a camera switch
         * (`status.cameras.switching`): the old camera closes, the new one opens (and a failed one
         * is given up after 5 s before the previous camera opens again). Also delays the video
         * restart (3 x this), so a switch never restarts the connection.
         */
        const val CAMERA_SWITCH_STALE_MS = 12_000L

        /** [base] stale time, raised to [CAMERA_SWITCH_STALE_MS] while the baby switches cameras. */
        fun cameraSwitchStaleMs(base: Long, switching: Boolean): Long =
            if (switching) maxOf(base, CAMERA_SWITCH_STALE_MS) else base
        /** Picture stalled this long while audio is fine: restart the peer connection. */
        const val VIDEO_RESTART_MS = 8_000L
        /** Wait after the first video restart; doubles per restart ... */
        const val VIDEO_RESTART_BACKOFF_MS = 15_000L
        /** ... up to this. */
        const val VIDEO_RESTART_BACKOFF_MAX_MS = 300_000L
        /** Video fine this long: the restart backoff starts over. */
        const val VIDEO_HEALTHY_RESET_MS = 60_000L
        /** WebRTC audio flowing this long again: stop the emergency channel. */
        const val FALLBACK_STOP_MS = 2_000L
        /** Longest interval between WebRTC rebuild attempts while the emergency channel works. */
        const val FALLBACK_RECONNECT_MAX_MS = 30_000L
    }
}
