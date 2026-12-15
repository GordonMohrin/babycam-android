package de.mohrin.babyphone.rtc

import java.util.Locale

/**
 * Debug-only scene control of the synthetic camera ([SyntheticVideoCapturer]), so the parent's
 * motion alert can be tested on emulators (same commands as the iOS fake baby, MOTION.md §5).
 *
 * Process-wide on purpose: a camera switch or a capture restart creates a new capturer, the
 * scene stays. Only the debug test hooks (`--es scene`, `--es motionCmd`) change it; in release
 * builds nothing calls [command], so the synthetic source (which only exists in debug builds
 * anyway) always shows the normal pattern.
 *
 * Coordinates of `move` are normalized (0..1, top-left origin) in the picture AS THE PARENT
 * DISPLAYS IT, i.e. after the frame rotation the baby unit sets (0 or 180 on a landscape
 * buffer). The capturer maps them into its buffer with [DisplayMap].
 */
object SyntheticScene {
    enum class Mode(val wire: String) { NORMAL("normal"), STILL("still"), STILL_CLOCK("stillClock") }

    const val MOVE_DEFAULT_S = 4.0
    const val MOVE_MIN_S = 1.0
    const val MOVE_MAX_S = 30.0
    const val FLASH_DEFAULT_S = 2.0
    const val FLASH_MIN_S = 0.2
    const val FLASH_MAX_S = 30.0
    const val FLASH_GAIN = 1.8

    /** Normalized rect (top-left origin, display orientation). */
    data class Rect(val x: Double, val y: Double, val w: Double, val h: Double)

    /** Everything the capturer needs for one frame. */
    data class Snapshot(val mode: Mode, val move: Rect?, val moveT: Double, val flashing: Boolean, val frozen: Boolean)

    /** Clock in ns (tests inject one). */
    @Volatile var clockNs: () -> Long = { System.nanoTime() }

    private val lock = Any()
    private var mode = Mode.NORMAL
    private var moveRect: Rect? = null
    private var moveStartNs = 0L
    private var moveEndNs = 0L
    private var flashEndNs = 0L
    private var frozen = false

    /** Back to the normal scene: no move, no flash, not frozen. */
    fun reset() = synchronized(lock) {
        mode = Mode.NORMAL
        moveRect = null
        moveEndNs = 0L
        flashEndNs = 0L
        frozen = false
    }

    fun snapshot(): Snapshot = synchronized(lock) {
        val now = clockNs()
        val r = moveRect
        val moving = r != null && now < moveEndNs
        if (r != null && !moving) moveRect = null
        Snapshot(
            mode = mode,
            move = if (moving) r else null,
            moveT = if (moving) (now - moveStartNs) / 1e9 else 0.0,
            flashing = now < flashEndNs,
            frozen = frozen,
        )
    }

    /** Stats fields: `scene=still moving=0 flash=0 frozen=0`. */
    fun stats(): String {
        val s = snapshot()
        return "scene=${s.mode.wire} moving=${if (s.move != null) 1 else 0} flash=${if (s.flashing) 1 else 0} frozen=${if (s.frozen) 1 else 0}"
    }

    /** `--es scene <normal|still|stillClock>`; returns the result line ("ok ..." or "error: ..."). */
    fun setScene(arg: String): String = command("scene $arg")

