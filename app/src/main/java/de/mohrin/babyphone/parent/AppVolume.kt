package de.mohrin.babyphone.parent

/**
 * The parent unit's own volume for the baby's sound, on top of the system media volume, so the
 * monitor can be quieter or louder than other things played on the phone. Percent: 100 = as
 * received; above 100 the sound is amplified (may distort when the baby is loud). Never 0: a
 * baby monitor that is silent by its own setting is the failure this app exists to avoid. The
 * alarm is not affected (own stream, always full).
 */
object AppVolume {
    const val MIN = 10
    const val MAX = 200
    const val DEFAULT = 100
    const val STEP = 10
    /** At or below this the screen says the monitor is turned down in the app. */
    const val LOW = 30

    fun clamp(percent: Int): Int {
        val p = percent.coerceIn(MIN, MAX)
        return (p + STEP / 2) / STEP * STEP
    }

    /** Linear gain for WebRTC's AudioTrack.setVolume and the emergency channel. */
    fun gain(percent: Int): Double = clamp(percent) / 100.0

    fun isLow(percent: Int): Boolean = clamp(percent) <= LOW

    /** Scales 16-bit PCM in place (clipped); gain 1 leaves it untouched. */
    fun scale(samples: ShortArray, gain: Double) {
        if (gain == 1.0 || !gain.isFinite() || gain < 0) return
        for (i in samples.indices) {
            val v = Math.round(samples[i] * gain)
            samples[i] = v.coerceIn(Short.MIN_VALUE.toLong(), Short.MAX_VALUE.toLong()).toInt().toShort()
        }
    }
}
