package de.mohrin.babyphone.rtc

import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.os.SystemClock
import android.util.Log
import de.mohrin.babyphone.diag.DiagLog
import de.mohrin.babyphone.light.Brightness
import de.mohrin.babyphone.light.CameraTuning
import de.mohrin.babyphone.light.LightCaps
import de.mohrin.babyphone.protocol.BabyCameras
import de.mohrin.babyphone.protocol.CameraFacing
import de.mohrin.babyphone.protocol.CameraInfo
import de.mohrin.babyphone.protocol.CameraLight
import de.mohrin.babyphone.protocol.Protocol
import de.mohrin.babyphone.protocol.DeviceHealth
import org.webrtc.Camera1Enumerator
import org.webrtc.Camera2Enumerator
import org.webrtc.CameraEnumerator
import org.webrtc.CameraVideoCapturer
import org.webrtc.CapturerObserver
import org.webrtc.EglBase
import org.webrtc.SurfaceTextureHelper
import org.webrtc.VideoCapturer
import org.webrtc.VideoFrame
import org.webrtc.VideoSource
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * Owns the video capturer (camera or synthetic) feeding one [VideoSource] and keeps it alive:
 * camera errors, disconnects (eviction by another app), freezes and "no frames for 5 s" all
 * trigger a restart with backoff 1, 2, 4, 8, 10 s. After 3 failed restarts the capturer is
 * disposed and created again from scratch.
 *
 * The camera only runs while [setWanted] is true (at least one parent wants video), so the baby
 * unit does not capture with nobody watching or with all parents in audio-only mode.
 *
 * Threading: state lives on [rtc]; the blocking capturer calls (startCapture, stopCapture,
 * dispose; Camera2's stopCapture can block for seconds when the camera HAL hangs) run in order
 * on a separate "capture-ctl" thread, so the WebRTC thread never waits for the camera.
 * Only [release] waits (bounded) for them, because the VideoSource is disposed right after.
 *
 * Picture orientation: every frame's rotation is rewritten before it enters the VideoSource so
 * the picture is ALWAYS landscape, whatever the display, lock screen or activity orientation
 * say ([LandscapeChooser]; the gravity sensor only picks which landscape is upright). No camera
 * restart is needed for a change. The synthetic source behaves like a back camera with sensor
 * orientation 90 (so the debug `gravity` hook can exercise the logic on emulators).
 *
 * Brightness (0.2.3): real cameras are opened with our own [LightCamera2Capturer] (WebRTC's
 * Camera2 capturer cannot change exposure). If it fails [OwnCapturerPolicy.MAX_FAILURES] times in
 * a row in a way that speaks against the capturer itself (session or request refused, or no frame
 * although the session runs; transient trouble such as "camera in use" does not count), the
 * controller falls back to WebRTC's capturer (brightness then only digital on the parents:
 * `control=false`). Our capturer is tried again when the camera is wanted again or a parent
 * raises the brightness (at most once a minute). Camera1 devices (no Camera2 support) use
 * WebRTC's Camera1 capturer, also without camera brightness. The shared
 * brightness level ([setLightLevel]) is applied through [TunableCapturer.applyTuning] without a
 * restart and survives camera restarts.
 *
 * Camera choice (0.2.4): all usable cameras are listed once ([cameras], [CameraCatalog]); the
 * camera to start with is [initialCameraId] if it still exists, else the default (back) one
 * ([CameraChoice]; a missing stored camera is reported via [failedCameraId]). [selectCamera] only
 * swaps the capturer (old one stopped and disposed, new one created on the same
 * SurfaceTextureHelper and VideoSource): no PeerConnection, track or audio is touched, so the
 * parents just get frames of another camera. Sensor orientation and facing are per capturer, so
 * the landscape rotation is right for front cameras too (their frames are un-mirrored like
 * WebRTC's). The brightness capabilities are read for the new camera and the shared level is
 * applied again. Until the new camera has delivered its first frame the previous one is kept as
 * fall-back: if the new one fails (any restart reason, also "no frames for 5 s"), the controller
 * goes back to the previous camera at once and reports it ([failedCameraId], [failReason]).
 * If only our own capturer fails for the new camera (session or request refused), WebRTC's
 * capturer is tried once for it first. The "no frames for 5 s" time counts from the moment the
 * new camera is really started (after the old one has closed). A new controller (restart, media
 * rebuild) gets the last camera that delivered a picture ([goodCameraId], persisted by the baby
 * service from [confirmedCameraId]) as fall-back, so an unconfirmed choice that fails at the next
 * start does not leave the baby unit without a picture either.
 */
class VideoCaptureController(
    private val context: Context,
    private val rtc: RtcExecutor,
    private val eglContext: EglBase.Context,
    private val videoSource: VideoSource,
    private val synthetic: Boolean,
    private val width: Int = 640,
    private val height: Int = 480,
    private val fps: Int = 15,
    /** Debug: scene brightness of the synthetic source (1 = normal, 0.15 = dark room). */
    private val syntheticDarkRoom: Double = 1.0,
    /** The camera chosen last time (persisted by the baby service), null = default. */
    initialCameraId: String? = null,
    /**
     * The last camera that delivered a picture (persisted by the baby service). If
     * [initialCameraId] is another, unconfirmed camera, this one (else the default camera) is the
     * fall-back should [initialCameraId] fail before its first frame, also across restarts.
     */
    goodCameraId: String? = null,
    /** Debug (synthetic only): offer a third camera that never starts. */
    syntheticBrokenCamera: Boolean = false,
) {
    private val ctl: ExecutorService = Executors.newSingleThreadExecutor { r -> Thread(r, "capture-ctl").apply { isDaemon = true } }
    private var capturer: VideoCapturer? = null
    private var textureHelper: SurfaceTextureHelper? = null
    @Volatile private var capturing = false
    /** When the current start was queued; set again when startCapture really runs (ctl thread). */
    @Volatile private var startedAt = 0L
    private var restartFuture: ScheduledFuture<*>? = null
    private var failedRestarts = 0
    private val backoff = de.mohrin.babyphone.util.Backoff(1_000, 10_000)
    @Volatile private var released = false
    /**
     * Held while a capturer callback calls into [videoSource], and while [release] sets
     * [released]. So once release() has set the flag, no callback is inside the VideoSource any
     * more and none can enter: the caller may dispose the VideoSource even if the camera HAL
     * hangs in stopCapture() and the capture thread is abandoned after [RELEASE_WAIT_MS].
     */
    private val sourceLock = Any()
    var wanted = false
        private set

    private val framesCaptured = AtomicLong(0)
    @Volatile private var lastFrameAt = 0L

    // --- picture orientation (frame callbacks run under [sourceLock]) ---
    private val gravity = GravityTracker(context)
    /** Sensor orientation / facing of the current capturer (set on rtc, read on the capture thread). */
    @Volatile private var sensorOrientation = 90
    @Volatile private var frontFacing = false
    private val chooser = LandscapeChooser(lastDeviceRotation)
    @Volatile private var lastFrameRotation = -1
    @Volatile private var lastCameraRotation = -1
    /** Synthetic source: last clear physical rotation and the up marker's direction in the buffer. */
    @Volatile private var syntheticPhysical = LandscapeRotation.DEFAULT_DEVICE_ROTATION
    @Volatile private var syntheticUp = -1
    @Volatile private var sentWidth = 0
    @Volatile private var sentHeight = 0

    var cameraName: String = if (synthetic) "synthetic" else "none"
        private set

    // --- brightness (rtc thread, except the volatile reads for status/stats) ---
    /** Shared camera brightness level 0..[Brightness.CAMERA_MAX] (last parent change wins). */
    @Volatile var lightLevel = 0
        private set
    /** Which capturer runs: synthetic, camera2-own, webrtc-camera2, webrtc-camera1, none. */
    @Volatile var capturerKind: String = if (synthetic) "synthetic" else "none"
        private set
    /**
     * Our own capturer failed for the current camera (see [OwnCapturerPolicy]); WebRTC's is used
     * for it until the next retry. Kept per camera ([ownDisabledCameras], rtc thread): a camera
     * only our capturer cannot drive does not take the brightness control from the others.
     */
    @Volatile private var ownDisabled = false
    private val ownDisabledCameras = HashSet<String>()
    /** A pending switch already tried WebRTC's capturer after ours failed for the new camera. */
    private var switchTriedWebrtc = false
    @Volatile private var ownFailures = 0
    private var lastOwnRetryAt = 0L
    /** Times our capturer was tried again after a fallback (stats). */
    @Volatile private var ownRetries = 0
    /** The current start got onCapturerStarted(true) (session configured, request accepted). */
    @Volatile private var sessionStarted = false
    /**
     * Brightness capabilities of the camera, known before it is opened (read from its
     * characteristics), so `status.light` is right while the camera is off. Null = unknown.
     */
    @Volatile private var knownCaps: LightCaps? = null
    /**
     * Called on [rtc] when the camera has applied new brightness settings after [setLightLevel]
     * returned (our Camera2 capturer applies them asynchronously): the baby sends its status again.
     */
    var onLightApplied: (() -> Unit)? = null
    private val camera2Supported: Boolean by lazy { synthetic || Camera2Enumerator.isSupported(context) }
    var restarts = 0
        private set
    @Volatile var lastError: String? = null
        private set

    val frameCount: Long get() = framesCaptured.get()

    /** ms since the last captured frame, -1 if none yet. */
    fun frameAgeMs(): Long = lastFrameAt.let { if (it == 0L) -1 else SystemClock.elapsedRealtime() - it }

    /** OFF = not wanted; FAILED = wanted but restarting or no frames for > 5 s; else OK. */
    fun health(): DeviceHealth {
        if (!wanted) return DeviceHealth.OFF
        // Going back to the previous camera after a failed switch is reported in status.cameras,
        // not as a broken camera (the previous one is opened at once).
        if (restartFuture != null) return if (reverting) DeviceHealth.OK else DeviceHealth.FAILED
        val now = SystemClock.elapsedRealtime()
        val last = if (lastFrameAt == 0L) startedAt else lastFrameAt
        return if (capturing && now - last <= NO_FRAME_TIMEOUT_MS) DeviceHealth.OK else DeviceHealth.FAILED
    }

    // --- camera choice (0.2.4; rtc thread, except the volatile reads for status/stats) ---
    /** Characteristics of every usable camera, in Android's order. */
    private val specs: List<CameraSpec>
    /** Every usable camera with its label data (fixed for this controller). */
    val cameras: List<CameraInfo>
    /** The selected camera; null if the device has none. */
    @Volatile var cameraId: String? = null
        private set
    /**
     * The camera to go back to while the selected one has not delivered a frame since it was
     * chosen; null = nothing to fall back to (the selected camera has worked or is the original).
     */
    @Volatile private var revertTo: String? = null
    @Volatile private var switchPending = false
    /** The last camera that delivered a picture (the baby service persists it as fall-back). */
    @Volatile var confirmedCameraId: String? = null
        private set
    /** Camera of the last failure and why ([Protocol.CAMERA_FAIL_OPEN] / [Protocol.CAMERA_FAIL_MISSING]). */
    @Volatile var failedCameraId: String? = null
        private set
    @Volatile var failReason: String? = null
        private set
    /** Successful switches / switches that fell back (stats, status). */
    @Volatile var cameraSwitches = 0
        private set
    @Volatile var cameraSwitchFailures = 0
        private set
    /** Called on [rtc] when the selected camera, its state or a failure changed: the baby sends its status. */
    var onCameraChanged: (() -> Unit)? = null
    /** Incremented per created capturer; callbacks of older capturers do not steer this controller. */
    private var capturerToken = 0
    /** [capturerToken] of the current capturer, for the capture thread. */
    @Volatile private var activeToken = 0

    init {
        specs = when {
            synthetic -> CameraCatalog.syntheticSpecs(syntheticBrokenCamera)
            camera2Supported -> CameraEnumeration.camera2(context)
            else -> CameraEnumeration.camera1()
        }
        cameras = CameraCatalog.build(specs)
        val resolved = CameraChoice.resolve(initialCameraId, cameras)
        cameraId = resolved.camera?.id
        // Started with a camera that never delivered a picture (chosen while the camera was off,
        // or the app ended before its first frame): keep the last good one as fall-back.
        confirmedCameraId = goodCameraId?.takeIf { g -> cameras.any { it.id == g } }
        revertTo = CameraChoice.startFallback(cameraId, confirmedCameraId, cameras)
        if (revertTo != null) {
            DiagLog.log("CAMERA", "camera ${cameraLabelOf(cameraId)} has not delivered a picture yet; falls back to ${cameraLabelOf(revertTo)} if it fails")
        }
        if (resolved.storedMissing) {
            failedCameraId = initialCameraId
            failReason = Protocol.CAMERA_FAIL_MISSING
            DiagLog.log("CAMERA", "the saved camera \"$initialCameraId\" no longer exists; using ${CameraCatalog.statsLabel(resolved.camera)}")
        }
        DiagLog.log(
            "CAMERA",
            "cameras: " + specs.joinToString(", ") { s ->
                val c = cameras.firstOrNull { it.id == s.id }
                "${s.id}=${c?.let { CameraCatalog.label(it) } ?: "?"} (sensor ${s.sensorOrientation}," +
                    " fov ${CameraCatalog.fovOf(s)?.let { String.format(java.util.Locale.ROOT, "%.0f", it) } ?: "?"} deg)"
            }.ifEmpty { "none" } + "; using ${cameraId ?: "none"}",
        )
        knownCaps = if (synthetic) SYNTHETIC_CAPS else probeCaps(cameraId)
    }

    /**
     * Forwards one capturer's callbacks to the VideoSource. Each capturer gets its own instance
     * with its camera's sensor orientation and facing, so a frame of the old camera that arrives
     * during a switch is still rotated correctly, and its failures cannot restart the new one.
     */
    private inner class CountingObserver(
        private val token: Int,
        private val sensor: Int,
        private val front: Boolean,
    ) : CapturerObserver {
        @Volatile private var firstFrame = true

        override fun onCapturerStarted(success: Boolean) {
            if (success && token == activeToken) sessionStarted = true
            synchronized(sourceLock) {
                if (released) return
                videoSource.capturerObserver.onCapturerStarted(success)
            }
            if (!success) rtc.post { if (token == capturerToken) scheduleRestart("capturer failed to start") }
        }

        override fun onCapturerStopped() {
            synchronized(sourceLock) {
                if (!released) videoSource.capturerObserver.onCapturerStopped()
            }
        }

        override fun onFrameCaptured(frame: VideoFrame) {
            synchronized(sourceLock) {
                if (released) return // the VideoSource may already be disposed
                val now = SystemClock.elapsedRealtime()
                val current = token == activeToken
                if (current) {
                    lastFrameAt = now
                    framesCaptured.incrementAndGet()
                    if (firstFrame) {
                        firstFrame = false
                        rtc.post { onFirstFrame(token) }
                    }
                }
                val buffer = frame.buffer
                val rotation = chooser.update(now, sensor, front, buffer.width >= buffer.height, gravity.current())
                lastDeviceRotation = chooser.deviceRotation
                lastCameraRotation = frame.rotation
                lastFrameRotation = rotation
                // Same buffer, own rotation. The capturer releases the original frame after this
                // call; the source retains the buffer itself where it needs it, so the wrapper
                // must not be released here.
                val out = if (rotation == frame.rotation) frame else VideoFrame(buffer, rotation, frame.timestampNs)
                sentWidth = out.rotatedWidth
                sentHeight = out.rotatedHeight
                videoSource.capturerObserver.onFrameCaptured(out)
            }
        }
    }

    /** Camera events of one capturer (see [CountingObserver]); stale capturers are ignored. */
    private inner class CameraEvents(private val token: Int) : CameraVideoCapturer.CameraEventsHandler {
        private fun onRtc(block: () -> Unit) {
            rtc.post { if (token == capturerToken) block() }
        }

        override fun onCameraError(error: String?) = onRtc { scheduleRestart("camera error: $error") }

        override fun onCameraDisconnected() = onRtc { scheduleRestart("camera disconnected") }

        override fun onCameraFreezed(error: String?) = onRtc { scheduleRestart("camera freeze: $error") }

        override fun onCameraOpening(name: String?) {
            Log.i(TAG, "camera opening: $name")
        }

        override fun onFirstFrameAvailable() {
            Log.i(TAG, "first camera frame")
            onRtc {
                failedRestarts = 0
                ownFailures = 0
                backoff.reset()
            }
        }

        override fun onCameraClosed() {
            Log.i(TAG, "camera closed")
        }
    }

    /** The current capturer delivered its first frame: a pending camera switch has worked. rtc thread. */
    private fun onFirstFrame(token: Int) {
        if (released || token != capturerToken) return
        val from = revertTo
        val confirmedBefore = confirmedCameraId
        confirmedCameraId = cameraId
        switchTriedWebrtc = false
        if (from != null) {
            revertTo = null
            if (switchPending) {
                cameraSwitches++
                DiagLog.log("CAMERA", "camera switch ${cameraLabelOf(from)} -> ${cameraLabelOf(cameraId)} done (first picture)")
            } else {
                DiagLog.log("CAMERA", "camera ${cameraLabelOf(cameraId)} works (first picture)")
            }
            switchPending = false
        } else if (confirmedBefore == cameraId) {
            return
        }
        onCameraChanged?.invoke()
    }

    /** Our capturer is off / on again for the current camera (rtc thread). */
    private fun setOwnDisabled(v: Boolean) {
        ownDisabled = v
        val id = cameraId ?: return
        if (v) ownDisabledCameras += id else ownDisabledCameras -= id
    }

    /** The camera became [cameraId]: its own "our capturer failed" state applies. rtc thread. */
    private fun syncOwnDisabled() {
        ownDisabled = cameraId?.let { it in ownDisabledCameras } ?: false
    }

    /**
     * Films with camera [id] from now on (rtc thread). Only the capturer is swapped (see the class
     * comment); while the camera is off, only the choice changes and is used at the next start.
     * False if [id] is not one of [cameras].
     */
    fun selectCamera(id: String, why: String): Boolean {
        check(rtc.isOnThread())
        if (released) return false
        if (cameras.none { it.id == id }) return false
        failedCameraId = null
        failReason = null
        val old = cameraId
        if (id == old) {
            onCameraChanged?.invoke()
            return true
        }
        // Back to the camera we would fall back to anyway: nothing to fall back to any more.
        revertTo = if (revertTo == null) old else revertTo.takeUnless { it == id }
        switchPending = revertTo != null
        switchTriedWebrtc = false
        cameraId = id
        syncOwnDisabled()
        knownCaps = if (synthetic) SYNTHETIC_CAPS else probeCaps(id)
        DiagLog.log(
            "CAMERA",
            "switching camera ${cameraLabelOf(old)} -> ${cameraLabelOf(id)} ($why)" +
                if (wanted) "" else "; the camera is off, used at its next start",
        )
        restartFuture?.cancel(false)
        reverting = false
        restartFuture = null
        failedRestarts = 0
        ownFailures = 0
        backoff.reset()
        if (capturer != null) disposeCapturerAsync()
        if (wanted) start()
        onCameraChanged?.invoke()
        return true
    }

    /** The newly chosen camera failed before its first frame: back to [back] at once. rtc thread. */
    private fun revertSwitch(back: String, reason: String) {
        val failed = cameraId
        revertTo = null
        switchPending = false
        cameraSwitchFailures++
        lastError = "camera $failed failed: $reason"
        Log.w(TAG, "camera $failed failed ($reason), back to $back")
        DiagLog.log("CAMERA", "camera ${cameraLabelOf(failed)} could not be used ($reason); back to ${cameraLabelOf(back)}")
        // Our capturer gets the first chance again if this camera is chosen again.
        if (failed != null) ownDisabledCameras -= failed
        switchTriedWebrtc = false
        cameraId = back
        syncOwnDisabled()
        failedCameraId = failed
        failReason = Protocol.CAMERA_FAIL_OPEN
        knownCaps = if (synthetic) SYNTHETIC_CAPS else probeCaps(back)
        disposeCapturerAsync()
        failedRestarts = 0
        ownFailures = 0
        backoff.reset()
        reverting = true
        restartFuture = rtc.schedule(REVERT_DELAY_MS) {
            restartFuture = null
            reverting = false
            start()
        }
        onCameraChanged?.invoke()
    }

    /** The short pause before the previous camera is opened again (not a camera failure: see [health]). */
    @Volatile private var reverting = false

    /**
     * A camera is on its way and has not delivered a picture yet (a switch, a start with an
     * unconfirmed camera, or going back / trying WebRTC's capturer after a failure), while the
     * camera is wanted: the parents then accept a longer picture gap.
     */
    private fun switchingNow(): Boolean = wanted && (switchPending || reverting || (revertTo != null && capturing))

    /** `status.cameras` (any thread); null if the device has no camera. */
    fun cameraStatus(): BabyCameras? {
        val id = cameraId ?: return null
        if (cameras.isEmpty()) return null
        return BabyCameras(
            current = id,
            // Parents read at most MAX_CAMERAS entries: never leave out the current camera.
            list = CameraCatalog.forWire(cameras, id, Protocol.MAX_CAMERAS),
            // Also while going back to the previous camera: the parents allow a longer picture gap.
            switching = switchingNow(),
            switches = cameraSwitches,
            failedId = failedCameraId,
            failReason = failReason,
        )
    }

    private fun cameraLabelOf(id: String?): String = cameras.firstOrNull { it.id == id }?.let { CameraCatalog.label(it) } ?: (id ?: "none")

    /** Camera-choice fields of the baby stats line (no spaces in values). */
    fun cameraStats(): String {
        val f = java.util.Locale.ROOT
        val fov = specs.joinToString("|") { s -> "${s.id}:${CameraCatalog.fovOf(s)?.let { String.format(f, "%.0f", it) } ?: "-"}" }.ifEmpty { "-" }
        return "cameraId=${cameraId ?: "-"} cameraLabel=${CameraCatalog.statsLabel(cameras.firstOrNull { it.id == cameraId })}" +
            " cameras=${CameraCatalog.statsList(cameras)} cameraFov=$fov cameraSwitches=$cameraSwitches" +
            " cameraSwitchFailures=$cameraSwitchFailures cameraSwitching=${switchingNow()}" +
            " cameraFailed=${failedCameraId ?: "-"} cameraFailReason=${failReason ?: "-"}"
    }

    /** Size of the picture as sent (after the landscape rotation), 0 x 0 before the first frame. */
    val sentSize: Pair<Int, Int> get() = sentWidth to sentHeight

    /** Starts or stops the camera. Idempotent. rtc thread. [why] is only logged. */
    fun setWanted(w: Boolean, why: String = if (w) "a parent wants video" else "no parent wants video") {
        check(rtc.isOnThread())
        if (released || w == wanted) return
        wanted = w
        DiagLog.log("CAMERA", if (w) "camera on ($why)" else "camera off ($why)")
        if (w) {
            failedRestarts = 0
            backoff.reset()
            gravity.start()
            maybeRetryOwn("camera wanted again")
            start()
        } else {
            restartFuture?.cancel(false)
            reverting = false
            restartFuture = null
            stopCaptureAsync()
            gravity.stop()
        }
    }

    private fun start() {
        check(rtc.isOnThread())
        if (released || !wanted) return
        if (capturer == null && !createCapturer()) {
            scheduleRestart("no camera available")
            return
        }
        val c = capturer ?: return
        // The kept landscape choice is a guess from before the pause (the phone may have been
        // turned while the camera was off or restarting): the first fresh reading wins at once.
        synchronized(sourceLock) { chooser.restart() }
        capturing = true
        startedAt = SystemClock.elapsedRealtime()
        lastFrameAt = 0L
        sessionStarted = false
        runOnCtl {
            // The "no frames" timeout counts from here, not from the queueing: a slow close of the
            // previous camera (queued before this) must not count against the new one.
            startedAt = SystemClock.elapsedRealtime()
            try {
                c.startCapture(width, height, fps)
            } catch (e: RuntimeException) {
                rtc.post { scheduleRestart("startCapture threw: ${e.message}") }
            }
        }
    }

    /** Called once per second from the service tick: detects "no frames" stalls. */
    fun watchdog() {
        if (released || !wanted || !capturing || restartFuture != null) return
        val now = SystemClock.elapsedRealtime()
        val last = if (lastFrameAt == 0L) startedAt else lastFrameAt
        if (now - last > NO_FRAME_TIMEOUT_MS) {
            scheduleRestart("no frames for ${(now - last) / 1000} s", noFrameTimeout = true)
        }
    }

    private fun scheduleRestart(reason: String, noFrameTimeout: Boolean = false) {
        if (released || !wanted || restartFuture != null) return
        // A newly chosen camera that has not delivered a picture yet: no backoff, no retries,
        // straight back to the camera that worked (never end up without a picture).
        val back = revertTo
        if (back != null && back != cameraId) {
            // Unless only our own capturer is the problem (session or request refused, or no
            // frame although the session runs): then WebRTC's capturer gets one try with this
            // camera first (a picture with digital brightness only beats not reaching the camera).
            val ownNow = capturer as? LightCamera2Capturer
            if (!switchTriedWebrtc && ownNow != null && capturerKind == "camera2-own" &&
                OwnCapturerPolicy.countsAsFailure(
                    ownCapturer = true,
                    gotFrame = lastFrameAt != 0L,
                    incompatible = ownNow.lastFailureIncompatible,
                    sessionStarted = sessionStarted,
                    noFrameTimeout = noFrameTimeout,
                )
            ) {
                switchTriedWebrtc = true
                lastError = reason
                Log.w(TAG, "own capturer cannot drive camera $cameraId ($reason), trying WebRTC's")
                DiagLog.log("CAMERA", "own camera capturer cannot drive ${cameraLabelOf(cameraId)} ($reason); trying WebRTC's capturer once")
                setOwnDisabled(true)
                disposeCapturerAsync()
                reverting = true
                restartFuture = rtc.schedule(REVERT_DELAY_MS) {
                    restartFuture = null
                    reverting = false
                    start()
                }
                return
            }
            revertSwitch(back, reason)
            return
        }
        lastError = reason
        Log.w(TAG, "restarting capture: $reason")
        DiagLog.log("CAMERA", "restarting camera: $reason")
        stopCaptureAsync()
        // Our own capturer failed on this start in a way that speaks against it (not just a busy or
        // vanished camera): after a few such starts, fall back to WebRTC's capturer (a picture
        // without brightness control beats no picture).
        val own = capturer as? LightCamera2Capturer
        if (OwnCapturerPolicy.countsAsFailure(
                ownCapturer = own != null && capturerKind == "camera2-own",
                gotFrame = lastFrameAt != 0L,
                incompatible = own?.lastFailureIncompatible == true,
                sessionStarted = sessionStarted,
                noFrameTimeout = noFrameTimeout,
            )
        ) {
            ownFailures++
            if (ownFailures >= OwnCapturerPolicy.MAX_FAILURES) {
                setOwnDisabled(true)
                Log.w(TAG, "own Camera2 capturer failed $ownFailures times, falling back to WebRTC's")
                DiagLog.log("CAMERA", "own camera capturer failed $ownFailures times without a picture; using WebRTC's capturer (brightness only digital)")
                disposeCapturerAsync()
                failedRestarts = 0
            }
        }
        failedRestarts++
        if (failedRestarts > 3) {
            Log.w(TAG, "too many failed restarts, recreating capturer")
            disposeCapturerAsync()
            failedRestarts = 1
        }
        val delay = backoff.next()
        restartFuture = rtc.schedule(delay) {
            restartFuture = null
            restarts++
            start()
        }
    }

    private fun createCapturer(): Boolean {
        val helper = textureHelper ?: SurfaceTextureHelper.create("capture-thread", eglContext).also { textureHelper = it }
        val spec = specs.firstOrNull { it.id == cameraId }
            ?: CameraChoice.default(cameras)?.let { d -> specs.firstOrNull { it.id == d.id } }
            ?: return false
        cameraId = spec.id
        val token = ++capturerToken
        val events = CameraEvents(token)
        val sensor = spec.sensorOrientation
        val front = spec.facing == CameraFacing.FRONT
        sensorOrientation = sensor
        frontFacing = front
        cameraName = "${spec.facing.wire}:${spec.id}"
        val c: VideoCapturer = if (synthetic) {
            capturerKind = "synthetic"
            SyntheticVideoCapturer({
                // Where a real camera would see "up": follows the physical orientation
                // (the last clear one while portrait/flat is not landscape-relevant: keep it).
                val phys = LandscapeRotation.physicalRotation(gravity.current())
                if (phys >= 0) syntheticPhysical = phys
                LandscapeRotation.worldUpInBuffer(sensor, syntheticPhysical, front = front).also { syntheticUp = it }
            }, syntheticDarkRoom, failStart = spec.id == CameraCatalog.SYNTHETIC_BROKEN,
                // Debug scenes: `move` coordinates are in the picture as the parent shows it.
                displayRotation = { lastFrameRotation })
        } else {
            val camera2 = camera2Supported
            DiagLog.log("CAMERA", "camera $cameraName (${cameraLabelOf(spec.id)}) sensor orientation $sensor; picture always landscape")
            createOwnCapturer(spec.id, camera2, events) ?: run {
                capturerKind = if (camera2) "webrtc-camera2" else "webrtc-camera1"
                val enumerator: CameraEnumerator = if (camera2) Camera2Enumerator(context) else Camera1Enumerator(true)
                enumerator.createCapturer(spec.id, events)
            } ?: return false
        }
        c.initialize(helper, context, CountingObserver(token, sensor, front))
        activeToken = token
        capturer = c
        (c as? TunableCapturer)?.let { t ->
            knownCaps = t.lightCaps
            t.applyTuning(Brightness.tuning(lightLevel, t.lightCaps))
            if (!synthetic) {
                DiagLog.log(
                    "CAMERA",
                    "own Camera2 capturer: exposure compensation ${t.lightCaps.compMin}..${t.lightCaps.compMax}" +
                        " x ${String.format(java.util.Locale.ROOT, "%.3f", t.lightCaps.compStepEv)} EV," +
                        " fps ranges ${t.lightCaps.fpsRanges.joinToString(",")}, night scene ${t.lightCaps.nightScene}," +
                        " adjustable ${t.lightCaps.adjustable}",
                )
            }
        }
        return true
    }

    /** Brightness capabilities of camera [id], read without opening it (they differ per camera). */
    private fun probeCaps(id: String?): LightCaps? = try {
        if (!camera2Supported) {
            LightCaps.NONE
        } else {
            id?.let { name ->
                val chars = (context.getSystemService(Context.CAMERA_SERVICE) as CameraManager).getCameraCharacteristics(name)
                val raw = chars.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)?.toList().orEmpty()
                LightCamera2Capturer.capsOf(chars, Brightness.fpsUnitFactor(raw.map { it.upper }))
            }
        }
    } catch (e: Exception) {
        Log.w(TAG, "camera capabilities unknown", e)
        null
    }

    /** Applied asynchronously by our Camera2 capturer (camera thread): tell the baby service on rtc. */
    private val tuningListener = TuningListener { rtc.post { if (!released) onLightApplied?.invoke() } }

    /**
     * After a fallback to WebRTC's capturer: use ours again (the next [start] creates it). False if
     * there is no fallback or the last retry was less than [OwnCapturerPolicy.RETRY_MIN_INTERVAL_MS] ago.
     */
    private fun maybeRetryOwn(why: String): Boolean {
        if (synthetic || released) return false
        val now = SystemClock.elapsedRealtime()
        if (!OwnCapturerPolicy.retryOwn(ownDisabled, now, lastOwnRetryAt)) return false
        lastOwnRetryAt = now
        setOwnDisabled(false)
        ownFailures = 0
        ownRetries++
        DiagLog.log("CAMERA", "trying the own camera capturer again ($why)")
        if (capturer != null) disposeCapturerAsync()
        return true
    }

    /** Our tunable Camera2 capturer, or null (Camera1 device, disabled after failures, or it threw). */
    private fun createOwnCapturer(name: String, camera2: Boolean, events: CameraVideoCapturer.CameraEventsHandler): VideoCapturer? {
        if (!camera2 || ownDisabled) return null
        return try {
            LightCamera2Capturer(context, name, events, tuningListener).also { capturerKind = "camera2-own" }
        } catch (e: Exception) {
            // CameraAccessException, IllegalArgumentException, missing characteristics ...
            Log.w(TAG, "own Camera2 capturer not usable, using WebRTC's", e)
            DiagLog.log("CAMERA", "own camera capturer not usable (${e.javaClass.simpleName}); using WebRTC's capturer, brightness only digital")
            setOwnDisabled(true)
            null
        }
    }

    /**
     * Sets the shared brightness level (rtc thread). Applied at once if the camera runs (only the
     * repeating request changes: no restart, the PeerConnections and the audio are untouched),
     * else when it starts.
     */
    fun setLightLevel(level: Int) {
        check(rtc.isOnThread())
        val l = level.coerceIn(0, Brightness.CAMERA_MAX)
        val raised = l > lightLevel
        lightLevel = l
        // On WebRTC's fallback capturer a parent asks for camera brightness: worth one camera
        // restart to try ours again (only the picture pauses briefly; audio is separate).
        if (raised && wanted && capturing && restartFuture == null && maybeRetryOwn("brightness raised to $l")) {
            start()
            return
        }
        val t = capturer as? TunableCapturer ?: return
        t.applyTuning(Brightness.tuning(l, t.lightCaps))
    }

    /**
     * What the camera does for brightness right now (`status.light`). Any thread.
     *
     * `ev`/`lowLight`/fps/`night` are what the running camera really applies (nothing while it
     * is off); `applied` says whether that is already the shared [lightLevel] (false while the
     * camera is off or new settings are still on their way to it). `control` is true only if the
     * camera can change something at all ([LightCaps.adjustable]).
     */
    fun lightStatus(): CameraLight {
        val c = capturer
        val t = c as? TunableCapturer
        val caps = t?.lightCaps ?: knownCaps ?: LightCaps.NONE
        val a: CameraTuning? = t?.appliedTuning
        val control = if (c != null) {
            t != null && t.lightCaps.adjustable
        } else {
            // No capturer yet (or it is created anew at the next start): ours, unless it fell back.
            !ownDisabled && camera2Supported && (knownCaps?.adjustable ?: true)
        }
        return CameraLight(
            level = lightLevel,
            control = control,
            ev = a?.ev ?: 0.0,
            evMax = minOf(caps.evMax, Brightness.MAX_EV),
            lowLight = a?.lowLight ?: false,
            minFps = a?.fps?.min ?: -1,
            maxFps = a?.fps?.max ?: -1,
            night = a?.night ?: false,
            applied = control && a != null && a.level == lightLevel,
        )
    }

    /** Brightness fields of the baby stats line. */
    fun lightStats(): String {
        val t = capturer as? TunableCapturer
        val a = t?.appliedTuning
        val f = java.util.Locale.ROOT
        return "capturer=$capturerKind brightness=$lightLevel exposureComp=${String.format(f, "%.2f", a?.ev ?: 0.0)}" +
            " compSteps=${a?.compSteps ?: 0} fpsRange=${a?.fps ?: "-"} lowLight=${a?.lowLight ?: false} night=${a?.night ?: false}" +
            " evMax=${String.format(f, "%.2f", t?.lightCaps?.evMax ?: 0.0)} cameraControl=${lightStatus().control}" +
            " captureSize=${(capturer as? LightCamera2Capturer)?.captureSize ?: "-"}" +
            " synthLuma=${(capturer as? SyntheticVideoCapturer)?.lastLuma ?: -1}" +
            " lightApplied=${lightStatus().applied} ownFallback=$ownDisabled ownFailures=$ownFailures ownRetries=$ownRetries"
    }

    /** Orientation fields of the baby stats line (no spaces in values). */
    fun orientationStats(): String {
        val g = gravity.current()
        val gs = if (g == null) "-" else g.joinToString(",") { String.format(java.util.Locale.ROOT, "%.1f", it) }
        val size = if (sentWidth > 0) "${sentWidth}x$sentHeight" else "-"
        return "frameRotation=$lastFrameRotation cameraRotation=$lastCameraRotation sentSize=$size" +
            " sentLandscape=${if (sentWidth > 0) sentWidth > sentHeight else "-"}" +
            " deviceRotation=${chooser.deviceRotation.takeIf { sentWidth > 0 } ?: lastDeviceRotation}" +
            " cameraSensor=$sensorOrientation cameraFacing=${if (frontFacing) "front" else "back"}" +
            " gravity=$gs gravitySensor=${gravity.source} gravityAgeMs=${gravity.ageMs()}" +
            " orientationFresh=${!chooser.awaitingFresh}" +
            " synthUp=${if (synthetic) syntheticUp else -1}"
    }

    private fun stopCaptureAsync() {
        if (!capturing) return
        capturing = false
        val c = capturer ?: return
        runOnCtl { stopQuietly(c) }
    }

    private fun disposeCapturerAsync() {
        stopCaptureAsync()
        val c = capturer ?: return
        capturer = null
        runOnCtl { disposeQuietly(c) }
    }

    private fun runOnCtl(block: () -> Unit) {
        try {
            ctl.execute {
                try {
                    block()
                } catch (t: Throwable) {
                    Log.e(TAG, "capture control task failed", t)
                }
            }
        } catch (_: RejectedExecutionException) {
            // released
        }
    }

    private fun stopQuietly(c: VideoCapturer) {
        val t0 = SystemClock.elapsedRealtime()
        try {
            c.stopCapture()
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
        } catch (e: RuntimeException) {
            Log.w(TAG, "stopCapture failed", e)
        }
        val took = SystemClock.elapsedRealtime() - t0
        if (took > 1_000) DiagLog.log("CAMERA", "stopCapture took $took ms (off the WebRTC thread)")
    }

    private fun disposeQuietly(c: VideoCapturer) {
        try {
            c.dispose()
        } catch (e: RuntimeException) {
            Log.w(TAG, "capturer dispose failed", e)
        }
    }

    /**
     * Stops and frees the capturer and its SurfaceTextureHelper (in that order, on the control
     * thread). Waits at most [RELEASE_WAIT_MS]; frames arriving later are dropped. The
     * VideoSource is not touched.
     */
    fun release() {
        check(rtc.isOnThread())
        if (released) return
        // Waits for a frame that is being delivered right now; after this no frame reaches the source.
        synchronized(sourceLock) { released = true }
        gravity.stop()
        restartFuture?.cancel(false)
        reverting = false
        restartFuture = null
        val c = capturer
        capturer = null
        capturing = false
        val helper = textureHelper
        textureHelper = null
        runOnCtl {
            if (c != null) {
                stopQuietly(c)
                disposeQuietly(c)
            }
            try {
                helper?.dispose()
            } catch (e: RuntimeException) {
                Log.w(TAG, "texture helper dispose failed", e)
            }
        }
        ctl.shutdown()
        try {
            if (!ctl.awaitTermination(RELEASE_WAIT_MS, TimeUnit.MILLISECONDS)) {
                Log.w(TAG, "camera release still running after $RELEASE_WAIT_MS ms, continuing")
                DiagLog.log("CAMERA", "camera release took longer than $RELEASE_WAIT_MS ms")
            }
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
    }

    companion object {
        private const val TAG = "VideoCapture"
        private const val NO_FRAME_TIMEOUT_MS = 5_000L
        private const val RELEASE_WAIT_MS = 3_000L
        /** A failed camera switch: the previous camera is opened again after this pause (no backoff). */
        private const val REVERT_DELAY_MS = 300L

        /** Camera-choice fields while there is no capture controller (same keys as [cameraStats]). */
        const val CAMERA_STATS_NONE = "cameraId=- cameraLabel=- cameras=- cameraFov=- cameraSwitches=0" +
            " cameraSwitchFailures=0 cameraSwitching=false cameraFailed=- cameraFailReason=-"

        /** Brightness fields while there is no capture controller (same keys as [lightStats]). */
        const val LIGHT_STATS_NONE = "capturer=none brightness=-1 exposureComp=0.00 compSteps=0 fpsRange=- lowLight=false" +
            " night=false evMax=0.00 cameraControl=false captureSize=- synthLuma=-1" +
            " lightApplied=false ownFallback=false ownFailures=0 ownRetries=0"

        /** Orientation fields while there is no capture controller (same keys as [orientationStats]). */
        const val ORIENTATION_STATS_NONE = "frameRotation=-1 cameraRotation=-1 sentSize=- sentLandscape=- deviceRotation=-1" +
            " cameraSensor=-1 cameraFacing=- gravity=- gravitySensor=none gravityAgeMs=-1 orientationFresh=false synthUp=-1"

        /**
         * The last landscape choice, kept across media rebuilds / camera restarts (process-wide),
         * so a rebuild does not briefly fall back to the default landscape.
         */
        @Volatile var lastDeviceRotation = -1
            private set
    }
}
