package de.mohrin.babyphone.parent

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Digital zoom of the live picture on the parent unit.
 *
 * [scale] 1 … [MAX_SCALE]; ([cx], [cy]) is the picture point shown in the middle of the view, in
 * picture coordinates 0 … 1 with y pointing DOWN (like the screen). The visible part is always
 * inside the picture ([clamped]).
 */
data class Zoom(val scale: Float = 1f, val cx: Float = 0.5f, val cy: Float = 0.5f) {
    val zoomed: Boolean get() = scale > 1f + EPS

    /**
     * One step of a gesture, all in view fractions (0 … 1 of the view's width/height): the picture
     * point under the focus ([fx], [fy]) stays under the fingers while scaling by [factor], then
     * the picture follows the fingers by ([dx], [dy]).
     */
    fun transform(factor: Float, fx: Float, fy: Float, dx: Float, dy: Float): Zoom {
        val f = if (factor.isFinite() && factor > 0f) factor else 1f
        val s2 = (scale * f).coerceIn(1f, MAX_SCALE)
        var nx = cx + (fx.finiteOr(0.5f) - 0.5f) * (1f / scale - 1f / s2)
        var ny = cy + (fy.finiteOr(0.5f) - 0.5f) * (1f / scale - 1f / s2)
        nx -= dx.finiteOr(0f) / s2
        ny -= dy.finiteOr(0f) / s2
        return Zoom(s2, nx, ny).clamped()
    }

    /** Double tap: zoomed → back to the whole picture; whole picture → [DOUBLE_TAP_SCALE] at the tap. */
    fun toggleAt(fx: Float, fy: Float): Zoom =
        if (zoomed) Zoom()
        else Zoom(DOUBLE_TAP_SCALE, fx.finiteOr(0.5f), fy.finiteOr(0.5f)).clamped()

    /**
     * Where the picture point ([px], [py]) (0 … 1, y down) appears in the view (0 … 1 of its width /
     * height) with this zoom; outside 0 … 1 = not visible. Used to draw overlays (motion area)
     * through the same transform as the picture.
     */
    fun viewX(px: Float): Float = (px - cx) * scale + 0.5f
    fun viewY(py: Float): Float = (py - cy) * scale + 0.5f

    fun clamped(): Zoom {
        val s = if (scale.isFinite()) scale.coerceIn(1f, MAX_SCALE) else 1f
        val half = 0.5f / s
        return Zoom(s, cx.finiteOr(0.5f).coerceIn(half, 1f - half), cy.finiteOr(0.5f).coerceIn(half, 1f - half))
    }

    /**
     * The WebRTC drawer maps the quad's texture coordinates (0 … 1, y UP) through [texMatrix]
     * (column-major 4×4: frame transform, rotation, layout). Zooming = mapping the quad onto the
     * visible part first: returns texMatrix × Z, or [texMatrix] itself when not zoomed.
     */
    fun applyTo(texMatrix: FloatArray): FloatArray {
        if (!zoomed || texMatrix.size < 16) return texMatrix
        val inv = 1f / scale
        val left = cx - 0.5f * inv
        val bottom = (1f - cy) - 0.5f * inv // y up in texture coordinates
        val z = floatArrayOf(
            inv, 0f, 0f, 0f,
            0f, inv, 0f, 0f,
            0f, 0f, 1f, 0f,
            left, bottom, 0f, 1f,
        )
        return multiply(texMatrix, z)
    }

    companion object {
        const val MAX_SCALE = 4f
        const val DOUBLE_TAP_SCALE = 2f
        private const val EPS = 0.01f

        private fun Float.finiteOr(d: Float) = if (isFinite()) this else d

        /** Column-major a × b (same layout as android.opengl.Matrix.multiplyMM). */
        internal fun multiply(a: FloatArray, b: FloatArray): FloatArray {
            val r = FloatArray(16)
            for (col in 0 until 4) for (row in 0 until 4) {
                var sum = 0f
                for (k in 0 until 4) sum += a[k * 4 + row] * b[col * 4 + k]
                r[col * 4 + row] = sum
            }
            return r
        }
    }
}

/**
 * The zoom of the running parent session. Kept while the session runs (screen rotation, leaving
 * and reopening the app, reconnects); [ParentService] resets it when a session starts or stops.
 * [current] is read by the renderer thread for every frame.
 */
object VideoZoom {
    private val _state = MutableStateFlow(Zoom())
    val state: StateFlow<Zoom> = _state.asStateFlow()

    @Volatile
    var current: Zoom = Zoom()
        private set

    fun update(f: (Zoom) -> Zoom) {
        synchronized(this) {
            val z = f(current)
            current = z
            _state.value = z
        }
    }

    fun reset() = update { Zoom() }
}
