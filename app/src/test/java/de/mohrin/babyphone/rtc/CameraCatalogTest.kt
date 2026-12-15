package de.mohrin.babyphone.rtc

import de.mohrin.babyphone.protocol.CameraFacing
import de.mohrin.babyphone.protocol.CameraInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CameraCatalogTest {
    // Pixel-3-like main back camera: 4.44 mm on a 5.76 x 4.29 mm sensor (~78 degrees diagonal).
    private val back = CameraSpec("0", CameraFacing.BACK, 4.44f, 5.76f, 4.29f, 90)
    private val front = CameraSpec("1", CameraFacing.FRONT, 3.38f, 4.54f, 3.42f, 270) // ~80 degrees: not wide
    private val frontWide = CameraSpec("2", CameraFacing.FRONT, 2.3f, 4.54f, 3.42f, 270) // ~102 degrees

    @Test
    fun fieldOfViewFromFocalLengthAndSensor() {
        val fov = CameraCatalog.diagonalFovDeg(4.44f, 5.76f, 4.29f)!!
        assertEquals(77.9, fov, 0.5)
        assertNull(CameraCatalog.diagonalFovDeg(null, 5f, 4f))
        assertNull(CameraCatalog.diagonalFovDeg(0f, 5f, 4f))
        assertNull(CameraCatalog.diagonalFovDeg(4f, -1f, 4f))
        assertNull(CameraCatalog.diagonalFovDeg(Float.NaN, 5f, 4f))
    }

    @Test
    fun labelsBackFrontAndWide() {
        val list = CameraCatalog.build(listOf(back, front, frontWide))
        assertEquals(listOf("Back", "Front", "Front (wide)"), list.map { CameraCatalog.label(it) })
        assertEquals(listOf(0, 0, 0), list.map { it.number })
    }

    @Test
    fun wideComparesWithTheMainBackCameraNotWithATelephoto() {
        val tele = CameraSpec("3", CameraFacing.BACK, 7.0f, 5.76f, 4.29f, 90) // ~54 degrees
        val ultra = CameraSpec("4", CameraFacing.BACK, 2.2f, 5.76f, 4.29f, 90) // ~117 degrees
        val list = CameraCatalog.build(listOf(back, tele, ultra))
        // Main and tele both "Back" (not wide): numbered; the ultra-wide one is unique.
        assertEquals(listOf("Back 1", "Back 2", "Back (wide)"), list.map { CameraCatalog.label(it) })
    }

    @Test
    fun aWideBackCameraNextToANormalFrontCameraIsTheWideOne() {
        // Like the Android emulator: back ~116 degrees, front ~78 degrees.
        val wideBack = CameraSpec("10", CameraFacing.BACK, 2.6f, 5.76f, 4.29f, 90)
        val list = CameraCatalog.build(listOf(front.copy(id = "1", focalLengthMm = 4.44f, sensorWidthMm = 5.76f, sensorHeightMm = 4.29f), wideBack))
        assertEquals(listOf("Front", "Back (wide)"), list.map { CameraCatalog.label(it) })
    }

    @Test
    fun duplicateLabelsAreNumberedAndUniqueOnesAreNot() {
        val front2 = front.copy(id = "5")
        val list = CameraCatalog.build(listOf(back, front, front2))
        assertEquals(listOf("Back", "Front 1", "Front 2"), list.map { CameraCatalog.label(it) })
        assertEquals(list.map { CameraCatalog.label(it) }.toSet().size, list.size)
    }

    @Test
    fun missingLensDataIsNeverWideAndDuplicateIdsCollapse() {
        val unknown = CameraSpec("7", CameraFacing.FRONT)
        val list = CameraCatalog.build(listOf(back, unknown, unknown))
        assertEquals(2, list.size)
        assertFalse(list[1].wide)
        // No back camera: the first camera is the reference.
        val fronts = CameraCatalog.build(listOf(front, frontWide))
        assertEquals(listOf(false, true), fronts.map { it.wide })
        // Reference without lens data: nobody is wide.
        assertTrue(CameraCatalog.build(listOf(CameraSpec("0", CameraFacing.BACK), frontWide)).none { it.wide })
        assertTrue(CameraCatalog.build(emptyList()).isEmpty())
    }

    @Test
    fun localizedWordsAndStats() {
        val de = CameraWords("Hinten", "Vorne", "Extern", "%1\$s (Weitwinkel)", "%1\$s %2\$d")
        assertEquals("Vorne 2 (Weitwinkel)", CameraCatalog.label(CameraInfo("9", CameraFacing.FRONT, wide = true, number = 2), de))
        val list = CameraCatalog.build(listOf(back, frontWide))
        assertEquals("0:Back|2:Front_(wide)", CameraCatalog.statsList(list))
        assertEquals("-", CameraCatalog.statsList(emptyList()))
        assertEquals("-", CameraCatalog.statsLabel(null))
    }

    @Test
    fun syntheticCamerasAreBackAndWideFront() {
        val list = CameraCatalog.build(CameraCatalog.syntheticSpecs(withBroken = false))
        assertEquals(listOf("Back", "Front (wide)"), list.map { CameraCatalog.label(it) })
        assertEquals(3, CameraCatalog.syntheticSpecs(withBroken = true).size)
    }

    private val cams = listOf(
        CameraInfo("0", CameraFacing.BACK),
        CameraInfo("1", CameraFacing.FRONT),
        CameraInfo("2", CameraFacing.FRONT, wide = true),
    )

    @Test
    fun defaultIsBackThenFrontThenAny() {
        assertEquals("0", CameraChoice.default(cams)?.id)
        assertEquals("1", CameraChoice.default(cams.drop(1))?.id)
        assertEquals("x", CameraChoice.default(listOf(CameraInfo("x", CameraFacing.EXTERNAL)))?.id)
        assertNull(CameraChoice.default(emptyList()))
    }

    @Test
    fun storedChoiceAndFallbackWhenItIsGone() {
        assertEquals(CameraChoice.Resolved(cams[2], false), CameraChoice.resolve("2", cams))
        assertEquals(CameraChoice.Resolved(cams[0], false), CameraChoice.resolve(null, cams))
        assertEquals(CameraChoice.Resolved(cams[0], false), CameraChoice.resolve("  ", cams))
        // The stored camera no longer exists: default, and say so.
        assertEquals(CameraChoice.Resolved(cams[0], true), CameraChoice.resolve("7", cams))
        assertEquals(CameraChoice.Resolved(null, true), CameraChoice.resolve("7", emptyList()))
    }

    @Test
    fun nextCyclesAndRequestsAreParsed() {
        assertEquals("1", CameraChoice.next("0", cams)?.id)
        assertEquals("0", CameraChoice.next("2", cams)?.id)
        assertEquals("0", CameraChoice.next("gone", cams)?.id)
        assertEquals("0", CameraChoice.next(null, cams)?.id)
        assertNull(CameraChoice.next("0", emptyList()))
        assertEquals("0", CameraChoice.next("0", cams.take(1))?.id)
        assertEquals("2", CameraChoice.parseRequest("2", "0", cams)?.id)
        assertEquals("1", CameraChoice.parseRequest("next", "0", cams)?.id)
        assertEquals("1", CameraChoice.parseRequest(" NEXT ", "0", cams)?.id)
        assertNull(CameraChoice.parseRequest("9", "0", cams))
        assertNull(CameraChoice.parseRequest("", "0", cams))
        assertNull(CameraChoice.parseRequest(null, "0", cams))
    }

    @Test
    fun frontCameraLandscapeIsUprightLikeTheBackCamera() {
        // Both cameras allow the same device rotations, so a switch keeps the landscape choice,
        // and both give frame rotation 0 for the natural landscape (top of the phone left).
        assertEquals(
            LandscapeRotation.landscapeDeviceRotations(90, false, true),
            LandscapeRotation.landscapeDeviceRotations(270, true, true),
        )
        assertEquals(0, LandscapeRotation.frameRotation(90, false, 90))
        assertEquals(0, LandscapeRotation.frameRotation(270, true, 90))
        assertEquals(180, LandscapeRotation.frameRotation(270, true, 270))
        // Synthetic front camera: the marker ends up upright after the chosen rotation.
        for (d in listOf(90, 270)) {
            val up = LandscapeRotation.worldUpInBuffer(270, d, front = true)
            assertEquals(0, Math.floorMod(up + LandscapeRotation.frameRotation(270, true, d), 360))
        }
        val chooser = LandscapeChooser()
        val topRight = floatArrayOf(-9.81f, 0f, 0f)
        assertEquals(180, chooser.update(0, 90, false, true, topRight))
        chooser.restart() // camera switch = new capture start
        assertEquals(180, chooser.update(10, 270, true, true, topRight))
    }
}
