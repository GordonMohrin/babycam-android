package de.mohrin.babyphone.lookback

import android.content.ComponentCallbacks2
import java.nio.ByteBuffer

/*
 * Look-back on the parent unit: the last minute of the received PICTURE (never the sound) is kept
 * in memory as JPEGs, so the parent can jump back 10 s at a time and watch what just happened.
 * Everything in this file is pure Kotlin with an injected clock (unit-tested); the Android parts
 * (frame sink, JPEG encoder thread) are in LookbackRecorder.kt.
 *
 * Times are elapsedRealtime milliseconds ("now"); wall-clock times only label positions.
 */

/** One buffered picture. [jpeg] is never written to disk. */
class LookbackFrame(
    val id: Long,
    /** elapsedRealtime when the frame reached this phone. */
    val atMs: Long,
    /** Wall-clock time of the same moment (for the HH:MM:SS label). */
    val wallMs: Long,
    val jpeg: ByteArray,
    val width: Int,
    val height: Int,
    /** Rotation to apply when showing it (the frame's WebRTC rotation: 0/90/180/270). */
    val rotation: Int,
) {
    val bytes: Int get() = jpeg.size
}

/** Whether the parent unit currently records the look-back buffer. */
enum class LookbackMode {
    /** Recording. */
    ON,
    /** Audio-only mode: no picture, nothing is recorded. */
    AUDIO_ONLY,
    /** The system reported low memory: the buffer was dropped and recording pauses for a while. */
    LOW_MEMORY,
    /** Service not running. */
    OFF,
}

/**
 * Ring buffer of frames, bounded by time ([maxAgeMs], plus the one frame that still covers the
 * oldest reachable moment) AND by bytes ([maxBytes]: the oldest frames are dropped first).
 * Discontinuities (a new PeerConnection, recording paused) are recorded as breaks, so the frame
 * before a break is never stretched over the gap.
 */
class LookbackBuffer(
    val maxAgeMs: Long = Lookback.MAX_BACK_MS,
    val maxBytes: Long = LookbackPolicy.DEFAULT_MAX_BYTES,
) {
    private val frames = ArrayList<LookbackFrame>()
    private val breaks = ArrayList<Long>()

    var totalBytes = 0L
        private set
    val size: Int get() = frames.size
    val isEmpty: Boolean get() = frames.isEmpty()
    val oldestAt: Long? get() = frames.firstOrNull()?.atMs
    val newestAt: Long? get() = frames.lastOrNull()?.atMs

    /** Adds a frame (must not be older than the newest one). False if it was not taken. */
    fun add(frame: LookbackFrame, nowMs: Long): Boolean {
        if (frame.bytes <= 0 || frame.bytes > maxBytes) return false
        val newest = newestAt
        if (newest != null && frame.atMs < newest) return false
        frames += frame
        totalBytes += frame.bytes
        prune(nowMs)
        return true
    }

    /** A discontinuity at [atMs]: no earlier frame covers any moment from here on. */
    fun markBreak(atMs: Long) {
        if (breaks.isEmpty() || breaks.last() < atMs) breaks += atMs
    }

    /** Drops what is too old, then the oldest frames until the byte cap holds. */
    fun prune(nowMs: Long) {
        val cutoff = nowMs - maxAgeMs
        // Keep at most one frame before the cutoff: it still shows the picture AT the cutoff.
        var drop = 0
        while (frames.size - drop >= 2 && frames[drop + 1].atMs <= cutoff) drop++
        if (frames.size - drop == 1 && frames[drop].atMs < cutoff - Lookback.GAP_MS) drop++
        removeFirst(drop)
        var n = 0
        var bytes = totalBytes
        while (bytes > maxBytes && n < frames.size) {
            bytes -= frames[n].bytes
            n++
        }
        removeFirst(n)
        val keepFrom = frames.firstOrNull()?.atMs ?: cutoff
        breaks.removeAll { it < keepFrom && it < cutoff }
    }

    private fun removeFirst(n: Int) {
        if (n <= 0) return
        for (i in 0 until n) totalBytes -= frames[i].bytes
        frames.subList(0, n).clear()
    }

    fun clear() {
        frames.clear()
        breaks.clear()
        totalBytes = 0L
    }

    /**
     * The picture to show for moment [posMs]: the newest frame at or before it, unless it is
     * older than [Lookback.GAP_MS] or a break lies between it and [posMs] (then null = "no
     * picture in this stretch").
     */
    fun frameAt(posMs: Long): LookbackFrame? {
        var lo = 0
        var hi = frames.size - 1
        var idx = -1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (frames[mid].atMs <= posMs) {
                idx = mid
                lo = mid + 1
            } else {
                hi = mid - 1
            }
        }
        if (idx < 0) return null
        val f = frames[idx]
        if (posMs - f.atMs > Lookback.GAP_MS) return null
        if (breaks.any { it > f.atMs && it <= posMs }) return null
        return f
    }
}

