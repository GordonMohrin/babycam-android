package de.mohrin.babyphone.motion

import java.util.concurrent.atomic.AtomicBoolean

/**
 * Throttle of the motion frame sink (decoder thread): at most one frame per [intervalMs] and at
 * most one analysis in flight. [tryAcquire] never blocks; a frame it refuses is simply dropped.
 * Thread-safe ([tryAcquire] from the decoder thread, [release] from the analysis thread).
 */
class MotionFrameGate(private val intervalMs: Long = MotionConfig.ANALYSIS_INTERVAL_MS) {
    private val busy = AtomicBoolean(false)
    @Volatile private var lastAcceptedMs = Long.MIN_VALUE

    /** Frames refused because an analysis was still running (stats). */
    @Volatile var droppedBusy = 0L
        private set

    /** Whether an analysis is in flight. */
    val inFlight: Boolean get() = busy.get()

    /**
     * True if a frame at [nowMs] may be analysed: the interval since the last accepted frame has
     * passed and nothing is in flight. The caller must then call [release] exactly once.
     */
    fun tryAcquire(nowMs: Long): Boolean {
        val last = lastAcceptedMs
        if (last != Long.MIN_VALUE && nowMs - last < intervalMs) return false
        if (!busy.compareAndSet(false, true)) {
            droppedBusy++
            return false
        }
        lastAcceptedMs = nowMs
        return true
    }

    /** The analysis of the accepted frame is done (or was not started). */
    fun release() {
        busy.set(false)
    }

    /** Forget the last frame time (new session): the next frame is accepted at once. */
    fun reset() {
        lastAcceptedMs = Long.MIN_VALUE
    }
}
