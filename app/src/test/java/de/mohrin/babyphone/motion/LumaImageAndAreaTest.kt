package de.mohrin.babyphone.motion

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer

class LumaImageAndAreaTest {
    private val eps = 1e-9

    @Test
    fun downscaleAveragesBlocks() {
        val img = LumaImage(4, 2, floatArrayOf(0f, 4f, 8f, 8f, 4f, 0f, 8f, 8f))
        val d = img.downscale2x2()
        assertEquals(2, d.width)
        assertEquals(1, d.height)
        assertArrayEquals(floatArrayOf(2f, 8f), d.pixels, 0f)
    }

    @Test
    fun analysisGridSizes() {
        assertEquals(80, LumaImage.filled(160, 120, 1f).analysisGrid().width)
        assertEquals(60, LumaImage.filled(160, 120, 1f).analysisGrid().height)
        assertEquals(45, LumaImage.filled(160, 90, 1f).analysisGrid().height)
        assertEquals(45, LumaImage.filled(90, 160, 1f).analysisGrid().width)
        assertEquals(80, LumaImage.filled(80, 60, 1f).analysisGrid().width)
        assertEquals(80, LumaImage.filled(640, 480, 1f).analysisGrid().width)
    }

    @Test
    fun rotationIsClockwise() {
        // 3x2:  1 2 3
        //       4 5 6
        val img = LumaImage(3, 2, floatArrayOf(1f, 2f, 3f, 4f, 5f, 6f))
        val r90 = img.rotated(90)
        assertEquals(2, r90.width)
        assertEquals(3, r90.height)
        assertArrayEquals(floatArrayOf(4f, 1f, 5f, 2f, 6f, 3f), r90.pixels, 0f)
        assertArrayEquals(floatArrayOf(6f, 5f, 4f, 3f, 2f, 1f), img.rotated(180).pixels, 0f)
        val r270 = img.rotated(270)
        assertArrayEquals(floatArrayOf(3f, 6f, 2f, 5f, 1f, 4f), r270.pixels, 0f)
        assertEquals(img, img.rotated(0))
        assertEquals(img, img.rotated(360))
        assertEquals(r270, img.rotated(-90))
        assertEquals(img, r90.rotated(270))
    }

    @Test
    fun bytesInit() {
        val img = LumaImage.fromBytes(byteArrayOf(0, 128.toByte(), 255.toByte(), 7), 2, 2)
        assertEquals(128f, img[1, 0], 0f)
        assertEquals(255f, img[0, 1], 0f)
        assertEquals(97.5f, img.mean, 0f)
    }

    @Test
    fun lumaFitKeepsAspectAndEvenSizes() {
        assertEquals(160 to 120, LumaCapture.lumaFit(640, 480))
        assertEquals(160 to 90, LumaCapture.lumaFit(1280, 720))
        assertEquals(90 to 160, LumaCapture.lumaFit(720, 1280))
        assertEquals(120 to 90, LumaCapture.lumaFit(120, 90)) // small enough: unchanged
        assertEquals(160 to 2, LumaCapture.lumaFit(1000, 3)) // at least 2
    }

