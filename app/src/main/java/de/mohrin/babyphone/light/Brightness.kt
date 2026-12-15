package de.mohrin.babyphone.light

import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * An auto-exposure target frame-rate range (Camera2 `CONTROL_AE_TARGET_FPS_RANGE`).
 *
 * [min] / [max] are whole frames per second (for selection display and the status);
 * [milliMin] / [milliMax] are the exact values in 1/1000 fps, so a listed range such as
 * 7500..30000 on a device that reports ×1000 is requested exactly as listed ([cameraUnits]).
 */
data class FpsRange(val min: Int, val max: Int, val milliMin: Int = min * 1000, val milliMax: Int = max * 1000) {
    override fun toString(): String = "$min-$max"

    /** The range in the camera's own units ([unitFactor] 1 = fps, 1000 = 1/1000 fps), exactly as the camera listed it. */
    fun cameraUnits(unitFactor: Int): Pair<Int, Int> {
        val div = 1000 / unitFactor.coerceIn(1, 1000)
        return milliMin / div to milliMax / div
    }

    companion object {
        /** A range as listed by the camera ([unitFactor] see [Brightness.fpsUnitFactor]). */
        fun ofCamera(lower: Int, upper: Int, unitFactor: Int): FpsRange {
            val mul = 1000 / unitFactor.coerceIn(1, 1000)
            val mMin = lower * mul
            val mMax = upper * mul
            // A minimum below 1 fps (e.g. 500 = 0.5 fps) still counts as "at least 1" for display;
            // the exact value is kept in milliMin.
            return FpsRange(if (mMin <= 0) 0 else maxOf(1, mMin / 1000), maxOf(0, mMax / 1000), mMin, mMax)
        }
    }
}

/**
 * What the baby's camera can do for brightness (read from `CameraCharacteristics`, or simulated
 * by the synthetic source). Pure data.
 *
 * @param compMin / [compMax] exposure compensation range in steps (`CONTROL_AE_COMPENSATION_RANGE`)
 * @param compStepEv EV per step (`CONTROL_AE_COMPENSATION_STEP`, e.g. 1/3 or 1/6)
 * @param fpsRanges available AE target fps ranges (exact values kept, see [FpsRange])
 * @param nightScene `CONTROL_SCENE_MODE_NIGHT` is available
 */
data class LightCaps(
    val compMin: Int = 0,
    val compMax: Int = 0,
    val compStepEv: Double = 0.0,
    val fpsRanges: List<FpsRange> = emptyList(),
    val nightScene: Boolean = false,
) {
    /** Largest positive compensation the camera supports, in EV (0 if none). */
    val evMax: Double get() = if (compStepEv > 0 && compMax > 0) compMax * compStepEv else 0.0

    /**
     * The camera levels can change something: positive exposure compensation, a range with a
     * lower minimum frame rate than the normal one, or the night scene mode. False = the camera
     * reports `control=false` and the parents brighten the whole slider digitally.
     */
    val adjustable: Boolean
        get() = evMax > 0.0 || nightScene ||
            Brightness.lowLightFps(Brightness.DEEP_LOW_LIGHT_LEVEL, fpsRanges, Brightness.normalFps(fpsRanges)) != null

    companion object {
        /** A camera we cannot tune (WebRTC's own capturer, Camera1). */
        val NONE = LightCaps()
    }
}

/**
 * Camera settings for one brightness level (the result of [Brightness.tuning]).
 *
 * @param compSteps value for `CONTROL_AE_EXPOSURE_COMPENSATION`
 * @param ev the same in EV
 * @param fps AE target fps range, null = leave the camera's default
 * @param lowLight long exposures allowed (the minimum frame rate is below the normal one) or the
 *   night scene mode is on: fewer pictures per second in the dark
 * @param night `CONTROL_SCENE_MODE_NIGHT` is used
 */
data class CameraTuning(
    val level: Int,
    val compSteps: Int,
    val ev: Double,
    val fps: FpsRange?,
    val lowLight: Boolean,
    val night: Boolean,
)

/**
 * The parent unit's ONE brightness slider and what it means (pure, unit-tested).
 *
 * Slider 0..[SLIDER_MAX] (0 = "Auto": the camera's normal automatic exposure):
 *
 * | slider | baby camera (camera level = min(slider, 6), sent in `camera`) | parent display |
 * |---|---|---|
 * | 0 | normal auto exposure | ×1 |
 * | 1–4 | exposure compensation, 1/4 … 4/4 of the camera's positive range (at most [MAX_EV]) | ×1 |
 * | 5 | full compensation + **low-light mode**: AE fps range with a lower minimum (≥ [LOW_LIGHT_MIN_FPS] fps if available) | ×1 |
 * | 6 | full compensation + the lowest minimum frame rate + night scene mode (if the camera has it) | ×1 |
 * | 7–10 | as 6 | digital gain ×1.5, ×2, ×2.5, ×3 |
 *
 * If the baby unit cannot adjust its camera (old version, WebRTC fallback capturer, Camera1, or a
 * camera without compensation, lower frame rates and night mode: [LightCaps.adjustable]), the
 * whole slider is digital: ×(1 + 0.2 · slider), up to ×3.
 *
 * Darker than the camera's normal auto exposure is not offered (not needed for a baby monitor).
 */
