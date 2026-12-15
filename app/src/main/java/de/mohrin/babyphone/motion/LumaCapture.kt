package de.mohrin.babyphone.motion

import java.nio.ByteBuffer

/** A small owned copy of a frame's luma (Y) plane for the motion detector. */
class LumaCopy(
    val width: Int,
    val height: Int,
    /** [width] bytes per row (unsigned). */
    val y: ByteArray,
    /** Degrees clockwise the picture must be turned for display (0, 90, 180, 270). */
    val rotation: Int = 0,
    /**
     * The decoded frame's size before scaling: the encoder changes it when it adapts to the
     * bandwidth, which sharpens or blurs every edge (the monitor restarts the background).
     */
    val sourceWidth: Int = 0,
    val sourceHeight: Int = 0,
) {
    /** As detector input (not yet turned; [MotionMonitor.submit] turns it). */
    fun image(): LumaImage = LumaImage.fromBytes(y, width, height)
}

/**
 * Pure conversion of a decoded I420 Y plane into the capture-size luma copy (long side
 * [MotionConfig.CAPTURE_LONG_SIDE], aspect kept, box sampling, row stride respected). The
 * WebRTC `VideoSink` wrapper calls this with `JavaI420Buffer.getDataY()` / `getStrideY()`.
 */
object LumaCapture {
    /**
     * The size the copy scales to: long side [fitLong], aspect kept, even (at least 2); a
     * smaller picture keeps its size.
     */
    fun lumaFit(width: Int, height: Int, fitLong: Int = MotionConfig.CAPTURE_LONG_SIDE): Pair<Int, Int> {
        val long = maxOf(width, height)
        if (long <= fitLong) return width to height
        val scale = fitLong.toDouble() / long
        return maxOf(Math.round(width * scale).toInt() and 1.inv(), 2) to maxOf(Math.round(height * scale).toInt() and 1.inv(), 2)
    }

    /**
     * Copies the Y plane in [plane] (starting at its current position, [stride] bytes per row)
     * of a [width] x [height] frame, box-sampled down to [lumaFit]. Null for an empty frame or a
     * plane that is too short. The buffer's position is not changed.
     *
     * The plane is first copied in one bulk read into [scratch] (reused when large enough,
     * otherwise a new array): reading a direct buffer byte by byte costs ~50 ms for a 640x480
     * frame on a phone, the bulk read well under a millisecond.
     */
    fun fromYPlane(
        plane: ByteBuffer,
        width: Int,
        height: Int,
        stride: Int,
        rotation: Int = 0,
        fitLong: Int = MotionConfig.CAPTURE_LONG_SIDE,
        scratch: ByteArray? = null,
    ): LumaCopy? {
        if (!valid(width, height, stride, fitLong, plane.remaining())) return null
        val len = stride * (height - 1) + width
        val arr = if (scratch != null && scratch.size >= len) scratch else ByteArray(len)
        plane.duplicate().get(arr, 0, len)
        return fromYPlane(arr, width, height, stride, rotation, fitLong, 0)
    }

    /** Like the [ByteBuffer] variant, for a plane in [plane] starting at [offset]. */
    fun fromYPlane(
        plane: ByteArray,
        width: Int,
        height: Int,
        stride: Int,
        rotation: Int = 0,
        fitLong: Int = MotionConfig.CAPTURE_LONG_SIDE,
        offset: Int = 0,
    ): LumaCopy? {
        if (offset < 0 || !valid(width, height, stride, fitLong, plane.size - offset)) return null
        return sample(width, height, stride, rotation, fitLong) { i -> plane[offset + i].toInt() and 0xFF }
    }

    private fun valid(width: Int, height: Int, stride: Int, fitLong: Int, available: Int): Boolean =
        width >= 1 && height >= 1 && fitLong >= 2 && stride >= width &&
            available.toLong() >= stride.toLong() * (height - 1) + width

    private inline fun sample(
        sw: Int,
        sh: Int,
        stride: Int,
        rotation: Int,
        fitLong: Int,
        read: (Int) -> Int,
    ): LumaCopy {
        val (tw, th) = lumaFit(sw, sh, fitLong)
        val out = ByteArray(tw * th)
        if (tw == sw && th == sh) {
            for (y in 0 until sh) {
                val row = y * stride
                for (x in 0 until sw) out[y * sw + x] = read(row + x).toByte()
            }
        } else {
            for (ty in 0 until th) {
                val y0 = ty * sh / th
                val y1 = maxOf((ty + 1) * sh / th, y0 + 1)
                for (tx in 0 until tw) {
                    val x0 = tx * sw / tw
                    val x1 = maxOf((tx + 1) * sw / tw, x0 + 1)
                    var sum = 0
                    for (y in y0 until y1) {
                        val row = y * stride
                        for (x in x0 until x1) sum += read(row + x)
                    }
                    out[ty * tw + tx] = (sum / ((y1 - y0) * (x1 - x0))).toByte()
                }
            }
        }
        return LumaCopy(tw, th, out, rotation, sw, sh)
    }
}
