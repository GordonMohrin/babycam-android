package de.mohrin.babyphone.parent

import de.mohrin.babyphone.protocol.BabyStatus
import de.mohrin.babyphone.protocol.DeviceHealth
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BabyHealthTest {
    private fun st(bat: Int, charging: Boolean = false, temp: Double? = 30.0, camera: DeviceHealth = DeviceHealth.OK, video: Boolean = true) =
        BabyStatus(bat, charging, temp, DeviceHealth.OK, camera, 1, video)

    @Test
    fun lowBatteryWarnsOnceWithHysteresis() {
        val w = BabyHealthWatch()
        assertTrue(w.update(st(16)).isEmpty())
        assertEquals(setOf(BabyWarning.LOW_BATTERY), w.update(st(15)))
        assertTrue("no second sound", w.update(st(14)).isEmpty())
        assertEquals(setOf(BabyWarning.LOW_BATTERY), w.active)
        w.update(st(19))
        assertEquals(setOf(BabyWarning.LOW_BATTERY), w.active)
        w.update(st(20))
        assertTrue(w.active.isEmpty())
    }

    @Test
    fun chargingClearsLowBattery() {
        val w = BabyHealthWatch()
        w.update(st(10))
        w.update(st(10, charging = true))
        assertTrue(w.active.isEmpty())
        assertEquals("unplugged again: warns again", setOf(BabyWarning.LOW_BATTERY), w.update(st(10)))
    }

    @Test
    fun unknownBatteryNeverWarns() {
        val w = BabyHealthWatch()
        assertTrue(w.update(st(-1)).isEmpty())
        assertTrue(w.active.isEmpty())
    }

    @Test
    fun heatWarnsAtFortyFiveAndClearsAtFortyTwo() {
        val w = BabyHealthWatch()
        assertTrue(w.update(st(80, temp = 44.9)).isEmpty())
        assertEquals(setOf(BabyWarning.HOT), w.update(st(80, temp = 45.0)))
        w.update(st(80, temp = 43.0))
        assertEquals(setOf(BabyWarning.HOT), w.active)
        w.update(st(80, temp = 42.0))
        assertTrue(w.active.isEmpty())
        w.update(st(80, temp = null))
        assertTrue(w.active.isEmpty())
    }

    @Test
    fun cameraFailureIsAWarningOnlyWhenVideoIsWanted() {
        val w = BabyHealthWatch()
        assertEquals(setOf(BabyWarning.CAMERA_FAILED), w.update(st(80, camera = DeviceHealth.FAILED)))
        assertTrue(BabyWarning.CAMERA_FAILED !in BabyHealthWatch.AUDIBLE)
        w.update(st(80, camera = DeviceHealth.FAILED, video = false))
        assertTrue(w.active.isEmpty())
    }

    @Test
    fun noStatusClearsEverything() {
        val w = BabyHealthWatch()
        w.update(st(5, temp = 50.0))
        assertEquals(2, w.active.size)
        assertTrue(w.update(null).isEmpty())
        assertTrue(w.active.isEmpty())
    }
}
