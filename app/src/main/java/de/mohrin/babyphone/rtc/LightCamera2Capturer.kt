package de.mohrin.babyphone.rtc

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.os.Handler
import android.util.Log
import android.util.Range
import android.view.Surface
import de.mohrin.babyphone.diag.DiagLog
import de.mohrin.babyphone.light.Brightness
import de.mohrin.babyphone.light.CameraTuning
import de.mohrin.babyphone.light.FpsRange
import de.mohrin.babyphone.light.LightCaps
import org.webrtc.CameraVideoCapturer
import org.webrtc.CapturerObserver
import org.webrtc.SurfaceTextureHelper
import org.webrtc.TextureBufferImpl
import org.webrtc.VideoCapturer
import org.webrtc.VideoFrame
import org.webrtc.VideoSink
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** A capturer whose exposure / frame-rate settings can be changed while it runs. */
interface TunableCapturer {
    /** What the camera can do (fixed per camera). */
    val lightCaps: LightCaps
    /** Settings that are really in effect (null while not capturing). */
    val appliedTuning: CameraTuning?
    /** New settings; takes effect at once if capturing (no restart), else at the next start. Any thread. */
    fun applyTuning(tuning: CameraTuning)
}

/** Receives [TunableCapturer.appliedTuning] changes that happen after [TunableCapturer.applyTuning] has returned. */
fun interface TuningListener {
    /** Called on the camera thread after the camera accepted new settings. */
    fun onTuningApplied(tuning: CameraTuning)
}

/**
 * Our own small Camera2 capturer (replaces WebRTC's `Camera2Capturer` on the baby unit), because
 * WebRTC's `Camera2Session` builds its `CaptureRequest` internally and exposes no way to change
 * exposure compensation, the AE target fps range or the scene mode.
 *
 * It does exactly what `Camera2Session` does for the picture - camera output into the
 * [SurfaceTextureHelper]'s SurfaceTexture, texture frames with the transform matrix corrected
 * (mirror for the front camera, sensor orientation undone and reported as frame rotation instead)
 * - and adds a repeating request we control: AE on (never with flash; the torch is never used),
 * `CONTROL_AE_EXPOSURE_COMPENSATION`, `CONTROL_AE_TARGET_FPS_RANGE`, optionally the night scene
 * mode, continuous-video autofocus and optical stabilisation where available. A brightness change
 * only replaces the repeating request: no camera restart, no PeerConnection change, audio untouched.
 *
 * Errors are reported like WebRTC's capturer does ([CapturerObserver.onCapturerStarted] false,
 * [CameraVideoCapturer.CameraEventsHandler] callbacks), so [VideoCaptureController]'s watchdog,
 * restart backoff and landscape rotation work unchanged; the controller falls back to WebRTC's
 * capturer if this one cannot open the camera.
 *
 * Threading: everything camera-related runs on the SurfaceTextureHelper's handler thread (as in
 * WebRTC). [startCapture] is asynchronous, [stopCapture] waits (bounded) for the camera to close.
 */
