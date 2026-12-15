package de.mohrin.babyphone.motion

import kotlin.math.abs
import kotlin.math.max

/** Why the background model was restarted (and a grace period began). */
enum class MotionResetReason(val key: String) {
    /** The motion alert was switched on. */
    ENABLED("enabled"),
    /** The area changed. */
    AREA("area"),
    /** The sensitivity changed. */
    SENSITIVITY("sensitivity"),
    /** New connection or new PeerConnection. */
    SESSION("session"),
    /** The baby unit started or finished switching cameras. */
    CAMERA_SWITCH("cameraSwitch"),
    /** The brightness setting changed. */
    BRIGHTNESS("brightness"),
    /** `status.light` level / lowLight / night changed. */
    LIGHT("light"),
    /** No analysed frame for longer than [MotionConfig.PAUSE_AFTER_MS]. */
    FRAME_GAP("frameGap"),
    /** The grid size, the rotation or the decoded frame size (encoder resolution step) changed. */
    PICTURE_CHANGE("pictureChange"),
    /** Picture switched off / on, monitoring stopped / started, app request. */
    OTHER("other"),
}

/** The outcome of one analysed frame. */
data class MotionFrameResult(
    val kind: Kind,
    /** Changed cells inside the area. */
    val changedCells: Int = 0,
    /** Changed cells the area needs for a motion frame. */
    val neededCells: Int = 0,
    /** Consecutive motion frames so far. */
    val consecutive: Int = 0,
) {
    enum class Kind {
        /** Background is being learned; nothing is detected. */
        GRACE,
        /** No motion. */
        QUIET,
        /** Motion in this frame, not yet confirmed (persistence not reached). */
        MOTION,
        /** Confirmed motion: the persistence was reached (and every further motion frame after it). */
        TRIGGERED,
        /** The whole picture changed (light); ignored, the background restarts. */
        GLOBAL_CHANGE,
    }

    /** Motion in this frame (confirmed or not). */
    val isMotionFrame: Boolean get() = kind == Kind.MOTION || kind == Kind.TRIGGERED
}

/**
 * The motion detector: pure logic, no clocks or threads, not thread-safe (the [MotionMonitor]
 * owns one behind its lock). Feed it upright analysis grids ([LumaImage.analysisGrid] then
 * [LumaImage.rotated]) with their monotonic time.
 *
 * Per analysed frame: grace after a (re)start, difference to the background, global light
 * compensation (additive median shift or exposure gain, whichever explains the frame better),
 * robust noise sigma, whole-picture change check, changed cells with a changed 4-neighbour
 * inside the area, persistence, background update.
 */
