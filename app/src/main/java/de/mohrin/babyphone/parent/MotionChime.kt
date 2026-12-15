package de.mohrin.babyphone.parent

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Build
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.Log
import de.mohrin.babyphone.motion.MotionTone
import java.util.concurrent.Executors

/**
 * The motion alert's chime ([MotionTone], rising bell) on the MEDIA stream, so it follows the
 * media volume (like the baby's sound, but not the app's own volume slider), plus
 * [MotionTone.VIBRATIONS] short vibrations [MotionTone.VIBRATION_SPACING_MS] apart. Independent
 * of [AlarmPlayer] and of the supervision: everything runs on its own daemon thread, the caller
 * never waits. With [silent] (debug test hook `silentAlarm`) nothing is played or vibrated.
 */
class MotionChime(context: Context) {
    private val appContext = context.applicationContext
    private val executor = Executors.newSingleThreadExecutor { r -> Thread(r, "motion-chime").apply { isDaemon = true } }
    private val pcm: ShortArray by lazy { MotionTone.pcm() }
    @Volatile var silent = false

    /** Plays the chime once. Any thread, non-blocking. */
    fun play() {
        if (silent) return
        try {
            executor.execute {
                vibrate()
                playTone()
            }
        } catch (e: RuntimeException) {
            Log.w(TAG, "chime not started", e)
        }
    }

    fun release() {
        executor.shutdown()
    }

    private fun playTone() {
        var track: AudioTrack? = null
        try {
            val data = pcm
            val t = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build(),
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(MotionTone.SAMPLE_RATE)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build(),
                )
                .setTransferMode(AudioTrack.MODE_STATIC)
                .setBufferSizeInBytes(data.size * 2)
                .build()
            track = t
            val written = t.write(data, 0, data.size)
            check(written == data.size) { "write returned $written" }
            t.play()
            // This thread belongs to the chime: wait for the end, then release.
            Thread.sleep(MotionTone.durationMs().toLong() + 300)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
        } catch (e: Exception) {
            Log.w(TAG, "motion chime failed", e)
        } finally {
            track?.let {
                try {
                    it.stop()
                } catch (_: IllegalStateException) {
                }
                try {
                    it.release()
                } catch (e: RuntimeException) {
                    Log.w(TAG, "chime release failed", e)
                }
            }
        }
    }

    private fun vibrate() {
        try {
            val v = vibrator() ?: return
            if (!v.hasVibrator()) return
            val on = VIBRATION_MS
            val off = MotionTone.VIBRATION_SPACING_MS - on
            val pattern = LongArray(MotionTone.VIBRATIONS * 2) { i -> if (i == 0) 0L else if (i % 2 == 1) on else off }
            if (Build.VERSION.SDK_INT >= 33) {
                v.vibrate(
                    VibrationEffect.createWaveform(pattern, -1),
                    VibrationAttributes.createForUsage(VibrationAttributes.USAGE_ALARM),
                )
            } else if (Build.VERSION.SDK_INT >= 26) {
                @Suppress("DEPRECATION")
                v.vibrate(VibrationEffect.createWaveform(pattern, -1), alarmAttributes())
            } else {
                @Suppress("DEPRECATION")
                v.vibrate(pattern, -1, alarmAttributes())
            }
        } catch (e: Exception) {
            Log.w(TAG, "chime vibration failed", e)
        }
    }

    private fun alarmAttributes(): AudioAttributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ALARM)
        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
        .build()

    private fun vibrator(): Vibrator? = if (Build.VERSION.SDK_INT >= 31) {
        appContext.getSystemService(VibratorManager::class.java)?.defaultVibrator
    } else {
        @Suppress("DEPRECATION")
        appContext.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
    }

    companion object {
        private const val TAG = "MotionChime"
        private const val VIBRATION_MS = 250L
    }
}
