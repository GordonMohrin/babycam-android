package de.mohrin.babyphone.parent

import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.os.SystemClock
import android.util.Log
import de.mohrin.babyphone.motion.LumaCapture
import de.mohrin.babyphone.motion.LumaCopy
import de.mohrin.babyphone.motion.MotionConfig
import de.mohrin.babyphone.motion.MotionFrameGate
import de.mohrin.babyphone.motion.MotionMonitor
import org.webrtc.VideoFrame
import org.webrtc.VideoSink
import java.util.concurrent.atomic.AtomicLong

/**
 * Third sink on the remote video track of the parent unit (next to the renderer proxy and the
 * look-back recorder): feeds the motion alert.
 *
 * Normally it takes its frames from the look-back recorder's I420 copy ([offerI420]), so the
 * decoder's texture is read back only once per frame. Only while no such copy arrives (look-back
 * off or busy) does [onFrame] copy by itself. Either way, on the delivering (decoder) thread it
 * only: returns at once while the alert is off ([MotionMonitor.wantsFrames]); throttles to one
 * frame per [MotionConfig.ANALYSIS_INTERVAL_MS] with at most one analysis in flight
 * ([MotionFrameGate]); copies the luma plane at the capture size ([LumaCapture]) and releases
 * every intermediate buffer before returning. The frame itself is never retained.
 * The analysis runs on its own background-priority thread. Never blocks, never throws.
 */
