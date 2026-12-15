package de.mohrin.babyphone.baby

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.os.Build
import android.os.SystemClock
import android.util.Log
import de.mohrin.babyphone.fallback.FallbackEncoder
import de.mohrin.babyphone.protocol.Message
import de.mohrin.babyphone.protocol.Protocol
import de.mohrin.babyphone.signaling.SignalingConnection
import org.webrtc.audio.JavaAudioDeviceModule
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.PI
import kotlin.math.sin

/**
 * Baby side of the audio emergency channel. Receives a copy of every recorded buffer from
 * WebRTC's audio record thread ([JavaAudioDeviceModule.SamplesReadyCallback]) and, only while at
 * least one parent asked for it, encodes it ([FallbackEncoder]) and sends `audio` messages over
 * those parents' TCP connections. One instance per baby service; it survives media rebuilds.
 *
 * WebRTC records only while a PeerConnection actually sends audio (a send stream on a transport
 * that became writable). When the media path is down - exactly when the emergency channel is
 * needed - WebRTC may not record at all. Then [ensureOwnRecorder] (called once per second by the
 * service) starts an own AudioRecord ([OwnRecorder]) that feeds the same encoder until WebRTC
 * delivers samples again. On Android < 10 an own recorder could make WebRTC's later start fail
 * (no concurrent capture), so there it is only used with the synthetic test tone.
 *
 * Also the microphone watchdog's data source: [lastSamplesAt] / [lastNonZeroAt] of WebRTC's
 * buffers (see [MicWatch]).
 *
 * Cheap when unused: with no targets the callback only scans the buffer for non-zero bytes and
 * stores two timestamps. Back-pressure: at
 * most [MAX_PENDING] frames (1 s) are queued per connection, the rest is dropped.
 */
class FallbackAudioTap : JavaAudioDeviceModule.SamplesReadyCallback {
    private val targets = CopyOnWriteArraySet<SignalingConnection>()
    private val encoder = FallbackEncoder()
    private val seq = AtomicLong(0)
    val framesSent = AtomicLong(0)
    /** elapsedRealtime of the last buffer recorded by WebRTC, 0 if none. */
    @Volatile var lastSamplesAt = 0L
        private set
    /** elapsedRealtime of the last WebRTC buffer with any non-zero sample, 0 if none. */
    @Volatile var lastNonZeroAt = 0L
        private set
    @Volatile private var own: OwnRecorder? = null
    val ownRecorderActive: Boolean get() = own != null
    val ownFramesSent = AtomicLong(0)
    private var ownFailedAt = 0L

    val activeTargets: Int get() = targets.size

    fun add(connection: SignalingConnection) {
        targets += connection
    }

    fun remove(connection: SignalingConnection) {
        targets -= connection
    }

    override fun onWebRtcAudioRecordSamplesReady(samples: JavaAudioDeviceModule.AudioSamples) {
        val now = SystemClock.elapsedRealtime()
        lastSamplesAt = now
        val data = samples.data
        if (hasNonZero(data, data.size)) lastNonZeroAt = now
        // 16-bit PCM is the WebRTC default; other formats are not supported here.
        if (samples.audioFormat != AudioFormat.ENCODING_PCM_16BIT) return
        feed(data, data.size, samples.channelCount, samples.sampleRate)
    }

    /** Encodes and sends PCM from either source (WebRTC's record thread or the own recorder). */
    @Synchronized
    private fun feed(data: ByteArray, bytes: Int, channels: Int, rate: Int): Int {
        if (targets.isEmpty()) {
            encoder.reset()
            return 0
        }
        var sent = 0
        encoder.feed(data, bytes, channels, rate) { frame ->
            val msg = Message.Audio(seq.incrementAndGet(), Protocol.FALLBACK_CODEC, encoder.rate, frame)
            for (t in targets) {
                if (t.isClosed) targets -= t else if (t.sendDroppable(msg, MAX_PENDING)) {
                    framesSent.incrementAndGet()
                    sent++
                }
            }
        }
        return sent
    }

    /**
     * Once per second (any thread): starts the own recorder if parents want the emergency audio
     * but WebRTC records nothing; it stops itself when WebRTC samples flow again or nobody wants
     * the channel. [micOk] false (microphone failed): no own recorder.
     */
    @Synchronized
    fun ensureOwnRecorder(micSource: Int, synthetic: Boolean, micOk: Boolean) {
        if (own != null) return
        val now = SystemClock.elapsedRealtime()
        val allowed = synthetic || Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
        if (!allowed || !micOk || targets.isEmpty()) return
        if (now - lastSamplesAt < OWN_START_GAP_MS) return
        if (ownFailedAt != 0L && now - ownFailedAt < OWN_RETRY_MS) return
        own = OwnRecorder(micSource, synthetic).also { it.start() }
    }

    fun stopOwnRecorder() {
        own?.stop()
    }

    @Synchronized
    private fun ownEnded(r: OwnRecorder, failed: Boolean) {
        if (own === r) own = null
        if (failed) ownFailedAt = SystemClock.elapsedRealtime()
    }

