package de.mohrin.babyphone.parent

import android.app.Service
import de.mohrin.babyphone.pairing.PairingCode
import de.mohrin.babyphone.pairing.PairingPrompt
import de.mohrin.babyphone.pairing.ParentHandshake
import de.mohrin.babyphone.pairing.ParentPairing
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Binder
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.text.format.DateFormat
import android.util.Log
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import de.mohrin.babyphone.Notifications
import de.mohrin.babyphone.Prefs
import de.mohrin.babyphone.R
import de.mohrin.babyphone.StatsLog
import de.mohrin.babyphone.diag.DiagLog
import de.mohrin.babyphone.lookback.Lookback
import de.mohrin.babyphone.lookback.LookbackMode
import de.mohrin.babyphone.lookback.LookbackPolicy
import de.mohrin.babyphone.lookback.LookbackRecorder
import de.mohrin.babyphone.lookback.LookbackView
import de.mohrin.babyphone.BuildConfig
import de.mohrin.babyphone.fallback.FallbackSequence
import de.mohrin.babyphone.fallback.MuLaw
import de.mohrin.babyphone.fallback.pcmLevel
import de.mohrin.babyphone.light.Brightness
import de.mohrin.babyphone.light.DisplayBoost
import de.mohrin.babyphone.motion.MotionSettings
import de.mohrin.babyphone.motion.MotionSettingsStore
import de.mohrin.babyphone.net.ConnectError
import de.mohrin.babyphone.net.ConnectErrors
import de.mohrin.babyphone.net.NetUtils
import de.mohrin.babyphone.protocol.BabyStatus
import de.mohrin.babyphone.protocol.DeviceHealth
import de.mohrin.babyphone.net.KeepAwakeLocks
import de.mohrin.babyphone.net.NetworkWatch
import de.mohrin.babyphone.protocol.Message
import de.mohrin.babyphone.protocol.Protocol
import de.mohrin.babyphone.protocol.Role
import de.mohrin.babyphone.rtc.CreateSdpObserver
import de.mohrin.babyphone.rtc.PcObserver
import de.mohrin.babyphone.rtc.CameraCatalog
import de.mohrin.babyphone.rtc.CameraChoice
import de.mohrin.babyphone.rtc.ProxyVideoSink

import de.mohrin.babyphone.rtc.RtcCommon
import de.mohrin.babyphone.rtc.RtcExecutor
import de.mohrin.babyphone.rtc.SdpMunger
import de.mohrin.babyphone.rtc.SetSdpObserver
import de.mohrin.babyphone.rtc.StatsSummary
import de.mohrin.babyphone.rtc.WebRtcInit
import de.mohrin.babyphone.rtc.fmt1
import de.mohrin.babyphone.rtc.fmt2
import de.mohrin.babyphone.signaling.SignalingConnection
import de.mohrin.babyphone.util.Backoff
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import org.webrtc.DefaultVideoDecoderFactory
import org.webrtc.DefaultVideoEncoderFactory
import org.webrtc.EglBase
import org.webrtc.IceCandidate
import org.webrtc.MediaStreamTrack
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.RtpTransceiver
import org.webrtc.SessionDescription
import org.webrtc.AudioTrack as RtcAudioTrack
import org.webrtc.VideoSink
import org.webrtc.VideoTrack
import org.webrtc.audio.JavaAudioDeviceModule
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Coarse link state, kept for the `state=` field of the stats line (phase 1 tests parse it).
 * Since phase 2 it is DERIVED from the supervision level: CONNECTED only while audio arrives.
 */
enum class LinkState { DISCONNECTED, CONNECTING, CONNECTED, RECONNECTING }

fun linkStateFor(level: SupervisionLevel, audioArriving: Boolean = false): LinkState = when {
    level == SupervisionLevel.OK -> LinkState.CONNECTED
    level == SupervisionLevel.STARTING -> LinkState.CONNECTING
    // A warning or alarm that is not about the link (volume off, baby microphone failed, ...):
    // sound still arrives, so nothing is being reconnected.
    audioArriving -> LinkState.CONNECTED
    else -> LinkState.RECONNECTING
}

data class ParentState(
    val running: Boolean = false,
    val host: String = "",
    val port: Int = Protocol.DEFAULT_PORT,
    val unitName: String = "",
    val link: LinkState = LinkState.DISCONNECTED,
    // Supervision (the source of truth for what the UI claims)
    val level: SupervisionLevel = SupervisionLevel.STARTING,
    val alarm: AlarmState = AlarmState.OFF,
    val cause: OutageCause = OutageCause.NONE,
    /** ms since audio last arrived (or since start if never). */
    val silenceMs: Long = 0,
    val everHadAudio: Boolean = false,
    /** ms since the baby's hello on the current connection, -1 if not connected. */
    val connectedForMs: Long = -1,
    val networkUsable: Boolean = true,
    val silentAlarm: Boolean = false,
    // Media / diagnostics
    val ice: String = "-",
    val pingAgeMs: Long = -1,
    val rttMs: Long = -1,
    val frameAgeMs: Long = -1,
    val videoStale: Boolean = false,
    val audioLevel: Double = -1.0,
    val bitrateKbps: Long = -1,
    val fps: Double = -1.0,
    val videoCodec: String = "-",
    val frameWidth: Int = 0,
    val frameHeight: Int = 0,
    // Volumes (index, max); -1 unknown
    val mediaVolume: Int = -1,
    val mediaVolumeMax: Int = -1,
    val alarmVolume: Int = -1,
    val alarmVolumeMax: Int = -1,
    /** Failed connection attempts since the last successful hello. */
    val attempts: Int = 0,
    val lastError: String? = null,
    /** Classified reason of the last connect failure / close, for a concrete text. */
    val errorKind: ConnectError? = null,
    // Phase 2: baby status, emergency channel, audio-only
    /** Latest status from the baby unit on this connection, null if none (old baby / not connected). */
    val babyStatus: BabyStatus? = null,
    val babyWarnings: Set<BabyWarning> = emptySet(),
    /** Sound currently arrives only over the TCP emergency channel. */
    val fallbackActive: Boolean = false,
    val fallbackRequested: Boolean = false,
    val audioOnly: Boolean = false,
    /** Debug test hook: WebRTC audio is ignored (forces the emergency channel). */
    val blockRtcAudio: Boolean = false,
    /** The baby unit can switch video per parent (null = not known yet / not connected). */
    val babyVideoControl: Boolean? = null,
    /** This phone's audio output reported an error on the current connection. */
    val playbackFailed: Boolean = false,
    /** The service was restarted by the system after its process had been killed. */
    val restoredAfterKill: Boolean = false,
    /**
     * Monitoring ended because the user pressed Stop on the baby unit (`bye stopped_by_user`):
     * no alarm, no reconnect. Kept in the state after the service stopped, for the screens.
     */
    val stoppedByBaby: Boolean = false,
    /** Wall-clock time of that stop (for "stopped at 21:14"), 0 if none. */
    val babyStoppedAtWallMs: Long = 0L,
    // Look-back (last minute of the picture, in memory only)
    val lookbackMode: LookbackMode = LookbackMode.OFF,
    /** Wall-clock time the buffer was dropped because of low memory, 0 if never (this run). */
    val lookbackDroppedAtWallMs: Long = 0L,
    // Brightness (0.2.3): one slider; camera on the baby unit + digital gain on this display
    /** Slider position 0..[Brightness.SLIDER_MAX] (0 = Auto), persisted on this phone. */
    val brightness: Int = 0,
    /** The parent's own volume of the baby's sound, percent (AppVolume). */
    val appVolume: Int = AppVolume.DEFAULT,
    /** Digital gain of this phone's display (live picture and look-back), 1 = off. */
    val displayGain: Double = 1.0,
    /** The baby's camera follows the slider (false: old baby / camera not adjustable: all digital). */
    val cameraControl: Boolean = true,
    /** The baby unit can switch cameras on request (0.2.4, [Protocol.CAP_CAMERA_SWITCH]). */
    val babyCameraSwitch: Boolean = false,
    // Pairing and standby (0.3.0, protocol version 2)
    /** The user must type (again) the code shown on the baby unit; NONE while paired/connected. */
    val pairing: PairingPrompt = PairingPrompt.NONE,
    /** Name of the baby unit that asks for the code (from its hello), null if unknown. */
    val pairingUnit: String? = null,
    /** A code was entered and is being tried right now. */
    val pairingInProgress: Boolean = false,
    /** Pairing succeeded on the current connection (short confirmation). */
    val justPaired: Boolean = false,
    /** The baby unit is on standby (no sound, no picture, no supervision, no alarm). */
    val babyStandby: Boolean = false,
    /** Who put it on standby / switched monitoring on last (another parent's name), null if unknown or the baby unit. */
    val standbyBy: String? = null,
    /** The baby unit can be switched between monitoring and standby ([Protocol.CAP_STANDBY]). */
    val babyStandbyControl: Boolean = false,
    /** Our `monitor` request that the baby has not confirmed yet (true = start, false = standby), null none. */
    val monitorPending: Boolean? = null,
)

/**
 * Parent unit foreground service (type mediaPlayback). Owns the signaling client, the
 * PeerConnection (recvonly) and audio playback, so sound continues with the screen off.
 * The activity binds to it only to attach a video renderer.
 */
class ParentService : Service() {
    inner class LocalBinder : Binder() {
        val service: ParentService get() = this@ParentService
    }

    private val binder = LocalBinder()
    private lateinit var rtc: RtcExecutor
    private lateinit var locks: KeepAwakeLocks
    private val mainHandler = Handler(Looper.getMainLooper())
    private var started = false
    /** Set once onDestroy began: this instance must no longer write the shared [state]. */
    @Volatile private var destroyed = false
    /** Error that made the service stop itself; stays visible after onDestroy. */
    @Volatile private var fatalError: String? = null

    // Connection loop
    @Volatile private var running = false
    @Volatile private var targetHost = ""
    @Volatile private var targetPort = Protocol.DEFAULT_PORT
    @Volatile private var targetName = ""
    @Volatile private var activeConnection: SignalingConnection? = null
    /** Incremented by [retarget]; the connect loop compares it after connecting. */
    @Volatile private var targetGeneration = 0
    private val wake = LinkedBlockingQueue<Unit>()
    /** Set by network callbacks / forced reconnects: retry now with a fresh backoff. */
    private val kick = AtomicBoolean(false)
    private val attempts = AtomicInteger(0)
    private var loopThread: Thread? = null
    @Volatile private var network: NetworkWatch? = null

    // Supervision and alarm (rtc thread only, except the thread-safe AlarmPlayer)
    private lateinit var supervisor: Supervisor
    private lateinit var alarmPlayer: AlarmPlayer
    @Volatile private var silentAlarm = false
    private var alarmSinceWallMs = 0L
    private var tickCount = 0L
    /** elapsedRealtime of the baby's hello on [pcConnection], 0 if none. */
    private var helloAt = 0L
    private var pcGeneration = 0
    /** When the current PeerConnection was created (rtc thread), -1 if there is none. */
    private var pcCreatedAt = -1L
    private val audioWatch = ProgressWatch()
    /** elapsedRealtime when inbound audio packets were last seen increasing, -1 never. */
    private var lastAudioAt = -1L
    private var lastFps = -1.0
    private val healthWatch = BabyHealthWatch()
    private lateinit var prefs: Prefs
    /** This start came from START_STICKY / the watchdog after the process had been killed. */
    private var restored = false
    private var lastHeartbeatWrite = 0L

    // Local playout. The ADM callbacks arrive on WebRTC's audio thread.
    /** WebRTC playout reported an error on the current PeerConnection (cleared by a new one). */
    @Volatile private var playoutFailed = false
    @Volatile private var playoutError: String? = null
    /** Since when every audio level that reached this phone was exactly 0, -1 if not. */
    private var zeroSignalSince = -1L

    // Main-thread watchdog of the rtc thread (supervision runs there).
    private val lastTickAt = AtomicLong(0L)
    @Volatile private var ticksSeen = false
    private val tickStall = StallWatch(TICK_STALL_MS)
    @Volatile private var watchdogAlarm = false
    private val tickWatchdog = object : Runnable {
        override fun run() {
            if (destroyed || !running) return
            checkTickWatchdog()
            mainHandler.postDelayed(this, 1_000)
        }
    }

    // Emergency channel. Written from the connection's reader thread, read on rtc.
    private val fallbackPlayer = FallbackPlayer()
    private val fallbackSeq = FallbackSequence()
    /** elapsedRealtime of the last emergency audio frame that ARRIVED, -1 never (stats only). */
    @Volatile private var lastFallbackArrivedAt = -1L
    /** Emergency audio counts as sound only when it was really written to the speaker. */
    private val lastFallbackAt: Long get() = fallbackPlayer.lastPlayedAt
    @Volatile private var fallbackLevel = -1.0
    /** rtc thread: whether `fallback enabled=true` was sent on [pcConnection]. */
    private var fallbackRequested = false
    /** Video wish announced in our hello / last video message on the current connection. */
    @Volatile private var sentVideoWanted = true
    /** rtc thread: caps from the baby's hello on [pcConnection]. */
    private var babyCaps: Set<String> = emptySet()
    private var babyStatus: BabyStatus? = null
    @Volatile private var audioOnly = false
    @Volatile private var blockRtcAudio = false
    private var remoteAudio: RtcAudioTrack? = null
    private var rtcRestarts = 0
    private var lastFallbackActive = false
    /**
     * The connection whose baby hello was processed, with that baby's caps (written on rtc,
     * read on the connection's reader thread for the strict "stopped by the user" check).
     */
    @Volatile private var established: Pair<SignalingConnection, Set<String>>? = null
    /** Same as [established], but set on the reader thread as soon as the baby's hello is read. */
    @Volatile private var readerHello: Pair<SignalingConnection, Set<String>>? = null
    /** Code typed by the user for the current target; used for the next connection only. */
    @Volatile private var pairCode: String? = null
    /** The connect loop waits for the user (pairing code / unblock) instead of retrying. */
    @Volatile private var waitingForUser = false
    /** The baby unit reported standby (kept while disconnected, cleared by a monitoring status or another unit). */
    @Volatile private var babyStandby = false
    /** rtc thread: our unconfirmed `monitor` request and when it was sent. */
    private var monitorPending: Boolean? = null
    private var monitorPendingAt = 0L