/**
 * Replay position. Live, or replaying from an anchor at normal speed: position = anchor + time
 * since the jump. The replay ends at [endAtMs] (the moment of the last "−10 s" tap, i.e. what
 * was live when the user looked back) and then returns to live by itself.
 */
class LookbackCursor {
    var isLive = true
        private set
    private var anchorPosMs = 0L
    private var anchorAtMs = 0L
    var endAtMs = 0L
        private set

    fun position(nowMs: Long): Long = if (isLive) nowMs else anchorPosMs + (nowMs - anchorAtMs)

    /** How far behind live the shown picture is (0 = live). */
    fun delayMs(nowMs: Long): Long = if (isLive) 0L else nowMs - position(nowMs)

    fun seek(targetMs: Long, nowMs: Long) {
        isLive = false
        anchorPosMs = targetMs
        anchorAtMs = nowMs
        endAtMs = nowMs
    }

    fun goLive() {
        isLive = true
    }

    /** True if the replay just reached its end and switched back to live. */
    fun update(nowMs: Long): Boolean {
        if (!isLive && position(nowMs) >= endAtMs) {
            isLive = true
            return true
        }
        return false
    }
}

/** What the UI shows (a snapshot; [frame] is null while live or in a gap). */
data class LookbackView(
    val live: Boolean,
    /** ms behind live, 0 = live (stats field lookbackPosMs). */
    val delayMs: Long,
    /** Wall-clock time of the shown moment (also in gaps). */
    val positionWallMs: Long,
    val frame: LookbackFrame?,
    /** Replaying, but no picture exists for this moment (reconnect, audio-only, stall). */
    val inGap: Boolean,
    /** How far back the buffer reaches (0 = nothing buffered). */
    val bufferedMs: Long,
    val canJumpBack: Boolean,
    /** "+5 s" / "+10 s" possible (only while looking back). */
    val canJumpForward: Boolean = false,
    /** Position within the buffered span: 0 = oldest, 1 = live. */
    val progress: Float,
    /** ms until the replay returns to live by itself (0 while live). */
    val remainingMs: Long,
    val frames: Int,
    val bytes: Long,
    val mode: LookbackMode = LookbackMode.ON,
) {
    /**
     * What the screen polls: while live only coarse values (whole buffered seconds, no clock,
     * no counters), so equal snapshots compare equal and the UI recomposes about once per second
     * instead of on every poll. A replay keeps every field (the picture and progress move).
     */
    fun forUi(): LookbackView = if (!live) this else copy(
        delayMs = 0, positionWallMs = 0, frame = null, inGap = false,
        bufferedMs = bufferedMs / 1000 * 1000, progress = 1f, remainingMs = 0, frames = 0, bytes = 0,
    )

    companion object {
        val OFF = LookbackView(
            live = true, delayMs = 0, positionWallMs = 0, frame = null, inGap = false, bufferedMs = 0,
            canJumpBack = false, progress = 1f, remainingMs = 0, frames = 0, bytes = 0, mode = LookbackMode.OFF,
        )
    }
}

