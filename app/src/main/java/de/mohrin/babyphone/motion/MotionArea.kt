package de.mohrin.babyphone.motion

import java.util.Locale
import kotlin.math.abs

/** A rectangle in view coordinates (pixels or dp), origin top-left. */
data class MotionRect(val x: Double, val y: Double, val width: Double, val height: Double) {
    val right: Double get() = x + width
    val bottom: Double get() = y + height

    companion object {
        val ZERO = MotionRect(0.0, 0.0, 0.0, 0.0)
    }
}

/**
 * The part of the picture the motion alert watches: a normalized rectangle (x, y, w, h in 0..1,
 * origin top-left) of the upright, unzoomed picture as displayed (aspect fit, without the black
 * bars). Zoom does not change it; the overlay is drawn through the zoom transform.
 */
data class MotionArea(val x: Double, val y: Double, val w: Double, val h: Double) {
    /** Covers (practically) the whole picture. */
    val isWhole: Boolean get() = x <= 0.001 && y <= 0.001 && x + w >= 0.999 && y + h >= 0.999

    /**
     * Inside the picture, each side at least [minSide] (a too small side grows around its
     * centre and is then shifted back into the picture). NaN/infinite -> whole.
     */
    fun clamped(minSide: Double = MotionConfig.MIN_REGION_SIDE): MotionArea {
        if (!(x.isFinite() && y.isFinite() && w.isFinite() && h.isFinite())) return WHOLE
        val (nx, nw) = clampAxis(x, w, minSide)
        val (ny, nh) = clampAxis(y, h, minSide)
        return MotionArea(nx, ny, nw, nh)
    }

    /** Whether the centre of grid cell ([cx], [cy]) of a [gridWidth] x [gridHeight] grid lies inside. */
    internal fun contains(cx: Int, cy: Int, gridWidth: Int, gridHeight: Int): Boolean {
        val px = (cx + 0.5) / gridWidth
        val py = (cy + 0.5) / gridHeight
        return px >= x && px < x + w && py >= y && py < y + h
    }

    /**
     * The cells of a [gridWidth] x [gridHeight] grid that belong to the area (cell centre inside
     * the clamped rect), as a row-major mask. An area with fewer than
     * [MotionConfig.MIN_REGION_CELLS] cells is grown around its centre until it has enough.
     */
    fun cells(gridWidth: Int, gridHeight: Int): BooleanArray {
        val n = maxOf(gridWidth, 0) * maxOf(gridHeight, 0)
        if (n <= 0) return BooleanArray(0)
        if (isWhole) return BooleanArray(n) { true }
        var area = clamped()
        val wanted = minOf(MotionConfig.MIN_REGION_CELLS, n)
        while (true) {
            val mask = BooleanArray(n)
            var count = 0
            for (cy in 0 until gridHeight) {
                for (cx in 0 until gridWidth) {
                    if (area.contains(cx, cy, gridWidth, gridHeight)) {
                        mask[cy * gridWidth + cx] = true
                        count++
                    }
                }
            }
            if (count >= wanted || area.isWhole) return mask
            // Grow by one cell in each direction (clamped to the picture) and try again.
            val dx = 1.0 / gridWidth
            val dy = 1.0 / gridHeight
            area = MotionArea(area.x - dx / 2, area.y - dy / 2, area.w + dx, area.h + dy).clamped()
        }
    }

    /** Number of cells of [cells]. */
    fun cellCount(gridWidth: Int, gridHeight: Int): Int = cells(gridWidth, gridHeight).count { it }

    /** The area in view coordinates of a picture shown at [picture] (see [pictureFrame]). */
    fun rectIn(picture: MotionRect): MotionRect =
        MotionRect(picture.x + x * picture.width, picture.y + y * picture.height, w * picture.width, h * picture.height)

    /**
     * The area grown ([factor] > 1) or shrunk ([factor] < 1) around its centre: each side times
     * [factor], at least [minSide], at most the whole picture, and shifted back into the picture
     * where it would stick out (so growing at an edge still grows). A non-positive or
     * non-finite factor changes nothing.
     */
    fun scaled(factor: Double, minSide: Double = MotionConfig.MIN_REGION_SIDE): MotionArea {
        if (!factor.isFinite() || factor <= 0) return this
        val a = clamped(minSide)
        fun axis(start: Double, length: Double): Pair<Double, Double> {
            val centre = start + length / 2
            val l = minOf(maxOf(length * factor, minOf(minSide, 1.0)), 1.0)
            val s = minOf(maxOf(centre - l / 2, 0.0), 1 - l)
            return (s + 0.0) to l
        }
        val (nx, nw) = axis(a.x, a.w)
        val (ny, nh) = axis(a.y, a.h)
        return MotionArea(nx, ny, nw, nh)
    }

