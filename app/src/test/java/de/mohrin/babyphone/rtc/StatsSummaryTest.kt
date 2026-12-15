package de.mohrin.babyphone.rtc

import org.junit.Assert.assertEquals
import org.junit.Test

class StatsSummaryTest {
    @Test
    fun bitrateUsesReportTimestamps() {
        val a = StatsSummary(timestampUs = 1_000_000.0, bytesReceived = 10_000)
        // 2 s later by the report clock, 50 000 bytes more: 400 000 bit / 2000 ms = 200 kbit/s,
        // regardless of when the snapshot was read.
        val b = StatsSummary(timestampUs = 3_000_000.0, bytesReceived = 60_000)
        assertEquals(200L, b.withBitrate(a) { it.bytesReceived }.bitrateKbps)
    }

    @Test
    fun bitrateUnknownWithoutUsablePrevious() {
        val b = StatsSummary(timestampUs = 3_000_000.0, bytesReceived = 60_000)
        assertEquals(-1L, b.withBitrate(null) { it.bytesReceived }.bitrateKbps)
        // Same snapshot again (no new report): no rate rather than 0.
        assertEquals(-1L, bitrateKbps(b, b) { it.bytesReceived })
        // Counter went backwards (different PeerConnection): unknown.
        val c = StatsSummary(timestampUs = 4_000_000.0, bytesReceived = 100)
        assertEquals(-1L, bitrateKbps(b, c) { it.bytesReceived })
        // Missing counter.
        val d = StatsSummary(timestampUs = 5_000_000.0)
        assertEquals(-1L, bitrateKbps(c, d) { it.bytesReceived })
    }
}
