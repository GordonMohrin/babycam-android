package de.mohrin.babyphone.parent

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppVolumeTest {
    @Test
    fun clampKeepsTheRangeAndTheSteps() {
        assertEquals(AppVolume.MIN, AppVolume.clamp(0)) // never silent
        assertEquals(AppVolume.MIN, AppVolume.clamp(-50))
        assertEquals(AppVolume.MAX, AppVolume.clamp(999))
        assertEquals(100, AppVolume.clamp(100))
        assertEquals(60, AppVolume.clamp(57))
        assertEquals(50, AppVolume.clamp(54))
    }

    @Test
    fun gainAndLowWarning() {
        assertEquals(1.0, AppVolume.gain(AppVolume.DEFAULT), 1e-9)
        assertEquals(0.1, AppVolume.gain(0), 1e-9)
        assertEquals(2.0, AppVolume.gain(200), 1e-9)
        assertTrue(AppVolume.isLow(30))
        assertFalse(AppVolume.isLow(40))
    }

    @Test
    fun scaleAmplifiesWithClippingAndAttenuates() {
        val loud = shortArrayOf(1000, -1000, 30000, -30000, 0)
        AppVolume.scale(loud, 2.0)
        assertArrayEquals(shortArrayOf(2000, -2000, Short.MAX_VALUE, Short.MIN_VALUE, 0), loud)
        val quiet = shortArrayOf(1000, -1001)
        AppVolume.scale(quiet, 0.5)
        assertArrayEquals(shortArrayOf(500, -500), quiet)
        val same = shortArrayOf(123, -7)
        AppVolume.scale(same, 1.0)
        assertArrayEquals(shortArrayOf(123, -7), same)
        AppVolume.scale(same, Double.NaN) // ignored
        assertArrayEquals(shortArrayOf(123, -7), same)
    }
}
