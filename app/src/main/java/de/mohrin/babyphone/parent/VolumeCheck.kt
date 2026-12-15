package de.mohrin.babyphone.parent

/** Classification of a stream volume, for the "you will not hear the baby" warning. Pure. */
enum class VolumeStatus { UNKNOWN, OFF, LOW, OK }

object VolumeCheck {
    /** Below this percentage of the maximum the volume counts as "very low". */
    const val LOW_PERCENT = 20
    /** "Raise volume" sets at least this percentage of the maximum (rounded up). */
    const val RAISE_PERCENT = 60

    fun classify(volume: Int, max: Int): VolumeStatus = when {
        volume < 0 || max <= 0 -> VolumeStatus.UNKNOWN
        volume == 0 -> VolumeStatus.OFF
        volume * 100 < max * LOW_PERCENT -> VolumeStatus.LOW
        else -> VolumeStatus.OK
    }

    /** The alarm stream is raised to at least this percentage of its maximum while the alarm sounds. */
    const val ALARM_MIN_PERCENT = 70

    /**
     * Alarm volume to set when the loud alarm starts, or null to leave it: an alarm at volume
     * 0 (or barely audible) must not be silent. Never lowers the volume.
     */
    fun alarmStartTarget(volume: Int, max: Int): Int? {
        if (max <= 0 || volume < 0) return null
        val wanted = (max * ALARM_MIN_PERCENT + 99) / 100
        return if (volume >= wanted) null else wanted.coerceAtMost(max)
    }

    /** Target index for the "raise volume" button: never lower than now, never above max. */
    fun raiseTarget(volume: Int, max: Int): Int {
        if (max <= 0) return 0
        val wanted = (max * RAISE_PERCENT + 99) / 100
        return maxOf(wanted, volume + 1).coerceIn(0, max)
    }
}

/**
 * Rate of a cumulative counter between two samples (e.g. framesDecoded -> fps), using the
 * samples' own timestamps in microseconds. -1 if unknown (no previous sample, counter went
 * backwards, or no time passed).
 */
fun counterRate(prevCount: Long, prevTsUs: Double, count: Long, tsUs: Double): Double {
    if (prevCount < 0 || count < prevCount) return -1.0
    val dtS = (tsUs - prevTsUs) / 1_000_000.0
    if (dtS <= 0.0) return -1.0
    return (count - prevCount) / dtS
}

/**
 * Maps a WebRTC audioLevel (linear 0..1, 1 = full scale) to a level meter fraction 0..1 on a
 * dB scale from [floorDb] to 0 dBFS, so quiet sounds (breathing) are still visible.
 * Negative input (unknown) gives 0.
 */
fun levelMeterFraction(level: Double, floorDb: Double = -60.0): Float {
    if (level <= 0.0) return 0f
    val db = 20.0 * kotlin.math.log10(level.coerceAtMost(1.0))
    return ((db - floorDb) / -floorDb).coerceIn(0.0, 1.0).toFloat()
}

/** "42 s", "7 min", "1 h 05 min". Negative -> "-". */
fun formatDuration(ms: Long): String {
    if (ms < 0) return "-"
    val s = ms / 1000
    return when {
        s < 60 -> "$s s"
        s < 3600 -> "${s / 60} min"
        else -> String.format(java.util.Locale.ROOT, "%d h %02d min", s / 3600, (s % 3600) / 60)
    }
}