    @Test
    fun yPlaneIsBoxSampledRespectingTheStride() {
        // 640x480 with stride 704 (padding filled with 255, must never be read): each 4x4 block
        // gets the value of its block index pattern.
        val w = 640
        val h = 480
        val stride = 704
        val plane = ByteArray(stride * h) { 255.toByte() }
        for (y in 0 until h) for (x in 0 until w) plane[y * stride + x] = (((x / 4) + (y / 4)) % 200).toByte()
        val copy = LumaCapture.fromYPlane(plane, w, h, stride, rotation = 90)!!
        assertEquals(160, copy.width)
        assertEquals(120, copy.height)
        assertEquals(90, copy.rotation)
        assertEquals(640, copy.sourceWidth)
        assertEquals(480, copy.sourceHeight)
        for (ty in 0 until 120) for (tx in 0 until 160) {
            assertEquals("($tx,$ty)", (tx + ty) % 200, copy.y[ty * 160 + tx].toInt() and 0xFF)
        }
        // The same through a direct ByteBuffer that starts at a position.
        val buf = ByteBuffer.allocateDirect(plane.size + 10)
        buf.position(10)
        buf.put(plane)
        buf.position(10)
        val viaBuffer = LumaCapture.fromYPlane(buf, w, h, stride)!!
        assertArrayEquals(copy.y, viaBuffer.y)
        assertEquals(10, buf.position())
        // Box mean: a 2x2 block 0/100/200/100 -> 100.
        val small = byteArrayOf(0, 100, 100, 200.toByte())
        val one = LumaCapture.fromYPlane(small, 2, 2, 2, fitLong = 1)
        assertNull(one) // fitLong below 2 is refused
        val mean = LumaCapture.fromYPlane(ByteArray(4 * 2) { if (it % 4 < 2) 0 else 200.toByte() }, 4, 2, 4, fitLong = 2)!!
        assertEquals(2, mean.width)
        assertEquals(0, mean.y[0].toInt() and 0xFF)
        assertEquals(200, mean.y[1].toInt() and 0xFF)
        // Too short a plane or a stride below the width: no copy.
        assertNull(LumaCapture.fromYPlane(ByteArray(10), 4, 4, 4))
        assertNull(LumaCapture.fromYPlane(ByteArray(100), 8, 4, 4))
        assertNull(LumaCapture.fromYPlane(ByteArray(0), 0, 0, 0))
    }

    @Test
    fun smallPlaneIsPackedAndFeedsTheMonitorImage() {
        val stride = 5
        val plane = ByteArray(stride * 2) { it.toByte() }
        val copy = LumaCapture.fromYPlane(plane, 3, 2, stride)!!
        assertArrayEquals(byteArrayOf(0, 1, 2, 5, 6, 7), copy.y)
        assertEquals(LumaImage(3, 2, floatArrayOf(0f, 1f, 2f, 5f, 6f, 7f)), copy.image())
    }

    @Test
    fun areaClamping() {
        val tiny = MotionArea(0.95, 0.5, 0.01, 0.01).clamped()
        assertEquals(0.10, tiny.w, eps)
        assertEquals(0.10, tiny.h, eps)
        assertEquals(0.90, tiny.x, eps)
        assertEquals(0.455, tiny.y, eps)
        val outside = MotionArea(-0.2, 0.5, 0.5, 0.8).clamped()
        assertEquals(0.0, outside.x, eps)
        assertEquals(0.3, outside.w, eps)
        assertEquals(0.5, outside.y, eps)
        assertEquals(0.5, outside.h, eps)
        assertEquals(MotionArea.WHOLE, MotionArea(Double.NaN, 0.0, 1.0, 1.0).clamped())
        val negative = MotionArea(0.6, 0.6, -0.4, -0.4).clamped()
        assertEquals(0.2, negative.x, eps)
        assertEquals(0.4, negative.w, eps)
        assertTrue(MotionArea.WHOLE.isWhole)
        assertFalse(tiny.isWhole)
    }

    @Test
    fun areaCells() {
        val left = MotionArea(0.0, 0.0, 0.5, 1.0)
        assertEquals(2_400, left.cellCount(80, 60))
        val mask = left.cells(80, 60)
        assertTrue(mask[39])
        assertFalse(mask[40])
        assertEquals(3_600, MotionArea.WHOLE.cellCount(80, 45))
        // The minimum area has 8x6 = 48 cells on 80x60 and is grown to 48 on 80x45.
        val minimal = MotionArea(0.4, 0.4, 0.1, 0.1)
        assertEquals(48, minimal.cellCount(80, 60))
        assertTrue(minimal.cellCount(80, 45) >= MotionConfig.MIN_REGION_CELLS)
        assertEquals(0, MotionArea(0.2, 0.2, 0.5, 0.5).cells(0, 0).size)
    }