/** Buffer + cursor + the seek rules. Not thread-safe: the recorder guards it with one lock. */
class LookbackTimeline(
    maxAgeMs: Long = Lookback.MAX_BACK_MS,
    maxBytes: Long = LookbackPolicy.DEFAULT_MAX_BYTES,
) {
    val buffer = LookbackBuffer(maxAgeMs, maxBytes)
    val cursor = LookbackCursor()
    /** Replays that ended by reaching the live edge. */
    var autoReturns = 0
        private set

    /** Oldest moment a jump may go to, null if nothing is buffered. */
    fun earliest(nowMs: Long): Long? {
        val oldest = buffer.oldestAt ?: return null
        return maxOf(oldest, nowMs - Lookback.MAX_BACK_MS)
    }

    fun add(frame: LookbackFrame, nowMs: Long): Boolean = buffer.add(frame, nowMs)

    fun canJumpBack(nowMs: Long): Boolean {
        val e = earliest(nowMs) ?: return false
        return cursor.position(nowMs) - e >= Lookback.MIN_JUMP_MS
    }

    /**
     * "−10 s": 10 s back from the CURRENT position (live or replay), clamped to the oldest
     * buffered moment and to 60 s behind live. False if it cannot go back (nothing buffered,
     * already at the start).
     */
    fun jumpBack(nowMs: Long): Boolean = jump(nowMs, -Lookback.STEP_MS)

    /** "+5 s" / "+10 s" are possible only while looking back. */
    fun canJumpForward(): Boolean = !cursor.isLive

    /**
     * "−10 s", "−5 s", "+5 s", "+10 s" from the CURRENT position. Back: clamped to the oldest
     * buffered moment and to 60 s behind live (false if it cannot go back). Forward: only while
     * looking back; landing closer than [Lookback.MIN_JUMP_MS] to live (or past it) goes live.
     */
    fun jump(nowMs: Long, deltaMs: Long): Boolean {
        tick(nowMs)
        if (deltaMs == 0L) return false
        if (deltaMs < 0) {
            if (!canJumpBack(nowMs)) return false
            val e = earliest(nowMs) ?: return false
            cursor.seek(maxOf(cursor.position(nowMs) + deltaMs, e), nowMs)
            return true
        }
        if (!canJumpForward()) return false
        val target = cursor.position(nowMs) + deltaMs
        if (nowMs - target < Lookback.MIN_JUMP_MS) cursor.goLive() else cursor.seek(target, nowMs)
        return true
    }

    /**
     * Seek to the moment [targetMs] (same clock as [nowMs]), e.g. a few seconds before a motion
     * event: clamped to the oldest buffered moment (and 60 s behind live). Landing closer than
     * [Lookback.MIN_JUMP_MS] to live goes live. False if nothing is buffered.
     */
    fun seekTo(nowMs: Long, targetMs: Long): Boolean {
        tick(nowMs)
        val e = earliest(nowMs) ?: return false
        val t = maxOf(targetMs, e)
        if (nowMs - t < Lookback.MIN_JUMP_MS) cursor.goLive() else cursor.seek(t, nowMs)
        return true
    }

    fun goLive() = cursor.goLive()

    /** Prunes and ends a replay that reached the live edge. True if it just returned to live. */
    fun tick(nowMs: Long): Boolean {
        buffer.prune(nowMs)
        if (!cursor.isLive) {
            val e = earliest(nowMs)
            // The buffer was emptied under the replay (cleared, byte cap): nothing to show.
            if (e == null) {
                cursor.goLive()
                return false
            }
        }
        val returned = cursor.update(nowMs)
        if (returned) autoReturns++
        return returned
    }

    fun clear() {
        buffer.clear()
        cursor.goLive()
    }

    fun view(nowMs: Long, wallNowMs: Long, mode: LookbackMode = LookbackMode.ON): LookbackView {
        tick(nowMs)
        val pos = cursor.position(nowMs)
        val live = cursor.isLive
        val e = earliest(nowMs)
        val buffered = if (e == null) 0L else (nowMs - e).coerceAtLeast(0L)
        val frame = if (live) null else buffer.frameAt(pos)
        val progress = when {
            live || buffered <= 0L -> 1f
            else -> ((pos - e!!).toFloat() / buffered).coerceIn(0f, 1f)
        }
        return LookbackView(
            live = live,
            delayMs = cursor.delayMs(nowMs),
            positionWallMs = wallNowMs - (nowMs - pos),
            frame = frame,
            inGap = !live && frame == null,
            bufferedMs = buffered,
            canJumpBack = canJumpBack(nowMs),
            canJumpForward = canJumpForward(),
            progress = progress,
            remainingMs = if (live) 0L else (cursor.endAtMs - pos).coerceAtLeast(0L),
            frames = buffer.size,
            bytes = buffer.totalBytes,
            mode = mode,
        )
    }
}

object Lookback {
    /** One tap goes this far back. */
    const val STEP_MS = 10_000L
    /** The short step ("−5 s", "+5 s"). */
    const val SHORT_STEP_MS = 5_000L
    /** At most this far behind live; also the time bound of the buffer. */
    const val MAX_BACK_MS = 60_000L
    /** A frame older than this at a position means "no picture in this stretch". */
    const val GAP_MS = 2_000L
    /** "−10 s" is offered only if it can go at least this far back. */
    const val MIN_JUMP_MS = 1_000L
    /** At most 10 frames per second are buffered. */
    const val FRAME_INTERVAL_MS = 100L
    const val JPEG_QUALITY = 70
    const val MAX_LONG_SIDE = 640
    const val MAX_SHORT_SIDE = 480
}

/**
 * Lets through at most one frame per [intervalMs] on average (a 15 fps stream gives 10 fps, not
 * 7.5: the schedule advances by the interval instead of restarting at every accepted frame).
 */
class FrameRateGate(private val intervalMs: Long = Lookback.FRAME_INTERVAL_MS) {
    private var nextAt = Long.MIN_VALUE