    /** Log / state form: `full` or `x,y,w,h` with two decimals. */
    val logValue: String
        get() = if (isWhole) "full" else listOf(x, y, w, h).joinToString(",") { String.format(Locale.ROOT, "%.2f", it) }

    companion object {
        /** The whole picture. */
        val WHOLE = MotionArea(0.0, 0.0, 1.0, 1.0)

        private fun clampAxis(start: Double, length: Double, minSide: Double): Pair<Double, Double> {
            var s = start
            var l = length
            if (l < 0) { s += l; l = -l }
            // Cut to the picture first, then enforce the minimum.
            val lo = minOf(maxOf(s, 0.0), 1.0)
            val hi = minOf(maxOf(s + l, 0.0), 1.0)
            s = lo
            l = hi - lo
            if (l < minSide) {
                val centre = s + l / 2
                l = minOf(minSide, 1.0)
                s = centre - l / 2
            }
            s = minOf(maxOf(s, 0.0), 1 - l)
            // + 0.0 turns -0.0 into 0.0 (data class equality tells them apart).
            return (s + 0.0) to (l + 0.0)
        }

        /**
         * Where a picture of [videoWidth] x [videoHeight] (upright, as displayed) appears in a view
         * of [containerWidth] x [containerHeight] with aspect fit (centred, black bars outside).
         * Zero rect for an empty container, the whole container for an unknown video size.
         */
        fun pictureFrame(containerWidth: Double, containerHeight: Double, videoWidth: Double, videoHeight: Double): MotionRect {
            if (!(containerWidth > 0 && containerHeight > 0)) return MotionRect.ZERO
            if (!(videoWidth > 0 && videoHeight > 0)) return MotionRect(0.0, 0.0, containerWidth, containerHeight)
            val scale = minOf(containerWidth / videoWidth, containerHeight / videoHeight)
            val w = videoWidth * scale
            val h = videoHeight * scale
            return MotionRect((containerWidth - w) / 2, (containerHeight - h) / 2, w, h)
        }

        /** The normalized, clamped area of a [rect] drawn over a picture shown at [picture]. */
        fun fromRect(rect: MotionRect, picture: MotionRect): MotionArea {
            if (!(picture.width > 0 && picture.height > 0)) return WHOLE
            return MotionArea(
                (rect.x - picture.x) / picture.width, (rect.y - picture.y) / picture.height,
                rect.width / picture.width, rect.height / picture.height,
            ).clamped()
        }
    }
}

/**
 * One-tap areas of the editor (for small screens and accessibility, where drawing a rectangle
 * is fiddly). [key] is the identifier suffix (`motion.area.preset.<key>`).
 */
enum class MotionAreaPreset(val key: String, val area: MotionArea, val text: MotionText) {
    WHOLE("whole", MotionArea.WHOLE, MotionText.PRESET_WHOLE),
    LEFT("left", MotionArea(0.0, 0.0, 0.5, 1.0), MotionText.PRESET_LEFT),
    RIGHT("right", MotionArea(0.5, 0.0, 0.5, 1.0), MotionText.PRESET_RIGHT),
    TOP("top", MotionArea(0.0, 0.0, 1.0, 0.5), MotionText.PRESET_TOP),
    BOTTOM("bottom", MotionArea(0.0, 0.5, 1.0, 0.5), MotionText.PRESET_BOTTOM),
    CENTRE("centre", MotionArea(0.25, 0.25, 0.5, 0.5), MotionText.PRESET_CENTRE);

    companion object {
        /** The preset that [area] is (within rounding), null if none. */
        fun matching(area: MotionArea): MotionAreaPreset? {
            if (area.isWhole) return WHOLE
            return entries.firstOrNull { p ->
                val b = p.area
                abs(b.x - area.x) < 0.005 && abs(b.y - area.y) < 0.005 && abs(b.w - area.w) < 0.005 && abs(b.h - area.h) < 0.005
            }
        }
    }
}