object Brightness {
    const val SLIDER_MAX = 10
    /** Highest camera level on the wire (`camera.brightness`). */
    const val CAMERA_MAX = 6
    /** Levels 1..EV_LEVELS step through the exposure compensation. */
    const val EV_LEVELS = 4
    const val LOW_LIGHT_LEVEL = 5
    const val DEEP_LOW_LIGHT_LEVEL = 6
    /** More compensation than this rarely helps (the picture just gets noisy). */
    const val MAX_EV = 3.0
    /** The frame rate the baby unit asks for normally. */
    const val NORMAL_FPS = 15
    /** Level 5 prefers a minimum frame rate of at least this (if the camera offers one). */
    const val LOW_LIGHT_MIN_FPS = 5
    const val MAX_DISPLAY_GAIN = 3.0

    fun clampSlider(v: Int): Int = v.coerceIn(0, SLIDER_MAX)

    /** The camera level to send to the baby unit for [slider]. */
    fun cameraLevel(slider: Int): Int = clampSlider(slider).coerceAtMost(CAMERA_MAX)

    /**
     * Digital gain on the parent display for [slider]. [cameraControl] = the baby's camera follows
     * the camera levels; false = the whole slider is digital.
     */
    fun displayGain(slider: Int, cameraControl: Boolean): Double {
        val s = clampSlider(slider)
        val g = if (cameraControl) {
            if (s <= CAMERA_MAX) 1.0 else 1.0 + 0.5 * (s - CAMERA_MAX)
        } else {
            1.0 + 0.2 * s
        }
        return g.coerceIn(1.0, MAX_DISPLAY_GAIN)
    }

    /**
     * Another parent unit changed the shared camera level to [babyLevel]: the slider position this
     * parent should take. Above the camera range (digital gain) the own position is kept while the
     * camera is at its top level, so the local display gain is not lost.
     */
    fun adoptSlider(current: Int, babyLevel: Int): Int {
        val b = babyLevel.coerceIn(0, CAMERA_MAX)
        val c = clampSlider(current)
        if (cameraLevel(c) == b) return c
        return if (b == CAMERA_MAX && c >= CAMERA_MAX) c else b
    }

    /**
     * The fps range WebRTC's own Camera2 capturer would choose for [fps]
     * (`CameraEnumerationAndroid.getClosestSupportedFramerateRange`), so the normal levels behave
     * exactly as before. Null if the camera lists none.
     */
    fun normalFps(ranges: List<FpsRange>, fps: Int = NORMAL_FPS): FpsRange? =
        ranges.minByOrNull { webrtcPenalty(it, fps) }

    private fun progressivePenalty(value: Int, threshold: Int, lowWeight: Int, highWeight: Int): Int =
        if (value < threshold) value * lowWeight else threshold * lowWeight + (value - threshold) * highWeight

    /** WebRTC's penalty in its 1/1000 fps units: low minimum fps is cheap, distance of max from [fps] is not. */
    internal fun webrtcPenalty(r: FpsRange, fps: Int): Int =
        progressivePenalty(r.milliMin, 8000, 1, 4) + progressivePenalty(abs(fps * 1000 - r.milliMax), 5000, 1, 3)

    /**
     * Low-light fps range for camera level [level] (5 or 6), null if no range allows fewer pictures
     * per second than [normal] (the camera is at its limit). Level 5: the smallest minimum that is
     * still >= [LOW_LIGHT_MIN_FPS] (else the largest one below it); level 6: the smallest minimum.
     * Ties: the maximum closest to [NORMAL_FPS].
     */
    fun lowLightFps(level: Int, ranges: List<FpsRange>, normal: FpsRange?): FpsRange? {
        val normalMin = normal?.milliMin ?: Int.MAX_VALUE
        val candidates = ranges.filter { it.milliMin in 1 until normalMin && it.milliMax >= it.milliMin }
        if (candidates.isEmpty()) return null
        val byMaxDistance = compareBy<FpsRange> { abs(it.milliMax - NORMAL_FPS * 1000) }
        if (level >= DEEP_LOW_LIGHT_LEVEL) {
            return candidates.sortedWith(compareBy<FpsRange> { it.milliMin }.then(byMaxDistance)).first()
        }
        val atLeast = candidates.filter { it.milliMin >= LOW_LIGHT_MIN_FPS * 1000 }
        return if (atLeast.isNotEmpty()) {
            atLeast.sortedWith(compareBy<FpsRange> { it.milliMin }.then(byMaxDistance)).first()
        } else {
            candidates.sortedWith(compareByDescending<FpsRange> { it.milliMin }.then(byMaxDistance)).first()
        }
    }