class MotionDetector(
    sensitivity: MotionSensitivity = MotionSensitivity.DEFAULT,
    area: MotionArea = MotionArea.WHOLE,
) {
    var sensitivity: MotionSensitivity = sensitivity
        private set
    var area: MotionArea = if (area.isWhole) MotionArea.WHOLE else area.clamped()
        private set

    private var background: FloatArray? = null
    private var gridWidth = 0
    private var gridHeight = 0
    private var rotation = 0
    private var mask = BooleanArray(0)
    private var areaCells = 0
    private var lastFrameMs: Long? = null
    private var graceStartMs = 0L
    private var graceDurationMs = 0L
    private var graceMinFrames = 0
    private var graceFramesSeen = 0
    private var inGrace = false
    private var consecutive = 0

    /** The reason of the last restart of the background (for logs / tests). */
    var lastResetReason: MotionResetReason = MotionResetReason.ENABLED
        private set
    private var pendingReset = true

    /** True while the background is being learned (also before the first frame). */
    val isInGrace: Boolean get() = pendingReset || background == null || inGrace

    /** Cells of the current area on the current grid (0 before the first frame). */
    val currentAreaCells: Int get() = areaCells

    /** Restarts the background with the next frame (grace period follows). */
    fun reset(reason: MotionResetReason) {
        pendingReset = true
        lastResetReason = reason
        consecutive = 0
    }

    fun setSensitivity(s: MotionSensitivity) {
        if (s == sensitivity) return
        sensitivity = s
        reset(MotionResetReason.SENSITIVITY)
    }

    fun setArea(a: MotionArea) {
        val n = if (a.isWhole) MotionArea.WHOLE else a.clamped()
        if (n == area) return
        area = n
        mask = BooleanArray(0)
        reset(MotionResetReason.AREA)
    }

    /**
     * Analyses one upright grid taken at [atMs] (monotonic). [rotation] is the rotation the grid
     * was turned by (a change restarts the background like a size change).
     */
    fun process(frame: LumaImage, rotation: Int = 0, atMs: Long): MotionFrameResult {
        if (frame.isEmpty) return MotionFrameResult(MotionFrameResult.Kind.GRACE)
        if (frame.width != gridWidth || frame.height != gridHeight || rotation != this.rotation) {
            if (background != null) lastResetReason = MotionResetReason.PICTURE_CHANGE
            gridWidth = frame.width
            gridHeight = frame.height
            this.rotation = rotation
            mask = BooleanArray(0)
            pendingReset = true
        }
        val last = lastFrameMs
        if (last != null && atMs - last > MotionConfig.PAUSE_AFTER_MS && !pendingReset) {
            lastResetReason = MotionResetReason.FRAME_GAP
            pendingReset = true
        }
        lastFrameMs = atMs
        if (mask.isEmpty()) {
            mask = area.cells(gridWidth, gridHeight)
            areaCells = mask.count { it }
        }
        val needed = sensitivity.neededCells(areaCells)

        if (pendingReset || background == null) {
            pendingReset = false
            startGrace(frame, atMs, MotionConfig.GRACE_MS, MotionConfig.GRACE_FRAMES)
            return MotionFrameResult(MotionFrameResult.Kind.GRACE, neededCells = needed)
        }
        if (inGrace) {
            if (atMs - graceStartMs >= graceDurationMs && graceFramesSeen >= graceMinFrames) {
                inGrace = false
            } else {
                graceFramesSeen++
                learn(frame, MotionConfig.GRACE_ALPHA)
                return MotionFrameResult(MotionFrameResult.Kind.GRACE, neededCells = needed)
            }
        }
        return detect(frame, atMs, needed)
    }

    private fun startGrace(frame: LumaImage, atMs: Long, durationMs: Long, minFrames: Int) {
        background = frame.pixels.copyOf()
        inGrace = true
        graceStartMs = atMs
        graceDurationMs = durationMs
        graceMinFrames = minFrames
        graceFramesSeen = 1
        consecutive = 0
    }

    private fun learn(frame: LumaImage, alpha: Float) {
        val bg = background
        if (bg == null || bg.size != frame.pixels.size) {
            background = frame.pixels.copyOf()
            return
        }
        val cur = frame.pixels
        for (i in bg.indices) bg[i] += alpha * (cur[i] - bg[i])
    }

    private fun detect(frame: LumaImage, atMs: Long, needed: Int): MotionFrameResult {
        val bg = background ?: return MotionFrameResult(MotionFrameResult.Kind.GRACE, neededCells = needed)
        val n = bg.size
        val cur = frame.pixels
        val d = FloatArray(n) { cur[it] - bg[it] }

        // Global light compensation. Two models of a whole-picture change: an additive shift
        // (median difference) and an exposure / gain change (median ratio; luma is gamma encoded,
        // so a camera gain step scales it). The model that explains the frame better (smaller
        // robust spread of the residuals) is used, so a gain step on a picture with a bright part
        // (lamp, IR-lit sheet) does not look like motion in the bright part.
        val m = median(d)
        var absDev = FloatArray(n) { abs(d[it] - m) }
        var spread = median(absDev)
        var gain = 1f
        var offset = m
        val g = gainEstimate(cur, bg)
        if (g != null && abs(g - 1f) > 0.005f) {
            val r = FloatArray(n) { cur[it] - g * bg[it] }
            val mg = median(r)
            val dev = FloatArray(n) { abs(r[it] - mg) }
            val spreadG = median(dev)
            if (spreadG < spread) {
                gain = g
                offset = mg
                spread = spreadG
                absDev = dev
            }
        }
        val sigma = 1.4826f * spread
        val tEff = max(sensitivity.threshold, MotionConfig.NOISE_FACTOR * sigma)

        val raw = BooleanArray(n)
        var rawCount = 0
        for (i in 0 until n) {
            if (absDev[i] > tEff) {
                raw[i] = true
                rawCount++
            }
        }

        // Whole-picture change (exposure jump, IR switch, light on/off): ignore and restart.
        if (abs(m) > MotionConfig.GLOBAL_SHIFT_MAX || abs(gain - 1f) > MotionConfig.GLOBAL_GAIN_MAX ||
            rawCount.toDouble() > MotionConfig.GLOBAL_CHANGE_FRACTION * n
        ) {
            startGrace(frame, atMs, MotionConfig.GLOBAL_GRACE_MS, 1)
            return MotionFrameResult(MotionFrameResult.Kind.GLOBAL_CHANGE, neededCells = needed)
        }

        // A cell counts only with at least one changed 4-neighbour (isolated noise cells drop out).
        val w = gridWidth
        val h = gridHeight
        var count = 0
        for (y in 0 until h) {
            for (x in 0 until w) {
                val i = y * w + x
                if (!raw[i] || !mask[i]) continue
                if ((x > 0 && raw[i - 1]) || (x + 1 < w && raw[i + 1]) || (y > 0 && raw[i - w]) || (y + 1 < h && raw[i + w])) {
                    count++
                }
            }
        }

        // Background: follow the light drift (gain and shift), then the running average per cell.
        for (i in 0 until n) {
            bg[i] = gain * bg[i] + offset
            val alpha = if (raw[i]) MotionConfig.BACKGROUND_ALPHA_CHANGED else MotionConfig.BACKGROUND_ALPHA
            bg[i] += alpha * (cur[i] - bg[i])
        }

        if (count >= needed) {
            consecutive++
            val kind = if (consecutive >= sensitivity.persistence) MotionFrameResult.Kind.TRIGGERED else MotionFrameResult.Kind.MOTION
            return MotionFrameResult(kind, count, needed, consecutive)
        }
        consecutive = 0
        return MotionFrameResult(MotionFrameResult.Kind.QUIET, count, needed)
    }

    companion object {
        /**
         * The exposure gain between [bg] and [cur]: the median ratio over cells that are not too
         * dark in the background (dark cells have noisy ratios), clamped to 0.5..2. Null if too
         * few cells are bright enough (a nearly black picture: only the additive model is used).
         */
        fun gainEstimate(cur: FloatArray, bg: FloatArray): Float? {
            val count = minOf(cur.size, bg.size)
            val ratios = FloatArray(count)
            var k = 0
            for (i in 0 until count) {
                if (bg[i] >= MotionConfig.GAIN_MIN_LUMA) ratios[k++] = cur[i] / bg[i]
            }
            if (k < maxOf(bg.size / 10, 1)) return null
            return median(ratios.copyOf(k)).coerceIn(0.5f, 2f)
        }

        /** Median (upper median for an even count); 0 for no values. [values] is not changed. */
        fun median(values: FloatArray): Float {
            if (values.isEmpty()) return 0f
            val v = values.copyOf()
            return quickSelect(v, v.size / 2)
        }

        /** The k-th smallest value (k zero-based), average O(n); reorders [a]. */
        fun quickSelect(a: FloatArray, k: Int): Float {
            var lo = 0
            var hi = a.size - 1
            while (lo < hi) {
                val pivot = a[(lo + hi) / 2]
                var i = lo
                var j = hi
                while (i <= j) {
                    while (a[i] < pivot) i++
                    while (a[j] > pivot) j--
                    if (i <= j) {
                        val t = a[i]; a[i] = a[j]; a[j] = t
                        i++
                        j--
                    }
                }
                if (k <= j) hi = j else if (k >= i) lo = i else return a[k]
            }
            return a[k]
        }
    }
}