    /**
     * Runs one command and returns a one-line result ("ok ..." / "error: ..."):
     * `scene normal|still|stillClock`, `move X Y W H [S]`, `flash [S]`, `freeze`, `unfreeze`,
     * `reset`, `status`.
     */
    fun command(text: String): String {
        val parts = text.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (parts.isEmpty()) return "error: empty command"
        val args = parts.drop(1)
        return when (parts[0].lowercase(Locale.ROOT)) {
            "scene" -> {
                val m = parseMode(args.joinToString("")) ?: return "error: usage: scene normal|still|stillClock"
                synchronized(lock) { mode = m }
                "ok scene ${m.wire}"
            }
            "move" -> {
                if (args.size !in 4..5) return "error: usage: move X Y W H [S]"
                val v = args.map { it.toDoubleOrNull() }
                if (v.any { it == null || it.isNaN() }) return "error: usage: move X Y W H [S]"
                val r = Rect(v[0]!!, v[1]!!, v[2]!!, v[3]!!)
                if (r.x < 0 || r.y < 0 || r.w <= 0 || r.h <= 0 || r.x + r.w > 1.0 + 1e-9 || r.y + r.h > 1.0 + 1e-9) {
                    return "error: move: X Y W H must be a rect inside 0..1 with W, H > 0"
                }
                val s = if (args.size == 5) v[4]!! else MOVE_DEFAULT_S
                if (s < MOVE_MIN_S || s > MOVE_MAX_S) return "error: move: S must be 1..30"
                synchronized(lock) {
                    val now = clockNs()
                    moveRect = r
                    moveStartNs = now
                    moveEndNs = now + (s * 1e9).toLong()
                }
                "ok move x=${r.x} y=${r.y} w=${r.w} h=${r.h} for $s s"
            }
            "flash" -> {
                if (args.size > 1) return "error: usage: flash [S]"
                val s = if (args.size == 1) args[0].toDoubleOrNull() else FLASH_DEFAULT_S
                if (s == null || s.isNaN() || s < FLASH_MIN_S || s > FLASH_MAX_S) return "error: flash: S must be 0.2..30"
                synchronized(lock) { flashEndNs = clockNs() + (s * 1e9).toLong() }
                "ok flash x$FLASH_GAIN for $s s"
            }
            "freeze" -> {
                synchronized(lock) { frozen = true }
                "ok freeze"
            }
            "unfreeze" -> {
                synchronized(lock) { frozen = false }
                "ok unfreeze"
            }
            "reset" -> {
                reset()
                "ok reset"
            }
            "status" -> "ok ${stats()}"
            else -> "error: unknown command \"${parts[0]}\" (scene, move, flash, freeze, unfreeze, reset, status)"
        }
    }

    fun parseMode(s: String): Mode? = when (s.trim().lowercase(Locale.ROOT).replace(" ", "").replace("_", "")) {
        "normal" -> Mode.NORMAL
        "still" -> Mode.STILL
        "stillclock" -> Mode.STILL_CLOCK
        else -> null
    }

    /**
     * The moving square at [t] s in DISPLAY pixels ([dw] x [dh]): left, top, side. Side is
     * 0.5 * min(W * dw, H * dh); it bounces horizontally (2.4 s round trip) and vertically
     * (1.6 s) and always stays inside the rect (like the iOS fake baby).
     */
    fun moveSquare(r: Rect, t: Double, dw: Int, dh: Int): IntArray {
        val rx = r.x * dw
        val ry = r.y * dh
        val rw = r.w * dw
        val rh = r.h * dh
        val side = maxOf(2.0, 0.5 * minOf(rw, rh))
        val left = rx + (rw - side) * pingPong(t, 2.4)
        val top = ry + (rh - side) * pingPong(t + 0.4, 1.6)
        return intArrayOf(left.toInt(), top.toInt(), side.toInt())
    }

    private fun pingPong(t: Double, period: Double): Double {
        val p = (t / period) % 1.0
        return if (p < 0.5) 2 * p else 2 - 2 * p
    }
}

/**
 * Maps a pixel of the picture as the parent displays it (the buffer turned clockwise by
 * [rotation] degrees, WebRTC's frame rotation) to the buffer pixel ([bw] x [bh]). Pure.
 */
class DisplayMap(val bw: Int, val bh: Int, rotation: Int) {
    val rotation = Math.floorMod(Math.round(rotation / 90.0).toInt(), 4) * 90
    /** Display size: the buffer's for 0/180, swapped for 90/270. */
    val dw = if (this.rotation % 180 == 0) bw else bh
    val dh = if (this.rotation % 180 == 0) bh else bw

    /** Buffer index (row * stride + column) of display pixel (x, y), -1 outside. */
    fun index(x: Int, y: Int, stride: Int): Int {
        if (x < 0 || y < 0 || x >= dw || y >= dh) return -1
        val bx: Int
        val by: Int
        when (rotation) {
            90 -> { bx = y; by = bh - 1 - x }
            180 -> { bx = bw - 1 - x; by = bh - 1 - y }
            270 -> { bx = bw - 1 - y; by = x }
            else -> { bx = x; by = y }
        }
        return by * stride + bx
    }
}