    /** Camera settings for camera level [level] (clamped to 0..[CAMERA_MAX]) on a camera with [caps]. */
    fun tuning(level: Int, caps: LightCaps): CameraTuning {
        val l = level.coerceIn(0, CAMERA_MAX)
        val normal = normalFps(caps.fpsRanges)
        val evTop = minOf(caps.evMax, MAX_EV)
        val steps = if (l == 0 || evTop <= 0.0 || caps.compStepEv <= 0.0) 0 else {
            val targetEv = evTop * minOf(l, EV_LEVELS) / EV_LEVELS
            (targetEv / caps.compStepEv).roundToInt().coerceIn(0, caps.compMax.coerceAtLeast(0))
        }
        val low = if (l >= LOW_LIGHT_LEVEL) lowLightFps(l, caps.fpsRanges, normal) else null
        val night = l >= DEEP_LOW_LIGHT_LEVEL && caps.nightScene
        return CameraTuning(
            level = l,
            compSteps = steps,
            ev = steps * caps.compStepEv,
            fps = low ?: normal,
            lowLight = low != null || night,
            night = night,
        )
    }

    /**
     * Picture age after which the parent calls the picture stale. 2 s normally; in the baby's
     * low-light mode (announced in its status) a few frame intervals of the minimum frame rate
     * more, so long exposures never look like a frozen picture. Never touches the audio alarm.
     */
    fun videoStaleMs(lowLight: Boolean, minFps: Int, normalMs: Long = 2_000L): Long {
        if (!lowLight) return normalMs
        if (minFps <= 0) return maxOf(normalMs, 4_000L) // night mode with unknown frame rate
        return maxOf(normalMs, 6_000L / minFps + 1_000L)
    }

    /** What a parent does with the baby's first `status.light` after a (re)connect. */
    enum class LightSync {
        /** The baby already runs this parent's level. */
        IN_SYNC,
        /** Send this parent's stored level (the baby restarted, or the user changed it while away). */
        SEND_OWN,
        /** Take over the baby's level (another parent unit changed it meanwhile). */
        ADOPT,
    }

    /**
     * The first `status.light` after a hello: the level is shared by all parent units, so a
     * parent that rejoins must not overwrite another parent's newer change with its stored one.
     *
     * @param slider this parent's (persisted) slider position
     * @param ownChangePending the user changed the camera level on this phone and the baby has
     *   not confirmed it yet (e.g. moved while disconnected): the own change is the newest
     * @param babyLevel the baby's current shared level
     * @param babySeq camera requests the baby has received since it started (`light.seq`):
     *   0 = nobody set a level (the baby restarted) - our stored level is re-sent;
     *   -1 = unknown (older baby) - our stored level is sent, as before
     */
    fun syncAfterHello(slider: Int, ownChangePending: Boolean, babyLevel: Int, babySeq: Int): LightSync = when {
        cameraLevel(slider) == babyLevel.coerceIn(0, CAMERA_MAX) -> LightSync.IN_SYNC
        ownChangePending || babySeq <= 0 -> LightSync.SEND_OWN
        else -> LightSync.ADOPT
    }

    /** WebRTC's `getClosestSupportedSize`: smallest |w - want| + |h - want|. */
    fun closestSize(sizes: List<Pair<Int, Int>>, width: Int, height: Int): Pair<Int, Int>? =
        sizes.minByOrNull { abs(it.first - width) + abs(it.second - height) }

    /** Camera2 fps ranges are in fps; some devices report them ×1000. */
    fun fpsUnitFactor(maxValues: List<Int>): Int = if (maxValues.any { it >= 1000 }) 1000 else 1
}

/**
 * Digital brightening on the parent display (stage B), identical in the live renderer (GL
 * shader) and in the look-back replay (lookup table): `out = 1 - (1 - in)^gain` per R, G, B
 * channel. Dark parts get about ×gain brighter, highlights are not clipped. Pure.
 */
object DisplayBoost {
    /** The current gain of this parent's display (process-wide; read by the GL drawer per frame). */
    @Volatile var gain: Double = 1.0

    fun curve(x: Double, gain: Double): Double {
        val v = x.coerceIn(0.0, 1.0)
        if (gain <= 1.0) return v
        return 1.0 - (1.0 - v).pow(gain)
    }

    /** 8-bit lookup table of [curve]. */
    fun lut(gain: Double): IntArray = IntArray(256) { (curve(it / 255.0, gain) * 255.0).roundToInt().coerceIn(0, 255) }

    /** Applies [lut] to ARGB pixels in place (alpha kept). */
    fun applyArgb(pixels: IntArray, lut: IntArray) {
        for (i in pixels.indices) {
            val p = pixels[i]
            pixels[i] = (p and -0x1000000) or (lut[(p shr 16) and 0xff] shl 16) or (lut[(p shr 8) and 0xff] shl 8) or lut[p and 0xff]
        }
    }
}
