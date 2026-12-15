package de.mohrin.babyphone.fallback

import de.mohrin.babyphone.protocol.Protocol
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

class FallbackCodecTest {
    @Test
    fun muLawKnownValues() {
        // G.711: silence encodes as 0xFF, the largest positive as 0x80, the largest negative as 0x00.
        assertEquals(0xFF.toByte(), MuLaw.encode(0))
        assertEquals(0x80.toByte(), MuLaw.encode(Short.MAX_VALUE))
        assertEquals(0x00.toByte(), MuLaw.encode(Short.MIN_VALUE))
        assertEquals(0, MuLaw.decode(0xFF.toByte()).toInt())
        assertEquals(32_124, MuLaw.decode(0x80.toByte()).toInt())
        assertEquals(-32_124, MuLaw.decode(0x00.toByte()).toInt())
    }

    @Test
    fun muLawRoundTripErrorIsBoundedAndSymmetric() {
        for (v in -32_768..32_767 step 7) {
            val s = v.toShort()
            val back = MuLaw.decode(MuLaw.encode(s)).toInt()
            // mu-law step size grows with the magnitude: at most ~1/16 of it (plus the bias region).
            val tolerance = maxOf(8, abs(v) / 16 + 4)
            val clipped = v.coerceIn(-32_635, 32_635)
            assertTrue("v=$v back=$back", abs(back - clipped) <= tolerance)
            if (v > -32_768) assertEquals(-back, MuLaw.decode(MuLaw.encode((-v).toShort())).toInt())
        }
    }

    @Test
    fun muLawIsMonotonic() {
        var prev = Int.MIN_VALUE
        for (v in -32_000..32_000 step 50) {
            val back = MuLaw.decode(MuLaw.encode(v.toShort())).toInt()
            assertTrue(back >= prev)
            prev = back
        }
    }

    private fun pcmChunk(rate: Int, channels: Int, ms: Int, startSample: Long, freq: Double = 440.0, amp: Double = 0.5): ByteArray {
        val frames = rate * ms / 1000
        val out = ByteArray(frames * channels * 2)
        var p = 0
        for (i in 0 until frames) {
            val v = (sin(2 * PI * freq * (startSample + i) / rate) * amp * Short.MAX_VALUE).toInt()
            repeat(channels) {
                out[p++] = (v and 0xff).toByte()
                out[p++] = (v shr 8).toByte()
            }
        }
        return out
    }

    private fun encodeSeconds(rate: Int, channels: Int, seconds: Int): List<ByteArray> {
        val enc = FallbackEncoder()
        val frames = ArrayList<ByteArray>()
        val chunkMs = 10
        var sample = 0L
        repeat(seconds * 1000 / chunkMs) {
            val chunk = pcmChunk(rate, channels, chunkMs, sample)
            sample += rate * chunkMs / 1000
            enc.feed(chunk, chunk.size, channels, rate) { frames += it }
        }
        assertEquals(minOf(rate, Protocol.FALLBACK_RATE), enc.rate)
        return frames
    }

    @Test
    fun encoderProducesTenFramesPerSecondAtEveryInputRate() {
        for (rate in listOf(48_000, 44_100, 16_000, 8_000)) {
            for (ch in listOf(1, 2)) {
                val frames = encodeSeconds(rate, ch, 2)
                assertTrue("rate=$rate ch=$ch frames=${frames.size}", frames.size in 19..20)
                assertTrue(frames.all { it.size == Protocol.FALLBACK_FRAME_SAMPLES })
            }
        }
    }

    @Test
    fun encodedToneKeepsItsLevel() {
        val frames = encodeSeconds(48_000, 1, 1)
        val pcm = MuLaw.decodeFrame(frames[5])
        val level = pcmLevel(pcm)
        // A 0.5 amplitude sine has RMS ~0.354; box filtering at 440 Hz loses very little.
        assertTrue("level=$level", level in 0.30..0.37)
    }

    @Test
    fun encoderResetsOnRateChange() {
        val enc = FallbackEncoder()
        val frames = ArrayList<ByteArray>()
        val a = pcmChunk(48_000, 1, 50, 0)
        enc.feed(a, a.size, 1, 48_000) { frames += it }
        val b = pcmChunk(16_000, 1, 100, 0)
        enc.feed(b, b.size, 1, 16_000) { frames += it }
        assertEquals(1, frames.size) // the partial 48 kHz frame was dropped, 100 ms at 16 kHz = 1 frame
    }

    @Test
    fun encoderIgnoresOddTrailingBytes() {
        val enc = FallbackEncoder()
        val chunk = pcmChunk(8_000, 1, 100, 0) + byteArrayOf(1)
        var n = 0
        enc.feed(chunk, chunk.size, 1, 8_000) { n++ }
        assertEquals(1, n)
    }

    @Test
    fun silenceHasZeroLevel() {
        assertEquals(0.0, pcmLevel(ShortArray(800)), 0.0)
        assertEquals(0.0, pcmLevel(ShortArray(0)), 0.0)
        assertEquals(1.0, pcmLevel(ShortArray(10) { Short.MAX_VALUE }), 0.001)
    }

    @Test
    fun sequenceCountsLossesAndAcceptsRestart() {
        val q = FallbackSequence()
        assertTrue(q.accept(1))
        assertTrue(q.accept(2))
        assertFalse(q.accept(2)) // duplicate
        assertTrue(q.accept(5)) // 3, 4 lost
        assertEquals(2, q.lost)
        assertTrue(q.accept(1)) // baby restarted its counter
        assertEquals(4, q.received)
        assertEquals(2, q.lost)
    }

    @Test
    fun downsamplerAveragesBoxes() {
        val d = Downsampler(48_000)
        val out = ArrayList<Short>()
        for (i in 0 until 12) d.push(if (i < 6) 600 else -600)?.let { out += it }
        assertEquals(listOf<Short>(600, -600), out)
        val pass = Downsampler(8_000)
        assertEquals(123.toShort(), pass.push(123))
        assertEquals(6_000, Downsampler(6_000).outRate) // below 8 kHz: passes through at its own rate
    }
}