    /** The user stopped the baby unit: this parent unit ends without alarm and never reconnects. */
    @Volatile private var stoppedByBaby = false
    @Volatile private var babyStoppedAtWallMs = 0L

    // Brightness (rtc thread, except the volatile slider value)
    /** Slider 0..[Brightness.SLIDER_MAX]; persisted, re-sent to the baby after every hello. */
    @Volatile private var brightness = 0
    @Volatile private var appVolume = AppVolume.DEFAULT
    /** Last camera level sent on [pcConnection] (or adopted from the baby), -1 none. */
    private var sentCameraLevel = -1
    /** `camera_select` messages sent to the baby unit (stats). */
    private var cameraRequestsSent = 0
    /** Until then a different `light.level` from the baby is an older status, not another parent's change. */
    private var brightnessPendingUntil = 0L
    /**
     * Last known camera control of the baby (kept while disconnected and persisted, so the gain
     * does not jump in reconnect gaps; false for a baby without [Protocol.CAP_CAMERA_CONTROL]).
     */
    private var lastCameraControl = true
    /** The first `status.light` after the current hello has been handled ([Brightness.syncAfterHello]). */
    private var lightSynced = false
    /** The own camera level is newer than what any baby confirmed (persisted, see [Prefs.brightnessUnsynced]). */
    private var brightnessUnsynced = false
    /** Last [Brightness.LightSync] decision after a hello (stats), "-" none yet. */
    private var lastLightSync = "-"
    /** Times another parent unit's change was taken over (stats). */
    private var brightnessAdoptions = 0

    // rtc thread only
    private var eglBase: EglBase? = null
    private var adm: JavaAudioDeviceModule? = null
    private var factory: PeerConnectionFactory? = null
    private var pc: PeerConnection? = null
    private var pcConnection: SignalingConnection? = null
    private var remoteVideo: VideoTrack? = null
    private val pendingCandidates = ArrayList<IceCandidate>()
    private var remoteDescriptionSet = false
    private var iceState = PeerConnection.IceConnectionState.NEW
    private var lastStats: StatsSummary? = null
    private var initFailures = 0

    private val proxySink = ProxyVideoSink()
    /** Look-back buffer: second sink on the remote video track (see lookback/). */
    private lateinit var lookback: LookbackRecorder
    /** Look-back recording pauses until then after a low-memory callback (elapsedRealtime). */
    @Volatile private var lookbackLowMemoryUntil = 0L
    @Volatile private var lookbackDroppedAtWallMs = 0L
    private var lastLookbackMode = LookbackMode.OFF
    private var lastLookbackAutoReturns = 0
    /** Motion alert (own threads; see [ParentMotion]). Never touches the supervision. */
    private lateinit var motion: ParentMotion
    private val _eglContext = MutableStateFlow<EglBase.Context?>(null)
    /** Shared EGL context for the UI renderer; null while the service is not ready / stopping. */
    val eglContext: StateFlow<EglBase.Context?> = _eglContext

    private var audioFocusRequest: AudioFocusRequest? = null

    override fun onCreate() {
        super.onCreate()
        rtc = RtcExecutor("parent-rtc")
        locks = KeepAwakeLocks(this, "parent")
        supervisor = Supervisor(SystemClock.elapsedRealtime())
        alarmPlayer = AlarmPlayer(this)
        prefs = Prefs(this)
        lookback = LookbackRecorder(LookbackPolicy.capBytes(Runtime.getRuntime().maxMemory()))
        brightness = Brightness.clampSlider(prefs.brightness)
        appVolume = prefs.appVolume
        fallbackPlayer.gain = AppVolume.gain(appVolume)
        brightnessUnsynced = prefs.brightnessUnsynced
        lastCameraControl = prefs.babyCameraControl
        DisplayBoost.gain = Brightness.displayGain(brightness, lastCameraControl)
        motion = ParentMotion(
            this, MotionSettingsStore.of(prefs.sharedPreferences), mainHandler,
            state = { _state.value },
            alarmOn = { _state.value.alarm == AlarmState.ON || watchdogAlarm },
            silent = { silentAlarm },
        )
        // The motion alert reads the look-back's I420 copy instead of the texture a second time.
        lookback.i420Tap = motion.sink::offerI420
    }

    override fun onBind(intent: Intent?): IBinder = binder

    /** Attach (or detach with null) the on-screen renderer. Thread-safe, never blocks. */
    fun setRenderer(sink: VideoSink?) {
        proxySink.target = sink
    }

    // --- look-back (any thread; the recorder is thread-safe) ---

    /** Current look-back state for the UI (polled while the screen shows the parent unit). */
    fun lookbackView(): LookbackView {
        val mode = currentLookbackMode()
        return if (mode == LookbackMode.OFF) LookbackView.OFF else lookback.view(mode)
    }

    /** "-10 s" (debug hook). */
    fun lookbackBack(source: String) = lookbackJump(-Lookback.STEP_MS, source)

    /** "−10 s", "−5 s", "+5 s", "+10 s" (buttons or debug hook). */
    fun lookbackJump(deltaMs: Long, source: String) {
        if (currentLookbackMode() != LookbackMode.ON) return
        val delay = lookback.jump(deltaMs)
        if (delay > 0) {
            Log.i(TAG, "look-back ${deltaMs / 1000} s -> -${delay / 1000} s ($source)")
            DiagLog.log("LOOKBK", "looking back ${delay / 1000} s (step ${deltaMs / 1000} s, $source); sound and supervision stay live")
        } else if (delay == 0L) {
            Log.i(TAG, "look-back +${deltaMs / 1000} s reached live ($source)")
            DiagLog.log("LOOKBK", "forward to the live picture ($source)")
        }
    }

    // --- own volume (any thread) ---

    /** The volume slider: stored at once, applied to WebRTC's sound and the emergency channel. */
    fun setAppVolume(percent: Int) {
        val p = AppVolume.clamp(percent)
        if (p == appVolume) return
        appVolume = p
        prefs.appVolume = p
        applyAppVolume()
        DiagLog.log("AUDIO", "app volume $p %")
        updateState { it.copy(appVolume = p) }
    }

    private fun applyAppVolume() {
        val g = AppVolume.gain(appVolume)
        fallbackPlayer.gain = g
        rtc.post {
            try {
                remoteAudio?.setVolume(g)
            } catch (e: IllegalStateException) {
                Log.w(TAG, "remote audio track already disposed", e)
            }
        }
    }

    /**
     * Look back to the moment [monoMs] (elapsedRealtime, e.g. a motion event minus 5 s), clamped
     * to the oldest buffered frame. Only while the look-back records.
     */
    fun lookbackSeek(monoMs: Long, source: String) {
        if (currentLookbackMode() != LookbackMode.ON) return
        val delay = lookback.seek(monoMs)
        if (delay >= 0) {
            Log.i(TAG, "look-back seek -> -${delay / 1000} s ($source)")
            DiagLog.log("LOOKBK", "looking back ${delay / 1000} s ($source); sound and supervision stay live")
        }
    }

    // --- motion alert (main thread) ---

    /** The parent changed the motion settings (UI). */
    fun setMotionSettings(settings: MotionSettings) {
        if (started && !destroyed) motion.setSettings(settings, "user")
    }

    /** The banner's OK. */
    fun dismissMotionBanner(id: Int) {
        if (started && !destroyed) motion.dismissBanner(id)
    }

    /** Back to the live picture (button, screen off, debug hook). */
    fun lookbackLive(source: String) {
        if (lookback.goLive()) {
            Log.i(TAG, "look-back -> live ($source)")
            DiagLog.log("LOOKBK", "back to the live picture ($source)")
        }
    }

