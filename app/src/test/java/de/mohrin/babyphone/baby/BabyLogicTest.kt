package de.mohrin.babyphone.baby

import de.mohrin.babyphone.protocol.BabyStatus
import de.mohrin.babyphone.protocol.DeviceHealth
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class BabyLogicTest {
    private val base = BabyStatus(80, true, 30.0, DeviceHealth.OK, DeviceHealth.OK, 1, true)

    @Test
    fun statusIsSentFirstPeriodicallyAndOnChange() {
        assertTrue(StatusSendPolicy.shouldSend(null, 0, base, 0))
        assertFalse(StatusSendPolicy.shouldSend(base, 0, base, 4_999))
        assertTrue(StatusSendPolicy.shouldSend(base, 0, base, 5_000))
        assertTrue(StatusSendPolicy.shouldSend(base, 0, base.copy(mic = DeviceHealth.FAILED), 100))
        assertTrue(StatusSendPolicy.shouldSend(base, 0, base.copy(batteryPercent = 79), 100))
        assertTrue(StatusSendPolicy.shouldSend(base, 0, base.copy(charging = false), 100))
        assertTrue(StatusSendPolicy.shouldSend(base, 0, base.copy(parents = 2), 100))
        assertTrue(StatusSendPolicy.shouldSend(base, 0, base.copy(video = false), 100))
        // Temperature jitter alone does not trigger, a full degree does.
        assertFalse(StatusSendPolicy.shouldSend(base, 0, base.copy(temperatureC = 30.6), 100))
        assertTrue(StatusSendPolicy.shouldSend(base, 0, base.copy(temperatureC = 31.0), 100))
        assertTrue(StatusSendPolicy.shouldSend(base, 0, base.copy(temperatureC = null), 100))
    }

    @Test
    fun nobodyHintAlsoWhenNoParentEverConnected() {
        val w = NobodyListeningWatch(thresholdMs = 120_000)
        // Never connected: the hint comes after the threshold counted from the start.
        assertFalse(w.update(0, 0, true).alert)
        assertFalse(w.update(119_999, 0, true).alert)
        val first = w.update(120_000, 0, true)
        assertTrue(first.alert)
        assertTrue(first.beep)
        assertEquals(120_000, first.nobodyForMs)
        assertFalse(w.everConnected)
        // A parent connects: hint gone; after it leaves the time counts anew.
        assertEquals(-1, w.update(600_500, 1, true).nobodyForMs)
        assertTrue(w.everConnected)
        assertFalse(w.update(601_000, 0, true).alert)
        assertFalse(w.update(720_999, 0, true).alert)
        val r = w.update(721_000, 0, true)
        assertTrue(r.alert)
        assertTrue(r.beep)
        assertEquals(120_000, r.nobodyForMs)
    }

    @Test
    fun nobodyBeepsEveryThirtySecondsAndStopsWhenAParentReturns() {
        val w = NobodyListeningWatch(thresholdMs = 60_000)
        w.update(0, 1, true)
        var beeps = 0
        var t = 1_000L
        while (t <= 1_000 + 60_000 + 95_000) {
            if (w.update(t, 0, true).beep) beeps++
            t += 1_000
        }
        assertEquals(4, beeps) // at 60 s, 90 s, 120 s, 150 s
        val back = w.update(t, 1, true)
        assertFalse(back.alert)
        assertFalse(back.beep)
    }

    @Test
    fun beepCanBeSwitchedOffButTheHintStays() {
        val w = NobodyListeningWatch(thresholdMs = 1_000)
        w.update(0, 1, false)
        w.update(10, 0, false)
        val r = w.update(5_000, 0, false)
        assertTrue(r.alert)
        assertFalse(r.beep)
    }

    @Test
    fun micHealthProbesWithBackoffAndRecovers() {
        val m = MicHealth(listOf(2_000, 4_000, 8_000))
        assertFalse(m.failed)
        assertFalse(m.probeDue(0))
        assertTrue(m.onError(0, "record: phone call"))
        assertFalse("second error is not a new failure", m.onError(100, "again"))
        assertTrue(m.failed)
        assertFalse(m.probeDue(1_999))
        assertTrue(m.probeDue(2_000))
        m.onProbe(2_000, ok = false)
        assertFalse(m.probeDue(5_999))
        assertTrue(m.probeDue(6_000)) // +4 s
        m.onProbe(6_000, ok = false)
        assertTrue(m.probeDue(14_000)) // +8 s
        m.onProbe(14_000, ok = false)
        assertTrue(m.probeDue(22_000)) // capped at 8 s
        assertTrue(m.onRecording())
        assertFalse(m.failed)
        assertNull(m.lastError)
        assertFalse(m.probeDue(1_000_000))
        assertFalse(m.onRecording())
    }

    @Test
    fun batteryExtrasAreInterpreted() {
        val b = BatteryReader.fromExtras(level = 57, scale = 100, status = 3 /* discharging */, plugged = 0, tempTenths = 315)
        assertEquals(57, b.percent)
        assertFalse(b.charging)
        assertEquals(31.5, b.temperatureC!!, 0.001)
        val c = BatteryReader.fromExtras(level = 128, scale = 255, status = 5 /* full */, plugged = 1, tempTenths = Int.MIN_VALUE)
        assertEquals(50, c.percent)
        assertTrue(c.charging)
        assertNull(c.temperatureC)
        assertEquals(-1, BatteryReader.fromExtras(-1, -1, -1, 0, 200).percent)
    }

    @Test
    fun hintToneIsQuietAndClickFree() {
        val pcm = HintTone.pcm()
        assertEquals(0, pcm.first().toInt())
        assertTrue(abs(pcm.last().toInt()) < 50)
        val peak = pcm.maxOf { abs(it.toInt()) }
        assertTrue("peak $peak", peak <= (HintTone.AMPLITUDE * Short.MAX_VALUE).toInt() + 1)
        var maxStep = 0
        for (i in 1 until pcm.size) maxStep = maxOf(maxStep, abs(pcm[i] - pcm[i - 1]))
        assertTrue("step $maxStep", maxStep < 3_000)
    }

    @Test
    fun defaultMicProbeBackoffIsCappedAtFiveSeconds() {
        val m = MicHealth()
        m.onError(0, "busy")
        assertTrue(m.probeDue(2_000))
        var t = 2_000L
        var last = 0L
        repeat(10) {
            m.onProbe(t, ok = false)
            var next = t
            while (!m.probeDue(next)) next += 100
            last = next - t
            assertTrue("delay $last", last <= MicHealth.MAX_RETRY_DELAY_MS)
            t = next
        }
        assertEquals(5_000L, last)
        assertEquals(MicHealth.MAX_RETRY_DELAY_MS, MicHealth.DEFAULT_RETRY_DELAYS_MS.max())
    }

    @Test
    fun batteryChangesTriggerAStatusPromptlyButRateLimited() {
        val gate = BatteryChangeGate(minIntervalMs = 1_000)
        val b = BatteryInfo(57, false, 30.0)
        assertFalse("first value is the baseline", gate.onBattery(0, b))
        assertFalse("no change", gate.onBattery(5_000, b))
        assertFalse("voltage-only broadcast / small temp jitter", gate.onBattery(6_000, b.copy(temperatureC = 30.4)))
        assertTrue(gate.onBattery(7_000, b.copy(percent = 56)))
        assertFalse("rate-limited", gate.onBattery(7_300, b.copy(percent = 56, charging = true)))
        assertTrue("after 1 s", gate.onBattery(8_000, b.copy(percent = 56, charging = true)))
        assertTrue(gate.onBattery(9_000, b.copy(percent = 56, charging = true, temperatureC = 31.0)))
        assertTrue(BatteryChangeGate.relevantChange(b, b.copy(temperatureC = null)))
        assertFalse(BatteryChangeGate.relevantChange(b, b.copy(temperatureC = 30.9)))
    }
}
