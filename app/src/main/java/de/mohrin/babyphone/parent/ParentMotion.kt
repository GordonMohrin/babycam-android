package de.mohrin.babyphone.parent

import android.content.Context
import android.os.Handler
import android.os.SystemClock
import de.mohrin.babyphone.StatsLog
import de.mohrin.babyphone.diag.DiagLog
import de.mohrin.babyphone.lookback.Lookback
import de.mohrin.babyphone.motion.MotionArea
import de.mohrin.babyphone.motion.MotionChange
import de.mohrin.babyphone.motion.MotionContext
import de.mohrin.babyphone.motion.MotionDebugArgs
import de.mohrin.babyphone.motion.MotionEvent
import de.mohrin.babyphone.motion.MotionMonitor
import de.mohrin.babyphone.motion.MotionPhase
import de.mohrin.babyphone.motion.MotionSensitivity
import de.mohrin.babyphone.motion.MotionSettings
import de.mohrin.babyphone.motion.MotionSettingsStore
import de.mohrin.babyphone.motion.MotionStatus
import de.mohrin.babyphone.motion.MotionTexts
import de.mohrin.babyphone.rtc.fmt1
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/** What the parent screen shows of the motion alert. */
data class MotionUiState(
    val status: MotionStatus = MotionStatus(),
    /** The newest event, until the parent taps OK (null: no banner). */
    val banner: MotionEvent? = null,
    /** "Paused for over a minute" notice (shown for [ParentMotion.NOTICE_MS]). */
    val pausedNotice: Boolean = false,
    /** Paused time while the app was in the background, shown once after returning (0 = none). */
    val backgroundNoticeMs: Long = 0,
    /** Settings are known (the baby unit's name is known); the controls are usable. */
    val ready: Boolean = false,
)

/**
 * The parent unit's motion alert around [MotionMonitor]: frame sink, per-unit settings, chime,
 * notices, logs and the UI state. Lives as long as one [ParentService] instance.
 *
 * Isolation from the sound supervision: nothing here runs on the service's rtc thread except
 * [statsFields] (volatile reads only). The monitor is ticked on the main thread (1 s timer and
 * service state changes); frames are analysed on the sink's own background thread; the chime has
 * its own thread. The supervisor, the watchdog and [AlarmPlayer] are never called; whether the
 * connection alarm is on is read from the published state.
 */
