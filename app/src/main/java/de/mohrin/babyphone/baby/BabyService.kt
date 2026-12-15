package de.mohrin.babyphone.baby

import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import de.mohrin.babyphone.BuildConfig
import de.mohrin.babyphone.Notifications
import de.mohrin.babyphone.Prefs
import de.mohrin.babyphone.R
import de.mohrin.babyphone.StatsLog
import de.mohrin.babyphone.diag.DiagLog
import de.mohrin.babyphone.net.KeepAwakeLocks
import de.mohrin.babyphone.net.NetUtils
import de.mohrin.babyphone.net.NsdAdvertiser
import de.mohrin.babyphone.pairing.BabyHandshake
import de.mohrin.babyphone.pairing.BabyPairing
import de.mohrin.babyphone.protocol.BabyStatus
import de.mohrin.babyphone.protocol.CameraLight
import de.mohrin.babyphone.protocol.DeviceHealth
import de.mohrin.babyphone.protocol.Message
import de.mohrin.babyphone.protocol.Protocol
import de.mohrin.babyphone.protocol.BabyCameras
import de.mohrin.babyphone.rtc.CameraChoice
import de.mohrin.babyphone.rtc.GravityTracker
import de.mohrin.babyphone.rtc.ProxyVideoSink
import org.webrtc.EglBase
import org.webrtc.VideoSink
import de.mohrin.babyphone.rtc.LandscapeRotation
import de.mohrin.babyphone.rtc.RtcExecutor
import de.mohrin.babyphone.rtc.StatsSummary
import de.mohrin.babyphone.rtc.WebRtcInit
import de.mohrin.babyphone.rtc.fmt1
import de.mohrin.babyphone.rtc.fmt2
import de.mohrin.babyphone.signaling.SignalingConnection
import de.mohrin.babyphone.signaling.SignalingServer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import java.io.IOException
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

data class BabyState(
    val running: Boolean = false,
    val port: Int = Protocol.DEFAULT_PORT,
    val listening: Boolean = false,
    val addresses: List<String> = emptyList(),
    val nsdName: String? = null,
    /** NSD registration problem (retried automatically); parents can still connect by IP. */
    val nsdError: String? = null,
    /** Parents that completed the hello handshake. */
    val parentsConnected: Int = 0,
    /** Parents whose media path (ICE) is connected. */
    val parentsStreaming: Int = 0,
    /** Parents that receive video (not in audio-only mode). */
    val parentsVideo: Int = 0,
    /** Parents that currently receive the emergency audio over TCP. */
    val parentsFallback: Int = 0,
    val parentNames: List<String> = emptyList(),
    val synthetic: Boolean = false,
    val camera: String = "-",
    val cameraHealth: DeviceHealth = DeviceHealth.OFF,
    val audioSource: String = "-",
    /** The microphone failed and has not recorded successfully since. */
    val audioFailed: Boolean = false,
    val micError: String? = null,
    val framesCaptured: Long = 0,
    val battery: BatteryInfo = BatteryInfo(),
    /** "Nobody is listening" hint (no parent for the set time, also if none ever connected). */
    val nobodyAlert: Boolean = false,
    /** ms without any parent (since the last one left, or since start), -1 while connected. */
    val nobodyForMs: Long = -1,
    val beepEnabled: Boolean = true,
    val nobodyMinutes: Int = 2,
    /** Debug test hook: hints without sound. */
    val silentHints: Boolean = false,
    /** Brightness in effect on the camera (shared level set by the parents), null before media exists. */
    val light: CameraLight? = null,
    /** Name of the parent unit that changed the brightness last, null if none yet. */
    val lightSetBy: String? = null,
    /** The cameras and the one in use (0.2.4), null before media exists / no camera. */
    val cameras: BabyCameras? = null,
    /** Who chose the camera last ("baby unit" or a parent's name), null if nobody since the start. */
    val cameraSetBy: String? = null,
    /** The setup preview is shown on the baby screen right now (the camera runs for it). */
    val previewOn: Boolean = false,
    /** Size of the picture as sent (landscape), 0 before the first frame. */
    val pictureWidth: Int = 0,
    val pictureHeight: Int = 0,
    /** Monitoring (true) or standby (false, switched by a parent unit or on this phone). */
    val monitoring: Boolean = true,
    /** Who switched monitoring/standby last: a parent unit's name, [BabyService.BY_BABY], or null (start). */
    val monitoringBy: String? = null,
    val error: String? = null,
)

/**
 * Baby unit foreground service (type camera|microphone). Owns camera, microphone, the
 * signaling server, NSD registration and one PeerConnection per parent. Keeps running with
 * the screen off and after the activity is closed, until Stop is pressed.
 *
 * Threads: main (lifecycle only), [rtc] (all WebRTC + session state), [io] (NSD, IP refresh,
 * battery, microphone probe), plus the server accept thread and per-connection threads.
 *
 * Failure handling:
 * - WebRTC/media setup failure: retried with backoff; after [MAX_MEDIA_FAILURES] attempts the
 *   service stops itself and the error stays visible in [state].
 * - Microphone failure (any record error, e.g. a phone call takes the mic): the connections
 *   stay up, the status tells the parents `mic=failed` (they alarm), and the microphone is
 *   probed with backoff ([MicHealth]). Only when a probe succeeds is the media stack rebuilt and
 *   every parent gets a new PeerConnection on its existing connection. A fatal error with
 *   VOICE_RECOGNITION switches to MIC at once.
 * - Camera: only on while at least one parent wants video ([VideoCaptureController.setWanted]).
 */
class BabyService : Service() {
    private lateinit var rtc: RtcExecutor
    private lateinit var io: ScheduledExecutorService
    private lateinit var locks: KeepAwakeLocks
    private lateinit var nsd: NsdAdvertiser
    private lateinit var prefs: Prefs
    private val mainHandler = Handler(Looper.getMainLooper())
    private var server: SignalingServer? = null
    private var started = false
    /** Set once onDestroy began: this instance must no longer write the shared [state]. */
    @Volatile private var destroyed = false
    /** Error that made the service stop itself; stays visible after onDestroy. */
    @Volatile private var fatalError: String? = null
    private val tap = FallbackAudioTap()
    @Volatile private var battery = BatteryInfo()
    @Volatile private var silentHints = false
    /** Main thread: battery broadcasts -> immediate status (rate-limited). */
    private val batteryGate = BatteryChangeGate()
    private var batteryReceiver: BroadcastReceiver? = null

