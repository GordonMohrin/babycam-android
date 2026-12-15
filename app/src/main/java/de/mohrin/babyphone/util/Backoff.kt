package de.mohrin.babyphone.util

/**
 * Exponential backoff: min, 2*min, 4*min ... capped at max. Not thread-safe.
 * Default: 1 s, 2 s, 4 s, 8 s, 10 s, 10 s, ...
 */
class Backoff(private val minMs: Long = 1_000, private val maxMs: Long = 10_000) {
    private var current = 0L

    fun next(): Long {
        current = if (current == 0L) minMs else (current * 2).coerceAtMost(maxMs)
        return current
    }

    fun reset() {
        current = 0L
    }
}