    @Test
    fun pictureFrameAndRoundTrip() {
        // 4:3 picture in a portrait 390x844 view: full width, centred vertically.
        val f = MotionArea.pictureFrame(390.0, 844.0, 640.0, 480.0)
        assertEquals(390.0, f.width, 1e-6)
        assertEquals(292.5, f.height, 1e-6)
        assertEquals((844 - 292.5) / 2, f.y, 1e-6)
        // Portrait picture in a landscape view: bars left and right.
        val g = MotionArea.pictureFrame(800.0, 400.0, 480.0, 640.0)
        assertEquals(400.0, g.height, 1e-6)
        assertEquals(300.0, g.width, 1e-6)
        assertEquals(250.0, g.x, 1e-6)
        assertEquals(MotionRect.ZERO, MotionArea.pictureFrame(0.0, 0.0, 1.0, 1.0))
        // Unknown video size: the whole container.
        assertEquals(MotionRect(0.0, 0.0, 300.0, 200.0), MotionArea.pictureFrame(300.0, 200.0, 0.0, 0.0))

        val a = MotionArea(0.1, 0.2, 0.5, 0.4)
        val back = MotionArea.fromRect(a.rectIn(f), f)
        assertEquals(a.x, back.x, eps)
        assertEquals(a.y, back.y, eps)
        assertEquals(a.w, back.w, eps)
        assertEquals(a.h, back.h, eps)
        // Dragged beyond the picture: clamped.
        val over = MotionArea.fromRect(MotionRect(-50.0, f.y - 20, 1_000.0, 100.0), f)
        assertEquals(0.0, over.x, eps)
        assertEquals(1.0, over.w, eps)
        assertEquals(MotionArea.WHOLE, MotionArea.fromRect(MotionRect(1.0, 1.0, 1.0, 1.0), MotionRect.ZERO))
    }

    @Test
    fun presets() {
        assertEquals(listOf("whole", "left", "right", "top", "bottom", "centre"), MotionAreaPreset.entries.map { it.key })
        assertEquals("0.00,0.00,0.50,1.00", MotionAreaPreset.LEFT.area.logValue)
        assertEquals("0.50,0.00,0.50,1.00", MotionAreaPreset.RIGHT.area.logValue)
        assertEquals("0.00,0.00,1.00,0.50", MotionAreaPreset.TOP.area.logValue)
        assertEquals("0.00,0.50,1.00,0.50", MotionAreaPreset.BOTTOM.area.logValue)
        assertEquals("0.25,0.25,0.50,0.50", MotionAreaPreset.CENTRE.area.logValue)
        assertEquals(MotionArea.WHOLE, MotionAreaPreset.WHOLE.area)
        for (p in MotionAreaPreset.entries) {
            assertEquals(p.key, p.area, p.area.clamped())
            assertEquals(p.key, p, MotionAreaPreset.matching(p.area))
        }
        assertNull(MotionAreaPreset.matching(MotionArea(0.1, 0.1, 0.3, 0.3)))
        assertEquals(MotionText.PRESET_CENTRE, MotionAreaPreset.CENTRE.text)
    }

    @Test
    fun scaledAroundTheCentre() {
        val a = MotionArea(0.3, 0.3, 0.4, 0.2)
        val up = a.scaled(1.1)
        assertEquals(0.44, up.w, eps)
        assertEquals(0.22, up.h, eps)
        assertEquals(0.5, up.x + up.w / 2, eps)
        assertEquals(0.4, up.y + up.h / 2, eps)
        val down = a.scaled(1 / 1.1)
        assertEquals(0.4 / 1.1, down.w, eps)
        assertEquals(0.5, down.x + down.w / 2, eps)
        // At the edge it grows and is shifted back into the picture.
        assertEquals("0.00,0.00,0.55,1.00", MotionAreaPreset.LEFT.area.scaled(1.1).logValue)
        // Never larger than the picture, never smaller than the minimum.
        assertEquals(MotionArea.WHOLE, MotionArea.WHOLE.scaled(1.1))
        var small = MotionArea(0.45, 0.45, 0.12, 0.12)
        repeat(10) { small = small.scaled(1 / 1.1) }
        assertEquals(MotionConfig.MIN_REGION_SIDE, small.w, eps)
        assertEquals(MotionConfig.MIN_REGION_SIDE, small.h, eps)
        assertEquals(0.51, small.x + small.w / 2, eps)
        var big = MotionArea(0.8, 0.8, 0.2, 0.2)
        repeat(40) { big = big.scaled(1.1) }
        assertTrue(big.logValue, big.isWhole)
        assertEquals(a, a.scaled(0.0))
        assertEquals(a, a.scaled(Double.NaN))
    }

    @Test
    fun logValue() {
        assertEquals("full", MotionArea.WHOLE.logValue)
        assertEquals("0.10,0.20,0.50,0.40", MotionArea(0.1, 0.2, 0.5, 0.4).logValue)
    }
}
