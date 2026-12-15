package de.mohrin.babyphone.parent

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.SystemClock
import android.util.Log
import de.mohrin.babyphone.fallback.MuLaw
import java.util.concurrent.LinkedBlockingDeque
import java.util.concurrent.TimeUnit

/**
 * Parent side of the audio emergency channel: plays decoded mu-law frames through an
 * AudioTrack with media usage on the loudspeaker (like the WebRTC playback). Own thread; [offer]
 * is thread-safe and never blocks. The track is created on the first frame and released after
 * [IDLE_RELEASE_MS] without frames or on [stop].
 *
 * Jitter: playback starts with [PREBUFFER_MS] of silence; at most [MAX_QUEUE] frames (1 s) are
 * queued, older frames are dropped so the delay cannot grow.
 *
 * Supervision: [lastPlayedAt] is the time a frame was last written successfully to the
 * speaker. Only that counts as "sound arrives" for the alarm: frames that arrive but cannot be
 * played (AudioTrack creation or write failed) must not keep the alarm off. After a failure the
 * track is recreated at most every [RETRY_MS].
 */
class FallbackPlayer {
    private val queue = LinkedBlockingDeque<ShortArray>()
    @Volatile private var running = false
    private var thread: Thread? = null
    @Volatile var playing = false
        private set
    /** elapsedRealtime of the last frame written to the speaker, -1 never. */
    @Volatile var lastPlayedAt = -1L
        private set
    @Volatile var failures = 0
        private set
    /** The parent's own volume (AppVolume gain), applied to every frame. */
    @Volatile var gain: Double = 1.0
    private var failedAt = 0L

    @Synchronized
    fun offer(data: ByteArray, rate: Int) {
        if (queue.size >= MAX_QUEUE) queue.pollFirst()
        queue.offerLast(MuLaw.decodeFrame(data))
        if (thread == null) {
            if (failedAt != 0L && SystemClock.elapsedRealtime() - failedAt < RETRY_MS) return
            running = true
            thread = Thread({ loop(rate) }, "fallback-audio").apply {
                isDaemon = true
                start()
            }
        }
    }

    @Synchronized
    fun stop() {
        running = false
        thread?.interrupt()
        thread = null
        queue.clear()
    }

    private fun loop(rate: Int) {
        var track: AudioTrack? = null
        try {
            val min = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
            track = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build(),
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(rate)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build(),
                )
                .setTransferMode(AudioTrack.MODE_STREAM)
                .setBufferSizeInBytes(maxOf(min, rate / 2 * 2)) // >= 0.5 s
                .build()
            check(track.state == AudioTrack.STATE_INITIALIZED) { "emergency audio track not initialized" }
            track.play()
            playing = true
            val silence = ShortArray(rate * PREBUFFER_MS / 1000)
            track.write(silence, 0, silence.size)
            Log.i(TAG, "emergency audio playback started ($rate Hz)")
            while (running) {
                val frame = queue.pollFirst(IDLE_RELEASE_MS, TimeUnit.MILLISECONDS) ?: break
                de.mohrin.babyphone.parent.AppVolume.scale(frame, gain)
                val n = track.write(frame, 0, frame.size)
                check(n >= 0) { "write returned $n" }
                if (n > 0) lastPlayedAt = SystemClock.elapsedRealtime()
            }
        } catch (_: InterruptedException) {
        } catch (e: Exception) {
            Log.e(TAG, "emergency audio playback failed", e)
            failures++
            synchronized(this) { failedAt = SystemClock.elapsedRealtime() }
        } finally {
            playing = false
            try {
                track?.pause()
                track?.flush()
                track?.stop()
            } catch (_: IllegalStateException) {
            }
            track?.release()
            Log.i(TAG, "emergency audio playback stopped")
            synchronized(this) {
                if (thread === Thread.currentThread()) thread = null
            }
        }
    }

    companion object {
        private const val TAG = "FallbackPlayer"
        private const val MAX_QUEUE = 10
        private const val PREBUFFER_MS = 200
        private const val IDLE_RELEASE_MS = 3_000L
        const val RETRY_MS = 1_000L
    }
}
