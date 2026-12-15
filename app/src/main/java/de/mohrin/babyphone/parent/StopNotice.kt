package de.mohrin.babyphone.parent

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.util.Log
import de.mohrin.babyphone.protocol.Message
import de.mohrin.babyphone.protocol.Protocol
import de.mohrin.babyphone.protocol.Role
import kotlin.math.PI
import kotlin.math.min
import kotlin.math.sin

/**
 * "Stop on the baby unit ends the parent unit too" - the strict decision (pure, unit-tested).
 *
 * Monitoring ends WITHOUT alarm only for a correctly decoded `bye` whose reason is exactly
 * [Protocol.BYE_STOPPED_BY_USER] (as sent, a JSON string, not trimmed or cut), received on a
 * connection on which the baby's hello was processed and that baby announced
 * [Protocol.CAP_STOP_NOTICE]. Everything else - crash, empty battery, Wi-Fi loss, system kill,
 * force-stop, a socket that simply closes, a bye with any other reason, a bye before the hello -
 * keeps alarming exactly as before. Silence must never look like "all good".
 */
object StopNotice {
    /** The parent accepts this hello from a baby unit (same check on the reader and the rtc thread). */
    fun helloAccepted(hello: Message.Hello): Boolean = hello.proto == Protocol.VERSION && hello.role == Role.BABY

    fun isUserStop(peerBye: Message.Bye?, helloCompleted: Boolean, babyCaps: Set<String>): Boolean =
        helloCompleted &&
            Protocol.CAP_STOP_NOTICE in babyCaps &&
            peerBye != null &&
            peerBye.rawReason == Protocol.BYE_STOPPED_BY_USER
}

/**
 * The "monitoring ended" notice: a falling two-tone (pure PCM, no clicks), played [REPEATS] times
 * on the ALARM stream - not the media stream, whose volume is often 0 at night on the parent phone.
 */
object NoticeTone {
    const val SAMPLE_RATE = 22_050
    const val AMPLITUDE = 0.4
    const val REPEATS = 3
    const val PAUSE_MS = 400

    /** One falling two-tone, < 1 s. */
    fun pcm(sampleRate: Int = SAMPLE_RATE): ShortArray {
        val parts = listOf(660 to 160, 0 to 60, 440 to 260, 0 to 60)
        val total = parts.sumOf { it.second * sampleRate / 1000 }
        val out = ShortArray(total)
        var pos = 0
        val fade = (10 * sampleRate / 1000).coerceAtLeast(1)
        for ((f, ms) in parts) {
            val n = ms * sampleRate / 1000
            if (f > 0) for (i in 0 until n) {
                val env = min(1.0, min(i, n - 1 - i).toDouble() / fade)
                out[pos + i] = (sin(2 * PI * f * i / sampleRate) * AMPLITUDE * env * Short.MAX_VALUE).toInt().toShort()
            }
            pos += n
        }
        return out
    }

    /** [repeats] times [pcm], separated by [PAUSE_MS] of silence: what [play] plays. */
    fun noticePcm(repeats: Int = REPEATS, sampleRate: Int = SAMPLE_RATE): ShortArray {
        val one = pcm(sampleRate)
        val pause = PAUSE_MS * sampleRate / 1000
        val n = repeats.coerceAtLeast(1)
        val out = ShortArray(one.size * n + pause * (n - 1))
        for (r in 0 until n) one.copyInto(out, r * (one.size + pause))
        return out
    }

    /** Duration of [noticePcm] in ms. */
    fun durationMs(repeats: Int = REPEATS): Long = noticePcm(repeats).size * 1000L / SAMPLE_RATE

    /**
     * Plays the notice once on the ALARM stream. Any thread, non-blocking. The track is released
     * on every path (also when write() or play() throws).
     */
    fun play() {
        var track: AudioTrack? = null
        try {
            val pcm = noticePcm()
            val t = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ALARM)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build(),
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(SAMPLE_RATE)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build(),
                )
                .setTransferMode(AudioTrack.MODE_STATIC)
                .setBufferSizeInBytes(pcm.size * 2)
                .build()
            track = t
            val written = t.write(pcm, 0, pcm.size)
            check(written == pcm.size) { "write returned $written" }
            t.play()
            val releaseAfter = durationMs() + 500
            Thread({
                try {
                    Thread.sleep(releaseAfter)
                } catch (_: InterruptedException) {
                }
                stopAndRelease(t)
            }, "notice-tone").apply { isDaemon = true }.start()
            track = null // the thread owns it now
        } catch (e: Exception) {
            Log.w("NoticeTone", "notice tone failed", e)
        } finally {
            track?.let { stopAndRelease(it) }
        }
    }

    private fun stopAndRelease(t: AudioTrack) {
        try {
            t.stop()
        } catch (_: IllegalStateException) {
        }
        try {
            t.release()
        } catch (e: RuntimeException) {
            Log.w("NoticeTone", "notice tone release failed", e)
        }
    }
}
