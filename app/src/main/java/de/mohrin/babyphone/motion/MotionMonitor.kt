package de.mohrin.babyphone.motion

import android.os.SystemClock
import de.mohrin.babyphone.parent.ParentState
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.ReentrantLock

/** Why the motion alert does not watch right now although it is switched on. */
enum class MotionPauseReason(val key: String) {
    /** No picture arrives (frozen, stale, decoder stopped). */
    NO_PICTURE("noPicture"),
    /** The parent switched the picture off (audio only). */
    AUDIO_ONLY("audioOnly"),
    /** The baby unit is on standby (chosen by a parent unit or on the baby unit). */
    STANDBY("standby"),
    /** No picture while the app is in the background. */
    BACKGROUND("background"),
    /** Not connected to the baby unit. */
    NOT_CONNECTED("notConnected"),
}

/** What the motion alert is doing. */
sealed class MotionPhase(
    /** Short name for logs and the state line: off, grace, active, paused. */
    val name: String,
) {
    data object Off : MotionPhase("off")

    /** Learning the picture after a (re)start; nothing is detected yet. */
    data object Grace : MotionPhase("grace")

    data object Active : MotionPhase("active")

    data class Paused(val reason: MotionPauseReason) : MotionPhase("paused")

    val pauseReason: MotionPauseReason? get() = (this as? Paused)?.reason
}

/** One detected movement: from its trigger until [MotionConfig.EVENT_END_MS] after its last motion frame. */
data class MotionEvent(
    /** 1, 2, 3, ... per [MotionMonitor] (not reset by [MotionMonitor.clearEvents]). */
    val id: Int,
    /** Monotonic ms of the trigger (same clock as the look-back buffer). */
    val startMono: Long,
    /** Wall-clock ms of the trigger (for the time shown). */
    val startWall: Long,
    /** Monotonic ms of the last motion frame of this event. */
    val lastMotionMono: Long,
    /** Set when the event ended. */
    val endMono: Long? = null,
    /** Most changed cells in one frame. */
    val peakCells: Int,
    /** Changed cells of the triggering frame and what was needed. */
    val cells: Int,
    val neededCells: Int,
    /** The trigger chimed (false: within the cooldown of an earlier chime). */
    val chimed: Boolean,
    /** Reminder chimes of continuing motion. */
    val repeats: Int = 0,
) {
    val isOpen: Boolean get() = endMono == null

    /** From the trigger to the last motion frame. */
    val durationMs: Long get() = lastMotionMono - startMono
}

/** What changed, delivered with the new status to [MotionMonitor.onChange]. */
sealed class MotionChange {
    /** Enabled, sensitivity or area changed. */
    data object Settings : MotionChange()

    /** The phase changed (also pause reasons). */
    data object Phase : MotionChange()

    /** "Moving" went on or off. */
    data object Moving : MotionChange()

    /** A new event opened; [chime] = play the chime now (not within the cooldown). */
    data class Detected(val event: MotionEvent, val chime: Boolean) : MotionChange()

    /** Continuing motion: reminder chime for an open event. */
    data class Repeated(val event: MotionEvent) : MotionChange()

    /** The event ended. */
    data class Ended(val event: MotionEvent) : MotionChange()

    /** The event list was cleared. */
    data object Cleared : MotionChange()

    /** A whole-picture light change was ignored (at most once per [MotionConfig.GLOBAL_REPORT_INTERVAL_MS]). */
    data object GlobalChange : MotionChange()

    /**
     * The alert has been paused without the parent choosing it (not [MotionPauseReason.AUDIO_ONLY])
     * for longer than [MotionConfig.PAUSED_NOTICE_MS]: once per pause episode, with the current
     * reason. The app plays the notice tone (unless the connection alarm sounds).
     */
    data class PausedTooLong(val reason: MotionPauseReason) : MotionChange()
}

/** Snapshot of the motion alert for the UI. */
data class MotionStatus(
    val enabled: Boolean = false,
    val sensitivity: MotionSensitivity = MotionSensitivity.DEFAULT,
    val area: MotionArea = MotionArea.WHOLE,
    val phase: MotionPhase = MotionPhase.Off,
    /** Motion within the last [MotionConfig.MOVING_HOLD_MS]. */
    val moving: Boolean = false,
    /** Newest event (open or ended), null if none since [MotionMonitor.clearEvents]. */
    val lastEvent: MotionEvent? = null,
    /** Newest first, at most [MotionConfig.MAX_EVENTS]. */
    val events: List<MotionEvent> = emptyList(),
    /** Monotonic ms of the last analysed frame, -1 none. */
    val lastAnalysedMs: Long = -1,
    /** How long the current pause lasts, 0 if not paused. */
    val pausedForMs: Long = 0,
    /** Paused time accumulated while the app was not in the foreground (see [MotionMonitor.takeBackgroundPausedMs]). */
    val backgroundPausedMs: Long = 0,
    /** Changed / needed cells of the last analysed frame (diagnostics). */
    val lastChangedCells: Int = 0,
    val neededCells: Int = 0,
)

