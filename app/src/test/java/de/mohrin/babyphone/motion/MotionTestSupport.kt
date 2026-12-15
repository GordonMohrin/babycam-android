package de.mohrin.babyphone.motion

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

/** Deterministic random numbers (SplitMix64) with Gaussian samples (Box-Muller). */
class TestRandom(seed: Long) {
    private var state: ULong = seed.toULong()

    fun next(): ULong {
        state += 0x9E3779B97F4A7C15uL
        var z = state
        z = (z xor (z shr 30)) * 0xBF58476D1CE4E5B9uL
        z = (z xor (z shr 27)) * 0x94D049BB133111EBuL
        return z xor (z shr 31)
    }

    fun uniform(): Double = (next() shr 11).toDouble() / (1uL shl 53).toDouble()

    fun gaussian(sigma: Double): Float {
        val u1 = max(uniform(), 1e-12)
        val u2 = uniform()
        return (sqrt(-2 * ln(u1)) * cos(2 * PI * u2) * sigma).toFloat()
    }
}

/** Synthetic analysis grids for the motion tests. */
object Scene {
    /** A textured background (values about 40..150) so the median/noise logic sees structure. */
    fun background(width: Int = 80, height: Int = 60): LumaImage {
        val p = FloatArray(width * height)
        for (y in 0 until height) {
            for (x in 0 until width) {
                p[y * width + x] = 95f + 35f * sin(x * 0.3).toFloat() + 20f * cos(y * 0.25).toFloat()
            }
        }
        return LumaImage(width, height, p)
    }

    /**
     * [base] with Gaussian noise, an optional bright [size] x [size] object at [obj], an
     * [offset] and a [gain] (light changes); clipped to 0..255.
     */
    fun frame(
        base: LumaImage,
        rng: TestRandom,
        sigma: Double = 0.0,
        obj: Pair<Int, Int>? = null,
        size: Int = 6,
        offset: Float = 0f,
        gain: Float = 1f,
    ): LumaImage {
        val img = base.copy()
        for (i in img.pixels.indices) {
            var v = img.pixels[i] * gain + offset
            if (sigma > 0) v += rng.gaussian(sigma)
            img.pixels[i] = v.coerceIn(0f, 255f)
        }
        if (obj != null) {
            val (ox, oy) = obj
            for (y in oy until minOf(oy + size, img.height)) {
                if (y < 0) continue
                for (x in ox until minOf(ox + size, img.width)) {
                    if (x >= 0) img[x, y] = 235f
                }
            }
        }
        return img
    }
}