class ParentMotion(
    context: Context,
    private val store: MotionSettingsStore,
    private val mainHandler: Handler,
    /** The service state (any thread). */
    private val state: () -> ParentState,
    /** The connection alarm sounds (or the watchdog alarm): no chime, no notice tone. */
    private val alarmOn: () -> Boolean,
    /** Debug hook `silentAlarm`: chime, vibration and notice tone silent; logic and logs unchanged. */
    private val silent: () -> Boolean,
) {
    private val monitor = MotionMonitor(callbackExecutor = Executor { mainHandler.post(it) })
    val sink = MotionSink(monitor)
    private val chime = MotionChime(context)
    private val mediaSession = AtomicInteger(0)
    private val tickPending = AtomicBoolean(false)
    @Volatile private var running = false
    /** Unit whose settings are applied, null until the baby unit's name is known. */
    private var unitKey: String? = null
    /** Debug edits that came before the unit was known. */
    private var pendingEdit: ((MotionSettings) -> MotionSettings)? = null
    private var lastPhase: MotionPhase = MotionPhase.Off
    private var lastForeground = foreground
    /** Last status, readable from the rtc thread for the stats line. */
    @Volatile private var snapshot = MotionStatus()

    private val timer = object : Runnable {
        override fun run() {
            if (!running) return
            tick()
            mainHandler.postDelayed(this, TIMER_MS)
        }
    }
    private val endPausedNotice = Runnable { _ui.update { it.copy(pausedNotice = false) } }
    private val endBackgroundNotice = Runnable { _ui.update { it.copy(backgroundNoticeMs = 0) } }

    init {
        monitor.onChange = { status, change -> onChange(status, change) }
    }

    /** Main thread: monitoring started. */
    fun start() {
        running = true
        _ui.value = MotionUiState()
        mainHandler.post(timer)
    }

    /** Any thread: a new PeerConnection (the background is learned again). */
    fun newMediaSession() {
        mediaSession.incrementAndGet()
        sink.reset()
        requestTick()
    }

    /** Any thread (cheap): the service state changed; ticks once on the main thread. */
    fun requestTick() {
        if (!running || !tickPending.compareAndSet(false, true)) return
        if (!mainHandler.post { tickPending.set(false); tick() }) tickPending.set(false)
    }

    /** Main thread: another baby unit was chosen. Events go; its settings are loaded once its name is known. */
    fun unitChanged() {
        unitKey = null
        monitor.configure(false, MotionSensitivity.DEFAULT, MotionArea.WHOLE)
        monitor.clearEvents()
        _ui.update { it.copy(banner = null, ready = false) }
        requestTick()
    }

    /** Main thread: the parent changed the settings (UI). */
    fun setSettings(settings: MotionSettings, source: String) {
        val key = unitKey ?: return
        store.set(key, settings)
        applySettings(settings, source)
    }

    /** Current settings of the unit (UI), null if not known yet. */
    fun currentSettings(): MotionSettings? = unitKey?.let { store.get(it) }

    /** Main thread: debug hook (`--ez motion`, `--es motionSens`, `--es motionArea`). */
    fun debugEdit(enabled: Boolean?, sensitivity: String?, area: String?) {
        val edit: (MotionSettings) -> MotionSettings = { MotionDebugArgs.apply(it, enabled, sensitivity, area) }
        val key = unitKey
        if (key == null) {
            val before = pendingEdit
            pendingEdit = if (before == null) edit else { s -> edit(before(s)) }
            DiagLog.log("MOTION", "debug settings kept until the baby unit is known (enabled=$enabled sens=$sensitivity area=$area)")
            return
        }
        setSettings(edit(store.get(key)), "debug")
    }

    /** Main thread: the banner's OK. */
    fun dismissBanner(id: Int) {
        _ui.update { if (it.banner?.id == id) it.copy(banner = null) else it }
    }

    /** Main thread: the service ends. Events are cleared, threads end. */
    fun release() {
        running = false
        mainHandler.removeCallbacks(timer)
        mainHandler.removeCallbacks(endPausedNotice)
        mainHandler.removeCallbacks(endBackgroundNotice)
        monitor.onChange = null
        monitor.configure(false, MotionSensitivity.DEFAULT, MotionArea.WHOLE)
        monitor.clearEvents()
        sink.release()
        chime.release()
        snapshot = MotionStatus()
        _ui.value = MotionUiState()
    }

    /** Main thread. */
    private fun tick() {
        if (!running) return
        val st = state()
        loadSettingsIfNeeded(st)
        val fg = foreground
        monitor.tick(context = MotionContext.from(st, mediaSession.get(), fg))
        if (fg != lastForeground) {
            lastForeground = fg
            if (fg) {
                val ms = monitor.takeBackgroundPausedMs()
                if (ms >= 1_000) {
                    log("backgroundNotice pausedMs=$ms")
                    _ui.update { it.copy(backgroundNoticeMs = ms) }
                    mainHandler.removeCallbacks(endBackgroundNotice)
                    mainHandler.postDelayed(endBackgroundNotice, NOTICE_MS)
                }
            }
        }
    }

    private fun loadSettingsIfNeeded(st: ParentState) {
        val key = st.unitName.trim()
        if (key.isEmpty() || key == unitKey) return
        unitKey = key
        var settings = store.get(key)
        pendingEdit?.let { edit ->
            pendingEdit = null
            settings = edit(settings)
            store.set(key, settings)
        }
        _ui.update { it.copy(ready = true) }
        applySettings(settings, "load")
    }

    private fun applySettings(settings: MotionSettings, source: String) {
        log("settings ${settings.logValue} source=$source")
        monitor.configure(settings.enabled, settings.sensitivity, settings.effectiveArea)
    }

    /** Main thread (monitor callback executor). */
    private fun onChange(status: MotionStatus, change: MotionChange) {
        if (!running) return
        snapshot = status
        _ui.update { ui ->
            val banner = when (change) {
                is MotionChange.Detected -> change.event
                is MotionChange.Cleared -> null
                else -> ui.banner?.let { b -> status.events.firstOrNull { it.id == b.id } ?: b }
            }
            ui.copy(status = status, banner = banner)
        }
        when (change) {
            is MotionChange.Phase -> logPhase(status)
            is MotionChange.Detected -> {
                val e = change.event
                val sound = chimeIfAllowed(change.chime)
                log(
                    "detected id=${e.id} time=${MotionTexts.clockTime(e.startWall)} cells=${e.cells} need=${e.neededCells}" +
                        " chime=$sound area=${status.area.logValue} sens=${status.sensitivity.key}",
                )
            }
            is MotionChange.Repeated -> log("repeat id=${change.event.id} chime=${chimeIfAllowed(true)}")
            is MotionChange.Ended -> log("end id=${change.event.id} durationMs=${change.event.durationMs} peakCells=${change.event.peakCells}")
            is MotionChange.GlobalChange -> log("global")
            is MotionChange.PausedTooLong -> {
                val sound = when {
                    alarmOn() -> "0"
                    silent() -> "silent"
                    else -> "1"
                }
                log("pausedNotice reason=${change.reason.key} sound=$sound")
                if (sound == "1") NoticeTone.play()
                _ui.update { it.copy(pausedNotice = true) }
                mainHandler.removeCallbacks(endPausedNotice)
                mainHandler.postDelayed(endPausedNotice, NOTICE_MS)
            }
            else -> Unit
        }
    }

    /** "1" played, "0" not (cooldown or connection alarm on), "silent" (debug hook). */
    private fun chimeIfAllowed(wanted: Boolean): String {
        if (!wanted || alarmOn()) return "0"
        if (silent()) return "silent"
        chime.play()
        return "1"
    }

    private fun logPhase(status: MotionStatus) {
        val old = lastPhase
        val now = status.phase
        lastPhase = now
        val reason = now.pauseReason
        when {
            reason != null && old.pauseReason != reason -> log("paused reason=${reason.key}")
            old is MotionPhase.Paused && now !is MotionPhase.Paused && now != MotionPhase.Off -> log("resumed phase=${now.name}")
            else -> DiagLog.log("MOTION", "phase ${old.name} -> ${now.name}")
        }
    }

    private fun log(text: String) {
        StatsLog.line("motion $text")
        DiagLog.log("MOTION", text)
    }

    /** Motion fields of the parent's stats line (rtc thread: volatile reads only). */
    fun statsFields(): String {
        val s = snapshot
        val p = s.phase
        return " motion=${p.name} motionReason=${p.pauseReason?.key ?: "-"} moving=${if (s.moving) 1 else 0}" +
            " motionEvents=${s.events.size} motionArea=${s.area.logValue} motionSens=${s.sensitivity.key}" +
            " motionAnalysed=${sink.analysedFrames} motionBusyDrops=${sink.droppedBusy} motionFailures=${sink.failureCount}" +
            " motionTapCopies=${sink.tapCopyCount} motionOwnCopies=${sink.ownCopyCount} motionCopyMs=${fmt1(sink.copyMs)} motionAnalyseMs=${fmt1(sink.analyseMs)}" +
            " motionForeground=${if (foreground) 1 else 0}"
    }

    companion object {
        private const val TIMER_MS = 1_000L
        /** How long the paused / background notices stay. */
        const val NOTICE_MS = 15_000L

        private val _ui = MutableStateFlow(MotionUiState())
        /** The motion alert of the running parent unit, for the screen. */
        val ui: StateFlow<MotionUiState> = _ui

        /** The parent screen's activity is started (set by MainActivity). */
        @Volatile var foreground = false

        /** Whether [event] can still be looked back at (its start minus 5 s is within the buffer). */
        fun canLookBack(event: MotionEvent, nowMono: Long = SystemClock.elapsedRealtime()): Boolean =
            event.startMono - LOOKBACK_LEAD_MS > nowMono - Lookback.MAX_BACK_MS

        /** Look back starts this long before the event. */
        const val LOOKBACK_LEAD_MS = 5_000L
    }
}