class MotionSink(
    private val monitor: MotionMonitor,
    private val clock: () -> Long = { SystemClock.elapsedRealtime() },
) : VideoSink {
    private val gate = MotionFrameGate()
    private val thread = HandlerThread("motion-analysis", Process.THREAD_PRIORITY_BACKGROUND).apply { start() }
    private val handler = Handler(thread.looper)
    @Volatile private var released = false

    private val analysed = AtomicLong(0)
    private val failures = AtomicLong(0)
    /** Smoothed time of the copy on the decoder thread / of the analysis, ms. */
    @Volatile var copyMs = -1.0
        private set
    @Volatile var analyseMs = -1.0
        private set

    /** Bulk-read buffer for the Y plane, per delivering thread: fits a 640x480 plane with a stride up to 1024 (larger planes get a temporary array). */
    private val scratch = object : ThreadLocal<ByteArray>() {
        override fun initialValue() = ByteArray(1024 * 480)
    }
    /** Raw Y plane taken from the look-back's copy, reused (written on the delivering thread only while the gate is held). */
    @Volatile private var planeCopy: ByteArray? = null
    private val tapCopies = AtomicLong(0)
    private val ownCopies = AtomicLong(0)
    /** When the look-back recorder last offered a copy ([offerI420]), -1 never. */
    @Volatile private var lastTapAt = -1L

    val analysedFrames: Long get() = analysed.get()
    /** Frames taken from the look-back recorder's copy / copied by this sink itself. */
    val tapCopyCount: Long get() = tapCopies.get()
    val ownCopyCount: Long get() = ownCopies.get()
    val droppedBusy: Long get() = gate.droppedBusy
    val failureCount: Long get() = failures.get()

    /**
     * Delivering thread, from [de.mohrin.babyphone.lookback.LookbackRecorder.i420Tap]: the
     * look-back recorder's own I420 copy of the frame (CPU memory). Taking the luma from it costs
     * well under a millisecond, while a second texture readback of the hardware decoder's frame
     * at another size costs ~20 ms on the delivering thread (the GPU converter switches sizes).
     * The buffer is only read here, never kept or released.
     */
    fun offerI420(i420: VideoFrame.I420Buffer, rotation: Int, sourceWidth: Int, sourceHeight: Int) {
        if (released || !monitor.wantsFrames) return
        val at = clock()
        lastTapAt = at
        if (!gate.tryAcquire(at)) return
        var handedOver = false
        try {
            val t0 = SystemClock.elapsedRealtimeNanos()
            val w = i420.width
            val h = i420.height
            val stride = i420.strideY
            val y = i420.dataY
            val len = stride * (h - 1) + w
            if (w < 1 || h < 1 || stride < w || y.remaining() < len) return
            // Only a bulk read here; the box sampling runs on the analysis thread. The gate lets
            // one analysis be in flight, so the one plane array is never written while read.
            val plane = planeCopy?.takeIf { it.size >= len } ?: ByteArray(len).also { planeCopy = it }
            y.duplicate().get(plane, 0, len)
            copyMs = smooth(copyMs, (SystemClock.elapsedRealtimeNanos() - t0) / 1e6)
            tapCopies.incrementAndGet()
            handedOver = try {
                handler.post {
                    val c = try {
                        LumaCapture.fromYPlane(plane, w, h, stride, rotation)
                    } catch (t: Throwable) {
                        null
                    }
                    if (c == null) {
                        failures.incrementAndGet()
                        gate.release()
                    } else {
                        analyse(LumaCopy(c.width, c.height, c.y, c.rotation, sourceWidth, sourceHeight), at)
                    }
                }
            } catch (e: RuntimeException) {
                false
            }
        } catch (t: Throwable) {
            failures.incrementAndGet()
            Log.w(TAG, "motion copy from look-back failed", t)
        } finally {
            if (!handedOver) gate.release()
        }
    }

    override fun onFrame(frame: VideoFrame) {
        if (released || !monitor.wantsFrames) return
        val at = clock()
        // The look-back recorder supplies copies (see offerI420): copy here only when it has not
        // for a while (look-back off, or its encoder busy), so the alert never goes blind.
        val tap = lastTapAt
        if (tap >= 0 && at - tap < OWN_COPY_AFTER_MS) return
        if (!gate.tryAcquire(at)) return
        var handedOver = false
        try {
            val t0 = SystemClock.elapsedRealtimeNanos()
            val copy = copyLuma(frame) ?: return
            ownCopies.incrementAndGet()
            copyMs = smooth(copyMs, (SystemClock.elapsedRealtimeNanos() - t0) / 1e6)
            handedOver = try {
                handler.post { analyse(copy, at) }
            } catch (e: RuntimeException) {
                false
            }
        } catch (t: Throwable) {
            // Never let the motion alert hurt the live picture or monitoring.
            failures.incrementAndGet()
            Log.w(TAG, "motion frame copy failed", t)
        } finally {
            if (!handedOver) gate.release()
        }
    }

    /** Decoder thread: scaled luma copy; [frame] stays owned by the caller (not retained). */
    private fun copyLuma(frame: VideoFrame): LumaCopy? {
        val buf = frame.buffer
        val sw = buf.width
        val sh = buf.height
        if (sw <= 0 || sh <= 0) return null
        val (w, h) = LumaCapture.lumaFit(sw, sh)
        val i420 = if (w == sw && h == sh) {
            buf.toI420()
        } else {
            val scaled = buf.cropAndScale(0, 0, sw, sh, w, h)
            try {
                scaled.toI420()
            } finally {
                scaled.release()
            }
        }
        if (i420 == null) {
            failures.incrementAndGet()
            return null
        }
        try {
            val c = LumaCapture.fromYPlane(i420.dataY, i420.width, i420.height, i420.strideY, frame.rotation, scratch = scratch.get()) ?: return null
            return LumaCopy(c.width, c.height, c.y, c.rotation, sw, sh)
        } finally {
            i420.release()
        }
    }

    /** Analysis thread. */
    private fun analyse(copy: LumaCopy, at: Long) {
        val t0 = SystemClock.elapsedRealtimeNanos()
        try {
            if (released) return
            monitor.submit(copy, at)
            analysed.incrementAndGet()
            analyseMs = smooth(analyseMs, (SystemClock.elapsedRealtimeNanos() - t0) / 1e6)
        } catch (t: Throwable) {
            failures.incrementAndGet()
            Log.w(TAG, "motion analysis failed", t)
        } finally {
            gate.release()
        }
    }

    /** New PeerConnection: the next frame is taken at once. */
    fun reset() = gate.reset()

    /** Service end: the analysis thread ends. */
    fun release() {
        released = true
        thread.quitSafely()
    }

    private fun smooth(avg: Double, ms: Double): Double = if (avg < 0) ms else avg * 0.9 + ms * 0.1

    companion object {
        private const val TAG = "MotionSink"
        /** No look-back copy for this long: copy the frame here instead. */
        const val OWN_COPY_AFTER_MS = 3 * MotionConfig.ANALYSIS_INTERVAL_MS
    }
}
