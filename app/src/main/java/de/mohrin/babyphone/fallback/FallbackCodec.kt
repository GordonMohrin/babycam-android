package de.mohrin.babyphone.fallback

import de.mohrin.babyphone.protocol.Protocol
import kotlin.math.sqrt

/**
 * The audio emergency channel ("sound always works", phase 2): when WebRTC media is stalled but
 * the TCP signaling connection still works, the baby sends its microphone over TCP as
 * G.711 mu-law, 8 kHz mono, 100 ms per message ([Protocol.FALLBACK_FRAME_SAMPLES]).
 * 64 kbit/s (+33 % base64) is negligible on a LAN. Everything in this file is pure Kotlin.
 */
object MuLaw {
    private const val BIAS = 0x84
    private const val CLIP = 32_635

    /** ITU-T G.711 mu-law encoding of one 16-bit linear sample. */
    fun encode(sample: Short): Byte {
        var pcm = sample.toInt()
        val sign = if (pcm < 0) 0x80 else 0
        if (pcm < 0) pcm = -pcm
        if (pcm > CLIP) pcm = CLIP
        pcm += BIAS
        var exponent = 7
        var mask = 0x4000
        while (exponent > 0 && pcm and mask == 0) {
            exponent--
            mask = mask shr 1
        }
        val mantissa = (pcm shr (exponent + 3)) and 0x0f
        return (sign or (exponent shl 4) or mantissa).inv().toByte()
    }

    fun decode(b: Byte): Short {
        val u = b.toInt().inv() and 0xff
        val sign = u and 0x80
        val exponent = (u shr 4) and 0x07
        val mantissa = u and 0x0f
        val magnitude = (((mantissa shl 3) + BIAS) shl exponent) - BIAS
        return (if (sign != 0) -magnitude else magnitude).toShort()
    }

    fun decodeFrame(data: ByteArray): ShortArray = ShortArray(data.size) { decode(data[it]) }
}

/**
 * Sample-rate reduction by box-filter averaging (each output sample is the mean of the input
 * samples in its interval). Not studio quality, but cheap and free of aliasing-heavy picks;
 * good enough for "can I hear the baby". Stateful across chunks. Input rates at or below the
 * output rate pass through unchanged (the frame then announces the input rate).
 */
class Downsampler(val inRate: Int, outRate: Int = Protocol.FALLBACK_RATE) {
    val outRate: Int = if (inRate <= outRate) inRate else outRate
    private val step = inRate.toDouble() / this.outRate
    private var acc = 0.0
    private var sum = 0L
    private var n = 0

    /** Feeds one mono sample; returns the finished output sample or null. */
    fun push(sample: Int): Short? {
        if (step <= 1.0) return sample.toShort()
        sum += sample
        n++
        acc += 1.0
        if (acc + 1e-9 >= step) {
            acc -= step
            val v = (sum / n).toInt()
            sum = 0
            n = 0
            return v.toShort()
        }
        return null
    }
}

/**
 * Baby side: turns the microphone's 16-bit PCM chunks (any rate, mono or stereo, as WebRTC's
 * record thread delivers them, usually 10 ms) into mu-law frames of
 * [Protocol.FALLBACK_FRAME_SAMPLES] samples. Not thread-safe: use from the audio thread only.
 */
class FallbackEncoder(private val frameSamples: Int = Protocol.FALLBACK_FRAME_SAMPLES) {
    private var down: Downsampler? = null
    private val frame = ByteArray(frameSamples)
    private var fill = 0

    /** Rate of the frames produced by the last [feed] (input rate if it was <= 8 kHz). */
    val rate: Int get() = down?.outRate ?: Protocol.FALLBACK_RATE

    /**
     * Feeds little-endian 16-bit PCM ([bytes] valid bytes of [data]). Calls [onFrame] with a
     * NEW array for each completed frame.
     */
    fun feed(data: ByteArray, bytes: Int, channels: Int, sampleRate: Int, onFrame: (ByteArray) -> Unit) {
        if (sampleRate <= 0) return
        val ch = channels.coerceAtLeast(1)
        var d = down
        if (d == null || d.inRate != sampleRate) {
            d = Downsampler(sampleRate)
            down = d
            fill = 0
        }
        val frameBytes = 2 * ch
        val frames = bytes.coerceAtMost(data.size) / frameBytes
        var p = 0
        for (f in 0 until frames) {
            var mixed = 0
            for (c in 0 until ch) {
                val lo = data[p].toInt() and 0xff
                val hi = data[p + 1].toInt()
                mixed += (hi shl 8) or lo
                p += 2
            }
            val out = d.push(mixed / ch) ?: continue
            frame[fill++] = MuLaw.encode(out)
            if (fill == frameSamples) {
                onFrame(frame.copyOf())
                fill = 0
            }
        }
    }

    fun reset() {
        fill = 0
        down = null
    }
}

/** RMS level 0..1 of 16-bit PCM (for the parent's level meter while on the emergency channel). */
fun pcmLevel(pcm: ShortArray): Double {
    if (pcm.isEmpty()) return 0.0
    var sum = 0.0
    for (s in pcm) sum += s.toDouble() * s
    return (sqrt(sum / pcm.size) / Short.MAX_VALUE).coerceIn(0.0, 1.0)
}

/**
 * Parent side: detects new emergency audio frames (sequence numbers increasing) and counts
 * losses. A sequence number lower than the last one means the baby restarted its counter
 * (new connection); it is accepted.
 */
class FallbackSequence {
    var received = 0L
        private set
    var lost = 0L
        private set
    private var last = -1L

    /** Returns false for a duplicate (same seq as the previous frame). */
    fun accept(seq: Long): Boolean {
        if (seq == last) return false
        if (last >= 0 && seq > last + 1) lost += seq - last - 1
        last = seq
        received++
        return true
    }

    fun reset() {
        last = -1L
    }
}
