package de.mohrin.babyphone.rtc

import org.junit.Assert.assertFalse
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LandscapeRotationTest {
    private val g = 9.81f
    private val upright = floatArrayOf(0f, g, 0f)
    private val topLeft = floatArrayOf(g, 0f, 0f) // turned counter-clockwise = display rotation 90
    private val topRight = floatArrayOf(-g, 0f, 0f) // display rotation 270
    private val upsideDown = floatArrayOf(0f, -g, 0f)
    private val flat = floatArrayOf(0f, 0f, g)

    @Test
    fun physicalRotationFromGravity() {
        assertEquals(0, LandscapeRotation.physicalRotation(upright))
        assertEquals(90, LandscapeRotation.physicalRotation(topLeft))
        assertEquals(270, LandscapeRotation.physicalRotation(topRight))
        assertEquals(180, LandscapeRotation.physicalRotation(upsideDown))
        assertEquals(-1, LandscapeRotation.physicalRotation(flat))
        assertEquals(-1, LandscapeRotation.physicalRotation(null))
        // Lying almost flat (tilted only ~20 degrees) is still "flat".
        assertEquals(-1, LandscapeRotation.physicalRotation(floatArrayOf(3.3f, 0f, 9.2f)))
        // Tilted ~40 degrees out of the table counts.
        assertEquals(90, LandscapeRotation.physicalRotation(floatArrayOf(6.3f, 0f, 7.5f)))
        // Halfway between portrait and landscape (45 degrees): no decision (hysteresis band).
        assertEquals(-1, LandscapeRotation.physicalRotation(floatArrayOf(6.9f, 6.9f, 0f)))
        // 20 degrees off landscape: still landscape.
        assertEquals(90, LandscapeRotation.physicalRotation(floatArrayOf(9.2f, 3.35f, 0f)))
        assertEquals(270, LandscapeRotation.physicalRotation(floatArrayOf(-9.2f, -3.35f, 0f)))
        // Free fall / shaking / garbage.
        assertEquals(-1, LandscapeRotation.physicalRotation(floatArrayOf(0.5f, 0.5f, 0f)))
        assertEquals(-1, LandscapeRotation.physicalRotation(floatArrayOf(30f, 0f, 0f)))
        assertEquals(-1, LandscapeRotation.physicalRotation(floatArrayOf(Float.NaN, g, 0f)))
    }

    @Test
    fun webRtcFormulaForBackAndFrontCamera() {
        // Back camera, sensor 90 (typical phone): portrait 90, natural landscape 0, other 180.
        assertEquals(90, LandscapeRotation.frameRotation(90, front = false, deviceRotation = 0))
        assertEquals(0, LandscapeRotation.frameRotation(90, front = false, deviceRotation = 90))
        assertEquals(180, LandscapeRotation.frameRotation(90, front = false, deviceRotation = 270))
        // Front camera, sensor 270.
        assertEquals(270, LandscapeRotation.frameRotation(270, front = true, deviceRotation = 0))
        assertEquals(0, LandscapeRotation.frameRotation(270, front = true, deviceRotation = 90))
        assertEquals(180, LandscapeRotation.frameRotation(270, front = true, deviceRotation = 270))
    }

    @Test
    fun lyingInLandscapeStaysLandscapeAndUpright() {
        // The bug: phone lies in landscape, gets locked (display forced to portrait). Our choice
        // depends on gravity only, so the rotation stays 0 - landscape and upright.
        assertEquals(0, LandscapeRotation.choose(90, false, topLeft, previousDeviceRotation = -1))
        assertEquals(180, LandscapeRotation.choose(90, false, topRight, previousDeviceRotation = -1))
        assertEquals(0, LandscapeRotation.choose(270, true, topLeft, previousDeviceRotation = -1))
        assertEquals(180, LandscapeRotation.choose(270, true, topRight, previousDeviceRotation = -1))
    }

    @Test
    fun portraitOrFlatKeepsThePreviousLandscape() {
        assertEquals(180, LandscapeRotation.choose(90, false, upright, previousDeviceRotation = 270))
        assertEquals(180, LandscapeRotation.choose(90, false, flat, previousDeviceRotation = 270))
        assertEquals(180, LandscapeRotation.choose(90, false, upsideDown, previousDeviceRotation = 270))
        assertEquals(0, LandscapeRotation.choose(90, false, upright, previousDeviceRotation = 90))
        // No previous choice: the natural landscape (device rotation 90).
        assertEquals(0, LandscapeRotation.choose(90, false, upright, previousDeviceRotation = -1))
        assertEquals(0, LandscapeRotation.choose(90, false, null, previousDeviceRotation = -1))
        assertEquals(90, LandscapeRotation.chooseDeviceRotation(90, false, true, flat, -1))
    }

    @Test
    fun tabletSensorZeroUsesItsNaturalLandscape() {
        assertEquals(listOf(0, 180), LandscapeRotation.landscapeDeviceRotations(0, front = false, bufferLandscape = true))
        assertEquals(0, LandscapeRotation.choose(0, false, null, -1))
        assertEquals(180, LandscapeRotation.choose(0, false, upsideDown, -1))
    }

    @Test
    fun portraitBufferIsTurnedToLandscape() {
        val r = LandscapeRotation.choose(90, false, upright, -1, bufferLandscape = false)
        assertTrue(LandscapeRotation.isLandscape(false, r))
        assertEquals(90, r % 180)
    }

    @Test
    fun theSentPictureIsLandscapeInEveryCase() {
        val gravities = listOf(upright, topLeft, topRight, upsideDown, flat, null, floatArrayOf(6.9f, 6.9f, 0f))
        for (sensor in listOf(0, 90, 180, 270, 89, 271)) for (front in listOf(false, true)) for (buffer in listOf(true, false)) {
            for (grav in gravities) for (prev in listOf(-1, 0, 90, 180, 270, 45)) {
                val r = LandscapeRotation.choose(sensor, front, grav, prev, buffer)
                assertTrue("sensor=$sensor front=$front buffer=$buffer prev=$prev r=$r", LandscapeRotation.isLandscape(buffer, r))
                assertEquals(0, r % 90)
            }
        }
    }

    @Test
    fun chooserNeedsAStableNewOrientationBeforeFlipping() {
        val c = LandscapeChooser(holdMs = 1_000)
        assertEquals(0, c.update(0, 90, false, true, topLeft)) // first choice at once
        assertEquals(90, c.deviceRotation)
        // Turned to the other landscape: flips only after 1 s without interruption.
        assertEquals(0, c.update(100, 90, false, true, topRight))
        assertEquals(0, c.update(900, 90, false, true, topRight))
        assertEquals(0, c.update(1_000, 90, false, true, upright)) // interrupted (portrait): restart
        assertEquals(0, c.update(1_100, 90, false, true, topRight))
        assertEquals(0, c.update(2_099, 90, false, true, topRight))
        assertEquals(180, c.update(2_100, 90, false, true, topRight))
        assertEquals(270, c.deviceRotation)
        // Portrait / flat: stays.
        assertEquals(180, c.update(5_000, 90, false, true, upright))
        assertEquals(180, c.update(9_000, 90, false, true, flat))
        // A remembered choice (media rebuild) is used at once.
        assertEquals(180, LandscapeChooser(initialDeviceRotation = 270).update(0, 90, false, true, null))
    }

    @Test
    fun chooserReactsAtOnceWhenTheCameraChanges() {
        val c = LandscapeChooser(holdMs = 1_000)
        c.update(0, 90, false, true, topLeft)
        // Camera with sensor 0 (tablet-like): 90 is no landscape candidate there, re-chosen at once.
        val r = c.update(10, 0, false, true, topLeft)
        assertTrue(LandscapeRotation.isLandscape(true, r))
        assertEquals(0, c.deviceRotation)
    }

    @Test
    fun parsersForHooksAndCamera1Names() {
        assertArrayEquals(floatArrayOf(-9.8f, 0f, 0.5f), LandscapeRotation.parseGravity("-9.8, 0,0.5"), 0f)
        assertNull(LandscapeRotation.parseGravity("1,2"))
        assertNull(LandscapeRotation.parseGravity("a,b,c"))
        assertNull(LandscapeRotation.parseGravity(null))
        assertEquals(90, LandscapeRotation.orientationFromCamera1Name("Camera 0, Facing back, Orientation 90"))
        assertEquals(270, LandscapeRotation.orientationFromCamera1Name("Camera 1, Facing front, Orientation 270"))
        assertNull(LandscapeRotation.orientationFromCamera1Name("0"))
        assertEquals(0, LandscapeRotation.normalize(-10))
        assertEquals(270, LandscapeRotation.normalize(-90))
        assertEquals(0, LandscapeRotation.normalize(360))
    }

    @Test
    fun restartTakesTheFirstFreshReadingAtOnce() {
        // Camera was at 90 (top left); while it was off the phone was turned to 270 (top right).
        val c = LandscapeChooser(holdMs = 1_000)
        assertEquals(0, c.update(0, 90, false, true, topLeft))
        c.restart()
        assertTrue(c.awaitingFresh)
        // No reading yet after the restart (tracker cleared): the kept choice, never portrait.
        assertEquals(0, c.update(10_000, 90, false, true, null))
        assertEquals(0, c.update(10_050, 90, false, true, flat))
        // The first landscape reading wins immediately - no 1 s of an upside-down picture.
        assertEquals(180, c.update(10_100, 90, false, true, topRight))
        assertEquals(270, c.deviceRotation)
        assertFalse(c.awaitingFresh)
        // After that the hold applies again.
        assertEquals(180, c.update(10_200, 90, false, true, topLeft))
        assertEquals(180, c.update(11_199, 90, false, true, topLeft))
        assertEquals(0, c.update(11_200, 90, false, true, topLeft))
    }

    @Test
    fun seededChooserFollowsTheFirstFreshReading() {
        // Process-wide seed 90 from an earlier controller, phone now lies the other way.
        val c = LandscapeChooser(initialDeviceRotation = 90, holdMs = 1_000)
        assertEquals(0, c.update(0, 90, false, true, null)) // seed while there is no reading
        assertEquals(180, c.update(50, 90, false, true, topRight)) // at once, not after 1 s
    }

    @Test
    fun restartDropsAPendingChange() {
        val c = LandscapeChooser(holdMs = 1_000)
        c.update(0, 90, false, true, topLeft)
        c.update(100, 90, false, true, topRight) // pending 270
        c.restart()
        // Fresh reading says 90 again: taken, and the old pending 270 is gone.
        assertEquals(0, c.update(150, 90, false, true, topLeft))
        assertEquals(0, c.update(1_200, 90, false, true, topLeft))
        assertEquals(90, c.deviceRotation)
    }

    @Test
    fun syntheticUpMarkerIsUprightAfterTheChosenRotationInBothLandscapes() {
        for (grav in listOf(topLeft, topRight)) {
            val phys = LandscapeRotation.physicalRotation(grav)
            val up = LandscapeRotation.worldUpInBuffer(90, phys)
            val rotation = LandscapeRotation.choose(90, false, grav, -1)
            // The receiver turns the buffer clockwise by the frame rotation: the arrow ends up at 0 (up).
            assertEquals("gravity=${grav.toList()}", 0, (up + rotation) % 360)
        }
        assertEquals(0, LandscapeRotation.worldUpInBuffer(90, 90))
        assertEquals(180, LandscapeRotation.worldUpInBuffer(90, 270))
        assertEquals(270, LandscapeRotation.worldUpInBuffer(90, 0)) // upright portrait: world-up is buffer-left
        assertEquals(90, LandscapeRotation.worldUpInBuffer(90, 180))
        assertEquals(0, LandscapeRotation.worldUpInBuffer(90, -1)) // unknown: natural landscape
    }
}