    // --- rtc thread only ---
    private var media: BabyMedia? = null
    /** Incremented per BabyMedia instance; callbacks of older instances are ignored. */
    private var mediaGeneration = 0
    private var mediaFailures = 0
    private var mediaRetry: ScheduledFuture<*>? = null
    private val sessions = ArrayList<ParentSession>()
    private var nextSessionId = 1
    private var useMicSource = false
    private var synthetic = false
    private val mic = MicHealth()
    private var probing = false
    private var mediaRebuilds = 0
    private val nobody = NobodyListeningWatch()
    private var tickCount = 0L
    /** Debug: simulate a microphone failure after this many seconds (0 = off) for [SIM_FAIL_MS]. */
    private var simulateMicFailAfterS = 0
    private var simulatedMicFailUntil = 0L
    /** elapsedRealtime when WebRTC's recording (re)started, -1 while it does not record. */
    private var recordingSince = -1L
    private var micProblem = MicWatch.Problem.NONE
    private var micSilencedBySystem = false
    /** Shared camera brightness level (last parent change wins); kept across media rebuilds. */
    private var lightLevel = 0
    private var lightSetBy: String? = null
    private var lightChanges = 0
    /** Camera requests received from parents since this baby unit started (`status.light.seq`). */
    private var lightRequests = 0
    /** Debug: synthetic picture as a dark room (luma x 0.15). */
    private var syntheticDarkRoom = false
    /** Debug (synthetic): offer a camera that never starts. */
    private var syntheticBrokenCamera = false
    /** The chosen camera (persisted), kept across media rebuilds; null = default. */
    private var cameraChoice: String? = null
    /** The last camera that delivered a picture (persisted): fall-back if [cameraChoice] fails at a start. */
    private var goodCamera: String? = null
    /** Camera requests received (UI, parents, debug) since the start (stats). */
    private var cameraRequests = 0
    private var lastPreviewOn = false
    /** Monitoring or standby, shared by all parents (last change wins). */
    private var monitoring = true
    private var monitoringBy: String? = null
    private var monitorChanges = 0

    // --- io thread only ---
    private var lastAddresses: Set<String>? = null

    /** The handshake of each session, for its parent's device id. rtc thread. */
    private val sessionPeers = HashMap<ParentSession, BabyHandshake>()