    fun accept(nowMs: Long): Boolean {
        if (nextAt != Long.MIN_VALUE && nowMs < nextAt) return false
        nextAt = if (nextAt == Long.MIN_VALUE || nowMs - nextAt > intervalMs) nowMs + intervalMs else nextAt + intervalMs
        return true
    }
}

object LookbackPolicy {
    /** Hard cap of the buffer (a 640x480 JPEG at quality 70 is ~20-50 KB: 600 frames fit easily). */
    const val DEFAULT_MAX_BYTES = 48L * 1024 * 1024
    private const val MIN_BYTES = 4L * 1024 * 1024
    /** After a low-memory callback the buffer stays off this long. */
    const val LOW_MEMORY_PAUSE_MS = 120_000L

    /** At most 48 MB and at most a quarter of this app's heap limit. */
    fun capBytes(maxHeapBytes: Long): Long {
        if (maxHeapBytes <= 0L || maxHeapBytes == Long.MAX_VALUE) return DEFAULT_MAX_BYTES
        return minOf(DEFAULT_MAX_BYTES, maxHeapBytes / 4).coerceAtLeast(MIN_BYTES)
    }

    /**
     * Which onTrimMemory levels drop the buffer: real memory pressure while running, or the
     * process about to be killed. NOT [ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN] (that comes
     * every time the screen goes off or the user leaves the app, exactly when the buffer must
     * keep running) and not RUNNING_MODERATE / BACKGROUND (no real pressure on our process).
     */
    @Suppress("DEPRECATION")
    fun shouldDrop(level: Int): Boolean = when (level) {
        ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW,
        ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL -> true
        ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN,
        ComponentCallbacks2.TRIM_MEMORY_BACKGROUND,
        ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE -> false
        else -> level >= ComponentCallbacks2.TRIM_MEMORY_MODERATE
    }

    fun mode(audioOnly: Boolean, lowMemoryUntilMs: Long, nowMs: Long): LookbackMode = when {
        lowMemoryUntilMs > nowMs -> LookbackMode.LOW_MEMORY
        audioOnly -> LookbackMode.AUDIO_ONLY
        else -> LookbackMode.ON
    }

    /**
     * Size to store a [width]x[height] buffer at: native size if it fits 640x480 (either
     * orientation), else scaled down keeping the aspect ratio. Always even (NV21 needs it), >= 2.
     */
    fun fitSize(width: Int, height: Int): Pair<Int, Int> {
        if (width <= 0 || height <= 0) return 0 to 0
        val long = maxOf(width, height).toDouble()
        val short = minOf(width, height).toDouble()
        val scale = minOf(1.0, Lookback.MAX_LONG_SIDE / long, Lookback.MAX_SHORT_SIDE / short)
        val w = ((width * scale).toInt() and 1.inv()).coerceAtLeast(2)
        val h = ((height * scale).toInt() and 1.inv()).coerceAtLeast(2)
        return w to h
    }
}

/** I420 planes -> NV21 (Y plane, then interleaved V/U), as android.graphics.YuvImage expects. */
object Yuv {
    fun nv21Size(width: Int, height: Int): Int = width * height + 2 * ((width + 1) / 2) * ((height + 1) / 2)

    /** Mean of the Y plane (first width*height bytes), sampling every 8th pixel of every 8th row; -1 if empty. */
    fun meanLuma(data: ByteArray, width: Int, height: Int): Int {
        if (width <= 0 || height <= 0 || data.size < width * height) return -1
        var sum = 0L
        var n = 0
        for (r in 0 until height step 8) {
            val base = r * width
            for (c in 0 until width step 8) {
                sum += data[base + c].toInt() and 0xff
                n++
            }
        }
        return if (n == 0) -1 else (sum / n).toInt()
    }

    fun i420ToNv21(
        y: ByteBuffer, strideY: Int,
        u: ByteBuffer, strideU: Int,
        v: ByteBuffer, strideV: Int,
        width: Int, height: Int,
        out: ByteArray,
    ) {
        require(out.size >= nv21Size(width, height)) { "output too small" }
        val yb = y.duplicate()
        for (row in 0 until height) {
            yb.position(row * strideY)
            yb.get(out, row * width, width)
        }
        val cw = (width + 1) / 2
        val ch = (height + 1) / 2
        val rowU = ByteArray(cw)
        val rowV = ByteArray(cw)
        val ub = u.duplicate()
        val vb = v.duplicate()
        var o = width * height
        for (row in 0 until ch) {
            ub.position(row * strideU)
            ub.get(rowU, 0, cw)
            vb.position(row * strideV)
            vb.get(rowV, 0, cw)
            for (i in 0 until cw) {
                out[o++] = rowV[i]
                out[o++] = rowU[i]
            }
        }
    }
}