    /** Own recording for the emergency channel while WebRTC does not record. */
    private inner class OwnRecorder(private val source: Int, private val synthetic: Boolean) {
        @Volatile private var running = true
        private val thread = Thread({ run() }, "fallback-rec").apply { isDaemon = true }

        fun start() = thread.start()

        fun stop() {
            running = false
            thread.interrupt()
        }

        private fun shouldContinue(): Boolean =
            running && targets.isNotEmpty() && SystemClock.elapsedRealtime() - lastSamplesAt > OWN_STOP_FRESH_MS

        @SuppressLint("MissingPermission") // RECORD_AUDIO is a precondition of the baby unit.
        private fun run() {
            var failed = false
            var rec: AudioRecord? = null
            Log.i(TAG, "own emergency recording started (synthetic=$synthetic)")
            try {
                val buf = ByteArray(RATE / 50 * 2) // 20 ms mono 16-bit
                if (synthetic) {
                    var phase = 0.0
                    val step = 2 * PI * 440.0 / RATE
                    var next = SystemClock.elapsedRealtime()
                    while (shouldContinue()) {
                        for (i in 0 until buf.size / 2) {
                            val s = (sin(phase) * 0.3 * Short.MAX_VALUE).toInt()
                            buf[2 * i] = s.toByte()
                            buf[2 * i + 1] = (s shr 8).toByte()
                            phase += step
                            if (phase > 2 * PI) phase -= 2 * PI
                        }
                        ownFramesSent.addAndGet(feed(buf, buf.size, 1, RATE).toLong())
                        next += 20
                        val wait = next - SystemClock.elapsedRealtime()
                        if (wait > 0) Thread.sleep(wait) else next = SystemClock.elapsedRealtime()
                    }
                } else {
                    val min = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
                    check(min > 0) { "no record buffer size" }
                    val r = AudioRecord(source, RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(min, buf.size) * 4)
                    rec = r
                    check(r.state == AudioRecord.STATE_INITIALIZED) { "AudioRecord not initialized" }
                    r.startRecording()
                    check(r.recordingState == AudioRecord.RECORDSTATE_RECORDING) { "AudioRecord did not start" }
                    while (shouldContinue()) {
                        val n = r.read(buf, 0, buf.size)
                        check(n >= 0) { "read returned $n" }
                        if (n > 0) ownFramesSent.addAndGet(feed(buf, n, 1, RATE).toLong())
                    }
                }
            } catch (_: InterruptedException) {
            } catch (e: Exception) {
                failed = true
                Log.w(TAG, "own emergency recording failed: ${e.message}")
            } finally {
                try {
                    rec?.stop()
                } catch (_: Exception) {
                }
                rec?.release()
                ownEnded(this, failed)
                Log.i(TAG, "own emergency recording stopped")
            }
        }
    }

    companion object {
        private const val TAG = "FallbackAudioTap"
        const val MAX_PENDING = 10
        private const val RATE = 16_000
        /** WebRTC silent this long while parents want the emergency audio: record ourselves. */
        const val OWN_START_GAP_MS = 500L
        /** WebRTC samples this fresh again: the own recorder stops (WebRTC takes over). */
        const val OWN_STOP_FRESH_MS = 200L
        private const val OWN_RETRY_MS = 5_000L

        /** True if any 16-bit sample in the first [bytes] bytes is non-zero. Pure. */
        fun hasNonZero(data: ByteArray, bytes: Int): Boolean {
            val n = bytes.coerceAtMost(data.size)
            for (i in 0 until n) if (data[i].toInt() != 0) return true
            return false
        }
    }
}

/**
 * Microphone watchdog of the baby unit (pure). WebRTC reports only hard record errors; two
 * failures come without any error and would let the parents hear (and trust) silence:
 * - [Problem.STALLED]: recording is on, but no buffers arrive any more;
 * - [Problem.SILENT]: buffers arrive, but every sample is exactly 0 - Android silences an app's
 *   AudioRecord this way during a phone call or when a higher-priority app records (Android 10+).
 *   A real microphone always has a noise floor above zero.
 */
object MicWatch {
    enum class Problem { NONE, STALLED, SILENT }

    const val STALL_MS = 3_000L
    const val SILENT_MS = 5_000L

    /**
     * @param recordingSinceMs when WebRTC's recording (re)started, -1 if it is not recording
     * @param lastSamplesAtMs / [lastNonZeroAtMs] from [FallbackAudioTap], 0 if never
     */
    fun check(nowMs: Long, recordingSinceMs: Long, lastSamplesAtMs: Long, lastNonZeroAtMs: Long): Problem {
        if (recordingSinceMs < 0) return Problem.NONE
        if (nowMs - maxOf(recordingSinceMs, lastSamplesAtMs) >= STALL_MS) return Problem.STALLED
        if (nowMs - maxOf(recordingSinceMs, lastNonZeroAtMs) >= SILENT_MS) return Problem.SILENT
        return Problem.NONE
    }
}
