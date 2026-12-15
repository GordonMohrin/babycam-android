package de.mohrin.babyphone.baby

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.os.BatteryManager
import android.os.Build
import android.os.SystemClock
import android.util.Log
import kotlin.math.PI
import kotlin.math.min
import kotlin.math.sin

/** Battery snapshot of the baby unit. */
data class BatteryInfo(val percent: Int = -1, val charging: Boolean = false, val temperatureC: Double? = null)

object BatteryReader {
    /** Reads the sticky ACTION_BATTERY_CHANGED broadcast (no receiver is registered). Any thread. */
    fun read(context: Context): BatteryInfo = try {
        val i: Intent? = context.applicationContext.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        if (i == null) BatteryInfo() else fromExtras(
            level = i.getIntExtra(BatteryManager.EXTRA_LEVEL, -1),
            scale = i.getIntExtra(BatteryManager.EXTRA_SCALE, -1),
            status = i.getIntExtra(BatteryManager.EXTRA_STATUS, -1),
            plugged = i.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0),
            tempTenths = i.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE),
        )
    } catch (e: RuntimeException) {
        Log.w("BatteryReader", "battery state unknown", e)
        BatteryInfo()
    }

    /** Pure part, unit-tested. "Charging" = plugged in (also when full), as the user means it. */
    fun fromExtras(level: Int, scale: Int, status: Int, plugged: Int, tempTenths: Int): BatteryInfo {
        val percent = if (level >= 0 && scale > 0) (level * 100 + scale / 2) / scale else -1
        val charging = plugged != 0 || status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL
        val temp = if (tempTenths == Int.MIN_VALUE || tempTenths <= -500) null else tempTenths / 10.0
        return BatteryInfo(percent.coerceIn(-1, 100), charging, temp)
    }
}

/**
 * Checks whether the microphone can record right now, with our own short-lived AudioRecord.
 * Used only while WebRTC's recording is dead after an error (a phone call, another app holding
 * the mic), so the media stack is rebuilt only when the mic works again. Blocking (~0.2 s):
 * call on a background thread.
 */
object MicProbe {
    @SuppressLint("MissingPermission") // RECORD_AUDIO is a precondition of the baby unit.
    fun probe(source: Int): Boolean {
        val rate = 16_000
        val min = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (min <= 0) return false
        var rec: AudioRecord? = null
        return try {
            rec = AudioRecord(source, rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, min * 2)
            if (rec.state != AudioRecord.STATE_INITIALIZED) return false
            rec.startRecording()
            if (rec.recordingState != AudioRecord.RECORDSTATE_RECORDING) return false
            val buf = ByteArray(min)
            val deadline = SystemClock.elapsedRealtime() + 400
            var total = 0
            var nonZero = false
            // A silenced microphone (phone call, higher-priority app) delivers zero-filled
            // buffers without an error: only real (non-zero) samples count as "works".
            while (SystemClock.elapsedRealtime() < deadline && !(nonZero && total >= 640)) {
                val n = if (Build.VERSION.SDK_INT >= 23) {
                    rec.read(buf, 0, buf.size, AudioRecord.READ_NON_BLOCKING)
                } else {
                    rec.read(buf, 0, minOf(buf.size, 640))
                }
                if (n < 0) return false
                total += n
                if (n > 0 && FallbackAudioTap.hasNonZero(buf, n)) nonZero = true
                if (n == 0) Thread.sleep(20)
            }
            total > 0 && nonZero
        } catch (e: Exception) {
            Log.w("MicProbe", "probe failed: ${e.message}")
            false
        } finally {
            try {
                rec?.stop()
            } catch (_: Exception) {
            }
            rec?.release()
        }
    }

    fun sourceFor(useMic: Boolean): Int =
        if (useMic) MediaRecorder.AudioSource.MIC else MediaRecorder.AudioSource.VOICE_RECOGNITION
}

/** The quiet "nobody is listening" double beep (pure PCM, no clicks). */
object HintTone {
    const val SAMPLE_RATE = 22_050
    const val AMPLITUDE = 0.2

    fun pcm(sampleRate: Int = SAMPLE_RATE): ShortArray {
        val parts = listOf(880 to 120, 0 to 120, 880 to 120, 0 to 60)
        val total = parts.sumOf { it.second * sampleRate / 1000 }
        val out = ShortArray(total)
        var pos = 0
        val fade = (8 * sampleRate / 1000).coerceAtLeast(1)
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
}

/** Plays [HintTone] once (sonification usage, follows the system's sound volume). Any thread. */
object HintBeeper {
    fun play() {
        try {
            val pcm = HintTone.pcm()
            val t = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build(),
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(HintTone.SAMPLE_RATE)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build(),
                )
                .setTransferMode(AudioTrack.MODE_STATIC)
                .setBufferSizeInBytes(pcm.size * 2)
                .build()
            t.write(pcm, 0, pcm.size)
            t.play()
            // Release after the tone (it is < 0.5 s); a daemon thread keeps this call non-blocking.
            Thread({
                try {
                    Thread.sleep(800)
                } catch (_: InterruptedException) {
                }
                try {
                    t.stop()
                } catch (_: IllegalStateException) {
                }
                t.release()
            }, "hint-beep").apply { isDaemon = true }.start()
        } catch (e: Exception) {
            Log.w("HintBeeper", "beep failed", e)
        }
    }
}
