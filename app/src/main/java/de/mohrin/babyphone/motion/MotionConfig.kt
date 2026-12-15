package de.mohrin.babyphone.motion

import kotlin.math.ceil
import kotlin.math.max

/**
 * Constants of the motion alert (parent side only: nothing here is sent to the baby unit, the
 * protocol is unchanged). The parent analyses the decoded remote picture and chimes when
 * something moves in the whole picture or in a chosen area.
 */
object MotionConfig {
    /** At most one analysed frame per this interval (5 fps). */
    const val ANALYSIS_INTERVAL_MS = 200L
    /** Long side of the luma copy taken on the decoder thread. */
    const val CAPTURE_LONG_SIDE = 160
    /** Long side of the analysis grid (80x60 for 4:3, 80x45 for 16:9). */
    const val GRID_LONG_SIDE = 80
    /** No analysed frame for this long: the motion alert is paused. */
    const val PAUSE_AFTER_MS = 3_000L
    /**
     * A pause the parent did not choose (no picture, background, not connected; not "picture
     * switched off") lasting longer than this gives the notice once per pause episode.
     */
    const val PAUSED_NOTICE_MS = 60_000L
    /** Each accessibility adjust step of the area editor grows or shrinks the sides by this factor. */
    const val ADJUST_STEP = 1.1
    /** No detection for this long after a (re)start of the background model ... */
    const val GRACE_MS = 3_000L
    /** ... and for at least this many analysed frames. */
    const val GRACE_FRAMES = 5
    /** Learning rate of the background during grace (quick settle). */
    const val GRACE_ALPHA = 0.3f
    /** Short grace after a whole-picture change (light switched on, IR switch, exposure jump). */
    const val GLOBAL_GRACE_MS = 1_000L
    /** Running average for unchanged cells (~4 s at 5 fps). */
    const val BACKGROUND_ALPHA = 0.05f
    /** Running average for changed cells (a child lying still is absorbed in ~20 s). */
    const val BACKGROUND_ALPHA_CHANGED = 0.01f
    /** Changed share of the WHOLE picture that counts as a light change, not as motion. */
    const val GLOBAL_CHANGE_FRACTION = 0.45
    /** |median difference| above this is a light jump. */
    const val GLOBAL_SHIFT_MAX = 30f
    /** An exposure gain step beyond 1 +- this is a light jump (whole-picture change). */
    const val GLOBAL_GAIN_MAX = 0.3f
    /** Background cells darker than this are left out of the gain estimate (noisy ratios). */
    const val GAIN_MIN_LUMA = 24f
    /** The per-cell threshold is at least this many robust sigmas of the frame noise. */
    const val NOISE_FACTOR = 3.0f
    /** No second chime within this time. */
    const val COOLDOWN_MS = 20_000L
    /** An event ends this long after its last motion frame. */
    const val EVENT_END_MS = 5_000L
    /** "Moving" stays shown this long after the last motion frame. */
    const val MOVING_HOLD_MS = 2_000L
    /** Minimum width and height of a chosen area (normalized). */
    const val MIN_REGION_SIDE = 0.10
    /** Minimum number of grid cells of a chosen area. */
    const val MIN_REGION_CELLS = 48
    /** Length of the event list. */
    const val MAX_EVENTS = 20
    /** "Light change ignored" is reported at most this often. */
    const val GLOBAL_REPORT_INTERVAL_MS = 5_000L
}

/** How easily the motion alert triggers. Medium is the default. */
enum class MotionSensitivity(
    /** Stored / logged name. */
    val key: String,
    /** Per-cell luma difference a cell must exceed (before the noise floor). */
    val threshold: Float,
    /** Share of the area's cells that must change. */
    val areaShare: Double,
    /** At least this many changed cells, however small the area. */
    val minCells: Int,
    /** Consecutive motion frames needed to trigger (2 frames = 400 ms at 5 fps). */
    val persistence: Int,
) {
    LOW("low", 28f, 0.025, 20, 3),
    MEDIUM("medium", 18f, 0.010, 8, 2),
    HIGH("high", 12f, 0.004, 4, 2);

    /** Changed cells needed in an area of [areaCells] cells. */
    fun neededCells(areaCells: Int): Int = max(minCells, ceil(areaShare * areaCells).toInt())

    companion object {
        val DEFAULT = MEDIUM

        /** The sensitivity stored as [key], null if unknown. */
        fun fromKey(key: String?): MotionSensitivity? = entries.firstOrNull { it.key == key }
    }
}
