package de.mohrin.babyphone.lookback

import android.graphics.ImageFormat
import android.graphics.Rect
import android.graphics.YuvImage
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.os.SystemClock
import android.util.Log
import org.webrtc.VideoFrame
import org.webrtc.VideoSink
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Second sink on the remote video track of the parent unit: keeps the last minute of the
 * picture as JPEGs in memory (never on disk) for the look-back.
 *
 * The decoder's frame is never held beyond [onFrame]: a hardware decoder delivers texture frames
 * and cannot output the next picture while an earlier texture is still referenced, so holding it
 * across a thread hop would tie the LIVE picture to the scheduling of a background thread. So
 * [onFrame] rate-limits (10 fps), drops the frame if the encoder is still busy with the previous
 * one, and otherwise copies it synchronously on the delivering thread (cropAndScale to at most
 * 640x480 -> toI420 -> NV21 into the one reused array) and lets go of it at once - it never calls
 * retain(). Only the JPEG compression (quality 70) of that private copy runs on the
 * background-priority encoder thread. All state is guarded by one lock; every public method is
 * thread-safe and cheap.
 */
class LookbackRecorder(
    maxBytes: Long,
    private val clock: () -> Long = { SystemClock.elapsedRealtime() },
    private val wallClock: () -> Long = { System.currentTimeMillis() },
) : VideoSink {
    private val lock = Any()
    private val timeline = LookbackTimeline(Lookback.MAX_BACK_MS, maxBytes)
    val capBytes: Long = maxBytes
    private val gate = FrameRateGate()
    private val busy = AtomicBoolean(false)
    private val thread = HandlerThread("lookback-enc", Process.THREAD_PRIORITY_BACKGROUND).apply { start() }
    private val handler = Handler(thread.looper)
    @Volatile private var released = false
    /** Incremented by [clear]: frames encoded for an older generation are thrown away. */
    @Volatile private var generation = 0
    private var nextId = 0L

    /** Recording on/off (audio-only, low memory). Frames in flight while off are discarded. */
    @Volatile var enabled = false
        set(v) {
            if (field && !v) markBreak()
            field = v
        }

    /**
     * Called on the delivering thread with every I420 copy this recorder makes (at most 10 per
     * second, up to 640x480), before that copy is released: lets the motion alert reuse it
     * instead of reading the decoder's texture a second time. Must not keep or release the buffer.
     * Arguments: buffer, frame rotation, decoded width, decoded height.
     */
    @Volatile var i420Tap: ((VideoFrame.I420Buffer, Int, Int, Int) -> Unit)? = null

    // Encoder thread, plus [onFrame] while it holds [busy] (busy hands the array back and forth).
    private val jpegOut = ByteArrayOutputStream(64 * 1024)
    private var nv21: ByteArray? = null

    // Counters for the stats line
    private val dropped = AtomicLong(0)
    private val encoded = AtomicLong(0)
    private val failures = AtomicLong(0)
    /** Smoothed time per frame on the encoder thread (JPEG), ms. */
    @Volatile private var encodeMsAvg = -1.0
    /** Smoothed time per frame of the synchronous copy in [onFrame] (on the delivering thread), ms. */
    @Volatile private var copyMsAvg = -1.0
    /** Mean luma (0..255) of the last stored frame as received (before any display gain), -1 none. */
    @Volatile var lastLuma = -1
        private set

    override fun onFrame(frame: VideoFrame) {
        if (!enabled || released) return
        val at = clock()
        if (!gate.accept(at)) return
        if (!busy.compareAndSet(false, true)) {
            dropped.incrementAndGet()
            return
        }
        var handedOver = false
        try {
            val gen = generation
            val wall = wallClock()
            val copyStart = SystemClock.elapsedRealtimeNanos()
            val copy = copyToNv21(frame) ?: return
            copyMsAvg = smooth(copyMsAvg, (SystemClock.elapsedRealtimeNanos() - copyStart) / 1e6)
            handedOver = try {
                handler.post { encode(copy, at, wall, gen) }
            } catch (e: RuntimeException) {
                false
            }
        } catch (t: Throwable) {
            // Never let the look-back hurt monitoring (or the live picture): count it and go on.
            failures.incrementAndGet()
            Log.w(TAG, "look-back frame copy failed", t)
        } finally {
            if (!handedOver) busy.set(false)
        }
    }

    /** Private copy of one frame, made while the caller still owns [frame]. */
    private class Nv21Copy(val data: ByteArray, val width: Int, val height: Int, val rotation: Int)

    /**
     * Delivering thread, holding [busy]. Converts [frame] (not retained: the caller keeps
     * ownership and releases it after onFrame) into the reused NV21 array; every intermediate
     * buffer is released before returning. Null = nothing to store.
     */
    private fun copyToNv21(frame: VideoFrame): Nv21Copy? {
        val buf = frame.buffer
        val (w, h) = LookbackPolicy.fitSize(buf.width, buf.height)
        if (w <= 0 || h <= 0) return null
        val i420 = if (w == buf.width && h == buf.height) {
            buf.toI420()
        } else {
            val scaled = buf.cropAndScale(0, 0, buf.width, buf.height, w, h)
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
            i420Tap?.let { tap ->
                try {
                    tap(i420, frame.rotation, buf.width, buf.height)
                } catch (t: Throwable) {
                    Log.w(TAG, "i420 tap failed", t)
                }
            }
            val fw = i420.width and 1.inv()
            val fh = i420.height and 1.inv()
            if (fw <= 0 || fh <= 0) return null
            val size = Yuv.nv21Size(fw, fh)
            val out = nv21?.takeIf { it.size == size } ?: ByteArray(size).also { nv21 = it }
            Yuv.i420ToNv21(i420.dataY, i420.strideY, i420.dataU, i420.strideU, i420.dataV, i420.strideV, fw, fh, out)
            return Nv21Copy(out, fw, fh, frame.rotation)
        } finally {
            // A software decoder's I420 buffer (toI420 = the same buffer, retained) goes back now too.
            i420.release()
        }
    }

    /** Encoder thread: JPEG of the private copy. Clears [busy] when done. */
    private fun encode(copy: Nv21Copy, at: Long, wall: Long, gen: Int) {
        val start = SystemClock.elapsedRealtime()
        try {
            if (!enabled || released || gen != generation) return
            val fw = copy.width
            val fh = copy.height
            jpegOut.reset()
            if (!YuvImage(copy.data, ImageFormat.NV21, fw, fh, null).compressToJpeg(Rect(0, 0, fw, fh), Lookback.JPEG_QUALITY, jpegOut)) {
                failures.incrementAndGet()
                return
            }
            lastLuma = Yuv.meanLuma(copy.data, fw, fh)
            val jpeg = jpegOut.toByteArray()
            synchronized(lock) {
                if (enabled && !released && gen == generation) {
                    timeline.add(LookbackFrame(nextId++, at, wall, jpeg, fw, fh, copy.rotation), clock())
                }
            }
            encoded.incrementAndGet()
            encodeMsAvg = smooth(encodeMsAvg, (SystemClock.elapsedRealtime() - start).toDouble())
        } catch (t: Throwable) {
            // Never let the look-back hurt monitoring: count it and go on.
            failures.incrementAndGet()
            Log.w(TAG, "look-back frame failed", t)
        } finally {
            busy.set(false)
        }
    }

    private fun smooth(avg: Double, ms: Double): Double = if (avg < 0) ms else avg * 0.9 + ms * 0.1

    /** UI snapshot (also ends a replay that reached the live edge). */
    fun view(mode: LookbackMode): LookbackView = synchronized(lock) {
        if (released) LookbackView.OFF else timeline.view(clock(), wallClock(), mode)
    }

    /** "−10 s". Returns the new delay behind live in ms, or -1 if it could not go back. */
    fun jumpBack(): Long = jump(-Lookback.STEP_MS)

    /** "−10/−5/+5/+10 s". Returns the new delay behind live in ms (0 = live again), or -1 if not possible. */
    fun jump(deltaMs: Long): Long = synchronized(lock) {
        val now = clock()
        if (released || !timeline.jump(now, deltaMs)) -1L else timeline.cursor.delayMs(now)
    }

    /** Seek to the moment [toMs] (this recorder's clock). Returns the new delay behind live in ms, or -1 if not possible. */
    fun seek(toMs: Long): Long = synchronized(lock) {
        val now = clock()
        if (released || !timeline.seekTo(now, toMs)) -1L else timeline.cursor.delayMs(now)
    }

    /** Back to live; true if a replay was running. */
    fun goLive(): Boolean = synchronized(lock) {
        val was = !timeline.cursor.isLive
        timeline.goLive()
        was
    }

    /** Prune + auto-return; true if the replay just reached the live edge. */
    fun tick(): Boolean = synchronized(lock) { timeline.tick(clock()) }

    /** A discontinuity (new PeerConnection, recording paused): the last frame ends here. */
    fun markBreak() = synchronized(lock) { timeline.buffer.markBreak(clock()) }

    /** Drops everything (stop, other baby unit, low memory). */
    fun clear() = synchronized(lock) {
        generation++
        timeline.clear()
    }

    fun stats(): LookbackStats = synchronized(lock) {
        val now = clock()
        val pos = timeline.cursor.position(now)
        val shown = if (timeline.cursor.isLive) null else timeline.buffer.frameAt(pos)
        LookbackStats(
            bufferedMs = timeline.earliest(now)?.let { now - it } ?: 0L,
            frames = timeline.buffer.size,
            bytes = timeline.buffer.totalBytes,
            posMs = timeline.cursor.delayMs(now),
            inGap = !timeline.cursor.isLive && shown == null,
            shownFrameId = shown?.id ?: -1L,
            encoded = encoded.get(),
            dropped = dropped.get(),
            failures = failures.get(),
            encodeMs = encodeMsAvg,
            copyMs = copyMsAvg,
            autoReturns = timeline.autoReturns,
        )
    }

    /** Service end: everything is dropped and the encoder thread ends. */
    fun release() {
        released = true
        enabled = false
        clear()
        thread.quitSafely()
    }

    companion object {
        private const val TAG = "Lookback"
    }
}

data class LookbackStats(
    val bufferedMs: Long,
    val frames: Int,
    val bytes: Long,
    val posMs: Long,
    val inGap: Boolean,
    /** Id of the buffered frame the replay shows now (ids grow by one per stored frame), -1 live/gap. */
    val shownFrameId: Long,
    val encoded: Long,
    val dropped: Long,
    val failures: Long,
    val encodeMs: Double,
    /** Smoothed time of the synchronous frame copy on the delivering (decoder/render) thread, ms. */
    val copyMs: Double,
    val autoReturns: Int,
)
