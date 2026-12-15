package de.mohrin.babyphone.parent

/**
 * Detects progress of a cumulative counter (e.g. inbound audio packetsReceived) across
 * PeerConnections. The counter starts at 0 for every new [generation] (= PeerConnection).
 */
class ProgressWatch {
    private var generation = Int.MIN_VALUE
    private var last = 0L

    /** Returns true if [counter] increased since the previous sample of the same generation. */
    fun update(generation: Int, counter: Long): Boolean {
        if (counter < 0) return false
        if (generation != this.generation) {
            this.generation = generation
            last = 0L
        }
        val increased = counter > last
        last = counter
        return increased
    }
}

/**
 * Digital-silence tracking for the received audio level (pure). A level of exactly 0 means
 * the baby's microphone delivers zeros (silenced by a call or another app): a real microphone
 * in a quiet room still has a noise floor above 0. Unknown levels (< 0) never count as zero.
 */
object ZeroSignal {
    /** Returns the new "zero since" time: kept / started while [level] is exactly 0, else -1. */
    fun update(zeroSinceMs: Long, level: Double, nowMs: Long): Long =
        if (level == 0.0) (if (zeroSinceMs >= 0) zeroSinceMs else nowMs) else -1L
}
