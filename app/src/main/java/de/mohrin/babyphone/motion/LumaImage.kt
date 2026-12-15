package de.mohrin.babyphone.motion

/**
 * A small 8-bit luma picture as floats (row-major, top-left origin), the input of the motion
 * detector. Cheap at the analysis sizes (at most 160x160). [pixels] is owned by the image:
 * the transformations return new images.
 */
class LumaImage(val width: Int, val height: Int, val pixels: FloatArray) {
    init {
        require(width >= 0 && height >= 0 && pixels.size == width * height) { "LumaImage size mismatch" }
    }

    val isEmpty: Boolean get() = width == 0 || height == 0

    operator fun get(x: Int, y: Int): Float = pixels[y * width + x]

    operator fun set(x: Int, y: Int, value: Float) {
        pixels[y * width + x] = value
    }

    fun copy(): LumaImage = LumaImage(width, height, pixels.copyOf())

    /**
     * Half the size in both directions, each output pixel the mean of a 2x2 block (an odd last
     * row/column is dropped). Halves sensor and compression noise.
     */
    fun downscale2x2(): LumaImage {
        val w = width / 2
        val h = height / 2
        if (w <= 0 || h <= 0) return this
        val out = FloatArray(w * h)
        val src = pixels
        for (y in 0 until h) {
            val r0 = 2 * y * width
            val r1 = r0 + width
            for (x in 0 until w) {
                val c = 2 * x
                out[y * w + x] = (src[r0 + c] + src[r0 + c + 1] + src[r1 + c] + src[r1 + c + 1]) * 0.25f
            }
        }
        return LumaImage(w, h, out)
    }

    /**
     * Halved ([downscale2x2]) until the long side is at most [longSide] (80x60 from 160x120,
     * 80x45 from 160x90). A picture that is already small enough is returned as it is.
     */
    fun analysisGrid(longSide: Int = MotionConfig.GRID_LONG_SIDE): LumaImage {
        var img = this
        while (maxOf(img.width, img.height) > longSide && minOf(img.width, img.height) >= 2) {
            img = img.downscale2x2()
        }
        return img
    }

    /**
     * Turned clockwise by [degrees] (0, 90, 180, 270; other values are rounded to a quarter
     * turn), i.e. upright the way the video view shows a frame with that rotation.
     */
    fun rotated(degrees: Int): LumaImage {
        val r = (((degrees % 360) + 360) % 360 + 45) / 90 % 4
        if (r == 0 || isEmpty) return this
        val w = width
        val h = height
        val ow = if (r == 2) w else h
        val oh = if (r == 2) h else w
        val out = FloatArray(w * h)
        val src = pixels
        for (y in 0 until h) {
            for (x in 0 until w) {
                val v = src[y * w + x]
                val nx: Int
                val ny: Int
                when (r) {
                    1 -> { nx = h - 1 - y; ny = x } // 90 clockwise
                    2 -> { nx = w - 1 - x; ny = h - 1 - y } // 180
                    else -> { nx = y; ny = w - 1 - x } // 270 clockwise
                }
                out[ny * ow + nx] = v
            }
        }
        return LumaImage(ow, oh, out)
    }

    /** Mean value (0 for an empty picture). */
    val mean: Float
        get() = if (pixels.isEmpty()) 0f else pixels.sum() / pixels.size

    override fun equals(other: Any?): Boolean =
        other is LumaImage && other.width == width && other.height == height && other.pixels.contentEquals(pixels)

    override fun hashCode(): Int = (width * 31 + height) * 31 + pixels.contentHashCode()

    override fun toString(): String = "LumaImage(${width}x$height)"

    companion object {
        /** A uniform picture. */
        fun filled(width: Int, height: Int, value: Float): LumaImage =
            LumaImage(width, height, FloatArray(maxOf(width, 0) * maxOf(height, 0)) { value })

        /** From tightly packed 8-bit luma ([width] bytes per row, unsigned). */
        fun fromBytes(bytes: ByteArray, width: Int, height: Int): LumaImage {
            require(bytes.size >= width * height) { "LumaImage: too few bytes" }
            return LumaImage(width, height, FloatArray(width * height) { (bytes[it].toInt() and 0xFF).toFloat() })
        }
    }
}
