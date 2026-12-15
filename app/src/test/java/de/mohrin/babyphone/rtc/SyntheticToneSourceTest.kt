package de.mohrin.babyphone.rtc

import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs

class SyntheticToneSourceTest {
    /**
     * Regression: without an AudioRecord, webrtc-sdk calls onBuffer with bytesRead = 0 and then
     * sends the whole buffer. The tone must still fill the buffer (not silence) and pace itself.
     */
    @Test
    fun fillsWholeBufferAndPacesWhenBytesReadIsZero() {
        val tone = SyntheticToneSource()
        val sampleRate = 8_000
        val buffer = ByteBuffer.allocateDirect(sampleRate / 100 * 2) // 10 ms, mono, 16 bit
        val start = System.nanoTime()
        repeat(10) { tone.onBuffer(buffer, 2, 1, sampleRate, 0, 0L) }
        val elapsedMs = (System.nanoTime() - start) / 1_000_000

        val samples = buffer.duplicate().order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        var peak = 0
        while (samples.hasRemaining()) peak = maxOf(peak, abs(samples.get().toInt()))
        assertTrue("tone is silent (peak=$peak)", peak > 5_000)
        // 10 buffers of 10 ms: real-time pacing (first buffer is not delayed).
        assertTrue("not paced: 10 buffers took $elapsedMs ms", elapsedMs >= 80)
    }
}
