package de.mohrin.babyphone.parent

import kotlin.math.PI
import kotlin.math.min
import kotlin.math.sin

/**
 * Synthesised alarm sound (no asset): one loop of two short high beeps followed by a pause,
 * as 16-bit mono PCM. The loop starts and ends in silence so looping it never clicks. Pure.
 */
object AlarmTone {
    const val SAMPLE_RATE = 22_050
    const val AMPLITUDE = 0.8

    /** (frequency Hz, duration ms); frequency 0 = silence. One loop is ~1 s. */
    val PATTERN: List<Pair<Int, Int>> = listOf(
        1_000 to 180, 0 to 70, 1_500 to 180, 0 to 70,
        1_000 to 180, 0 to 70, 1_500 to 180, 0 to 90,
    )

    /** Fade in/out per beep, avoids clicks. */
    const val FADE_MS = 8

    fun loopDurationMs(): Int = PATTERN.sumOf { it.second }

    fun pcm(sampleRate: Int = SAMPLE_RATE): ShortArray {
        val total = PATTERN.sumOf { samples(it.second, sampleRate) }
        val out = ShortArray(total)
        var pos = 0
        val fade = samples(FADE_MS, sampleRate).coerceAtLeast(1)
        for ((freq, ms) in PATTERN) {
            val n = samples(ms, sampleRate)
            if (freq > 0) {
                for (i in 0 until n) {
                    val env = min(1.0, min(i, n - 1 - i).toDouble() / fade)
                    val v = sin(2.0 * PI * freq * i / sampleRate) * AMPLITUDE * env
                    out[pos + i] = (v * Short.MAX_VALUE).toInt().toShort()
                }
            }
            pos += n
        }
        return out
    }

    private fun samples(ms: Int, sampleRate: Int) = (ms.toLong() * sampleRate / 1000).toInt()
}
