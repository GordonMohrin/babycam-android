package de.mohrin.babyphone.motion

import kotlin.math.abs
import kotlin.math.hypot

/**
 * One drag gesture of the area editor, pure geometry in view coordinates (px or dp, origin
 * top-left). The picture is shown at [picture] (see [MotionArea.pictureFrame]); [start] is the
 * area when the finger went down.
 *
 * - On a corner handle (within [handleRadius]): that corner follows the finger, the opposite
 *   corner stays.
 * - Inside the rectangle: the rectangle moves (kept inside the picture).
 * - Outside it, or anywhere while the whole picture is chosen: a new rectangle is drawn from the
 *   touch point.
 * Nothing changes until the finger has moved more than [slop] from where it went down, so a tap
 * never replaces the area. Results are clamped to the picture and the minimum size.
 */
class MotionAreaDrag(
    private val picture: MotionRect,
    private val start: MotionArea,
    private val downX: Double,
    private val downY: Double,
    private val handleRadius: Double,
    private val slop: Double,
) {
    enum class Mode { CORNER_TL, CORNER_TR, CORNER_BL, CORNER_BR, MOVE, NEW }

    val mode: Mode = modeFor()

    private var pastSlop = false

    private fun modeFor(): Mode {
        if (start.isWhole) return Mode.NEW
        val r = start.rectIn(picture)
        val corners = listOf(
            Mode.CORNER_TL to (r.x to r.y),
            Mode.CORNER_TR to (r.right to r.y),
            Mode.CORNER_BL to (r.x to r.bottom),
            Mode.CORNER_BR to (r.right to r.bottom),
        )
        val nearest = corners.minByOrNull { (_, p) -> hypot(p.first - downX, p.second - downY) }
        if (nearest != null && hypot(nearest.second.first - downX, nearest.second.second - downY) <= handleRadius) {
            return nearest.first
        }
        if (downX >= r.x && downX <= r.right && downY >= r.y && downY <= r.bottom) return Mode.MOVE
        return Mode.NEW
    }

    /**
     * The area for the finger at ([x], [y]), or null while the finger has not yet moved past
     * [slop] (the area stays as it was).
     */
    fun moveTo(x: Double, y: Double): MotionArea? {
        if (!pastSlop) {
            if (hypot(x - downX, y - downY) <= slop) return null
            pastSlop = true
        }
        if (!(picture.width > 0 && picture.height > 0)) return null
        val px = x.coerceIn(picture.x, picture.right)
        val py = y.coerceIn(picture.y, picture.bottom)
        val r = start.rectIn(picture)
        val rect = when (mode) {
            Mode.CORNER_TL -> span(px, py, r.right, r.bottom)
            Mode.CORNER_TR -> span(r.x, py, px, r.bottom)
            Mode.CORNER_BL -> span(px, r.y, r.right, py)
            Mode.CORNER_BR -> span(r.x, r.y, px, py)
            Mode.MOVE -> {
                val nx = (r.x + (x - downX)).coerceIn(picture.x, picture.right - r.width)
                val ny = (r.y + (y - downY)).coerceIn(picture.y, picture.bottom - r.height)
                MotionRect(nx, ny, r.width, r.height)
            }
            Mode.NEW -> {
                val sx = downX.coerceIn(picture.x, picture.right)
                val sy = downY.coerceIn(picture.y, picture.bottom)
                span(sx, sy, px, py)
            }
        }
        return MotionArea.fromRect(rect, picture)
    }

    private fun span(x0: Double, y0: Double, x1: Double, y1: Double): MotionRect =
        MotionRect(minOf(x0, x1), minOf(y0, y1), abs(x1 - x0), abs(y1 - y0))
}