class LightCamera2Capturer(
    context: Context,
    private val cameraId: String,
    private val events: CameraVideoCapturer.CameraEventsHandler,
    /** The camera accepted new settings (camera thread): lets the baby send its status at once. */
    private val tuningListener: TuningListener? = null,
) : VideoCapturer, TunableCapturer {
    private val cm = context.applicationContext.getSystemService(Context.CAMERA_SERVICE) as CameraManager
    private val chars: CameraCharacteristics = cm.getCameraCharacteristics(cameraId)
    private val frontFacing = chars.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_FRONT
    private val sensorOrientation = chars.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90
    private val fpsUnitFactor: Int
    override val lightCaps: LightCaps

    init {
        val raw = chars.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)?.toList().orEmpty()
        fpsUnitFactor = Brightness.fpsUnitFactor(raw.map { it.upper })
        lightCaps = capsOf(chars, fpsUnitFactor)
    }

    private var helper: SurfaceTextureHelper? = null
    private var observer: CapturerObserver? = null
    private var handler: Handler? = null

    // --- camera (handler) thread only ---
    private var running = false
    /** Incremented per start/stop; callbacks of an older start are ignored. */
    private var generation = 0
    private var startedReported = false
    private var firstFrameReported = false
    private var device: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var surface: Surface? = null

    @Volatile private var wanted: CameraTuning = Brightness.tuning(0, lightCaps)
    @Volatile override var appliedTuning: CameraTuning? = null
        private set
    /**
     * The last failure of this capturer was a refused capture session or request (speaks against
     * the capturer on this device), not a transient camera problem. Reset on every start.
     */
    @Volatile var lastFailureIncompatible = false
        private set
    /**
     * Open in progress: counted down when the device callback for it arrives (or the open threw).
     * [stopCapture] waits for it, so the CameraDevice of an open that completes after a stop is
     * still closed on a live camera thread (that thread ends when the SurfaceTextureHelper is
     * disposed, and a callback posted to a dead looper would be dropped with the camera held).
     */
    @Volatile private var pendingOpen: CountDownLatch? = null
    /** Capture size of the running session (stats), e.g. "640x480". */
    @Volatile var captureSize: String = "-"
        private set

    override fun initialize(helper: SurfaceTextureHelper, context: Context?, observer: CapturerObserver) {
        this.helper = helper
        this.observer = observer
        this.handler = helper.handler
    }

    override fun startCapture(width: Int, height: Int, framerate: Int) {
        val h = handler ?: throw IllegalStateException("not initialized")
        if (!h.post { startOnCameraThread(width, height) }) throw IllegalStateException("camera thread is gone")
    }

    override fun stopCapture() {
        val h = handler ?: return
        val done = CountDownLatch(1)
        if (!h.post { stopOnCameraThread(); done.countDown() }) return
        if (!done.await(STOP_WAIT_MS, TimeUnit.MILLISECONDS)) Log.w(TAG, "camera stop still running after $STOP_WAIT_MS ms")
        // An open that is still pending delivers its CameraDevice later: wait (bounded) for its
        // callback, which closes the stale device, while the camera thread is surely alive.
        val open = pendingOpen ?: return
        if (!open.await(STOP_WAIT_MS, TimeUnit.MILLISECONDS)) {
            Log.w(TAG, "camera open still pending after $STOP_WAIT_MS ms")
            DiagLog.log("CAMERA", "camera open did not complete within $STOP_WAIT_MS ms after stop")
        }
    }

    override fun changeCaptureFormat(width: Int, height: Int, framerate: Int) {
        stopCapture()
        startCapture(width, height, framerate)
    }

    override fun dispose() {
        stopCapture()
    }

    override fun isScreencast(): Boolean = false

    override fun applyTuning(tuning: CameraTuning) {
        wanted = tuning
        handler?.post { if (running && session != null) submitRequest() }
    }

    // --- camera thread ---

    @SuppressLint("MissingPermission") // the baby unit only starts with the CAMERA permission
    private fun startOnCameraThread(width: Int, height: Int) {
        if (running) return
        val helper = helper ?: return
        running = true
        val gen = ++generation
        startedReported = false
        firstFrameReported = false
        lastFailureIncompatible = false
        val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
        val sizes = map?.getOutputSizes(SurfaceTexture::class.java)?.map { it.width to it.height }.orEmpty()
        val (w, h) = Brightness.closestSize(sizes, width, height) ?: (width to height)
        captureSize = "${w}x$h"
        helper.setTextureSize(w, h)
        surface = Surface(helper.surfaceTexture)
        events.onCameraOpening(cameraId)
        val open = CountDownLatch(1)
        pendingOpen = open
        try {
            cm.openCamera(cameraId, deviceCallback(gen, open), handler)
        } catch (e: CameraAccessException) {
            openSettled(open)
            fail(gen, "openCamera: ${e.message}")
        } catch (e: SecurityException) {
            openSettled(open)
            fail(gen, "openCamera: ${e.message}")
        } catch (e: IllegalArgumentException) {
            openSettled(open)
            fail(gen, "openCamera: ${e.message}")
        }
    }

    /** The device callback of [open] arrived (or the open threw). Camera thread. */
    private fun openSettled(open: CountDownLatch) {
        open.countDown()
        if (pendingOpen === open) pendingOpen = null
    }

    private fun deviceCallback(gen: Int, open: CountDownLatch) = object : CameraDevice.StateCallback() {
        override fun onOpened(camera: CameraDevice) {
            openSettled(open)
            if (gen != generation || !running) {
                camera.close()
                return
            }
            device = camera
            val s = surface ?: return fail(gen, "no surface")
            try {
                @Suppress("DEPRECATION") // the List<Surface> variant is the one available since API 21
                camera.createCaptureSession(listOf(s), sessionCallback(gen), handler)
            } catch (e: CameraAccessException) {
                fail(gen, "createCaptureSession: ${e.message}")
            } catch (e: IllegalStateException) {
                fail(gen, "createCaptureSession: ${e.message}")
            } catch (e: IllegalArgumentException) {
                // The camera refuses our output surface: speaks against this capturer.
                fail(gen, "createCaptureSession: ${e.message}", incompatible = true)
            }
        }

        override fun onDisconnected(camera: CameraDevice) {
            openSettled(open)
            val current = gen == generation && running
            camera.close()
            if (device === camera) device = null
            if (current) {
                if (startedReported) events.onCameraDisconnected() else fail(gen, "camera disconnected while opening")
            }
        }

        override fun onError(camera: CameraDevice, error: Int) {
            openSettled(open)
            val current = gen == generation && running
            camera.close()
            if (device === camera) device = null
            if (current) {
                if (startedReported) events.onCameraError("camera device error $error") else fail(gen, "camera device error $error")
            }
        }

        override fun onClosed(camera: CameraDevice) {
            events.onCameraClosed()
        }
    }

    private fun sessionCallback(gen: Int) = object : CameraCaptureSession.StateCallback() {
        override fun onConfigured(s: CameraCaptureSession) {
            if (gen != generation || !running) {
                s.close()
                return
            }
            session = s
            helper?.startListening(frameSink)
            if (!submitRequest()) return
            startedReported = true
            observer?.onCapturerStarted(true)
        }

        override fun onConfigureFailed(s: CameraCaptureSession) {
            s.close()
            fail(gen, "capture session configuration failed", incompatible = true)
        }
    }

    /**
     * (Re)submits the repeating request with [wanted]. A request the camera rejects with the tuned
     * settings is retried once with the normal settings (some HALs refuse a scene mode or range),
     * so a brightness wish can never keep the camera from running. False = the camera failed.
     */
    private fun submitRequest(): Boolean {
        val d = device ?: return false
        val s = session ?: return false
        val t = wanted
        try {
            s.setRepeatingRequest(buildRequest(d, t), null, handler)
            setApplied(t)
            return true
        } catch (e: Exception) {
            if (e !is CameraAccessException && e !is IllegalStateException && e !is IllegalArgumentException) throw e
            val normal = Brightness.tuning(0, lightCaps)
            if (t != normal) {
                Log.w(TAG, "camera rejected the brightness settings $t, using the normal ones", e)
                DiagLog.log("CAMERA", "camera rejected brightness level ${t.level} (${e.javaClass.simpleName}); using normal exposure")
                try {
                    s.setRepeatingRequest(buildRequest(d, normal), null, handler)
                    // Still the asked level (so the parents see it confirmed), with what the
                    // camera really does: normal exposure (the parents show "camera at its limit").
                    setApplied(normal.copy(level = t.level))
                    return true
                } catch (e2: Exception) {
                    if (e2 !is CameraAccessException && e2 !is IllegalStateException && e2 !is IllegalArgumentException) throw e2
                }
            }
            // Even the normal request is refused: speaks against this capturer (a CameraAccessException
            // is the camera going away, which is transient).
            fail(generation, "setRepeatingRequest: ${e.message}", incompatible = e !is CameraAccessException)
            return false
        }
    }

    private fun setApplied(t: CameraTuning) {
        val changed = appliedTuning != t
        appliedTuning = t
        if (changed) tuningListener?.onTuningApplied(t)
    }

    private fun buildRequest(d: CameraDevice, t: CameraTuning): CaptureRequest {
        val b = d.createCaptureRequest(CameraDevice.TEMPLATE_RECORD)
        // Exactly a range the camera listed, in its own units (never a rounded one).
        t.fps?.let {
            val (lo, hi) = it.cameraUnits(fpsUnitFactor)
            b.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, Range(lo, hi))
        }
        // Auto exposure, never with flash: the torch/flash must never light up the baby's room.
        b.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
        b.set(CaptureRequest.FLASH_MODE, CaptureRequest.FLASH_MODE_OFF)
        b.set(CaptureRequest.CONTROL_AE_LOCK, false)
        if (lightCaps.compMax > 0 || lightCaps.compMin < 0) {
            b.set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, t.compSteps.coerceIn(lightCaps.compMin, lightCaps.compMax))
        }
        if (t.night) {
            b.set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_USE_SCENE_MODE)
            b.set(CaptureRequest.CONTROL_SCENE_MODE, CaptureRequest.CONTROL_SCENE_MODE_NIGHT)
        } else {
            b.set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
        }
        val af = chars.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES)
        if (af?.contains(CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO) == true) {
            b.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO)
        }
        // Like WebRTC: optical stabilisation if available (helps long exposures), else no video stabilisation.
        val ois = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION)
        if (ois?.contains(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_ON) == true) {
            b.set(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE, CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_ON)
            b.set(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE, CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_OFF)
        }
        surface?.let { b.addTarget(it) }
        return b.build()
    }

    /** Same frame handling as WebRTC's Camera2Session. */
    private val frameSink = VideoSink { frame ->
        if (!running) return@VideoSink
        if (!firstFrameReported) {
            firstFrameReported = true
            events.onFirstFrameAvailable()
        }
        val buffer = frame.buffer as? TextureBufferImpl ?: return@VideoSink
        // Undo the mirror the OS applies for the front camera, and the sensor orientation (it is
        // reported as the frame rotation instead; the controller rewrites that to landscape).
        val m = Matrix()
        m.preTranslate(0.5f, 0.5f)
        if (frontFacing) m.preScale(-1f, 1f)
        m.preRotate(-sensorOrientation.toFloat())
        m.preTranslate(-0.5f, -0.5f)
        val modified = VideoFrame(buffer.applyTransformMatrix(m, buffer.width, buffer.height), sensorOrientation, frame.timestampNs)
        observer?.onFrameCaptured(modified)
        modified.release()
    }

    /** A failure of the start [gen]: report it like WebRTC does and free the camera. */
    private fun fail(gen: Int, msg: String, incompatible: Boolean = false) {
        if (gen != generation || !running) return
        Log.w(TAG, "camera $cameraId: $msg")
        lastFailureIncompatible = incompatible
        val wasStarted = startedReported
        closeCamera()
        running = false
        if (wasStarted) events.onCameraError(msg) else observer?.onCapturerStarted(false)
    }

    private fun stopOnCameraThread() {
        if (!running) return
        running = false
        generation++
        val wasStarted = startedReported
        closeCamera()
        if (wasStarted) observer?.onCapturerStopped()
    }

    private fun closeCamera() {
        try {
            helper?.stopListening()
        } catch (e: RuntimeException) {
            Log.w(TAG, "stopListening failed", e)
        }
        try {
            session?.close()
        } catch (e: RuntimeException) {
            Log.w(TAG, "session close failed", e)
        }
        session = null
        try {
            device?.close()
        } catch (e: RuntimeException) {
            Log.w(TAG, "device close failed", e)
        }
        device = null
        surface?.release()
        surface = null
        appliedTuning = null
        startedReported = false
    }

    companion object {
        private const val TAG = "LightCamera2"
        private const val STOP_WAIT_MS = 3_000L

        /** Brightness capabilities of a Camera2 camera. */
        fun capsOf(chars: CameraCharacteristics, fpsUnitFactor: Int): LightCaps {
            val comp = chars.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE)
            val step = chars.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_STEP)
            val ranges = chars.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)?.toList().orEmpty()
            return LightCaps(
                compMin = comp?.lower ?: 0,
                compMax = comp?.upper ?: 0,
                compStepEv = step?.toDouble()?.takeIf { it.isFinite() && it > 0 } ?: 0.0,
                fpsRanges = ranges.map { FpsRange.ofCamera(it.lower, it.upper, fpsUnitFactor) },
                // Never use the camera's night scene mode: with CONTROL_MODE_USE_SCENE_MODE the
                // camera ignores the exposure compensation, so the picture got DARKER than on
                // level 4 (measured on a Pixel 3: luma 153 -> 80).
                nightScene = false,
            )
        }
    }
}