    /** A paired parent unit was removed on this phone: end its open connections at once. */
    private val pairingRemoved: () -> Unit = {
        if (!destroyed) rtc.post {
            val pairing = BabyPairing.get(this)
            sessionPeers.filter { (_, hs) -> hs.done && !pairing.isPaired(hs.peerId) }.keys.toList().forEach {
                DiagLog.log("PAIR", "[p${it.id}] parent \"${it.parentName}\" was removed: disconnecting")
                it.end(Protocol.BYE_NOT_PAIRED, sendBye = true)
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        BabyPairing.get(this).addRemovalListener(pairingRemoved)
        rtc = RtcExecutor("baby-rtc")
        io = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "baby-io") }
        locks = KeepAwakeLocks(this, "baby")
        nsd = NsdAdvertiser(this, io)
        prefs = Prefs(this)
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            // Plain startService (adb / tests; the notification's Stop now opens the app with a
            // confirmation instead, see Notifications.build(confirmStopInApp)). If
            // this instance was created just for it, answer with startForeground() anyway: the
            // intent may have come from startForegroundService() and would otherwise crash.
            ACTION_STOP -> {
                Log.i(TAG, "stop requested")
                // An explicit stop request: the user ends the baby unit on purpose.
                if (started) userStopRequested = true
                if (!started) goForeground(reportErrors = false)
                stopSelf()
            }
            // Settings changed on the screen (plain startService while the app is in front).
            ACTION_SETTINGS -> if (started) rtc.post { applySettings() } else {
                goForeground(reportErrors = false)
                stopSelf()
            }
            // Monitoring / standby switched on the baby screen (plain startService).
            ACTION_MONITOR -> if (started) {
                val on = intent.getBooleanExtra(EXTRA_MONITOR_ON, true)
                rtc.post { setMonitoring(on, BY_BABY) }
            } else {
                goForeground(reportErrors = false)
                stopSelf()
            }
            // Camera choice from the baby screen or the debug hook (plain startService).
            ACTION_CAMERA -> if (started) {
                val req = intent.getStringExtra(EXTRA_CAMERA).orEmpty()
                val by = intent.getStringExtra(EXTRA_CAMERA_BY) ?: BY_BABY
                rtc.post { selectCamera(req, by) }
            } else {
                goForeground(reportErrors = false)
                stopSelf()
            }
            // Any other intent came from startForegroundService() (or a sticky restart with a
            // null intent): always answer with startForeground() (inside start() / goForeground()).
            else -> if (!started) {
                val debug = BuildConfig.DEBUG && intent != null
                if (intent == null) DiagLog.log("APP", "baby unit restarted by the system after the process was killed")
                silentHints = debug && intent?.getBooleanExtra(EXTRA_SILENT_ALARM, false) == true
                simulateMicFailAfterS = if (debug) intent?.getIntExtra(EXTRA_SIMULATE_MIC_FAIL, 0) ?: 0 else 0
                // Debug hook: a fixed gravity vector instead of the sensor (picture orientation tests).
                GravityTracker.override = if (debug) LandscapeRotation.parseGravity(intent?.getStringExtra(EXTRA_GRAVITY)) else null
                syntheticDarkRoom = debug && intent?.getBooleanExtra(EXTRA_DARK_ROOM, false) == true
                syntheticBrokenCamera = debug && intent?.getBooleanExtra(EXTRA_BROKEN_CAMERA, false) == true
                startOnStandby = intent?.getBooleanExtra(EXTRA_STANDBY, false) == true
                start(debug && intent?.getBooleanExtra(EXTRA_SYNTHETIC, false) == true)
            } else {
                goForeground()
            }
        }
        // Restart decision (documented in README): from Android 11 (API 30) a service that the
        // system restarts in the background may NOT use camera or microphone ("while-in-use"
        // rule); a sticky restart would then stream silence that looks like a working unit. So
        // only below API 30 ask for a restart (the parents keep alarming until it is back).
        return if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) START_STICKY else START_NOT_STICKY
    }

    /** Returns false (and logs) if the system refused the foreground start. */
    private fun goForeground(reportErrors: Boolean = true): Boolean {
        val notification = Notifications.build(
            this, BabyService::class.java, ACTION_STOP,
            getString(R.string.notif_baby_title), getString(R.string.notif_baby_text),
            confirmStopInApp = true,
        )
        return try {
            val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            } else 0
            ServiceCompat.startForeground(this, Notifications.ID_BABY, notification, type)
            true
        } catch (e: Exception) {
            // SecurityException (permission missing) or ForegroundServiceStartNotAllowedException.
            Log.e(TAG, "startForeground failed", e)
            if (!reportErrors) return false
            val msg = "Could not start: ${e.message ?: e.javaClass.simpleName}"
            DiagLog.log("APP", "baby unit could not start: ${e.javaClass.simpleName} ${e.message}")
            if (!started) fatalError = msg // start() stops the service; keep the reason visible
            updateState { it.copy(error = msg) }
            false
        }
    }

    /** Start in standby (the parent units switch monitoring on). */
    private var startOnStandby = false

    private fun start(synthetic: Boolean) {
        if (!goForeground()) {
            stopSelf()
            return
        }
        started = true
        instance = this
        // A stop request that reached a previous instance (or none) must not mark this one.
        userStopRequested = false
        if (!locks.acquire(cpu = true, wifi = true, multicast = true)) {
            Log.w(TAG, "not all keep-awake locks could be acquired; continuing degraded")
        }
        val standby = startOnStandby
        updateState {
            BabyState(
                running = true, synthetic = synthetic, silentHints = silentHints,
                beepEnabled = prefs.nobodyBeep, nobodyMinutes = prefs.nobodyMinutes,
                monitoring = !standby,
            )
        }
        Log.i(TAG, "baby unit starting (synthetic=$synthetic) ${locks.describe()}")
        DiagLog.log("APP", "baby unit started (synthetic=$synthetic, darkRoom=$syntheticDarkRoom, silentHints=$silentHints, ${locks.describe()})")

        // A previous instance may still be releasing camera/microphone on its own rtc thread.
        val previousRelease = pendingRelease
        rtc.post {
            if (previousRelease != null && !previousRelease.await(RELEASE_WAIT_MS, TimeUnit.MILLISECONDS)) {
                Log.w(TAG, "previous instance still releasing media after $RELEASE_WAIT_MS ms, continuing")
            }
            this.synthetic = synthetic
            monitoring = !standby
            if (standby) DiagLog.log("APP", "baby unit started on standby")
            cameraChoice = prefs.babyCamera(synthetic).ifEmpty { null }
            goodCamera = prefs.babyGoodCamera(synthetic).ifEmpty { null }
            applySettings()
            initMedia()
        }
        server = SignalingServer(
            Protocol.DEFAULT_PORT,
            onListening = { port ->
                updateState { it.copy(listening = true, port = port) }
                DiagLog.log("CONN", "listening on TCP port $port")
                runOnIo { nsd.register("Babyphone ${Build.MODEL}", port) }
            },
            onAccepted = { socket ->
                // If the rtc thread is gone (stopping), nobody else will ever close this socket.
                if (!rtc.post { accept(socket) }) closeQuietly(socket)
            },
        ).also { it.start() }
        rtc.scheduleRepeating(1_000) { tick() }
        io.scheduleWithFixedDelay({
            try {
                refreshNetwork()
                battery = BatteryReader.read(this)
            } catch (e: RuntimeException) {
                Log.w(TAG, "network refresh failed", e) // must not cancel the periodic task
            }
        }, 0, 5, TimeUnit.SECONDS)
        registerBatteryReceiver()
    }

    /**
     * Battery changes reach the parents promptly (PROTOCOL.md: status "on change"): every
     * ACTION_BATTERY_CHANGED updates [battery]; a relevant change sends a status at once
     * (at most once per second, [BatteryChangeGate]). The 5 s poll above stays as a fallback.
     */
    private fun registerBatteryReceiver() {
        val r = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (destroyed) return
                val info = BatteryReader.fromExtras(
                    level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1),
                    scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1),
                    status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1),
                    plugged = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0),
                    tempTenths = intent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE),
                )
                battery = info
                if (batteryGate.onBattery(SystemClock.elapsedRealtime(), info)) {
                    batteryStatusSends++
                    DiagLog.log("STATUS", "battery changed: ${info.percent}% charging=${info.charging} temp=${info.temperatureC ?: "-"}C")
                    rtc.post { sessions.forEach { sendStatus(it) } }
                }
            }
        }
        try {
            // A protected system broadcast: delivered to a not-exported receiver as well.
            ContextCompat.registerReceiver(this, r, IntentFilter(Intent.ACTION_BATTERY_CHANGED), ContextCompat.RECEIVER_NOT_EXPORTED)
            batteryReceiver = r
        } catch (e: RuntimeException) {
            Log.w(TAG, "battery receiver not registered; polling only", e)
        }
    }

    /** Battery broadcasts that triggered an immediate status (stats line). */
    @Volatile private var batteryStatusSends = 0

    private fun applySettings() {
        nobody.thresholdMs = prefs.nobodyMinutes.coerceIn(1, 60) * 60_000L
        updateState { it.copy(beepEnabled = prefs.nobodyBeep, nobodyMinutes = prefs.nobodyMinutes) }
    }

    // --- io thread ---

    private fun refreshNetwork() {
        val addrs = NetUtils.localIpv4Addresses()
        val set = addrs.toSet()
        val previous = lastAddresses
        if (previous != null && previous != set) {
            DiagLog.log("NET", "addresses changed: ${addrs.joinToString().ifEmpty { "none" }}")
            // Network changed (Wi-Fi came up, new address): advertise again on the new network.
            if (set.isNotEmpty()) nsd.reRegister()
        }
        lastAddresses = set
        updateState { it.copy(addresses = addrs, nsdName = nsd.registeredName, nsdError = nsd.lastError) }
    }

    private fun runOnIo(block: () -> Unit) {
        try {
            io.execute(block)
        } catch (_: RejectedExecutionException) {
            // stopping
        }
    }

    // --- rtc thread ---

    /** Creates the media stack; on failure retries with backoff, finally stops the service. */
    private fun initMedia() {
        mediaRetry = null
        if (media != null || destroyed) return
        try {
            WebRtcInit.ensure(applicationContext)
            createMedia()
            mediaFailures = 0
            updateState { s -> s.copy(error = s.error?.takeUnless { it.startsWith(MEDIA_ERROR_PREFIX) }) }
            val m = media ?: return
            // EVERY session gets the new stack, also those whose hello is still on its way: they
            // were suspended by releaseMedia() too and would otherwise never get an offer.
            // (replaceMedia only restarts the PeerConnection once the hello is there.)
            sessions.forEach { it.replaceMedia(m, "media stack rebuilt") }
            updateCamera()
        } catch (t: Throwable) {
            // UnsatisfiedLinkError (no native lib), EglBase/ADM/factory/camera enumerator failures.
            mediaFailures++
            val msg = "$MEDIA_ERROR_PREFIX ${t.message ?: t.javaClass.simpleName}"
            Log.e(TAG, "media setup failed (attempt $mediaFailures of $MAX_MEDIA_FAILURES)", t)
            DiagLog.log("MEDIA", "media setup failed (attempt $mediaFailures): ${t.javaClass.simpleName} ${t.message}")
            updateState { it.copy(error = msg) }
            if (mediaFailures >= MAX_MEDIA_FAILURES) {
                // Do not pretend to be a working baby unit: stop, keep the error visible.
                fatalError = msg
                mainHandler.post { stopSelf() }
            } else {
                mediaRetry = rtc.schedule(MEDIA_RETRY_MS * mediaFailures) { initMedia() }
            }
        }
    }

    private fun createMedia() {
        val gen = ++mediaGeneration
        val m = BabyMedia.create(
            applicationContext, rtc, useMicSource, synthetic,
            onAudioRecordError = { msg, fatal ->
                Log.e(TAG, "audio record error: $msg (fatal=$fatal)")
                rtc.post { onAudioError(gen, msg, fatal) }
            },
            onAudioRecordStarted = { rtc.post { onAudioRecordStarted(gen) } },
            onAudioRecordStopped = { rtc.post { if (gen == mediaGeneration) recordingSince = -1L } },
            samplesTap = tap,
            syntheticDarkRoom = if (syntheticDarkRoom) DARK_ROOM_FACTOR else 1.0,
            cameraId = cameraChoice,
            goodCameraId = goodCamera,
            syntheticBrokenCamera = synthetic && syntheticBrokenCamera,
        )
        m.capture.setLightLevel(lightLevel)
        // Our Camera2 capturer applies a new level a moment later: the parents get the status
        // with the settings really in effect at once (not only with the next periodic one).
        m.capture.onLightApplied = {
            if (media === m) {
                updateState { it.copy(light = lightStatusOf(m)) }
                sendStatusNow()
            }
        }
        // Camera switched / failed / fell back: remember the camera really in use and tell everyone.
        m.capture.onCameraChanged = { if (media === m) onCameraChanged(m) }
        // Setup preview: the baby screen's renderer gets exactly the frames that are sent
        // (after the landscape rotation). Cheap: a sink on the existing track, no second camera.
        m.videoTrack.addSink(previewSink)
        _previewEgl.value = m.eglBase.eglBaseContext
        media = m
        updateState {
            it.copy(camera = m.capture.cameraName, audioSource = m.audioSourceName, cameras = m.capture.cameraStatus())
        }
    }

    /** The controller's camera changed (switch done, failed, fell back). rtc thread. */
    private fun onCameraChanged(m: BabyMedia) {
        // Two values: the choice (used at the next start, also before it has delivered a picture)
        // and the last camera that really delivered one. A new controller (restart, media rebuild)
        // falls back to the latter if the choice fails before its first frame.
        val id = m.capture.cameraId
        if (id != null && id != cameraChoice) {
            cameraChoice = id
            prefs.setBabyCamera(synthetic, id)
        }
        val good = m.capture.confirmedCameraId
        if (good != null && good != goodCamera) {
            goodCamera = good
            prefs.setBabyGoodCamera(synthetic, good)
        }
        // After a fall-back nobody chose the camera now in use: no "chosen on ..." any more.
        val fellBack = m.capture.failedCameraId != null
        updateState {
            it.copy(
                camera = m.capture.cameraName, cameras = m.capture.cameraStatus(), light = lightStatusOf(m),
                cameraSetBy = if (fellBack) null else it.cameraSetBy,
            )
        }
        sendStatusNow()
    }

    /**
     * Camera request ("next" or an id) from the baby screen, a parent or the debug hook; the last
     * change wins. rtc thread.
     */
    private fun selectCamera(request: String, by: String) {
        val m = media
        if (m == null) {
            DiagLog.log("CAMERA", "camera request \"$request\" from \"$by\" ignored: media not ready")
            return
        }
        val target = CameraChoice.parseRequest(request, m.capture.cameraId, m.capture.cameras)
        if (target == null) {
            DiagLog.log("CAMERA", "camera request \"$request\" from \"$by\" ignored: unknown camera")
            sendStatusNow()
            return
        }
        cameraRequests++
        updateState { it.copy(cameraSetBy = by) }
        m.capture.selectCamera(target.id, "chosen by \"$by\"")
    }

    private fun releaseMedia() {
        mediaRetry?.cancel(false)
        mediaRetry = null
        val m = media ?: return
        media = null
        recordingSince = -1L
        try {
            m.videoTrack.removeSink(previewSink)
        } catch (t: Throwable) {
            Log.w(TAG, "preview sink removal failed", t)
        }
        previewSink.reset()
        _previewEgl.value = null
        // PeerConnections of the old factory must be gone before the factory is disposed.
        sessions.forEach { it.suspendMedia() }
        try {
            m.release()
        } catch (t: Throwable) {
            Log.e(TAG, "media release failed", t)
        }
    }

    private fun onAudioRecordStarted(gen: Int) {
        if (gen != mediaGeneration) return
        recordingSince = SystemClock.elapsedRealtime()
        if (simulatedMicFailUntil > SystemClock.elapsedRealtime()) return
        if (mic.onRecording()) {
            Log.i(TAG, "microphone recording again")
            DiagLog.log("MIC", "microphone records again")
            updateState { it.copy(audioFailed = false, micError = null) }
            sendStatusNow()
        }
    }

    /**
     * Any microphone error. WebRTC does not resume recording by itself after an error (its
     * record thread ends). The connections stay up (so the parents learn `mic=failed` and alarm,
     * and nothing loops), and the mic is probed until it works again (see [probeMic]).
     */
    private fun onAudioError(gen: Int, msg: String, fatal: Boolean) {
        if (gen != mediaGeneration || media == null) return
        val now = SystemClock.elapsedRealtime()
        if (mic.onError(now, msg)) {
            DiagLog.log("MIC", "microphone failed: $msg (fatal=$fatal); parents are told, retrying")
        }
        updateState { it.copy(audioFailed = true, micError = msg) }
        sendStatusNow()
        if (fatal && !useMicSource && !synthetic) {
            // VOICE_RECOGNITION is not usable on this device: switch to MIC right away.
            Log.w(TAG, "falling back to MediaRecorder.AudioSource.MIC")
            DiagLog.log("MIC", "switching the audio source to MIC")
            useMicSource = true
            rebuildMedia("audio source changed to MIC")
        }
    }

    /** Probes the microphone on the io thread; a success rebuilds the media stack. */
    private fun probeMic() {
        if (probing || destroyed) return
        probing = true
        val source = MicProbe.sourceFor(useMicSource)
        val simulated = simulatedMicFailUntil > SystemClock.elapsedRealtime()
        val syntheticNow = synthetic
        runOnIo {
            val ok = if (syntheticNow) !simulated else MicProbe.probe(source)
            rtc.post {
                probing = false
                if (destroyed) return@post
                mic.onProbe(SystemClock.elapsedRealtime(), ok)
                Log.i(TAG, "microphone probe: ${if (ok) "ok" else "still failing"}")
                if (ok && mic.failed) {
                    // The probe recorded real samples: report the mic as OK again (if WebRTC's
                    // new recording fails, its error callback marks it failed again at once).
                    DiagLog.log("MIC", "microphone available again, rebuilding the media stack")
                    mic.onRecording()
                    updateState { it.copy(audioFailed = false, micError = null) }
                    rebuildMedia("microphone available again")
                    sendStatusNow()
                }
            }
        }
    }

    private fun rebuildMedia(reason: String) {
        mediaRebuilds++
        Log.w(TAG, "rebuilding media stack: $reason")
        releaseMedia()
        initMedia()
    }

    /** Debug hook: mute the microphone and report it failed, as a phone call would. */
    private fun maybeSimulateMicFailure(now: Long) {
        if (simulateMicFailAfterS <= 0 || sessions.none { it.isMediaConnected }) return
        if (tickCount < simulateMicFailAfterS) return
        simulateMicFailAfterS = 0 // once
        simulatedMicFailUntil = now + SIM_FAIL_MS
        DiagLog.log("MIC", "debug: simulating a microphone failure for ${SIM_FAIL_MS / 1000} s")
        media?.adm?.setMicrophoneMute(true)
        onAudioError(mediaGeneration, "simulated failure (debug)", fatal = false)
    }

    private fun accept(socket: Socket) {
        val m = media
        if (m == null || destroyed || sessions.size >= MAX_PARENTS) {
            val reason = if (m == null || destroyed) Protocol.BYE_NOT_READY else Protocol.BYE_TOO_MANY_PARENTS
            DiagLog.log("CONN", "rejected ${socket.inetAddress?.hostAddress}: $reason")
            SignalingConnection(socket, "reject", object : SignalingConnection.Listener {
                override fun onMessage(connection: SignalingConnection, message: Message) {}
                override fun onClosed(connection: SignalingConnection, reason: String) {}
            }).close(reason, sendBye = true)
            return
        }
        val id = nextSessionId++
        lateinit var session: ParentSession
        val handshake = BabyHandshake(
            BabyPairing.ownId(this), Build.MODEL, Protocol.CAPS, BabyPairing.get(this),
            log = { DiagLog.log("PAIR", "[p$id] $it") },
        )
        val conn = SignalingConnection(socket, "p$id", object : SignalingConnection.Listener {
            override fun onMessage(connection: SignalingConnection, message: Message) {
                rtc.post { session.onMessage(message) }
            }

            override fun onClosed(connection: SignalingConnection, reason: String) {
                rtc.post { session.end(reason) }
            }
        }, handshake)
        session = ParentSession(id, rtc, m, Build.MODEL, conn, tap, object : ParentSession.Listener {
            override fun onEnded(session: ParentSession) {
                sessionPeers.remove(session)
                sessions.remove(session)
                publishSessions()
                updateCamera()
            }

            override fun onSessionChanged(session: ParentSession) {
                publishSessions()
                updateCamera()
                sendStatus(session, force = true)
            }

            override fun onCameraSelect(session: ParentSession, id: String) {
                selectCamera(id, session.parentName)
            }

            override fun onCameraRequest(session: ParentSession, level: Int) {
                lightRequests++
                setLightLevel(level, session.parentName)
                // Every parent sees the shared value at once (also the one that asked: confirmation).
                sendStatusNow()
            }

            override fun onMonitorRequest(session: ParentSession, on: Boolean) {
                setMonitoring(on, session.parentName)
            }
        }, monitoring)
        sessions += session
        sessionPeers[session] = handshake
        conn.start()
        session.start()
        publishSessions()
    }

    /**
     * Monitoring or standby for every parent (last change wins), from a parent unit or this
     * phone's screen. Standby drops every PeerConnection (no microphone, no camera) but keeps the
     * connections, so a parent unit can switch monitoring on again. rtc thread.
     */
    private fun setMonitoring(on: Boolean, by: String) {
        if (on == monitoring) {
            sendStatusNow() // confirmation for the one that asked
            return
        }
        monitoring = on
        monitoringBy = by
        monitorChanges++
        DiagLog.log("APP", "${if (on) "monitoring switched ON" else "switched to STANDBY"} by \"$by\"")
        sessions.forEach { it.setMonitoring(on) }
        updateCamera()
        publishSessions()
        updateState { it.copy(monitoring = on, monitoringBy = by) }
        sendStatusNow()
    }

    /** A parent changed the shared brightness (last change wins). rtc thread. */
    private fun setLightLevel(level: Int, by: String) {
        val l = level.coerceIn(0, Protocol.MAX_CAMERA_BRIGHTNESS)
        if (l == lightLevel) return
        val old = lightLevel
        lightLevel = l
        lightSetBy = by
        lightChanges++
        media?.capture?.setLightLevel(l)
        val light = lightStatusOf(media)
        DiagLog.log(
            "CAMERA",
            "brightness $old -> $l set by \"$by\": ev=${light?.ev ?: 0.0} fps=${light?.minFps ?: -1}-${light?.maxFps ?: -1}" +
                " lowLight=${light?.lowLight ?: false} night=${light?.night ?: false} control=${light?.control ?: false}",
        )
        updateState { it.copy(light = light, lightSetBy = by) }
    }

    /**
     * Camera only while at least one connected parent wants video, or while the setup preview is
     * visible on the baby screen (also with no parent at all). Turning the preview on or off while
     * the camera runs for a parent changes nothing (no restart). On standby the camera is always
     * off, also for the preview (the screen promises "camera and microphone are off").
     */
    private fun updateCamera() {
        val preview = previewSink.target != null
        if (preview != lastPreviewOn) {
            lastPreviewOn = preview
            DiagLog.log("CAMERA", "setup preview ${if (preview) "shown" else "hidden"} on the baby screen")
            updateState { it.copy(previewOn = preview) }
        }
        val m = media ?: return
        val parentVideo = monitoring && sessions.any { it.helloReceived && it.videoWanted }
        val why = when {
            !monitoring -> "standby"
            parentVideo -> "a parent wants video"
            preview -> "setup preview on the baby screen"
            else -> "no parent wants video, no preview"
        }
        m.capture.setWanted(monitoring && (parentVideo || preview), why)
    }

    /** The preview renderer came or went (any thread). */
    private fun previewChanged() {
        if (!destroyed) rtc.post { updateCamera() }
    }

    private fun publishSessions() {
        val hello = sessions.filter { it.helloReceived }
        updateState {
            it.copy(
                parentsConnected = hello.size,
                parentsStreaming = hello.count { s -> s.isMediaConnected },
                parentsVideo = hello.count { s -> s.videoWanted },
                parentsFallback = hello.count { s -> s.fallbackRequested },
                parentNames = hello.map { s -> s.parentName },
            )
        }
    }

    private fun currentStatus(session: ParentSession): BabyStatus {
        val b = battery
        val m = media
        return BabyStatus(
            batteryPercent = b.percent,
            charging = b.charging,
            temperatureC = b.temperatureC,
            mic = if (mic.failed) DeviceHealth.FAILED else if (m == null) DeviceHealth.UNKNOWN else DeviceHealth.OK,
            camera = m?.capture?.health() ?: DeviceHealth.UNKNOWN,
            parents = sessions.count { it.helloReceived },
            video = session.videoWanted,
            light = lightStatusOf(m),
            cameras = m?.capture?.cameraStatus(),
            monitoring = monitoring,
            monitoringBy = monitoringBy?.takeIf { it != BY_BABY },
        )
    }

    /** `status.light` of [m] with the request counter (rtc thread). */
    private fun lightStatusOf(m: BabyMedia?) = m?.capture?.lightStatus()?.copy(seq = lightRequests)

    private fun sendStatus(session: ParentSession, force: Boolean = false) {
        if (!session.helloReceived || Protocol.CAP_STATUS !in session.parentCaps) return
        val now = SystemClock.elapsedRealtime()
        val st = currentStatus(session)
        if (force || StatusSendPolicy.shouldSend(session.lastStatusSent, session.lastStatusSentAt, st, now)) {
            session.connection.send(Message.Status(st))
            session.lastStatusSent = st
            session.lastStatusSentAt = now
        }
    }

    private fun sendStatusNow() = sessions.forEach { sendStatus(it, force = true) }

    private fun tick() {
        val now = SystemClock.elapsedRealtime()
        tickCount++
        val m = media
        m?.capture?.watchdog()
        maybeSimulateMicFailure(now)
        if (simulatedMicFailUntil in 1..now) {
            simulatedMicFailUntil = 0
            DiagLog.log("MIC", "debug: simulated microphone failure ends")
        }
        watchMicrophone(now)
        if (mic.probeDue(now)) probeMic()
        tap.ensureOwnRecorder(MicProbe.sourceFor(useMicSource), synthetic, micOk = !mic.failed && m != null)
        sessions.forEach { it.requestStats() }
        publishSessions()
        sessions.forEach { sendStatus(it) }

        val parents = sessions.count { it.helloReceived }
        // On standby nobody is meant to listen: no "nobody is listening" hint.
        val hint = nobody.update(now, if (monitoring) parents else maxOf(parents, 1), beepEnabled = prefs.nobodyBeep)
        val st = _state.value
        if (hint.alert && !st.nobodyAlert) DiagLog.log("HINT", "nobody is listening for ${hint.nobodyForMs / 1000} s")
        if (hint.beep && !silentHints) HintBeeper.play()

        val stats = sessions.mapNotNull { it.lastStats }
        // Per-session rates come from consecutive report timestamps of the same PeerConnection.
        val rates = stats.map { it.bitrateKbps }.filter { it >= 0 }
        val rate = if (rates.isEmpty()) -1 else rates.sum()
        val streaming = sessions.count { it.isMediaConnected }
        val stateName = when {
            m == null && mediaFailures > 0 -> "MEDIA_FAILED"
            m == null -> "STARTING"
            !monitoring -> "STANDBY"
            streaming > 0 -> "STREAMING"
            else -> "LISTENING"
        }
        val camHealth = m?.capture?.health() ?: DeviceHealth.UNKNOWN
        val b = battery
        val maxPingAge = sessions.maxOfOrNull { it.connection.pingAgeMs() } ?: -1
        StatsLog.line(
            "role=baby state=$stateName parents=$parents streaming=$streaming" +
                " framesCaptured=${m?.capture?.frameCount ?: 0} captureAgeMs=${m?.capture?.frameAgeMs() ?: -1}" +
                " framesEncoded=${stats.sumOrMinus { it.framesEncoded }} framesSent=${stats.sumOrMinus { it.framesSent }}" +
                " audioPacketsSent=${stats.sumOrMinus { it.audioPacketsSent }}" +
                " audioLevel=${fmt2(stats.maxOfOrNull { it.audioLevelOut } ?: -1.0)}" +
                " bitrateKbps=$rate videoCodec=${stats.firstOrNull()?.videoCodec ?: "-"}" +
                " audioCodec=${stats.firstOrNull()?.audioCodec ?: "-"}" +
                " maxPingAgeMs=$maxPingAge source=${m?.capture?.cameraName ?: "-"} audioSource=${m?.audioSourceName ?: "-"}" +
                " audioFailed=${mic.failed} mic=${if (mic.failed) "FAILED" else "OK"} mediaRebuilds=$mediaRebuilds" +
                " camera=${camHealth.name} cameraRestarts=${m?.capture?.restarts ?: 0}" +
                " videoParents=${sessions.count { it.helloReceived && it.videoWanted }}" +
                " fallbackParents=${tap.activeTargets} fallbackFramesSent=${tap.framesSent.get()}" +
                " pcRestarts=${sessions.sumOf { it.pcRestarts }}" +
                " battery=${b.percent} charging=${b.charging} tempC=${fmt1(b.temperatureC ?: -1.0)}" +
                " nobodyForMs=${hint.nobodyForMs} nobodyAlert=${hint.alert} beep=${prefs.nobodyBeep && !silentHints}" +
                " nsd=${if (nsd.registeredName != null) "registered" else "none"}" +
                " recording=${recordingSince >= 0} samplesAgeMs=${ageOf(tap.lastSamplesAt, now)}" +
                " nonZeroAgeMs=${ageOf(tap.lastNonZeroAt, now)} micWatch=$micProblem micSilenced=$micSilencedBySystem" +
                " ownRecorder=${tap.ownRecorderActive} ownFallbackFrames=${tap.ownFramesSent.get()}" +
                " ${m?.capture?.orientationStats() ?: de.mohrin.babyphone.rtc.VideoCaptureController.ORIENTATION_STATS_NONE}" +
                " encodedSize=${stats.firstOrNull { it.encodedWidth > 0 }?.let { "${it.encodedWidth}x${it.encodedHeight}" } ?: "-"}" +
                " micProbeMaxMs=${MicHealth.MAX_RETRY_DELAY_MS} batteryStatusSends=$batteryStatusSends" +
                " ${m?.capture?.lightStats() ?: de.mohrin.babyphone.rtc.VideoCaptureController.LIGHT_STATS_NONE}" +
                " lightChanges=$lightChanges lightRequests=$lightRequests darkRoom=$syntheticDarkRoom" +
                " ${m?.capture?.cameraStats() ?: de.mohrin.babyphone.rtc.VideoCaptureController.CAMERA_STATS_NONE}" +
                " cameraRequests=$cameraRequests preview=${if (previewSink.target != null) "on" else "off"}" +
                " previewFrames=${previewSink.frameCount} cameraWanted=${m?.capture?.wanted ?: false}" +
                " monitoring=$monitoring monitorChanges=$monitorChanges paired=${BabyPairing.get(this).state.value.parents.size}" +
                (if (BuildConfig.DEBUG) " pairCode=${BabyPairing.get(this).state.value.code ?: "blocked"}" else "") +
                " pairWrong=${BabyPairing.get(this).state.value.wrongAttempts}" +
                (if (synthetic) " ${de.mohrin.babyphone.rtc.SyntheticScene.stats()}" else ""),
        )
        if (tickCount % SNAPSHOT_EVERY_TICKS == 0L) {
            DiagLog.log(
                "STATUS",
                "parents=$parents streaming=$streaming mic=${if (mic.failed) "failed" else "ok"} camera=${camHealth.wire}" +
                    " battery=${b.percent}% charging=${b.charging} temp=${b.temperatureC ?: "-"}C" +
                    " fallback=${tap.activeTargets} cameraRestarts=${m?.capture?.restarts ?: 0}",
            )
        }
        updateState {
            it.copy(
                framesCaptured = m?.capture?.frameCount ?: 0,
                camera = m?.capture?.cameraName ?: it.camera,
                cameraHealth = camHealth,
                battery = b,
                light = lightStatusOf(m),
                cameras = m?.capture?.cameraStatus(),
                pictureWidth = m?.capture?.sentSize?.first ?: 0,
                pictureHeight = m?.capture?.sentSize?.second ?: 0,
                nobodyAlert = hint.alert,
                nobodyForMs = hint.nobodyForMs,
            )
        }
    }

    /**
     * Errors WebRTC does not report: no buffers any more, or only zeros (Android silences an
     * app's recording during a call / for a higher-priority app). Treated like a record error:
     * parents are told mic=failed (they alarm) and the mic is probed until it delivers real sound.
     * Not in synthetic mode (no microphone).
     */
    private fun watchMicrophone(now: Long) {
        val m = media
        if (synthetic || m == null || mic.failed) {
            micProblem = MicWatch.Problem.NONE
            return
        }
        micSilencedBySystem = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && recordingSince >= 0 && isSilencedBySystem()
        val problem = if (micSilencedBySystem) MicWatch.Problem.SILENT
        else MicWatch.check(now, recordingSince, tap.lastSamplesAt, tap.lastNonZeroAt)
        micProblem = problem
        when (problem) {
            MicWatch.Problem.NONE -> Unit
            MicWatch.Problem.STALLED -> onAudioError(mediaGeneration, "no microphone samples for ${MicWatch.STALL_MS / 1000} s", fatal = false)
            MicWatch.Problem.SILENT -> onAudioError(
                mediaGeneration,
                if (micSilencedBySystem) "microphone silenced by the system" else "microphone delivers only silence (zeros)",
                fatal = false,
            )
        }
    }

    /** API 29+: our own active recording is silenced by the system (call, other app). */
    private fun isSilencedBySystem(): Boolean = try {
        val am = getSystemService(Context.AUDIO_SERVICE) as android.media.AudioManager
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && am.activeRecordingConfigurations.any { it.isClientSilenced }
    } catch (e: RuntimeException) {
        false
    }

    private inline fun List<StatsSummary>.sumOrMinus(f: (StatsSummary) -> Long): Long =
        if (isEmpty()) -1 else sumOf { f(it).coerceAtLeast(0) }

    /** All writes to the shared [state] go through here; a destroyed instance writes nothing. */
    private fun updateState(f: (BabyState) -> BabyState) {
        synchronized(stateLock) {
            if (!destroyed) _state.update(f)
        }
    }

    private fun ageOf(t: Long, now: Long): Long = if (t <= 0L) -1L else now - t

    private fun closeQuietly(socket: Socket) {
        try {
            socket.close()
        } catch (_: IOException) {
        }
    }

    // --- teardown ---

    override fun onDestroy() {
        BabyPairing.get(this).removeRemovalListener(pairingRemoved)
        // Only the user's Stop (button or notification) tells the parents "stopped by the user";
        // they then end without alarm. A fatal error or anything else keeps the plain "stopped"
        // (the parents alarm). A process kill never gets here (the parents alarm on the lost link).
        val byUser = userStopRequested && fatalError == null && started
        userStopRequested = false
        val byeReason = if (byUser) Protocol.BYE_STOPPED_BY_USER else Protocol.BYE_STOPPED
        Log.i(TAG, "baby unit stopping (bye=$byeReason)")
        DiagLog.log(
            "APP",
            if (byUser) "baby unit stopped by the user; parents are told (bye $byeReason) and end without alarm"
            else "baby unit stopped (bye $byeReason)",
        )
        batteryReceiver?.let {
            try {
                unregisterReceiver(it)
            } catch (_: IllegalArgumentException) {
            }
        }
        batteryReceiver = null
        // From here on, late tasks of this instance (session ends, stats) must not touch the
        // shared state, which may already belong to a new instance. A fatal error stays visible.
        synchronized(stateLock) {
            destroyed = true
            _state.value = BabyState(error = fatalError)
        }
        if (instance === this) instance = null
        // Stop accepting first, so no new socket is handed to the rtc thread.
        server?.stop()
        server = null
        runOnIo { nsd.unregister() }
        io.shutdown()
        val released = CountDownLatch(1)
        pendingRelease = released
        val posted = rtc.post {
            try {
                sessions.toList().forEach { it.end(byeReason, sendBye = true) }
                sessions.clear()
                tap.stopOwnRecorder()
                releaseMedia()
                Log.i(TAG, "media released")
            } finally {
                released.countDown()
            }
        }
        if (!posted) released.countDown()
        rtc.shutdown()
        locks.release()
        started = false
        super.onDestroy()
    }

    companion object {
        private const val TAG = "BabyService"
        private const val MAX_PARENTS = 4
        private const val MAX_MEDIA_FAILURES = 3
        private const val MEDIA_RETRY_MS = 3_000L
        private const val RELEASE_WAIT_MS = 5_000L
        private const val SIM_FAIL_MS = 30_000L
        private const val SNAPSHOT_EVERY_TICKS = 60L
        private const val MEDIA_ERROR_PREFIX = "Media setup failed:"
        const val ACTION_START = "de.mohrin.babyphone.action.BABY_START"
        const val ACTION_STOP = "de.mohrin.babyphone.action.BABY_STOP"
        const val ACTION_SETTINGS = "de.mohrin.babyphone.action.BABY_SETTINGS"
        const val EXTRA_SYNTHETIC = "synthetic"
        /** Debug test hook: the "nobody is listening" hint without beeps. */
        const val EXTRA_SILENT_ALARM = "silentAlarm"
        /** Debug test hook: simulate a microphone failure N s after start (lasts 30 s). */
        const val EXTRA_SIMULATE_MIC_FAIL = "simulateMicFail"
        /** Debug test hook: fixed gravity vector "x,y,z" (m/s^2, device axes) instead of the sensor. */
        const val EXTRA_GRAVITY = "gravity"
        /** Debug test hook (synthetic only): the test pattern as a dark room (luma x [DARK_ROOM_FACTOR]). */
        const val EXTRA_DARK_ROOM = "darkRoom"
        const val DARK_ROOM_FACTOR = 0.15
        /** Debug test hook (synthetic only): offer a third camera that never starts (switch fall-back test). */
        const val EXTRA_BROKEN_CAMERA = "brokenCamera"
        /** Camera choice (baby screen, debug hook `--es camera <id|next>`): extras [EXTRA_CAMERA], [EXTRA_CAMERA_BY]. */
        const val ACTION_CAMERA = "de.mohrin.babyphone.action.BABY_CAMERA"
        /** Monitoring / standby from the baby screen: extra [EXTRA_MONITOR_ON]. */
        const val ACTION_MONITOR = "de.mohrin.babyphone.action.BABY_MONITOR"
        const val EXTRA_MONITOR_ON = "monitorOn"
        /** Start on standby (the parent units switch monitoring on). */
        const val EXTRA_STANDBY = "standby"
        const val EXTRA_CAMERA = "camera"
        const val EXTRA_CAMERA_BY = "cameraBy"
        /** "Who chose the camera" for choices made on the baby unit itself (a marker: the screen shows "chosen here"). */
        const val BY_BABY = "baby unit"

        /** The running instance (set on start, cleared on destroy); only used to react to preview changes. */
        @Volatile private var instance: BabyService? = null

        /** Process-wide sink for the setup preview; attached to the video track of every media stack. */
        private val previewSink = ProxyVideoSink()
        private val _previewEgl = MutableStateFlow<EglBase.Context?>(null)
        /** EGL context of the current media stack (the preview renderer must share it), null = no media. */
        val previewEgl: StateFlow<EglBase.Context?> = _previewEgl

        /**
         * The baby screen shows the setup preview in [sink] (main thread). The camera then runs even
         * without any parent; it is released again with [clearPreview].
         */
        fun setPreview(sink: VideoSink) {
            previewSink.target = sink
            instance?.previewChanged()
        }

        /** The preview renderer [sink] is gone (screen locked, app in the background, preview hidden). */
        fun clearPreview(sink: VideoSink) {
            if (previewSink.target !== sink) return
            previewSink.target = null
            instance?.previewChanged()
        }

        /** Camera choice from the baby screen or the debug hook: a camera id or "next". */
        fun selectCamera(context: Context, request: String, by: String = BY_BABY) {
            if (!state.value.running) return
            try {
                context.startService(
                    Intent(context, BabyService::class.java).setAction(ACTION_CAMERA)
                        .putExtra(EXTRA_CAMERA, request).putExtra(EXTRA_CAMERA_BY, by),
                )
            } catch (e: IllegalStateException) {
                Log.w(TAG, "camera choice failed", e)
            }
        }

        /** Monitoring on/off from the baby screen (the parents follow; last change wins). */
        fun setMonitoring(context: Context, on: Boolean) {
            if (!state.value.running) return
            try {
                context.startService(Intent(context, BabyService::class.java).setAction(ACTION_MONITOR).putExtra(EXTRA_MONITOR_ON, on))
            } catch (e: IllegalStateException) {
                Log.w(TAG, "monitoring switch failed", e)
            }
        }

        /** Set by the user's Stop (UI or notification) right before the service is stopped. */
        @Volatile private var userStopRequested = false

        private val stateLock = Any()
        private val _state = MutableStateFlow(BabyState())
        val state: StateFlow<BabyState> = _state

        /**
         * Counted down when the most recently stopped instance has released camera, microphone
         * and WebRTC objects. A new instance waits for it (on its rtc thread) before opening them.
         */
        @Volatile private var pendingRelease: CountDownLatch? = null

        fun start(
            context: Context,
            synthetic: Boolean,
            silentAlarm: Boolean = false,
            simulateMicFailS: Int = 0,
            gravity: String? = null,
            darkRoom: Boolean = false,
            brokenCamera: Boolean = false,
            standby: Boolean = false,
        ) {
            val i = Intent(context, BabyService::class.java)
                .setAction(ACTION_START)
                .putExtra(EXTRA_SYNTHETIC, synthetic)
                .putExtra(EXTRA_DARK_ROOM, darkRoom)
                .putExtra(EXTRA_BROKEN_CAMERA, brokenCamera)
                .putExtra(EXTRA_SILENT_ALARM, silentAlarm)
                .putExtra(EXTRA_SIMULATE_MIC_FAIL, simulateMicFailS)
                .putExtra(EXTRA_STANDBY, standby)
            if (gravity != null) i.putExtra(EXTRA_GRAVITY, gravity)
            ContextCompat.startForegroundService(context, i)
        }

        /** Tells a running baby unit that its settings changed (app in front). */
        fun settingsChanged(context: Context) {
            if (!state.value.running) return
            try {
                context.startService(Intent(context, BabyService::class.java).setAction(ACTION_SETTINGS))
            } catch (e: IllegalStateException) {
                Log.w(TAG, "settings update failed", e)
            }
        }

        /**
         * The user pressed AND confirmed Stop (BabyScreen dialog): the parents are told
         * "stopped by the user" and end without alarm.
         */
        fun stop(context: Context) {
            if (state.value.running) userStopRequested = true
            context.stopService(Intent(context, BabyService::class.java))
        }
    }
}