/**
 * What the app knows about the monitoring, fed to [MotionMonitor.tick]. A change of
 * [mediaSession], [connected], [cameraSwitching], [brightness], the light fields or of
 * [audioOnly] restarts the background (grace); [foreground] alone does not.
 */
data class MotionContext(
    /** Monitoring with ICE connected. */
    val connected: Boolean = true,
    /** The parent switched the picture off. */
    val audioOnly: Boolean = false,
    /** The baby unit is on standby: no picture on purpose. */
    val standby: Boolean = false,
    /** The parent screen is in the foreground (activity started / resumed). */
    val foreground: Boolean = true,
    /** The baby unit is switching cameras (`status.cameras.switching`). */
    val cameraSwitching: Boolean = false,
    /** The parent's brightness slider ([ParentState.brightness]). */
    val brightness: Int = 0,
    /** `status.light` level / lowLight / night. */
    val lightLevel: Int = 0,
    val lowLight: Boolean = false,
    val night: Boolean = false,
    /** Changes with every new connection / PeerConnection (the service's PeerConnection generation). */
    val mediaSession: Int = 0,
) {
    companion object {
        /**
         * The context of a service state: connected = running with ICE connected or completed.
         * [mediaSession] is a counter the service increments per PeerConnection.
         */
        fun from(state: ParentState, mediaSession: Int, foreground: Boolean): MotionContext {
            val status = state.babyStatus
            val light = status?.light
            return MotionContext(
                connected = state.running && (state.ice == "CONNECTED" || state.ice == "COMPLETED"),
                audioOnly = state.audioOnly,
                standby = state.babyStandby,
                foreground = foreground,
                cameraSwitching = status?.cameras?.switching == true,
                brightness = state.brightness,
                lightLevel = light?.level ?: 0,
                lowLight = light?.lowLight ?: false,
                night = light?.night ?: false,
                mediaSession = mediaSession,
            )
        }
    }
}

/**
 * The motion alert's state machine around [MotionDetector]: events, chime cooldown and
 * reminders, "moving", and the pause when no frame is analysed.
 *
 * Thread-safe: [submit] comes from the analysis thread, [tick] and the settings from the main
 * thread. [onChange] is called only on changes, never per frame, outside the lock, on
 * [callbackExecutor] (synchronously on the calling thread if null).
 *
 * @param clock monotonic ms (the look-back buffer's clock)
 * @param wallClock wall-clock ms for the event times
 * @param callbackExecutor where [onChange] runs (the app passes the main thread)
 */
