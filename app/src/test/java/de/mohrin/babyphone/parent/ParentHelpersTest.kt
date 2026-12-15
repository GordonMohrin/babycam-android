package de.mohrin.babyphone.parent

import de.mohrin.babyphone.util.Backoff
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class ParentHelpersTest {
    @Test
    fun volumeClassification() {
        assertEquals(VolumeStatus.UNKNOWN, VolumeCheck.classify(-1, 15))
        assertEquals(VolumeStatus.UNKNOWN, VolumeCheck.classify(3, 0))
        assertEquals(VolumeStatus.OFF, VolumeCheck.classify(0, 15))
        assertEquals(VolumeStatus.LOW, VolumeCheck.classify(2, 15)) // < 3
        assertEquals(VolumeStatus.OK, VolumeCheck.classify(3, 15))
        assertEquals(VolumeStatus.OK, VolumeCheck.classify(15, 15))
        assertEquals(VolumeStatus.LOW, VolumeCheck.classify(1, 7))
        assertEquals(VolumeStatus.OK, VolumeCheck.classify(2, 7))
    }

    @Test
    fun raiseTargetNeverLowersAndStaysInRange() {
        assertEquals(9, VolumeCheck.raiseTarget(0, 15))
        assertEquals(9, VolumeCheck.raiseTarget(2, 15))
        assertEquals(13, VolumeCheck.raiseTarget(12, 15))
        assertEquals(15, VolumeCheck.raiseTarget(15, 15))
        assertEquals(5, VolumeCheck.raiseTarget(0, 7))
        assertEquals(0, VolumeCheck.raiseTarget(0, 0))
    }

    @Test
    fun counterRateUsesTimestamps() {
        assertEquals(15.0, counterRate(100, 1_000_000.0, 115, 2_000_000.0), 1e-9)
        assertEquals(30.0, counterRate(100, 0.0, 115, 500_000.0), 1e-9)
        assertEquals(-1.0, counterRate(-1, 0.0, 115, 500_000.0), 0.0)
        assertEquals(-1.0, counterRate(100, 0.0, 90, 500_000.0), 0.0) // counter went back
        assertEquals(-1.0, counterRate(100, 5.0, 110, 5.0), 0.0) // no time passed
    }

    @Test
    fun levelMeterUsesDbScale() {
        assertEquals(0f, levelMeterFraction(-1.0), 0f)
        assertEquals(0f, levelMeterFraction(0.0), 0f)
        assertEquals(1f, levelMeterFraction(1.0), 1e-6f)
        assertEquals(1f, levelMeterFraction(2.0), 1e-6f)
        assertEquals(0.5f, levelMeterFraction(0.0316227766), 1e-4f) // -60 dB floor, -30 dB = half
        assertEquals(0f, levelMeterFraction(0.001), 1e-6f) // -60 dB = floor
        assertEquals(0f, levelMeterFraction(1e-5), 0f) // below floor
        // quiet sounds stay visible
        assertTrue(levelMeterFraction(0.01) > 0.3f)
    }

    @Test
    fun durationFormatting() {
        assertEquals("-", formatDuration(-1))
        assertEquals("0 s", formatDuration(0))
        assertEquals("59 s", formatDuration(59_999))
        assertEquals("1 min", formatDuration(60_000))
        assertEquals("59 min", formatDuration(3_599_000))
        assertEquals("1 h 00 min", formatDuration(3_600_000))
        assertEquals("2 h 05 min", formatDuration(7_500_000))
    }

    @Test
    fun alarmToneLoopIsCleanAndLoud() {
        val pcm = AlarmTone.pcm()
        val expected = AlarmTone.PATTERN.sumOf { it.second.toLong() * AlarmTone.SAMPLE_RATE / 1000 }.toInt()
        assertEquals(expected, pcm.size)
        assertTrue(AlarmTone.loopDurationMs() in 800..1500)
        // starts and ends in silence: no click at the loop point
        assertEquals(0, pcm.first().toInt())
        assertTrue(abs(pcm.last().toInt()) < 200)
        val peak = pcm.maxOf { abs(it.toInt()) }
        assertTrue("peak $peak", peak > (Short.MAX_VALUE * 0.75).toInt())
        assertTrue(peak <= (Short.MAX_VALUE * AlarmTone.AMPLITUDE).toInt() + 1)
        // a pause exists (beeps, not a constant tone)
        val silentRun = pcm.toList().windowed(200, 200).count { w -> w.all { it.toInt() == 0 } }
        assertTrue(silentRun > 0)
        // no sample-to-sample jump bigger than a 1.5 kHz sine at full amplitude allows
        val maxStep = (2 * Math.PI * 1_500 / AlarmTone.SAMPLE_RATE * Short.MAX_VALUE).toInt() + 50
        for (i in 1 until pcm.size) assertTrue(abs(pcm[i] - pcm[i - 1]) <= maxStep)
    }

    @Test
    fun parentReconnectBackoffIsFastAndCapped() {
        val b = Backoff(ParentService.BACKOFF_MIN_MS, ParentService.BACKOFF_MAX_MS)
        assertEquals(listOf(500L, 1_000L, 2_000L, 4_000L, 5_000L, 5_000L), List(6) { b.next() })
        b.reset()
        assertEquals(500L, b.next())
    }

    @Test
    fun linkStateFollowsSupervision() {
        assertEquals(LinkState.CONNECTED, linkStateFor(SupervisionLevel.OK))
        assertEquals(LinkState.CONNECTING, linkStateFor(SupervisionLevel.STARTING))
        assertEquals(LinkState.RECONNECTING, linkStateFor(SupervisionLevel.WARNING))
        assertEquals(LinkState.RECONNECTING, linkStateFor(SupervisionLevel.RECOVERING))
        assertEquals(LinkState.RECONNECTING, linkStateFor(SupervisionLevel.ALARM))
        assertEquals(LinkState.CONNECTED, linkStateFor(SupervisionLevel.ALARM, audioArriving = true))
        assertEquals(LinkState.CONNECTING, linkStateFor(SupervisionLevel.STARTING, audioArriving = true))
    }
}
