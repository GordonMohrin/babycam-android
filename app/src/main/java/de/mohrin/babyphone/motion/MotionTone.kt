package de.mohrin.babyphone.motion

import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.sin

/**
 * The motion chime (no asset): a rising bell triad G5 - B5 - D6, each note 150 ms with 40 ms
 * gaps, exponential decay plus a 30 % second harmonic, played [REPEATS] times with a 500 ms
 * pause. Clearly different from the alarm (looping 1000/1500 Hz beeps). 16-bit mono PCM;
 * starts and ends in silence. Pure.
 */
object MotionTone {
    const val SAMPLE_RATE = 22_050
    const val AMPLITUDE = 0.6
    /** G5, B5, D6. */
    val NOTES_HZ: List<Double> = listOf(784.0, 988.0, 1_175.0)
    const val NOTE_MS = 150
    const val GAP_MS = 40
    /** Decay time constant of each note. */
    const val DECAY_TAU_MS = 90.0
    /** Level of the second harmonic relative to the fundamental. */
    const val SECOND_HARMONIC = 0.3
    const val REPEATS = 2
    const val PAUSE_MS = 500
    /** Attack and release ramps per note (no clicks). */
    const val ATTACK_MS = 3
    const val RELEASE_MS = 10
    /** Vibrations that go with the chime and their spacing. */
    const val VIBRATIONS = 2
    const val VIBRATION_SPACING_MS = 600L

    /** One chime (three notes) in ms. */
    fun chimeDurationMs(): Int = NOTES_HZ.size * NOTE_MS + (NOTES_HZ.size - 1) * GAP_MS

    /** The whole sound in ms: [repeats] chimes with pauses between them. */
    fun durationMs(repeats: Int = REPEATS): Int {
        val r = maxOf(repeats, 1)
        return r * chimeDurationMs() + (r - 1) * PAUSE_MS
    }

    fun pcm(repeats: Int = REPEATS, sampleRate: Int = SAMPLE_RATE): ShortArray {
        fun samples(ms: Int): Int = (ms.toLong() * sampleRate / 1000).toInt()
        val r = maxOf(repeats, 1)
        val n = samples(NOTE_MS)
        val gap = samples(GAP_MS)
        val pause = samples(PAUSE_MS)
        val chime = NOTES_HZ.size * n + (NOTES_HZ.size - 1) * gap
        val out = ShortArray(r * chime + (r - 1) * pause)
        val attack = maxOf(samples(ATTACK_MS), 1)
        val release = maxOf(samples(RELEASE_MS), 1)
        val norm = AMPLITUDE / (1 + SECOND_HARMONIC) // peak of fundamental + harmonic <= amplitude
        val tauSamples = DECAY_TAU_MS * sampleRate / 1000
        var pos = 0
        for (rep in 0 until r) {
            if (rep > 0) pos += pause
            for ((k, f) in NOTES_HZ.withIndex()) {
                if (k > 0) pos += gap
                for (i in 0 until n) {
                    val t = i.toDouble() / sampleRate
                    var env = exp(-i / tauSamples)
                    if (i < attack) env *= i.toDouble() / attack
                    if (i >= n - release) env *= (n - 1 - i).toDouble() / release
                    val wave = sin(2 * PI * f * t) + SECOND_HARMONIC * sin(4 * PI * f * t)
                    out[pos + i] = roundHalfAway(wave * norm * env * Short.MAX_VALUE).toShort()
                }
                pos += n
            }
        }
        return out
    }

    /** As floats in -1..1 (for an AudioTrack in float mode). */
    fun pcmFloat(repeats: Int = REPEATS, sampleRate: Int = SAMPLE_RATE): FloatArray {
        val s = pcm(repeats, sampleRate)
        return FloatArray(s.size) { s[it] / Short.MAX_VALUE.toFloat() }
    }

    private fun roundHalfAway(v: Double): Int = if (v >= 0) floor(v + 0.5).toInt() else -floor(-v + 0.5).toInt()
}