class MotionMonitor(
    private val clock: () -> Long = { SystemClock.elapsedRealtime() },
    private val wallClock: () -> Long = { System.currentTimeMillis() },
    private val callbackExecutor: Executor? = null,
) {
    private val lock = ReentrantLock()

    private val detector = MotionDetector()
    private var status = MotionStatus()
    private var context: MotionContext? = null
    private var nextId = 1
    private var openEvent: MotionEvent? = null
    private var lastChimeMs: Long? = null
    private var lastMotionMs: Long? = null
    private var lastGlobalReportMs: Long? = null
    /** Reference for "no frame for 3 s" before the first frame after a (re)start. */
    private var watchSinceMs = 0L
    private var pauseStartMs: Long? = null
    /** Start of the current pause the parent did not choose (see [MotionChange.PausedTooLong]). */
    private var unwantedPauseStartMs: Long? = null
    private var pausedNoticeGiven = false
    /** Decoded frame size of the last submitted frame (width * 100000 + height). */
    private var lastSourceSize: Long? = null
    private var accountedMs: Long? = null

    @Volatile private var callback: ((MotionStatus, MotionChange) -> Unit)? = null

    /** Called on every change (see the class comment). */
    var onChange: ((MotionStatus, MotionChange) -> Unit)?
        get() = callback
        set(value) {
            callback = value
        }

    private val wants = AtomicBoolean(false)

    /** Current snapshot. */
    val currentStatus: MotionStatus
        get() {
            lock.lock()
            try {
                return status
            } finally {
                lock.unlock()
            }
        }

    /**
     * Cheap check for the frame sink (decoder thread): frames are wanted only while enabled.
     * Never waits for an analysis that holds the lock.
     */
    val wantsFrames: Boolean get() = wants.get()

    // Settings

    /**
     * Switches the alert on/off and sets sensitivity and area (clamped). Any change restarts the
     * background (grace); switching off ends an open event and clears "moving".
     */
    fun configure(enabled: Boolean, sensitivity: MotionSensitivity, area: MotionArea) {
        val a = if (area.isWhole) MotionArea.WHOLE else area.clamped()
        val changes = ArrayList<MotionChange>()
        lock.lock()
        val now = clock()
        account(now)
        val wasEnabled = status.enabled
        if (wasEnabled != enabled || status.sensitivity != sensitivity || status.area != a) {
            status = status.copy(enabled = enabled, sensitivity = sensitivity, area = a)
            detector.setSensitivity(sensitivity)
            detector.setArea(a)
            if (enabled && !wasEnabled) detector.reset(MotionResetReason.ENABLED)
            restartWatch(now)
            changes.add(MotionChange.Settings)
            if (!enabled) stopWatching(changes)
            updatePhase(now, changes)
        }
        unlockAndDeliver(changes)
    }

    /** Restarts the background model (grace) for [reason]. */
    fun resetGrace(reason: MotionResetReason) {
        val changes = ArrayList<MotionChange>()
        lock.lock()
        val now = clock()
        detector.reset(reason)
        restartWatch(now)
        updatePhase(now, changes)
        unlockAndDeliver(changes)
    }

    /** Clears the event list (monitoring stopped). Event ids keep counting. */
    fun clearEvents() {
        val changes = ArrayList<MotionChange>()
        lock.lock()
        val now = clock()
        openEvent?.let { endEvent(it, changes) }
        openEvent = null
        status = status.copy(events = emptyList(), lastEvent = null)
        setMoving(false, changes)
        lastChimeMs = null
        lastMotionMs = null
        updatePhase(now, changes)
        changes.add(MotionChange.Cleared)
        unlockAndDeliver(changes)
    }

    /**
     * The paused time accumulated while the app was not in the foreground, reset to 0 (shown
     * once on return to the foreground).
     */
    fun takeBackgroundPausedMs(): Long {
        lock.lock()
        try {
            val ms = status.backgroundPausedMs
            status = status.copy(backgroundPausedMs = 0)
            return ms
        } finally {
            lock.unlock()
        }
    }

    // Frames (analysis thread)

    /**
     * Analyses one luma picture as copied from the frame (any size; it is reduced to the
     * analysis grid and turned upright by [rotation], clockwise degrees). Ignored (null) while
     * disabled. [sourceWidth] x [sourceHeight] is the decoded frame size before scaling (0 =
     * unknown): when the encoder steps its resolution (bandwidth adaptation), every edge gets
     * sharper or softer while the grid size stays the same, so the background restarts like on
     * a grid size change.
     */
    fun submit(luma: LumaImage, rotation: Int, atMs: Long, sourceWidth: Int = 0, sourceHeight: Int = 0): MotionFrameResult? {
        if (!wantsFrames) return null
        // The heavy part outside the lock: grid + rotation.
        val grid = luma.analysisGrid().rotated(rotation)
        val changes = ArrayList<MotionChange>()
        lock.lock()
        if (!status.enabled) {
            lock.unlock()
            return null
        }
        account(atMs)
        if (sourceWidth > 0 && sourceHeight > 0) {
            val size = sourceWidth.toLong() * 100_000 + sourceHeight
            val last = lastSourceSize
            if (last != null && last != size) detector.reset(MotionResetReason.PICTURE_CHANGE)
            lastSourceSize = size
        }
        val result = detector.process(grid, rotation, atMs)
        status = status.copy(lastAnalysedMs = atMs, lastChangedCells = result.changedCells, neededCells = result.neededCells)
        handle(result, atMs, changes)
        updatePhase(atMs, changes)
        unlockAndDeliver(changes)
        return result
    }

    /** [submit] for a capture copy (its rotation and source size). */
    fun submit(copy: LumaCopy, atMs: Long): MotionFrameResult? =
        submit(copy.image(), copy.rotation, atMs, copy.sourceWidth, copy.sourceHeight)

    // Tick (main thread, about once a second and on service state updates)

    /** Pause detection, event end, "moving" timeout; a context change restarts the background. */
    fun tick(nowMs: Long? = null, context: MotionContext) {
        val changes = ArrayList<MotionChange>()
        lock.lock()
        val now = nowMs ?: clock()
        account(now)
        val old = this.context
        if (old != null && status.enabled) {
            val reason = resetReason(old, context)
            if (reason != null) {
                detector.reset(reason)
                restartWatch(now)
            }
        }
        this.context = context
        if (status.enabled) expire(now, changes)
        updatePhase(now, changes)
        unlockAndDeliver(changes)
    }

    // Internals (lock held)

    /**
     * Adds the time since the last call to [MotionStatus.backgroundPausedMs] if the alert was
     * paused and the app not in the foreground during it (call before the context or phase changes).
     */
    private fun account(now: Long) {
        val acc = accountedMs
        if (acc != null && status.phase is MotionPhase.Paused && context?.foreground == false && now > acc) {
            status = status.copy(backgroundPausedMs = status.backgroundPausedMs + (now - acc))
        }
        accountedMs = maxOf(acc ?: now, now)
    }

    private fun restartWatch(now: Long) {
        watchSinceMs = now
    }

    private fun handle(r: MotionFrameResult, now: Long, changes: MutableList<MotionChange>) {
        when (r.kind) {
            MotionFrameResult.Kind.TRIGGERED -> {
                lastMotionMs = now
                val open = openEvent
                if (open != null) {
                    var e = open.copy(lastMotionMono = now, peakCells = maxOf(open.peakCells, r.changedCells))
                    val lastChime = lastChimeMs
                    if (lastChime != null && now - lastChime >= MotionConfig.COOLDOWN_MS) {
                        lastChimeMs = now
                        e = e.copy(repeats = e.repeats + 1)
                        store(e)
                        changes.add(MotionChange.Repeated(e))
                    } else {
                        store(e)
                    }
                } else {
                    val lastChime = lastChimeMs
                    val chime = lastChime == null || now - lastChime >= MotionConfig.COOLDOWN_MS
                    if (chime) lastChimeMs = now
                    val e = MotionEvent(
                        id = nextId, startMono = now, startWall = wallClock(), lastMotionMono = now, endMono = null,
                        peakCells = r.changedCells, cells = r.changedCells, neededCells = r.neededCells, chimed = chime, repeats = 0,
                    )
                    nextId++
                    status = status.copy(events = (listOf(e) + status.events).take(MotionConfig.MAX_EVENTS), lastEvent = e)
                    openEvent = e
                    changes.add(MotionChange.Detected(e, chime))
                }
                setMoving(true, changes)
            }
            MotionFrameResult.Kind.GLOBAL_CHANGE -> {
                val last = lastGlobalReportMs
                if (last == null || now - last >= MotionConfig.GLOBAL_REPORT_INTERVAL_MS) {
                    lastGlobalReportMs = now
                    changes.add(MotionChange.GlobalChange)
                }
                expire(now, changes)
            }
            MotionFrameResult.Kind.GRACE, MotionFrameResult.Kind.QUIET, MotionFrameResult.Kind.MOTION -> expire(now, changes)
        }
    }

    /** Ends an event after [MotionConfig.EVENT_END_MS] without motion; "moving" after [MotionConfig.MOVING_HOLD_MS]. */
    private fun expire(now: Long, changes: MutableList<MotionChange>) {
        val last = lastMotionMs
        if (last != null) {
            if (now - last >= MotionConfig.MOVING_HOLD_MS) setMoving(false, changes)
            val e = openEvent
            if (e != null && now - e.lastMotionMono >= MotionConfig.EVENT_END_MS) endEvent(e, changes)
        } else {
            setMoving(false, changes)
        }
    }

    private fun endEvent(event: MotionEvent, changes: MutableList<MotionChange>) {
        val e = event.copy(endMono = event.lastMotionMono + MotionConfig.EVENT_END_MS)
        store(e)
        openEvent = null
        changes.add(MotionChange.Ended(e))
    }

    /** Replaces the stored copy of [e] in the list and as last event. */
    private fun store(e: MotionEvent) {
        if (openEvent?.id == e.id) openEvent = e
        status = status.copy(
            events = status.events.map { if (it.id == e.id) e else it },
            lastEvent = if (status.lastEvent?.id == e.id) e else status.lastEvent,
        )
    }

    private fun setMoving(moving: Boolean, changes: MutableList<MotionChange>) {
        if (status.moving != moving) {
            status = status.copy(moving = moving)
            changes.add(MotionChange.Moving)
        }
    }

    /** Disabled: end the open event, clear "moving". */
    private fun stopWatching(changes: MutableList<MotionChange>) {
        openEvent?.let { endEvent(it, changes) }
        setMoving(false, changes)
        lastMotionMs = null
    }

    private fun updatePhase(now: Long, changes: MutableList<MotionChange>) {
        val phase: MotionPhase = if (!status.enabled) {
            MotionPhase.Off
        } else {
            val ctx = context ?: MotionContext()
            val reference = maxOf(status.lastAnalysedMs, watchSinceMs)
            val frameFresh = status.lastAnalysedMs >= 0 && now - status.lastAnalysedMs <= MotionConfig.PAUSE_AFTER_MS
            val waitedTooLong = now - reference > MotionConfig.PAUSE_AFTER_MS
            when {
                ctx.standby -> MotionPhase.Paused(MotionPauseReason.STANDBY)
                ctx.audioOnly -> MotionPhase.Paused(MotionPauseReason.AUDIO_ONLY)
                frameFresh -> if (detector.isInGrace) MotionPhase.Grace else MotionPhase.Active
                !ctx.connected -> MotionPhase.Paused(MotionPauseReason.NOT_CONNECTED)
                waitedTooLong -> MotionPhase.Paused(if (ctx.foreground) MotionPauseReason.NO_PICTURE else MotionPauseReason.BACKGROUND)
                else -> MotionPhase.Grace
            }
        }
        if (phase is MotionPhase.Paused) {
            val start = pauseStartMs ?: now
            pauseStartMs = start
            status = status.copy(pausedForMs = now - start)
        } else {
            pauseStartMs = null
            status = status.copy(pausedForMs = 0)
        }
        if (phase != status.phase) {
            if (phase is MotionPhase.Paused) {
                // Paused: the open event cannot continue.
                openEvent?.let { endEvent(it, changes) }
                setMoving(false, changes)
            }
            status = status.copy(phase = phase)
            changes.add(MotionChange.Phase)
        }
        val framesArrive = status.lastAnalysedMs >= 0 && now - status.lastAnalysedMs <= MotionConfig.PAUSE_AFTER_MS
        checkUnwantedPause(phase, framesArrive, now, changes)
    }

    /**
     * One [MotionChange.PausedTooLong] per pause episode that the parent did not choose. The
     * episode lasts while no frames arrive: across reason changes among noPicture / background /
     * notConnected and across a grace without frames (the stale-picture handling restarts the
     * video with growing backoff, each restart briefly shows grace while waiting for the picture
     * - that must not restart the minute). Arriving frames, "picture switched off" and switching
     * off end it.
     */
    private fun checkUnwantedPause(phase: MotionPhase, framesArrive: Boolean, now: Long, changes: MutableList<MotionChange>) {
        if (phase == MotionPhase.Off || phase.pauseReason == MotionPauseReason.AUDIO_ONLY ||
            phase.pauseReason == MotionPauseReason.STANDBY || framesArrive) {
            unwantedPauseStartMs = null
            pausedNoticeGiven = false
            return
        }
        // Grace while waiting for the picture: the episode (if any) goes on, nothing starts.
        val reason = phase.pauseReason ?: return
        val start = unwantedPauseStartMs ?: now
        unwantedPauseStartMs = start
        if (!pausedNoticeGiven && now - start > MotionConfig.PAUSED_NOTICE_MS) {
            pausedNoticeGiven = true
            changes.add(MotionChange.PausedTooLong(reason))
        }
    }

    /**
     * Called with the lock held; releases it. With an executor the changes are enqueued before
     * the lock is released, so the snapshots arrive in the order they were taken (the analysis
     * thread and the main thread both change the status; enqueueing after unlocking could let an
     * older snapshot overwrite a newer one in the app).
     */
    private fun unlockAndDeliver(changes: List<MotionChange>) {
        wants.set(status.enabled)
        val snapshot = status
        val cb = callback
        if (changes.isEmpty() || cb == null) {
            lock.unlock()
            return
        }
        val ex = callbackExecutor
        if (ex != null) {
            try {
                ex.execute { for (c in changes) cb(snapshot, c) }
            } finally {
                lock.unlock()
            }
        } else {
            lock.unlock()
            for (c in changes) cb(snapshot, c)
        }
    }

    companion object {
        /** The reset reason for a context change, null if nothing relevant changed. */
        fun resetReason(a: MotionContext, b: MotionContext): MotionResetReason? = when {
            a.mediaSession != b.mediaSession || a.connected != b.connected -> MotionResetReason.SESSION
            a.cameraSwitching != b.cameraSwitching -> MotionResetReason.CAMERA_SWITCH
            a.brightness != b.brightness -> MotionResetReason.BRIGHTNESS
            a.lightLevel != b.lightLevel || a.lowLight != b.lowLight || a.night != b.night -> MotionResetReason.LIGHT
            a.audioOnly != b.audioOnly -> MotionResetReason.OTHER
            else -> null
        }
    }
}