    private fun currentLookbackMode(): LookbackMode =
        if (!started || destroyed) LookbackMode.OFF
        else LookbackPolicy.mode(audioOnly, lookbackLowMemoryUntil, SystemClock.elapsedRealtime())

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (LookbackPolicy.shouldDrop(level)) dropLookback("onTrimMemory level $level")
    }

    @Deprecated("Deprecated in Java")
    override fun onLowMemory() {
        @Suppress("DEPRECATION")
        super.onLowMemory()
        dropLookback("onLowMemory")
    }

    /** Low memory: drop the buffer, pause recording for a while, say so in the UI. */
    private fun dropLookback(why: String) {
        if (!started || destroyed) return
        val st = lookback.stats()
        // The pause first: from here on updateLookback() (rtc thread) computes LOW_MEMORY and
        // cannot switch recording back on.
        lookbackLowMemoryUntil = SystemClock.elapsedRealtime() + LookbackPolicy.LOW_MEMORY_PAUSE_MS
        lookbackDroppedAtWallMs = System.currentTimeMillis()
        lookback.enabled = false
        lookback.clear()
        // An updateLookback() that computed ON just before the pause was set may still switch
        // recording on after the lines above: repeat both on the rtc thread, behind it.
        rtc.post {
            lookback.enabled = false
            lookback.clear()
        }
        Log.w(TAG, "look-back buffer dropped ($why): ${st.frames} frames, ${st.bytes} bytes")
        DiagLog.log(
            "LOOKBK",
            "look-back buffer dropped because this phone is low on memory ($why); paused for ${LookbackPolicy.LOW_MEMORY_PAUSE_MS / 1000} s",
        )
        updateState { it.copy(lookbackMode = LookbackMode.LOW_MEMORY, lookbackDroppedAtWallMs = lookbackDroppedAtWallMs) }
    }

    /** rtc thread, every tick: recording on/off by mode, pruning, auto-return to live. */
    private fun updateLookback() {
        val mode = currentLookbackMode()
        lookback.enabled = mode == LookbackMode.ON
        if (mode != lastLookbackMode) {
            if (mode != LookbackMode.ON) lookback.goLive()
            DiagLog.log("LOOKBK", "look-back $lastLookbackMode -> $mode")
            lastLookbackMode = mode
        }
        lookback.tick()
        // Counted, not taken from tick(): the UI's polling may be the one that noticed it.
        val autoReturns = lookback.stats().autoReturns
        if (autoReturns != lastLookbackAutoReturns) {
            lastLookbackAutoReturns = autoReturns
            Log.i(TAG, "look-back reached the live edge -> live")
            DiagLog.log("LOOKBK", "replay reached the live edge, back to the live picture")
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            // Normally delivered by a notification action via PendingIntent.getService (plain
            // startService). If this instance was created just for it (service not running) the
            // intent may still have come from startForegroundService(), which must be answered
            // with startForeground() or the app crashes; goForeground() is harmless otherwise.
            ACTION_BRIGHTNESS -> {
                // Plain startService() (slider / debug hook): never meant to create the service.
                if (!started) {
                    stopSelf()
                } else {
                    val level = intent.getIntExtra(EXTRA_BRIGHTNESS, brightness)
                    val source = intent.getStringExtra(EXTRA_SOURCE) ?: "user"
                    rtc.post { setBrightness(level, source) }
                }
            }
            ACTION_LOOKBACK -> {
                // Plain startService() (debug hook): never meant to create the service.
                if (!started) {
                    stopSelf()
                } else {
                    when (intent.getStringExtra(EXTRA_LOOKBACK)) {
                        LOOKBACK_BACK -> lookbackBack("debug")
                        LOOKBACK_BACK5 -> lookbackJump(-Lookback.SHORT_STEP_MS, "debug")
                        LOOKBACK_FWD5 -> lookbackJump(Lookback.SHORT_STEP_MS, "debug")
                        LOOKBACK_FWD -> lookbackJump(Lookback.STEP_MS, "debug")
                        LOOKBACK_LIVE -> lookbackLive("debug")
                        LOOKBACK_TRIM -> if (BuildConfig.DEBUG) {
                            @Suppress("DEPRECATION")
                            onTrimMemory(android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL)
                        }
                        else -> Log.w(TAG, "unknown look-back command")
                    }
                }
            }
            ACTION_MOTION -> {
                // Plain startService() (debug hook): never meant to create the service.
                if (!started) {
                    stopSelf()
                } else {
                    motion.debugEdit(
                        if (intent.hasExtra(EXTRA_MOTION)) intent.getBooleanExtra(EXTRA_MOTION, false) else null,
                        intent.getStringExtra(EXTRA_MOTION_SENS),
                        intent.getStringExtra(EXTRA_MOTION_AREA),
                    )
                }
            }
            ACTION_PAIR_CODE, ACTION_MONITOR -> {
                // Plain startService() (UI / debug hook): never meant to create the service.
                if (!started) {
                    stopSelf()
                } else if (intent.action == ACTION_PAIR_CODE) {
                    onPairCode(intent.getStringExtra(EXTRA_CODE).orEmpty())
                } else {
                    val on = intent.getBooleanExtra(EXTRA_MONITOR_ON, true)
                    rtc.post { requestMonitoring(on) }
                }
            }
            ACTION_CAMERA -> {
                // Plain startService() (button / debug hook): never meant to create the service.
                if (!started) {
                    stopSelf()
                } else {
                    val req = intent.getStringExtra(EXTRA_CAMERA).orEmpty()
                    val source = intent.getStringExtra(EXTRA_SOURCE) ?: "user"
                    rtc.post { requestCamera(req, source) }
                }
            }
            ACTION_STOP, ACTION_MUTE_ALARM, ACTION_AUDIO_ONLY -> {
                if (!started) {
                    goForeground(getString(R.string.notif_parent_title), reportErrors = false)
                    stopSelf()
                } else if (intent.action == ACTION_STOP) {
                    Log.i(TAG, "stop requested")
                    stopSelf()
                } else if (intent.action == ACTION_AUDIO_ONLY) {
                    val on = intent.getBooleanExtra(EXTRA_AUDIO_ONLY, false)
                    rtc.post { setAudioOnly(on) }
                } else {
                    // The rtc thread may be the one that hangs (watchdog alarm): stop the sound here.
                    if (watchdogAlarm) {
                        alarmPlayer.stop()
                        Log.w(ALARM_TAG, "watchdog alarm muted by user")
                    }
                    rtc.post { muteAlarm() }
                }
            }
            // null: START_STICKY restart after the process was killed; ACTION_RESTORE: watchdog.
            null, ACTION_RESTORE -> {
                if (started) {
                    goForeground(targetName.ifBlank { targetHost })
                } else {
                    restoreFromPrefs(fromWatchdog = intent != null)
                }
            }
            else -> {
                val host = intent?.getStringExtra(EXTRA_HOST)?.trim().orEmpty()
                val port = intent?.getIntExtra(EXTRA_PORT, Protocol.DEFAULT_PORT) ?: Protocol.DEFAULT_PORT
                val name = intent?.getStringExtra(EXTRA_NAME).orEmpty()
                intent?.getStringExtra(EXTRA_CODE)?.let { PairingCode.normalize(it) }?.let { pairCode = it }
                silentAlarm = intent?.getBooleanExtra(EXTRA_SILENT_ALARM, false) == true
                alarmPlayer.silent = silentAlarm
                val block = intent?.getBooleanExtra(EXTRA_BLOCK_RTC_AUDIO, false) == true
                if (started && block != blockRtcAudio) {
                    // Debug hook switched at runtime: the current remote track must follow, or a
                    // track disabled earlier stays silent (zero level) after unblocking.
                    rtc.post {
                        try {
                            remoteAudio?.setEnabled(!block)
                        } catch (e: IllegalStateException) {
                            Log.w(TAG, "remote audio track already disposed", e)
                        }
                    }
                }
                blockRtcAudio = block
                if (!started) audioOnly = intent?.getBooleanExtra(EXTRA_AUDIO_ONLY, false) == true
                if (host.isEmpty()) {
                    // This intent came from startForegroundService(): it must be answered with
                    // startForeground() even if it is invalid, or the app crashes (API 26+).
                    goForeground(getString(R.string.notif_parent_title))
                    if (!started) stopSelf()
                } else if (!started) {
                    start(host, port, name)
                } else {
                    // Every startForegroundService() must be answered with startForeground().
                    goForeground(name.ifBlank { host })
                    if (host != targetHost || port != targetPort) retarget(host, port, name)
                }
            }
        }
        // Sticky: if the system kills the process, it restarts the service with a null intent and
        // the target is restored from [Prefs] (a parent unit has no camera/microphone, so the
        // "while-in-use" rule that keeps the baby unit non-sticky does not apply here).
        return START_STICKY
    }

    /** Restart after a process kill: reconnect to the saved target, or report why not. */
    private fun restoreFromPrefs(fromWatchdog: Boolean) {
        val host = if (prefs.parentActive) prefs.parentHost else ""
        if (host.isEmpty()) {
            // Not meant to run (stopped normally): answer startForegroundService() and end.
            goForeground(getString(R.string.notif_parent_title), reportErrors = false)
            stopSelf()
            return
        }
        silentAlarm = prefs.parentSilentAlarm
        alarmPlayer.silent = silentAlarm
        audioOnly = prefs.audioOnly
        restored = true
        val how = if (fromWatchdog) "the watchdog" else "the system"
        DiagLog.log("APP", "parent unit restarted by $how after the process was killed; monitoring was interrupted")
        if (!goForeground(prefs.parentName.ifBlank { host })) {
            ParentWatchdog.notifyStopped(this, getString(R.string.stopped_reason_system), silentAlarm)
            stopSelf()
            return
        }
        start(host, prefs.parentPort.takeIf { it in 1..65535 } ?: Protocol.DEFAULT_PORT, prefs.parentName)
        // Replaces a "monitoring stopped" alarm if one was posted (own ID: the baby-health
        // warnings cancel ID_WARNING whenever the baby is fine).
        Notifications.post(
            this, Notifications.ID_STOPPED,
            Notifications.buildWarning(
                this, getString(R.string.restored_notif_title), getString(R.string.restored_notif_text), silent = silentAlarm,
            ),
        )
    }

    /** Remembers what to monitor, so a restart after a process kill can resume it. */
    private fun saveTarget(host: String, port: Int, name: String) {
        prefs.parentHost = host
        prefs.parentPort = port
        prefs.parentName = name
        prefs.parentSilentAlarm = silentAlarm
        prefs.parentHeartbeat = SystemClock.elapsedRealtime()
        prefs.parentActive = true
    }

    /** [reportErrors] false: a failure is only logged (used on the stop path). */
    private fun goForeground(text: String, reportErrors: Boolean = true): Boolean {
        val notification = Notifications.build(
            this, ParentService::class.java, ACTION_STOP,
            getString(R.string.notif_parent_title), text,
        )
        return try {
            val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
            } else 0
            ServiceCompat.startForeground(this, Notifications.ID_PARENT, notification, type)
            true
        } catch (e: Exception) {
            Log.e(TAG, "startForeground failed", e)
            if (!reportErrors) return false
            val msg = "Could not start: ${e.message ?: e.javaClass.simpleName}"
            if (!started) fatalError = msg // start() stops the service; keep the reason visible
            updateState { it.copy(lastError = msg) }
            false
        }
    }

    private fun start(host: String, port: Int, name: String) {
        if (!goForeground(name.ifBlank { host })) {
            stopSelf()
            return
        }
        started = true
        running = true
        VideoZoom.reset() // a new session starts with the whole picture
        targetHost = host
        targetPort = port
        targetName = name
        saveTarget(host, port, name)
        if (!restored) Notifications.cancel(this, Notifications.ID_STOPPED)
        Notifications.cancel(this, Notifications.ID_BABY_STOPPED)
        ParentWatchdog.schedule(this)
        if (!locks.acquire(cpu = true, wifi = true, multicast = false)) {
            Log.w(TAG, "not all keep-awake locks could be acquired; continuing degraded")
        }
        setupAudioOutput()
        updateState {
            ParentState(
                running = true, host = host, port = port, unitName = name,
                link = LinkState.CONNECTING, silentAlarm = silentAlarm,
                brightness = brightness, displayGain = DisplayBoost.gain, appVolume = appVolume,
                audioOnly = audioOnly, blockRtcAudio = blockRtcAudio, restoredAfterKill = restored,
            )
        }
        DiagLog.log(
            "APP",
            "parent unit started for $host:$port (audioOnly=$audioOnly silentAlarm=$silentAlarm blockRtcAudio=$blockRtcAudio)",
        )
        network = NetworkWatch(this) { reason -> kickReconnect(reason) }.also { it.start() }

        // A previous instance may still be releasing its audio device / EGL on its rtc thread.
        val previousRelease = pendingRelease
        rtc.post {
            if (previousRelease != null && !previousRelease.await(RELEASE_WAIT_MS, TimeUnit.MILLISECONDS)) {
                Log.w(TAG, "previous instance still releasing after $RELEASE_WAIT_MS ms, continuing")
            }
            initFactory()
        }
        rtc.post { supervisor.reset(SystemClock.elapsedRealtime()) }
        motion.start()
        rtc.scheduleRepeating(TICK_MS) { tick() }
        lastTickAt.set(SystemClock.elapsedRealtime())
        mainHandler.postDelayed(tickWatchdog, 1_000)
        loopThread = Thread({ connectLoop() }, "parent-connect").apply {
            isDaemon = true
            start()
        }
    }

    private fun retarget(host: String, port: Int, name: String) {
        Log.i(TAG, "switching to $host:$port")
        VideoZoom.reset() // another baby unit, another picture
        targetHost = host
        targetPort = port
        targetName = name
        saveTarget(host, port, name)
        // Bump the generation BEFORE reading activeConnection: the connect loop publishes
        // activeConnection before it re-reads the generation, so one side always sees the other.
        targetGeneration++
        attempts.set(0)
        updateState {
            it.copy(host = host, port = port, unitName = name, attempts = 0, lastError = null, errorKind = null, silentAlarm = silentAlarm)
        }
        DiagLog.log("CONN", "switching to baby unit $host:$port")
        // Another unit: its own pairing and standby state.
        pairCode = null
        waitingForUser = false
        babyStandby = false
        updateState { it.copy(pairing = PairingPrompt.NONE, pairingUnit = null, pairingInProgress = false, justPaired = false, babyStandby = false, standbyBy = null) }
        // Another baby unit: the last minute of the old one must not show as its picture.
        lookback.clear()
        motion.unitChanged()
        activeConnection?.close("switching unit", sendBye = true)
        // A new unit starts a new supervision ("never connected" grace period again).
        rtc.post {
            supervisor.reset(SystemClock.elapsedRealtime())
            applyAlarm(AlarmState.OFF, supervisor.status)
        }
        kickReconnect("switching unit")
    }

    /**
     * Retry immediately with a fresh (short) backoff. Any thread. If a connection exists but
     * sound is not arriving (e.g. Wi-Fi just came back and the old socket is dead), it is torn
     * down right away instead of waiting for the read timeout / the 5 s supervision.
     */
    private fun kickReconnect(reason: String) {
        if (!running) return
        if (activeConnection == null) Log.i(TAG, "retrying now: $reason")
        kick.set(true)
        wake.offer(Unit)
        // Addresses that were only added (typically IPv6 a moment after IPv4) do not break an
        // existing socket: retry a failing connect at once, but keep a working connection.
        if (reason == NetworkWatch.REASON_ADDRESSES_ADDED) return
        rtc.post {
            val level = supervisor.status.level
            if (pcConnection != null && level != SupervisionLevel.OK && level != SupervisionLevel.STARTING) {
                forceReconnect("reconnect: $reason")
            }
        }
    }

    // --- audio output: loudspeaker / media stream, never the earpiece ---

    private fun setupAudioOutput() {
        val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        am.mode = AudioManager.MODE_NORMAL
        val attrs = mediaAttributes()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(attrs)
                .setWillPauseWhenDucked(false)
                .setOnAudioFocusChangeListener { Log.i(TAG, "audio focus change $it (playback continues)") }
                .build()
            audioFocusRequest = req
            am.requestAudioFocus(req)
        } else {
            @Suppress("DEPRECATION")
            am.requestAudioFocus(null, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN)
        }
    }

    private fun releaseAudioOutput() {
        val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            audioFocusRequest?.let { am.abandonAudioFocusRequest(it) }
        } else {
            @Suppress("DEPRECATION")
            am.abandonAudioFocus(null)
        }
        audioFocusRequest = null
    }

    private fun mediaAttributes(): AudioAttributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
        .build()

    // --- connection loop (own thread) ---

    private fun connectLoop() {
        val backoff = Backoff(BACKOFF_MIN_MS, BACKOFF_MAX_MS)
        while (running) {
            // Clear pending wake-ups BEFORE reading the target, so a retarget() that happens
            // after this point is never lost.
            wake.clear()
            val generation = targetGeneration
            val host = targetHost
            val port = targetPort
            val n = attempts.incrementAndGet()
            updateState { it.copy(attempts = n) }
            val socket = Socket()
            try {
                socket.connect(InetSocketAddress(host, port), CONNECT_TIMEOUT_MS)
            } catch (e: IOException) {
                closeQuietly(socket)
                onConnectFailed(host, port, e.javaClass.simpleName, e.message, n)
                if (!waitBackoff(backoff)) break
                continue
            } catch (e: IllegalArgumentException) {
                closeQuietly(socket)
                onConnectFailed(host, port, "IllegalArgumentException", e.message, n)
                if (!waitBackoff(backoff)) break
                continue
            }
            Log.i(TAG, "connected to $host:$port")
            DiagLog.log("CONN", "TCP connected to $host:$port (attempt $n)")
            val closed = CountDownLatch(1)
            val video = !audioOnly
            sentVideoWanted = video
            val code = pairCode
            val handshake = ParentHandshake(
                ParentPairing.ownId(this), Build.MODEL, Protocol.CAPS, video, ParentPairing.store(this), code,
                log = { DiagLog.log("PAIR", it) },
            )
            if (code != null) updateState { it.copy(pairingInProgress = true) }
            val conn = SignalingConnection(socket, "baby", object : SignalingConnection.Listener {
                override fun onMessage(connection: SignalingConnection, message: Message) {
                    // The baby's hello is recorded HERE too (reader thread), so a bye that follows
                    // it on this connection is judged against it even while the rtc thread has
                    // not processed the hello yet (busy building the PeerConnection).
                    if (message is Message.Hello && StopNotice.helloAccepted(message)) readerHello = connection to message.caps
                    if (message is Message.Audio) onFallbackAudio(connection, message)
                    else rtc.post { handleMessage(connection, message) }
                }

                override fun onClosed(connection: SignalingConnection, reason: String) {
                    // Decided HERE, on the reader thread and before closed.countDown(), so the
                    // connect loop sees running=false and never reconnects. Strict: see StopNotice.
                    val est = readerHello?.takeIf { it.first === connection }
                        ?: established?.takeIf { it.first === connection }
                    if (running && StopNotice.isUserStop(connection.peerBye, est != null, est?.second.orEmpty())) {
                        onBabyStoppedByUser(connection)
                    }
                    onHandshakeEnd(connection, handshake)
                    val kind = ConnectErrors.classifyClose(reason)
                    updateState { it.copy(lastError = reason, errorKind = kind ?: it.errorKind) }
                    DiagLog.log("CONN", "connection closed: $reason")
                    rtc.post { teardownPeerConnection(connection) }
                    closed.countDown()
                }
            }, handshake)
            activeConnection = conn
            rtc.post { pcConnection = conn }
            // Sends our hello (the handshake: id, nonce, and the pairing key when a code was typed).
            conn.start()
            if (!running) {
                conn.close(Protocol.BYE_STOPPED, sendBye = true)
            } else if (generation != targetGeneration) {
                // retarget() ran while we were connecting (possibly before activeConnection was
                // set, so it could not close this one): drop it and connect to the new target.
                conn.close("switching unit", sendBye = true)
            }
            try {
                closed.await()
            } catch (_: InterruptedException) {
                conn.close(Protocol.BYE_STOPPED, sendBye = true)
                break
            }
            activeConnection = null
            if (helloOk.getAndSet(false)) backoff.reset()
            if (!running) break
            if (!waitBackoff(backoff)) break
        }
        Log.i(TAG, "connect loop ended")
    }

    /**
     * Reader thread, the connection ended: was it the handshake? Then the user is asked for the
     * code (not paired, wrong code, the baby forgot us) and the loop waits for it - no alarm, no
     * endless retries. A successful handshake was already handled with the hello.
     */
    private fun onHandshakeEnd(connection: SignalingConnection, hs: ParentHandshake) {
        if (hs.done || !running) {
            if (pairCode != null && hs.done) pairCode = null
            return
        }
        val bye = connection.peerBye?.reason
        val prompt = when {
            hs.failure == ParentHandshake.Failure.PAIRING_NEEDED -> PairingPrompt.CODE_NEEDED
            hs.failure == ParentHandshake.Failure.AUTH_FAILED -> PairingPrompt.NOT_VERIFIED
            bye == Protocol.BYE_WRONG_CODE -> PairingPrompt.WRONG_CODE
            bye == Protocol.BYE_PAIRING_BLOCKED -> PairingPrompt.BLOCKED
            bye == Protocol.BYE_NOT_PAIRED -> {
                // The baby unit no longer knows us (its pairings were removed): our key is useless.
                hs.babyId?.let { ParentPairing.store(this).remove(it) }
                ParentPairing.refresh(this)
                PairingPrompt.CODE_NEEDED
            }
            else -> null
        } ?: run {
            if (pairCode != null) updateState { it.copy(pairingInProgress = false) }
            return
        }
        pairCode = null
        waitingForUser = true
        DiagLog.log("PAIR", "waiting for the user: $prompt (baby unit \"${hs.babyName ?: "?"}\", bye=${bye ?: "-"})")
        updateState { it.copy(pairing = prompt, pairingUnit = hs.babyName ?: it.pairingUnit, pairingInProgress = false, justPaired = false) }
        updateRunningNotificationNow()
    }

    /** The user typed a code (any thread): try it on the next connection, right away. */
    private fun onPairCode(raw: String) {
        val code = PairingCode.normalize(raw)
        if (code == null) {
            DiagLog.log("PAIR", "ignored an invalid code (${raw.length} characters)")
            return
        }
        pairCode = code
        waitingForUser = false
        updateState { it.copy(pairingInProgress = true) }
        DiagLog.log("PAIR", "code entered, connecting to pair")
        kickReconnect("pairing code entered")
    }

    /** Monitoring on (true) or standby (false) for the baby unit, last change wins. rtc thread. */
    private fun requestMonitoring(on: Boolean) {
        val c = pcConnection
        if (c == null || helloAt <= 0L || c.isClosed || Protocol.CAP_STANDBY !in babyCaps) {
            DiagLog.log("APP", "monitor=$on not sent: baby unit not connected or without standby")
            return
        }
        c.send(Message.Monitor(on))
        monitorPending = on
        monitorPendingAt = SystemClock.elapsedRealtime()
        DiagLog.log("APP", "asked the baby unit for ${if (on) "monitoring" else "standby"}")
        updateState { it.copy(monitorPending = on) }
    }

    private val helloOk = AtomicBoolean(false)
    @Volatile private var lastConnectErrorKind: ConnectError? = null

    /** Connect thread: classify the failure for a concrete text; log only when the kind changes. */
    private fun onConnectFailed(host: String, port: Int, exName: String, message: String?, attempt: Int) {
        val kind = ConnectErrors.classifyConnect(exName, message, host, NetUtils.localIpv4WithPrefix())
        updateState { it.copy(lastError = "connect $host:$port failed: ${message ?: exName}", errorKind = kind) }
        if (kind != lastConnectErrorKind || attempt == 1) {
            DiagLog.log("CONN", "connect $host:$port failed: $kind ($exName: $message)")
        }
        lastConnectErrorKind = kind
    }

    /**
     * Emergency audio frame, called on the connection's READER thread (not rtc), so a busy rtc
     * thread never delays the sound. Plays it unless WebRTC audio is flowing.
     */
    private fun onFallbackAudio(conn: SignalingConnection, msg: Message.Audio) {
        if (conn !== activeConnection || msg.codec != Protocol.FALLBACK_CODEC || msg.rate <= 0) return
        if (!fallbackSeq.accept(msg.seq)) return
        val now = SystemClock.elapsedRealtime()
        lastFallbackArrivedAt = now
        fallbackLevel = pcmLevel(MuLaw.decodeFrame(msg.data))
        val rtcAge = if (lastAudioAtShared >= 0) now - lastAudioAtShared else Long.MAX_VALUE
        // Both paths at once would play the sound twice: WebRTC wins while it flows.
        if (rtcAge >= Supervisor.FLOW_GAP_MS) fallbackPlayer.offer(msg.data, msg.rate)
    }

    /** Copy of [lastAudioAt] readable from the reader thread. */
    @Volatile private var lastAudioAtShared = -1L

    /**
     * Sleeps for the next backoff delay; returns early on retarget / [kickReconnect] (which also
     * resets the backoff). False if the loop must end.
     */
    private fun waitBackoff(backoff: Backoff): Boolean {
        if (!running) return false
        if (waitingForUser) {
            // Pairing: nothing to retry until the user typed a code (or chose another unit).
            while (running && waitingForUser) {
                try {
                    wake.poll(1_000, TimeUnit.MILLISECONDS)
                } catch (_: InterruptedException) {
                    return false
                }
            }
            kick.set(false)
            backoff.reset()
            return running
        }
        if (kick.getAndSet(false)) {
            backoff.reset()
            return running
        }
        return try {
            wake.poll(backoff.next(), TimeUnit.MILLISECONDS)
            if (kick.getAndSet(false)) backoff.reset()
            running
        } catch (_: InterruptedException) {
            false
        }
    }

    private fun closeQuietly(s: Socket) {
        try {
            s.close()
        } catch (_: IOException) {
        }
    }

    /** All writes to the shared [state] go through here; a destroyed instance writes nothing. */
    private fun updateState(f: (ParentState) -> ParentState) {
        synchronized(stateLock) {
            if (!destroyed) _state.update(f)
        }
        // The motion alert follows the state on the main thread (never on the caller's thread).
        if (started && !destroyed) motion.requestTick()
    }

    // --- rtc thread ---

    /**
     * Creates EglBase, audio device module and factory. Any failure (UnsatisfiedLinkError, EGL,
     * ADM) is retried a few times and then stops the service with a visible error, instead of
     * leaving a parent unit that connects but silently drops every offer.
     */
    private fun initFactory() {
        if (factory != null || destroyed) return
        try {
            WebRtcInit.ensure(applicationContext)
            createFactory()
            initFailures = 0
        } catch (t: Throwable) {
            initFailures++
            val msg = "Media setup failed: ${t.message ?: t.javaClass.simpleName}"
            Log.e(TAG, "WebRTC init failed (attempt $initFailures of $MAX_INIT_FAILURES)", t)
            updateState { it.copy(lastError = msg) }
            if (initFailures >= MAX_INIT_FAILURES) {
                fatalError = msg
                DiagLog.log("APP", "parent unit stops itself: $msg")
                mainHandler.post {
                    // Loud: the user may have locked the phone right after pressing Connect.
                    ParentWatchdog.notifyStopped(this, msg, silentAlarm)
                    stopSelf()
                }
            } else {
                rtc.schedule(INIT_RETRY_MS * initFailures) { initFactory() }
            }
        }
    }

    private fun createFactory() {
        var egl: EglBase? = null
        var a: JavaAudioDeviceModule? = null
        try {
            val e = EglBase.create()
            egl = e
            val created = JavaAudioDeviceModule.builder(applicationContext)
                .setAudioAttributes(mediaAttributes())
                .setUseHardwareAcousticEchoCanceler(false)
                .setUseHardwareNoiseSuppressor(false)
                .setUseStereoOutput(false)
                .setAudioTrackErrorCallback(object : JavaAudioDeviceModule.AudioTrackErrorCallback {
                    override fun onWebRtcAudioTrackInitError(msg: String?) = onPlayoutError("init: $msg")
                    override fun onWebRtcAudioTrackStartError(
                        code: JavaAudioDeviceModule.AudioTrackStartErrorCode?,
                        msg: String?,
                    ) = onPlayoutError("start $code: $msg")

                    override fun onWebRtcAudioTrackError(msg: String?) = onPlayoutError("write: $msg")
                })
                .createAudioDeviceModule()
            a = created
            val f = PeerConnectionFactory.builder()
                .setAudioDeviceModule(created)
                .setVideoEncoderFactory(DefaultVideoEncoderFactory(e.eglBaseContext, false, false))
                .setVideoDecoderFactory(DefaultVideoDecoderFactory(e.eglBaseContext))
                .createPeerConnectionFactory()
            eglBase = e
            adm = created
            factory = f
            _eglContext.value = e.eglBaseContext
        } catch (t: Throwable) {
            // Release whatever was created before the failure.
            try {
                a?.release()
            } catch (x: Throwable) {
                Log.w(TAG, "adm release after failed init", x)
            }
            try {
                egl?.release()
            } catch (x: Throwable) {
                Log.w(TAG, "egl release after failed init", x)
            }
            throw t
        }
    }

    /**
     * WebRTC could not play the sound (any thread). Arriving packets no longer count as sound
     * (the parent hears nothing), so the normal escalation runs: emergency channel after 3 s,
     * a new PeerConnection (which starts the playout again) after 5 s, alarm after 10 s.
     */
    private fun onPlayoutError(msg: String) {
        Log.e(TAG, "audio playout error: $msg")
        playoutError = msg
        if (!playoutFailed) {
            playoutFailed = true
            DiagLog.log("AUDIO", "this phone cannot play the sound: $msg")
        }
    }

    private fun handleMessage(conn: SignalingConnection, msg: Message) {
        if (conn !== pcConnection || conn.isClosed) return
        when (msg) {
            is Message.Hello -> {
                if (!StopNotice.helloAccepted(msg)) {
                    conn.close(Protocol.BYE_UNSUPPORTED_PROTOCOL, sendBye = true)
                    return
                }
                helloOk.set(true)
                helloAt = SystemClock.elapsedRealtime()
                waitingForUser = false
                if (pairCode != null) {
                    pairCode = null
                    ParentPairing.refresh(this)
                    DiagLog.log("PAIR", "paired with baby unit \"${msg.name}\"")
                    updateState { it.copy(justPaired = true) }
                }
                attempts.set(0)
                babyCaps = msg.caps
                established = conn to msg.caps
                lastConnectErrorKind = null
                DiagLog.log("CONN", "baby unit \"${msg.name}\" said hello (caps=${msg.caps.sorted().joinToString(",").ifEmpty { "none" }})")
                val videoControl = Protocol.CAP_VIDEO_CONTROL in msg.caps
                updateState {
                    it.copy(
                        unitName = it.unitName.ifBlank { msg.name }, lastError = null, errorKind = null, attempts = 0,
                        babyVideoControl = videoControl,
                        babyCameraSwitch = Protocol.CAP_CAMERA_SWITCH in msg.caps,
                        babyStandbyControl = Protocol.CAP_STANDBY in msg.caps,
                        pairing = PairingPrompt.NONE, pairingInProgress = false,
                    )
                }
                // Brightness: nothing is sent yet. The level is shared by all parents, so the
                // baby's first status.light decides (onBabyLight): re-send ours if the baby
                // restarted or we changed it meanwhile, else take over another parent's change.
                sentCameraLevel = -1
                brightnessPendingUntil = 0L
                lightSynced = false
                if (Protocol.CAP_CAMERA_CONTROL !in msg.caps) setLastCameraControl(false)
                updateDisplayGain()
                // The audio-only switch may have been flipped while our hello was on its way.
                if (videoControl && sentVideoWanted != !audioOnly) {
                    sentVideoWanted = !audioOnly
                    conn.send(Message.Video(!audioOnly))
                    DiagLog.log("VIDEO", "re-sent video=${!audioOnly} after the hello (switched meanwhile)")
                }
            }
            is Message.Offer -> onOffer(conn, msg)
            is Message.Status -> {
                onBabyStandby(conn, msg.status)
                onBabyStatus(msg.status)
            }
            is Message.Ice -> {
                val c = IceCandidate(msg.mid, msg.mLineIndex, msg.candidate)
                if (remoteDescriptionSet) pc?.addIceCandidate(c) else pendingCandidates += c
            }
            else -> Unit
        }
    }

    /**
     * Standby / monitoring as the baby reports it (shared by all parents). Standby: our
     * PeerConnection is dropped (the baby dropped its side), the supervision rests, no alarm.
     * Monitoring again: a fresh supervision start (grace period) and the baby's new offer.
     */
    private fun onBabyStandby(conn: SignalingConnection, st: BabyStatus) {
        val m = st.monitoring ?: return
        val standby = !m
        val pending = monitorPending
        if (pending != null && (pending == m || SystemClock.elapsedRealtime() - monitorPendingAt > MONITOR_PENDING_MS)) {
            monitorPending = null
        }
        if (standby != babyStandby) {
            babyStandby = standby
            DiagLog.log(
                "APP",
                "baby unit ${if (standby) "on STANDBY" else "MONITORING again"}${st.monitoringBy?.let { " (switched by \"$it\")" } ?: ""}",
            )
            if (standby) {
                if (fallbackRequested) {
                    fallbackRequested = false
                    fallbackPlayer.stop()
                }
                if (pc != null) closePeerConnection()
            }
            supervisor.reset(SystemClock.elapsedRealtime())
            applyAlarm(AlarmState.OFF, supervisor.status)
            updateRunningNotificationNow()
        }
        updateState { it.copy(babyStandby = standby, standbyBy = st.monitoringBy, monitorPending = monitorPending) }
    }

    private fun onBabyStatus(st: BabyStatus) {
        val prev = babyStatus
        babyStatus = st
        onBabyLight(st)
        val cams = st.cameras
        val prevCams = prev?.cameras
        if (cams != null && (prevCams == null || prevCams.current != cams.current || prevCams.failedId != cams.failedId)) {
            DiagLog.log(
                "CAMERA",
                "baby camera: ${CameraCatalog.statsLabel(cams.list.firstOrNull { it.id == cams.current })} (${cams.current})" +
                    " of ${CameraCatalog.statsList(cams.list)}" +
                    (cams.failedId?.let { " - camera $it failed: ${cams.failReason ?: "?"}" } ?: ""),
            )
        }
        if (prev == null || prev.mic != st.mic || prev.camera != st.camera || prev.charging != st.charging) {
            DiagLog.log(
                "BABY",
                "status: battery=${st.batteryPercent}% charging=${st.charging} temp=${st.temperatureC ?: "-"}C" +
                    " mic=${st.mic.wire} camera=${st.camera.wire} parents=${st.parents} video=${st.video}",
            )
        }
        applyBabyHealth(st)
    }

    // --- camera switch (rtc thread) ---

    /**
     * Asks the baby unit to film with another camera: [request] is a camera id from its status or
     * "next" (the one after the current one). Only for babies with [Protocol.CAP_CAMERA_SWITCH].
     */
    private fun requestCamera(request: String, source: String) {
        val c = pcConnection
        if (c == null || helloAt <= 0L || c.isClosed || Protocol.CAP_CAMERA_SWITCH !in babyCaps) {
            DiagLog.log("CAMERA", "camera request \"$request\" ($source) not sent: baby unit not connected or cannot switch")
            return
        }
        // "next" is resolved by the baby unit from the camera it really uses right now: rapid taps
        // then cycle through all cameras, and a change made meanwhile on the baby unit counts
        // (our last status may be behind by a switch).
        if (request.trim().equals(CameraChoice.NEXT, ignoreCase = true)) {
            if ((babyStatus?.cameras?.list?.size ?: 0) < 2) {
                DiagLog.log("CAMERA", "camera request \"next\" ($source) not sent: the baby unit has no other camera")
                return
            }
            c.send(Message.CameraSelect(CameraChoice.NEXT))
            cameraRequestsSent++
            DiagLog.log("CAMERA", "asked the baby unit for its next camera ($source)")
            return
        }
        val cams = babyStatus?.cameras
        val target = CameraChoice.parseRequest(request, cams?.current, cams?.list.orEmpty())
        if (target == null) {
            DiagLog.log("CAMERA", "camera request \"$request\" ($source) not sent: unknown camera")
            return
        }
        c.send(Message.CameraSelect(target.id))
        cameraRequestsSent++
        DiagLog.log("CAMERA", "asked the baby unit for camera ${CameraCatalog.label(target)} (${target.id}, $source)")
    }

    /** Camera fields of the stats line (baby* = what the baby's status says). */
    private fun cameraStatsFields(): String {
        val cams = babyStatus?.cameras
        return " cameraSwitchCap=${Protocol.CAP_CAMERA_SWITCH in babyCaps} babyCameraId=${cams?.current ?: "-"}" +
            " babyCameraLabel=${CameraCatalog.statsLabel(cams?.list?.firstOrNull { it.id == cams.current })}" +
            " babyCameras=${CameraCatalog.statsList(cams?.list.orEmpty())} babyCameraSwitches=${cams?.switches ?: -1}" +
            " babyCameraSwitching=${cams?.switching ?: "-"} babyCameraFailed=${cams?.failedId ?: "-"}" +
            " cameraRequestsSent=$cameraRequestsSent"
    }

    // --- brightness (rtc thread) ---

    /** The slider moved (UI, debug hook). Display gain at once; camera level to the baby if it changed. */
    private fun setBrightness(level: Int, source: String) {
        val l = Brightness.clampSlider(level)
        val old = brightness
        brightness = l
        if (l != old) prefs.brightness = l
        if (Brightness.cameraLevel(l) != Brightness.cameraLevel(old)) setBrightnessUnsynced(true)
        updateDisplayGain()
        sendCameraLevel(force = false)
        if (l != old) {
            DiagLog.log(
                "LIGHT",
                "brightness $old -> $l ($source): camera level ${Brightness.cameraLevel(l)}" +
                    " display x${fmt2(DisplayBoost.gain)} cameraControl=${cameraControlNow()}",
            )
        }
        updateState { it.copy(brightness = l, displayGain = DisplayBoost.gain, cameraControl = cameraControlNow()) }
    }

    /** Sends the camera level of the slider to a baby with [Protocol.CAP_CAMERA_CONTROL]. */
    private fun sendCameraLevel(force: Boolean) {
        val c = pcConnection ?: return
        if (helloAt <= 0L || c.isClosed || Protocol.CAP_CAMERA_CONTROL !in babyCaps) return
        val level = Brightness.cameraLevel(brightness)
        if (!force && level == sentCameraLevel) return
        c.send(Message.CameraControl(level))
        sentCameraLevel = level
        brightnessPendingUntil = SystemClock.elapsedRealtime() + BRIGHTNESS_PENDING_MS
    }

    /**
     * The baby's `light` status. The level is shared by all parents (last change wins): a level
     * that differs from ours, and is not an older status overtaken by our own request, came from
     * another parent unit - the slider follows it (the local digital part is kept at the top).
     */
    private fun onBabyLight(st: BabyStatus) {
        val light = st.light ?: return
        if (Protocol.CAP_CAMERA_CONTROL !in babyCaps) return
        setLastCameraControl(light.control)
        val mine = Brightness.cameraLevel(brightness)
        val now = SystemClock.elapsedRealtime()
        if (!lightSynced) {
            // First light after this hello: never overwrite another parent's newer change.
            lightSynced = true
            val sync = Brightness.syncAfterHello(brightness, brightnessUnsynced, light.level, light.seq)
            lastLightSync = sync.name
            DiagLog.log(
                "LIGHT",
                "after hello: baby level ${light.level} (requests ${light.seq}), ours $mine" +
                    " (unsynced=$brightnessUnsynced) -> $sync",
            )
            when (sync) {
                Brightness.LightSync.IN_SYNC -> {
                    sentCameraLevel = mine
                    setBrightnessUnsynced(false)
                }
                Brightness.LightSync.SEND_OWN -> sendCameraLevel(force = true)
                Brightness.LightSync.ADOPT -> adoptBabyLevel(light.level, "another parent unit changed it while this one was away")
            }
            updateDisplayGain()
            updateState { it.copy(brightness = brightness, displayGain = DisplayBoost.gain, cameraControl = cameraControlNow()) }
            return
        }
        if (light.level == mine) {
            brightnessPendingUntil = 0L
            sentCameraLevel = mine
            setBrightnessUnsynced(false)
        } else if (now >= brightnessPendingUntil) {
            adoptBabyLevel(light.level, "another parent unit changed it")
        }
        updateDisplayGain()
    }

    /** Takes over the shared camera level [level] from the baby unit (another parent's change). */
    private fun adoptBabyLevel(level: Int, why: String) {
        val adopted = Brightness.adoptSlider(brightness, level)
        DiagLog.log("LIGHT", "brightness from the baby unit ($why): camera level $level; slider $brightness -> $adopted")
        brightnessAdoptions++
        brightness = adopted
        prefs.brightness = adopted
        sentCameraLevel = level
        setBrightnessUnsynced(false)
    }

    private fun setBrightnessUnsynced(v: Boolean) {
        if (brightnessUnsynced == v) return
        brightnessUnsynced = v
        prefs.brightnessUnsynced = v
    }

    private fun setLastCameraControl(v: Boolean) {
        if (lastCameraControl == v) return
        lastCameraControl = v
        prefs.babyCameraControl = v
    }

    /** Camera follows the slider: the baby has the cap and its camera is adjustable. */
    private fun cameraControlNow(): Boolean {
        if (helloAt > 0L && Protocol.CAP_CAMERA_CONTROL !in babyCaps) return false
        return babyStatus?.light?.control ?: lastCameraControl
    }

    private fun updateDisplayGain() {
        DisplayBoost.gain = Brightness.displayGain(brightness, cameraControlNow())
    }

    /** Picture age that counts as stale: longer while the baby announces its low-light mode. */
    private fun videoStaleMs(): Long {
        val st = babyStatus
        val light = st?.light
        val base = if (light == null) Supervisor.VIDEO_STALE_MS else Brightness.videoStaleMs(light.lowLight, light.minFps, Supervisor.VIDEO_STALE_MS)
        // While the baby unit switches cameras (or goes back after a failed switch) the picture
        // pauses on purpose: no red "stale" frame for that (the line says "switching...").
        return Supervisor.cameraSwitchStaleMs(base, st?.cameras?.switching == true)
    }

    private fun applyBabyHealth(st: BabyStatus?) {
        val added = healthWatch.update(st)
        val active = healthWatch.active
        updateState { it.copy(babyStatus = st, babyWarnings = active) }
        if (added.isNotEmpty()) DiagLog.log("BABY", "warning: ${added.joinToString()}")
        val audible = added intersect BabyHealthWatch.AUDIBLE
        if (audible.isNotEmpty() && !destroyed) {
            val text = audible.joinToString(" ") { w ->
                when (w) {
                    BabyWarning.LOW_BATTERY -> getString(R.string.baby_warn_battery, st?.batteryPercent ?: 0)
                    BabyWarning.HOT -> getString(R.string.baby_warn_hot, String.format(java.util.Locale.getDefault(), "%.0f", st?.temperatureC ?: 0.0))
                    BabyWarning.CAMERA_FAILED -> getString(R.string.baby_warn_camera)
                }
            }
            Notifications.post(
                this, Notifications.ID_WARNING,
                Notifications.buildWarning(this, getString(R.string.warning_notif_title), text, silent = silentAlarm),
            )
        } else if (active.intersect(BabyHealthWatch.AUDIBLE).isEmpty()) {
            Notifications.cancel(this, Notifications.ID_WARNING)
        }
    }

    private fun setAudioOnly(on: Boolean) {
        if (on == audioOnly) return
        audioOnly = on
        DiagLog.log("VIDEO", "audio-only mode ${if (on) "on" else "off"}")
        updateState { it.copy(audioOnly = on) }
        val c = pcConnection
        if (c != null && Protocol.CAP_VIDEO_CONTROL in babyCaps) {
            sentVideoWanted = !on
            c.send(Message.Video(!on))
        } else if (c != null && !on) {
            // An old baby unit cannot switch video per parent; nothing to do (it always sends).
            Log.i(TAG, "baby unit has no video control")
        }
    }

    private fun onOffer(conn: SignalingConnection, msg: Message.Offer) {
        val f = factory
        if (f == null) {
            // Not silently: the baby would keep a dead session and we would show CONNECTING forever.
            Log.e(TAG, "offer received but WebRTC is not ready")
            conn.close(Protocol.BYE_NOT_READY, sendBye = true)
            // Our own fault, not the baby's: no "baby unit is starting" text.
            updateState { it.copy(lastError = "Media on this phone not ready (WebRTC init pending or failed)", errorKind = null) }
            return
        }
        if (pc != null) closePeerConnection()
        val gen = ++pcGeneration
        motion.newMediaSession()
        pcCreatedAt = SystemClock.elapsedRealtime()
        // A new PeerConnection starts the playout again; a new error will be reported anew.
        if (playoutFailed) DiagLog.log("AUDIO", "new PeerConnection, retrying the playout")
        playoutFailed = false
        playoutError = null
        val observer = object : PcObserver() {
            override fun onIceCandidate(candidate: IceCandidate) {
                conn.send(Message.Ice(candidate.sdpMid, candidate.sdpMLineIndex, candidate.sdp))
            }

            override fun onIceConnectionChange(state: PeerConnection.IceConnectionState) {
                // Events of a replaced PeerConnection must not act on the new one.
                rtc.post { if (gen == pcGeneration) onIceState(conn, state) }
            }
        }
        val p = f.createPeerConnection(RtcCommon.lanRtcConfiguration(), observer) ?: run {
            conn.close("createPeerConnection failed", sendBye = true)
            return
        }
        pc = p
        remoteDescriptionSet = false
        val offer = SessionDescription(SessionDescription.Type.OFFER, SdpMunger.mungeOpus(msg.sdp))
        p.setRemoteDescription(SetSdpObserver(
            onSuccess = { rtc.post { if (pc === p) onRemoteOfferSet(conn, p) } },
            onFailure = { err -> rtc.post { if (pc === p) conn.close("setRemoteDescription failed: $err", sendBye = true) } },
        ), offer)
    }

    private fun onRemoteOfferSet(conn: SignalingConnection, p: PeerConnection) {
        remoteDescriptionSet = true
        pendingCandidates.forEach { p.addIceCandidate(it) }
        pendingCandidates.clear()
        // Parent only receives.
        for (t in p.transceivers) {
            t.setDirection(RtpTransceiver.RtpTransceiverDirection.RECV_ONLY)
            if (t.mediaType == MediaStreamTrack.MediaType.MEDIA_TYPE_AUDIO) {
                val track = t.receiver.track() as? RtcAudioTrack
                if (track != null) {
                    remoteAudio = track
                    track.setVolume(AppVolume.gain(appVolume))
                    // Debug: ignore WebRTC audio entirely so the emergency channel is exercised.
                    if (blockRtcAudio) track.setEnabled(false)
                }
            }
            if (t.mediaType == MediaStreamTrack.MediaType.MEDIA_TYPE_VIDEO) {
                val track = t.receiver.track() as? VideoTrack
                if (track != null && remoteVideo == null) {
                    track.addSink(proxySink)
                    // Second sink: never blocks (drops frames while its encoder is busy).
                    track.addSink(lookback)
                    // Third sink: the motion alert (returns at once while it is off; drops frames while busy).
                    track.addSink(motion.sink)
                    remoteVideo = track
                }
            }
        }
        p.createAnswer(CreateSdpObserver(
            onSuccess = { sdp ->
                rtc.post {
                    if (pc !== p) return@post
                    val munged = SessionDescription(sdp.type, SdpMunger.mungeOpus(sdp.description))
                    p.setLocalDescription(SetSdpObserver(
                        onSuccess = { conn.send(Message.Answer(munged.description)) },
                        onFailure = { err -> conn.close("setLocalDescription failed: $err", sendBye = true) },
                    ), munged)
                }
            },
            onFailure = { err -> conn.close("createAnswer failed: $err", sendBye = true) },
        ), RtcCommon.emptyConstraints())
    }

    private fun onIceState(conn: SignalingConnection, state: PeerConnection.IceConnectionState) {
        if (conn !== pcConnection) return
        Log.i(TAG, "ICE $state")
        if (state != iceState) DiagLog.log("RTC", "ICE $state")
        iceState = state
        updateState { it.copy(ice = state.name) }
        // What the UI shows follows from the supervision (audio arriving), not from ICE alone.
        if (state == PeerConnection.IceConnectionState.FAILED) {
            if (fallbackRequested && Protocol.CAP_RESTART in babyCaps) {
                // The TCP connection carries the emergency audio: keep it, rebuild only WebRTC.
                conn.send(Message.Restart("ICE failed"))
            } else {
                conn.close("ICE failed", sendBye = true)
            }
        }
    }

    private fun teardownPeerConnection(conn: SignalingConnection) {
        if (conn !== pcConnection) return
        pcConnection = null
        if (established?.first === conn) established = null
        if (readerHello?.first === conn) readerHello = null
        helloAt = 0L
        babyCaps = emptySet()
        sentCameraLevel = -1
        brightnessPendingUntil = 0L
        updateState { it.copy(babyVideoControl = null, babyCameraSwitch = false) }
        fallbackRequested = false
        fallbackSeq.reset()
        babyStatus = null
        applyBabyHealth(null)
        closePeerConnection()
    }

    private fun closePeerConnection() {
        pcCreatedAt = -1L
        remoteVideo?.removeSink(proxySink)
        remoteVideo?.removeSink(lookback)
        remoteVideo?.removeSink(motion.sink)
        // The look-back timeline goes on; the last frame of this PeerConnection ends here.
        lookback.markBreak()
        remoteVideo = null
        remoteAudio = null
        pc?.let {
            it.close()
            it.dispose()
        }
        pc = null
        pendingCandidates.clear()
        remoteDescriptionSet = false
        iceState = PeerConnection.IceConnectionState.NEW
        lastStats = null // also resets the bitrate base: rates never span two PeerConnections
        lastFps = -1.0
        proxySink.reset()
        updateState { it.copy(ice = "-") }
    }

    private fun iceHealth(): IceHealth = when (iceState) {
        PeerConnection.IceConnectionState.CONNECTED,
        PeerConnection.IceConnectionState.COMPLETED -> IceHealth.CONNECTED
        PeerConnection.IceConnectionState.CHECKING -> IceHealth.CHECKING
        PeerConnection.IceConnectionState.DISCONNECTED -> IceHealth.DISCONNECTED
        PeerConnection.IceConnectionState.FAILED -> IceHealth.FAILED
        else -> IceHealth.NONE
    }

    private fun onStats(generation: Int, s: StatsSummary, at: Long) {
        if (generation != pcGeneration) return
        // blockRtcAudio (debug): WebRTC audio does not count, as if it never arrived.
        // Packets only count as sound while this phone can play them.
        if (audioWatch.update(generation, s.audioPacketsReceived) && !blockRtcAudio && !playoutFailed) {
            lastAudioAt = at
            lastAudioAtShared = at
        }
        val prev = lastStats
        lastFps = if (prev == null) -1.0 else counterRate(prev.framesDecoded, prev.timestampUs, s.framesDecoded, s.timestampUs)
        // Bitrate from the report timestamps of two consecutive snapshots of this PC.
        lastStats = s.withBitrate(prev) { it.bytesReceived }
    }

    /**
     * The user pressed (and confirmed) Stop on the baby unit (reader thread of [conn]). Monitoring
     * ends without alarm: no reconnect, the notice tone (3x on the alarm stream, independent of the
     * media volume), a heads-up notification, then the service stops.
     */
    private fun onBabyStoppedByUser(conn: SignalingConnection) {
        running = false // first: the connect loop must not reconnect
        stoppedByBaby = true
        babyStoppedAtWallMs = System.currentTimeMillis()
        wake.offer(Unit)
        Log.w(ALARM_TAG, "baby unit stopped by the user (bye ${Protocol.BYE_STOPPED_BY_USER}): monitoring ends, no alarm")
        DiagLog.log(
            "CONN",
            "baby unit was stopped by the user (bye ${Protocol.BYE_STOPPED_BY_USER} from ${conn.remoteAddress}):" +
                " monitoring ends without alarm, no reconnect",
        )
        StatsLog.line(
            "role=parent state=DISCONNECTED level=STOPPED alarm=OFF cause=NONE stoppedByBaby=true" +
                " reason=${Protocol.BYE_STOPPED_BY_USER} host=$targetHost:$targetPort silentAlarm=$silentAlarm",
        )
        mainHandler.post { finishStoppedByBaby() }
    }

    /** Main thread: notice tone + heads-up notification, then stop the service. */
    private fun finishStoppedByBaby() {
        if (destroyed) return
        alarmPlayer.stop()
        if (!silentAlarm) NoticeTone.play()
        val time = DateFormat.getTimeFormat(this).format(java.util.Date(babyStoppedAtWallMs))
        Notifications.post(
            this, Notifications.ID_BABY_STOPPED,
            Notifications.buildStopNotice(
                this, getString(R.string.baby_stopped_title), getString(R.string.baby_stopped_text, time), silent = silentAlarm,
            ),
        )
        stopSelf()
    }

    /** Every [TICK_MS] on the rtc thread: poll stats, run the supervision, log once per second. */
    private fun tick() {
        lastTickAt.set(SystemClock.elapsedRealtime())
        ticksSeen = true
        // Ending on purpose (baby stopped by the user): no supervision, no alarm any more.
        if (stoppedByBaby) return
        val p = pc
        val gen = pcGeneration
        p?.getStats { report ->
            val summary = StatsSummary.from(report)
            val at = SystemClock.elapsedRealtime()
            rtc.post { if (pc === p) onStats(gen, summary, at) }
        }
        val now = SystemClock.elapsedRealtime()
        val conn = pcConnection
        val signalingUp = conn != null && !conn.isClosed && helloAt > 0L
        val pingAge = conn?.pingAgeMs() ?: -1
        val lastFrame = proxySink.lastFrameAt.takeIf { it > 0L } ?: -1L
        val net = network
        val prev = supervisor.status
        val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val mediaVol = am.getStreamVolume(AudioManager.STREAM_MUSIC)
        val mediaMax = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        val alarmVol = am.getStreamVolume(AudioManager.STREAM_ALARM)
        val alarmMax = am.getStreamMaxVolume(AudioManager.STREAM_ALARM)
        val mediaMuted = mediaVol == 0 || am.isStreamMute(AudioManager.STREAM_MUSIC)
        val s0 = lastStats
        val audioAge0 = if (lastAudioAt >= 0) now - lastAudioAt else -1L
        val fbAge0 = if (lastFallbackAt >= 0) now - lastFallbackAt else -1L
        // The level that really reaches this phone; exactly 0 for a while = digital silence
        // (the baby's microphone is silenced). Unknown (-1) never counts as zero.
        val heardLevel = when {
            !blockRtcAudio && audioAge0 in 0 until Supervisor.WARN_MS -> s0?.audioLevelIn ?: -1.0
            prev.fallbackActive && fbAge0 in 0 until Supervisor.WARN_MS -> fallbackLevel
            else -> -1.0
        }
        zeroSignalSince = ZeroSignal.update(zeroSignalSince, heardLevel, now)
        // Standby (on purpose) or waiting for the pairing code: nothing is expected, so the
        // supervision rests (a fresh start = grace period once monitoring begins) and never alarms.
        val resting = babyStandby || waitingForUser
        if (resting) supervisor.reset(now)
        val sup = supervisor.update(
            SupervisionInput(
                nowMs = now,
                networkAvailable = net?.usable ?: true,
                signalingUp = signalingUp,
                connectionAgeMs = if (signalingUp) now - helloAt else -1L,
                pongAgeMs = pingAge,
                lastAudioAtMs = lastAudioAt,
                lastFrameAtMs = lastFrame,
                ice = iceHealth(),
                videoExpected = !audioOnly || Protocol.CAP_VIDEO_CONTROL !in babyCaps,
                lastFallbackAudioAtMs = lastFallbackAt,
                babyMicFailed = !resting && signalingUp && babyStatus?.mic == DeviceHealth.FAILED,
                localPlaybackFailed = !resting && playoutFailed && pc != null,
                mediaVolumeOff = !resting && mediaMuted,
                zeroSignalSinceMs = if (resting) -1L else zeroSignalSince,
                peerAgeMs = if (pc != null && pcCreatedAt >= 0) now - pcCreatedAt else -1L,
                videoStaleMs = videoStaleMs(),
                babyCameraFailed = signalingUp && babyStatus?.camera == DeviceHealth.FAILED,
            ),
        )
        updateDisplayGain()
        onSupervision(prev, sup)
        updateFallbackRequest(sup)
        updateLookback()
        if (watchdogAlarm) {
            // Ticks run again after a stall: hand the alarm back to the supervision.
            watchdogAlarm = false
            DiagLog.log("ALARM", "supervision runs again after a stall")
            applyAlarm(sup.alarm, sup)
        } else if (sup.alarm == AlarmState.ON) {
            keepAlarmAudible(sup)
        }
        if (now - lastHeartbeatWrite >= WatchdogPolicy.HEARTBEAT_EVERY_MS) {
            lastHeartbeatWrite = now
            prefs.parentHeartbeat = now
        }

        val s = lastStats
        val audioAge = if (lastAudioAt >= 0) now - lastAudioAt else -1L
        // The level meter only shows a CURRENT level: a stale value must not look like sound.
        val fbAge = if (lastFallbackAt >= 0) now - lastFallbackAt else -1L
        val meter = when {
            !blockRtcAudio && audioAge in 0 until Supervisor.WARN_MS -> s?.audioLevelIn ?: -1.0
            sup.fallbackActive && fbAge in 0 until Supervisor.WARN_MS -> fallbackLevel
            else -> -1.0
        }
        updateState {
            it.copy(
                link = linkStateFor(sup.level, !blockRtcAudio && audioAge in 0 until Supervisor.WARN_MS),
                level = sup.level,
                alarm = sup.alarm,
                cause = sup.cause,
                silenceMs = sup.silenceMs,
                everHadAudio = sup.everHadAudio,
                connectedForMs = if (signalingUp) now - helloAt else -1L,
                networkUsable = net?.usable ?: true,
                silentAlarm = silentAlarm,
                ice = iceState.name,
                pingAgeMs = pingAge,
                rttMs = conn?.rttMs ?: -1,
                frameAgeMs = sup.frameAgeMs,
                videoStale = sup.videoStale,
                audioLevel = meter,
                bitrateKbps = s?.bitrateKbps ?: -1,
                fps = lastFps,
                videoCodec = s?.videoCodec ?: "-",
                frameWidth = proxySink.frameWidth,
                frameHeight = proxySink.frameHeight,
                mediaVolume = mediaVol,
                mediaVolumeMax = mediaMax,
                alarmVolume = alarmVol,
                alarmVolumeMax = alarmMax,
                fallbackActive = sup.fallbackActive,
                fallbackRequested = fallbackRequested,
                audioOnly = audioOnly,
                blockRtcAudio = blockRtcAudio,
                playbackFailed = playoutFailed && pc != null,
                lookbackMode = lastLookbackMode,
                lookbackDroppedAtWallMs = lookbackDroppedAtWallMs,
                brightness = brightness,
                displayGain = DisplayBoost.gain,
                appVolume = appVolume,
                cameraControl = cameraControlNow(),
            )
        }
        if (sup.fallbackActive != lastFallbackActive) {
            lastFallbackActive = sup.fallbackActive
            DiagLog.log("FALLBK", if (sup.fallbackActive) "sound now arrives over the emergency channel" else "emergency channel no longer carries the sound")
        }
        if (tickCount % SNAPSHOT_EVERY_TICKS == 0L) {
            DiagLog.log(
                "STATUS",
                "level=${sup.level} cause=${sup.cause} silenceMs=${sup.silenceMs} ice=${iceState.name} signaling=$signalingUp" +
                    " rtt=${conn?.rttMs ?: -1} fallback=${sup.fallbackActive} fallbackPkts=${fallbackSeq.received}" +
                    " baby=${babyStatus?.let { "${it.batteryPercent}%/${if (it.charging) "charging" else "battery"}/mic=${it.mic.wire}" } ?: "-"}",
            )
        }
        if (tickCount++ % LOG_EVERY_TICKS != 0L) return
        val st = _state.value
        StatsLog.line(
            "role=parent state=${st.link} level=${sup.level} alarm=${sup.alarm} cause=${sup.cause}" +
                " silenceMs=${sup.silenceMs} audioAgeMs=$audioAge ice=${iceState.name} signaling=$signalingUp" +
                " pingAgeMs=$pingAge rttMs=${conn?.rttMs ?: -1}" +
                " audioPacketsRecv=${s?.audioPacketsReceived ?: -1} audioLevel=${fmt2(s?.audioLevelIn ?: -1.0)}" +
                " framesDecoded=${s?.framesDecoded ?: -1} frameAgeMs=${sup.frameAgeMs} videoStale=${sup.videoStale}" +
                " fps=${fmt1(lastFps)} frameSize=${proxySink.frameWidth}x${proxySink.frameHeight}" +
                " bitrateKbps=${s?.bitrateKbps ?: -1}" +
                " videoCodec=${s?.videoCodec ?: "-"} audioCodec=${s?.audioCodec ?: "-"}" +
                " candidate=${s?.candidateType ?: "-"} host=${st.host}:${st.port} attempts=${attempts.get()}" +
                " net=${net?.transport ?: "-"} mediaVol=$mediaVol/$mediaMax alarmVol=$alarmVol/$alarmMax" +
                " silentAlarm=$silentAlarm appVolume=$appVolume renderer=${proxySink.target != null}" +
                " rtcSilenceMs=${sup.rtcSilenceMs} fallback=${if (sup.fallbackActive) "ON" else "OFF"}" +
                " fallbackRequested=$fallbackRequested fallbackPkts=${fallbackSeq.received} fallbackLost=${fallbackSeq.lost}" +
                " fallbackPlaying=${fallbackPlayer.playing} rtcRestarts=$rtcRestarts audioOnly=$audioOnly blockRtcAudio=$blockRtcAudio" +
                " errorKind=${st.errorKind ?: "-"} babyCaps=${babyCaps.sorted().joinToString(",").ifEmpty { "-" }}" +
                " babyBattery=${babyStatus?.batteryPercent ?: -1} babyCharging=${babyStatus?.charging ?: "-"}" +
                " babyTempC=${fmt1(babyStatus?.temperatureC ?: -1.0)} babyMic=${babyStatus?.mic?.name ?: "-"}" +
                " babyCamera=${babyStatus?.camera?.name ?: "-"} babyParents=${babyStatus?.parents ?: -1}" +
                " babyWarnings=${healthWatch.active.sorted().joinToString(",").ifEmpty { "-" }}" +
                " playoutFailed=${playoutFailed && pc != null} mediaMuted=$mediaMuted zeroSignalMs=${sup.zeroSignalMs}" +
                " recentOutages=${sup.recentOutages} alarmSound=${if (sup.alarm == AlarmState.ON) alarmPlayer.soundOk else "-"}" +
                " fallbackPlayedAgeMs=${if (lastFallbackAt >= 0) now - lastFallbackAt else -1}" +
                " fallbackArrivedAgeMs=${if (lastFallbackArrivedAt >= 0) now - lastFallbackArrivedAt else -1}" +
                " fallbackPlayFailures=${fallbackPlayer.failures} restored=$restored stoppedByBaby=$stoppedByBaby" +
                lookbackStatsFields() + brightnessStatsFields() + cameraStatsFields() + motion.statsFields(),
        )
    }

    /** Brightness fields of the stats line (baby* = what the baby's status says is in effect). */
    private fun brightnessStatsFields(): String {
        val l = babyStatus?.light
        return " brightness=$brightness displayGain=${fmt2(DisplayBoost.gain)} cameraLevel=${Brightness.cameraLevel(brightness)}" +
            " cameraControl=${cameraControlNow()} babyBrightness=${l?.level ?: -1}" +
            " babyExposureComp=${if (l == null) "-" else fmt2(l.ev)} babyLowLight=${l?.lowLight ?: "-"}" +
            " babyFpsRange=${if (l == null || l.minFps < 0) "-" else "${l.minFps}-${l.maxFps}"} babyNight=${l?.night ?: "-"}" +
            " babyCameraControl=${l?.control ?: "-"} babyLightApplied=${l?.applied ?: "-"} babyLightSeq=${l?.seq ?: -1}" +
            " videoStaleMs=${videoStaleMs()} brightnessAdopted=$brightnessAdoptions" +
            " brightnessUnsynced=$brightnessUnsynced lightSync=$lastLightSync" +
            " rxLuma=${lookback.lastLuma}"
    }

    /** Look-back fields of the stats line (lookbackPosMs 0 = live). */
    private fun lookbackStatsFields(): String {
        val lb = lookback.stats()
        return " lookback=$lastLookbackMode lookbackBufferedMs=${lb.bufferedMs} lookbackFrames=${lb.frames}" +
            " lookbackBytes=${lb.bytes} lookbackPosMs=${lb.posMs} lookbackGap=${lb.inGap} lookbackFrameId=${lb.shownFrameId}" +
            " lookbackEncoded=${lb.encoded} lookbackDropped=${lb.dropped} lookbackFailures=${lb.failures}" +
            " lookbackEncodeMs=${fmt1(lb.encodeMs)} lookbackCopyMs=${fmt1(lb.copyMs)} lookbackCapBytes=${lookback.capBytes}" +
            " lookbackAutoLive=${lb.autoReturns}"
    }

    /** Reacts to supervision changes: logs transitions, drives the alarm, executes actions. */
    private fun onSupervision(prev: SupervisionStatus, now: SupervisionStatus) {
        if (now.level != prev.level || now.cause != prev.cause) {
            Log.i(ALARM_TAG, "level ${prev.level} -> ${now.level} cause=${now.cause} silenceMs=${now.silenceMs}")
            DiagLog.log("LEVEL", "${prev.level} -> ${now.level} cause=${now.cause} silenceMs=${now.silenceMs}")
            updateRunningNotification(now)
        }
        if (now.alarm != prev.alarm) {
            Log.w(
                ALARM_TAG,
                "alarm ${prev.alarm} -> ${now.alarm} cause=${now.cause} silenceMs=${now.silenceMs}" +
                    " silent=$silentAlarm",
            )
            DiagLog.log("ALARM", "${prev.alarm} -> ${now.alarm} cause=${now.cause} silenceMs=${now.silenceMs} silent=$silentAlarm")
            applyAlarm(now.alarm, now)
        }
        when (now.action) {
            SupervisionAction.RECONNECT ->
                rebuildMedia("no WebRTC audio for ${now.rtcSilenceMs / 1000} s", preferRestart = now.fallbackActive || fallbackRequested)
            SupervisionAction.RESTART_FOR_VIDEO -> rebuildMedia("picture stalled (${now.frameAgeMs} ms)", preferRestart = true)
            SupervisionAction.NONE -> Unit
        }
    }

    /**
     * Rebuild WebRTC. If the baby understands `restart` and the TCP connection is healthy
     * (heartbeat fresh), only the PeerConnection is replaced and the TCP connection (with the
     * emergency audio) stays; otherwise the whole connection is torn down and rebuilt.
     */
    private fun rebuildMedia(why: String, preferRestart: Boolean) {
        val c = pcConnection ?: return
        val pongAge = c.pingAgeMs()
        if (preferRestart && Protocol.CAP_RESTART in babyCaps && pongAge in 0 until Supervisor.HEARTBEAT_WARN_MS) {
            rtcRestarts++
            Log.w(ALARM_TAG, "restart WebRTC: $why")
            DiagLog.log("RECON", "asking the baby unit for a new PeerConnection: $why")
            c.send(Message.Restart(why))
        } else {
            forceReconnect("reconnect: $why")
        }
    }

    /** Requests / stops the emergency audio according to the supervision (rtc thread). */
    private fun updateFallbackRequest(sup: SupervisionStatus) {
        val c = pcConnection ?: return
        if (Protocol.CAP_AUDIO_FALLBACK !in babyCaps || helloAt == 0L) return
        if (sup.fallbackWanted != fallbackRequested) {
            fallbackRequested = sup.fallbackWanted
            c.send(Message.Fallback(fallbackRequested))
            DiagLog.log("FALLBK", "${if (fallbackRequested) "requesting" else "stopping"} the emergency audio (WebRTC silent for ${sup.rtcSilenceMs} ms)")
            if (!fallbackRequested) fallbackPlayer.stop()
        }
    }

    private fun applyAlarm(alarm: AlarmState, st: SupervisionStatus) {
        if (destroyed) {
            alarmPlayer.stop()
            return
        }
        when (alarm) {
            AlarmState.ON -> {
                alarmSinceWallMs = System.currentTimeMillis() - st.silenceMs
                alarmPlayer.start()
                alarmSoundNotified = !alarmPlayer.soundOk
                postAlarmNotification(st, muted = false, withSound = alarmSoundNotified)
            }
            AlarmState.MUTED -> {
                alarmPlayer.stop()
                postAlarmNotification(st, muted = true)
            }
            AlarmState.OFF -> {
                alarmPlayer.stop()
                alarmSoundNotified = false
                Notifications.cancel(this, Notifications.ID_ALARM)
            }
        }
    }

    /** Whether the current alarm notification is the one with its own sound. */
    private var alarmSoundNotified = false

    /**
     * While the alarm is on: retry the alarm tone if it does not play; if it still does not,
     * the alarm notification switches to the channel with its own (insistent) sound.
     */
    private fun keepAlarmAudible(st: SupervisionStatus) {
        val ok = alarmPlayer.ensurePlaying()
        if (!ok && !alarmSoundNotified) {
            alarmSoundNotified = true
            DiagLog.log("ALARM", "alarm tone does not play; using the notification sound")
            postAlarmNotification(st, muted = false, withSound = true)
        } else if (ok && alarmSoundNotified) {
            alarmSoundNotified = false
            postAlarmNotification(st, muted = false, withSound = false)
        }
    }

    private fun postAlarmNotification(st: SupervisionStatus, muted: Boolean, withSound: Boolean = false) {
        if (destroyed) return
        val since = DateFormat.getTimeFormat(this).format(java.util.Date(alarmSinceWallMs))
        val text = getString(R.string.alarm_notif_text, since, getString(ParentTexts.causeText(st.cause)))
        val title = getString(if (muted) R.string.alarm_notif_title_muted else R.string.alarm_notif_title)
        val n = if (withSound && !muted) {
            Notifications.buildSoundAlarm(this, title, text, silent = silentAlarm, ongoing = true)
        } else {
            Notifications.buildAlarm(this, ParentService::class.java, ACTION_MUTE_ALARM, title, text, muted)
        }
        Notifications.post(this, Notifications.ID_ALARM, n)
    }

    /**
     * Main thread, every second: if the rtc thread (which runs the supervision) stopped ticking,
     * nobody would ever raise the alarm. Sound it from here; [tick] hands it back when it runs.
     */
    private fun checkTickWatchdog() {
        val threshold = if (ticksSeen) TICK_STALL_MS else TICK_STALL_FIRST_MS
        when (tickStall.update(SystemClock.elapsedRealtime(), lastTickAt.get(), threshold)) {
            StallWatch.Edge.STALLED -> {
                watchdogAlarm = true
                Log.e(ALARM_TAG, "supervision thread stalled, alarm from the watchdog")
                DiagLog.log("ALARM", "supervision thread does not respond; watchdog alarm")
                alarmSinceWallMs = System.currentTimeMillis() - threshold
                alarmPlayer.start()
                if (destroyed) return
                Notifications.post(
                    this, Notifications.ID_ALARM,
                    Notifications.buildSoundAlarm(
                        this, getString(R.string.alarm_notif_title), getString(R.string.alarm_watchdog_text),
                        silent = silentAlarm, ongoing = true,
                    ),
                )
            }
            else -> Unit
        }
    }

    private fun updateRunningNotificationNow() {
        if (!started || destroyed) return
        rtc.post { updateRunningNotification(supervisor.status) }
    }

    private fun updateRunningNotification(st: SupervisionStatus) {
        if (!started || destroyed) return
        val text = when {
            waitingForUser -> getString(R.string.notif_parent_pairing)
            babyStandby -> getString(R.string.notif_parent_standby)
            else -> getString(ParentTexts.statusTitle(st.level, st.cause, st.silenceMs))
        }
        Notifications.post(
            this, Notifications.ID_PARENT,
            Notifications.build(this, ParentService::class.java, ACTION_STOP, getString(R.string.notif_parent_title), text),
        )
    }

    private fun muteAlarm() {
        val prev = supervisor.status
        if (supervisor.mute()) {
            Log.w(ALARM_TAG, "alarm ${prev.alarm} -> MUTED by user (until this outage ends)")
            applyAlarm(AlarmState.MUTED, supervisor.status)
            updateState { it.copy(alarm = AlarmState.MUTED) }
        }
    }

    /** Tears down the current connection; the connect loop rebuilds it right away. rtc thread. */
    private fun forceReconnect(reason: String) {
        val c = pcConnection ?: return
        Log.w(ALARM_TAG, reason)
        DiagLog.log("RECON", reason)
        kick.set(true)
        c.close(reason, sendBye = true)
        wake.offer(Unit)
    }

    // --- teardown ---

    override fun onDestroy() {
        Log.i(TAG, "parent unit stopping")
        // From here on, late callbacks of this instance (onClosed, stats) must not touch the
        // shared state, which may already belong to a new instance. A fatal error stays visible.
        synchronized(stateLock) {
            destroyed = true
            _state.value = ParentState(
                lastError = fatalError, stoppedByBaby = stoppedByBaby, babyStoppedAtWallMs = babyStoppedAtWallMs,
            )
        }
        running = false
        VideoZoom.reset() // the zoom belongs to this session only
        mainHandler.removeCallbacks(tickWatchdog)
        // An orderly stop (Stop button, fatal error): nothing to restore. A process kill never
        // gets here, so the saved target stays for START_STICKY / the watchdog.
        if (started) {
            prefs.parentActive = false
            ParentWatchdog.cancel(this)
            if (fatalError == null) Notifications.cancel(this, Notifications.ID_STOPPED)
        }
        network?.stop()
        network = null
        alarmPlayer.release()
        fallbackPlayer.stop()
        Notifications.cancel(this, Notifications.ID_ALARM)
        Notifications.cancel(this, Notifications.ID_WARNING)
        DiagLog.log("APP", if (stoppedByBaby) "parent unit stopped (baby unit stopped by the user)" else "parent unit stopped")
        proxySink.target = null
        // Look-back: memory only, gone with the service (no recording feature).
        lookback.release()
        // Motion alert: off, events cleared (the sink is detached with the PeerConnection below).
        motion.release()
        _eglContext.value = null
        activeConnection?.close(Protocol.BYE_STOPPED, sendBye = true)
        wake.offer(Unit)
        loopThread?.interrupt()
        val released = CountDownLatch(1)
        pendingRelease = released
        val posted = rtc.post {
            try {
                pcConnection = null
                closePeerConnection()
                factory?.dispose()
                factory = null
                adm?.release()
                adm = null
                eglBase?.release()
                eglBase = null
                Log.i(TAG, "media released")
            } finally {
                released.countDown()
            }
        }
        if (!posted) released.countDown()
        rtc.shutdown()
        if (started) releaseAudioOutput()
        locks.release()
        started = false
        super.onDestroy()
    }

    companion object {
        private const val TAG = "ParentService"
        /** Tag for supervision level / alarm transitions (one line per transition). */
        const val ALARM_TAG = "BabyphoneAlarm"
        private const val CONNECT_TIMEOUT_MS = 4_000
        private const val TICK_MS = 500L
        private const val LOG_EVERY_TICKS = 2L
        /** Reconnect backoff: 0.5, 1, 2, 4, 5, 5, ... s (unlimited attempts). */
        const val BACKOFF_MIN_MS = 500L
        const val BACKOFF_MAX_MS = 5_000L
        private const val MAX_INIT_FAILURES = 3
        private const val INIT_RETRY_MS = 3_000L
        private const val RELEASE_WAIT_MS = 5_000L
        const val ACTION_START = "de.mohrin.babyphone.action.PARENT_START"
        const val ACTION_STOP = "de.mohrin.babyphone.action.PARENT_STOP"
        const val ACTION_MUTE_ALARM = "de.mohrin.babyphone.action.PARENT_MUTE_ALARM"
        const val EXTRA_HOST = "host"
        const val EXTRA_PORT = "port"
        const val EXTRA_NAME = "name"
        /** Debug test hook: run the alarm state machine and logs, but no sound / vibration. */
        const val EXTRA_SILENT_ALARM = "silentAlarm"
        /** Debug test hook: ignore WebRTC audio so the TCP emergency channel takes over. */
        const val EXTRA_BLOCK_RTC_AUDIO = "blockRtcAudio"
        const val EXTRA_AUDIO_ONLY = "audioOnly"
        const val ACTION_AUDIO_ONLY = "de.mohrin.babyphone.action.PARENT_AUDIO_ONLY"
        /** Look-back command (debug hook from MainActivity): extra [EXTRA_LOOKBACK]. */
        const val ACTION_LOOKBACK = "de.mohrin.babyphone.action.PARENT_LOOKBACK"
        const val EXTRA_LOOKBACK = "lookback"
        const val LOOKBACK_BACK = "back"
        const val LOOKBACK_BACK5 = "back5"
        const val LOOKBACK_FWD5 = "fwd5"
        const val LOOKBACK_FWD = "fwd"
        const val LOOKBACK_LIVE = "live"
        /** Debug only: behave as if onTrimMemory(RUNNING_CRITICAL) came. */
        const val LOOKBACK_TRIM = "trim"
        /** Brightness slider (UI and debug hook `--ei brightness N`): extras [EXTRA_BRIGHTNESS], [EXTRA_SOURCE]. */
        const val ACTION_BRIGHTNESS = "de.mohrin.babyphone.action.PARENT_BRIGHTNESS"
        const val EXTRA_BRIGHTNESS = "brightness"
        const val EXTRA_SOURCE = "source"
        /** Camera switch on the baby unit (button and debug hook `--es camera <id|next>`): extras [EXTRA_CAMERA], [EXTRA_SOURCE]. */
        const val ACTION_CAMERA = "de.mohrin.babyphone.action.PARENT_CAMERA"
        /** Motion alert settings (debug hook): extras [EXTRA_MOTION], [EXTRA_MOTION_SENS], [EXTRA_MOTION_AREA]. */
        const val ACTION_MOTION = "de.mohrin.babyphone.action.PARENT_MOTION"
        /** The pairing code typed by the user (UI, debug hook `--es pairCode ABCD`): extra [EXTRA_CODE]. */
        const val ACTION_PAIR_CODE = "de.mohrin.babyphone.action.PARENT_PAIR_CODE"
        const val EXTRA_CODE = "code"
        /** Monitoring / standby of the baby unit (UI, debug hook `--ez monitor`): extra [EXTRA_MONITOR_ON]. */
        const val ACTION_MONITOR = "de.mohrin.babyphone.action.PARENT_MONITOR"
        const val EXTRA_MONITOR_ON = "monitorOn"
        /** An unconfirmed `monitor` request is forgotten after this (the baby answers within ms). */
        private const val MONITOR_PENDING_MS = 5_000L
        const val EXTRA_MOTION = "motion"
        const val EXTRA_MOTION_SENS = "motionSens"
        const val EXTRA_MOTION_AREA = "motionArea"
        const val EXTRA_CAMERA = "camera"
        /** A baby status with another level is not taken as another parent's change this soon after our request. */
        private const val BRIGHTNESS_PENDING_MS = 3_000L
        /** Watchdog: resume the saved target after the process had been killed. */
        const val ACTION_RESTORE = "de.mohrin.babyphone.action.PARENT_RESTORE"
        /** No supervision tick for this long: the main-thread watchdog alarms ... */
        private const val TICK_STALL_MS = 8_000L
        /** ... before the first tick (start may wait up to RELEASE_WAIT_MS for an old instance). */
        private const val TICK_STALL_FIRST_MS = 15_000L
        private const val SNAPSHOT_EVERY_TICKS = 120L

        private val stateLock = Any()
        private val _state = MutableStateFlow(ParentState())
        val state: StateFlow<ParentState> = _state

        /** Counted down when the most recently stopped instance has released its WebRTC objects. */
        @Volatile private var pendingRelease: CountDownLatch? = null

        fun start(
            context: Context,
            host: String,
            port: Int,
            name: String,
            silentAlarm: Boolean = false,
            audioOnly: Boolean = false,
            blockRtcAudio: Boolean = false,
            /** The pairing code, if the user (or a test) already knows it. */
            pairCode: String? = null,
        ) {
            val i = Intent(context, ParentService::class.java)
                .setAction(ACTION_START)
                .putExtra(EXTRA_HOST, host)
                .putExtra(EXTRA_PORT, port)
                .putExtra(EXTRA_NAME, name)
                .putExtra(EXTRA_SILENT_ALARM, silentAlarm)
                .putExtra(EXTRA_AUDIO_ONLY, audioOnly)
                .putExtra(EXTRA_BLOCK_RTC_AUDIO, blockRtcAudio)
            if (pairCode != null) i.putExtra(EXTRA_CODE, pairCode)
            ContextCompat.startForegroundService(context, i)
        }

        /**
         * Watchdog: start the service again for the saved target. False if Android refused the
         * start (background start limits); the caller then notifies the user.
         */
        fun restore(context: Context): Boolean = try {
            ContextCompat.startForegroundService(
                context, Intent(context, ParentService::class.java).setAction(ACTION_RESTORE),
            )
            true
        } catch (e: Exception) {
            Log.w(TAG, "restart refused", e)
            false
        }

        /** Switches audio-only mode of the running parent unit (from the UI). */
        fun setAudioOnly(context: Context, on: Boolean) {
            try {
                context.startService(
                    Intent(context, ParentService::class.java).setAction(ACTION_AUDIO_ONLY).putExtra(EXTRA_AUDIO_ONLY, on),
                )
            } catch (e: IllegalStateException) {
                Log.w(TAG, "audio-only switch failed", e)
            }
        }

        /** Look-back command for the running parent unit (debug hook; the UI uses the binder). */
        fun lookbackCommand(context: Context, command: String) {
            try {
                context.startService(
                    Intent(context, ParentService::class.java).setAction(ACTION_LOOKBACK).putExtra(EXTRA_LOOKBACK, command),
                )
            } catch (e: IllegalStateException) {
                Log.w(TAG, "look-back command failed", e)
            }
        }

        /**
         * The brightness slider (UI or debug hook). Stored at once (also while not monitoring:
         * used at the next start); a running parent unit applies it.
         */
        fun setBrightness(context: Context, level: Int, source: String = "user") {
            val l = Brightness.clampSlider(level)
            val prefs = Prefs(context)
            if (!state.value.running && Brightness.cameraLevel(l) != Brightness.cameraLevel(prefs.brightness)) {
                // Changed while not monitoring: the newest change, sent after the next hello.
                prefs.brightnessUnsynced = true
            }
            prefs.brightness = l
            if (!state.value.running) {
                _state.update { it.copy(brightness = l) }
                return
            }
            try {
                context.startService(
                    Intent(context, ParentService::class.java).setAction(ACTION_BRIGHTNESS)
                        .putExtra(EXTRA_BRIGHTNESS, l).putExtra(EXTRA_SOURCE, source),
                )
            } catch (e: IllegalStateException) {
                Log.w(TAG, "brightness change failed", e)
            }
        }

        /** Asks the baby unit for another camera: an id from its status or "next". */
        fun selectCamera(context: Context, request: String, source: String = "user") {
            if (!state.value.running) return
            try {
                context.startService(
                    Intent(context, ParentService::class.java).setAction(ACTION_CAMERA)
                        .putExtra(EXTRA_CAMERA, request).putExtra(EXTRA_SOURCE, source),
                )
            } catch (e: IllegalStateException) {
                Log.w(TAG, "camera request failed", e)
            }
        }

        /**
         * Debug hook: motion settings of the running parent unit (null = unchanged). Applied to the
         * connected baby unit's settings, or as soon as its name is known.
         */
        fun motionDebug(context: Context, enabled: Boolean?, sensitivity: String?, area: String?) {
            try {
                val i = Intent(context, ParentService::class.java).setAction(ACTION_MOTION)
                if (enabled != null) i.putExtra(EXTRA_MOTION, enabled)
                sensitivity?.let { i.putExtra(EXTRA_MOTION_SENS, it) }
                area?.let { i.putExtra(EXTRA_MOTION_AREA, it) }
                context.startService(i)
            } catch (e: IllegalStateException) {
                Log.w(TAG, "motion hook failed", e)
            }
        }

        /** Mutes the alarm for the current outage (from the UI, app in foreground). */
        fun muteAlarm(context: Context) {
            try {
                context.startService(Intent(context, ParentService::class.java).setAction(ACTION_MUTE_ALARM))
            } catch (e: IllegalStateException) {
                Log.w(TAG, "mute alarm failed", e)
            }
        }

        /** The user stops monitoring: nothing is to be restored, also if the process is gone. */
        /** The pairing code the user typed (running service only). */
        fun submitPairCode(context: Context, code: String) {
            if (!state.value.running) return
            try {
                context.startService(Intent(context, ParentService::class.java).setAction(ACTION_PAIR_CODE).putExtra(EXTRA_CODE, code))
            } catch (e: IllegalStateException) {
                Log.w(TAG, "pairing code not delivered", e)
            }
        }

        /** Start monitoring (true) or put the baby unit on standby (false). */
        fun setMonitoring(context: Context, on: Boolean) {
            if (!state.value.running) return
            try {
                context.startService(Intent(context, ParentService::class.java).setAction(ACTION_MONITOR).putExtra(EXTRA_MONITOR_ON, on))
            } catch (e: IllegalStateException) {
                Log.w(TAG, "monitoring switch not delivered", e)
            }
        }

        fun stop(context: Context) {
            Prefs(context).parentActive = false
            ParentWatchdog.cancel(context)
            Notifications.cancel(context, Notifications.ID_STOPPED)
            context.stopService(Intent(context, ParentService::class.java))
        }
    }
}
