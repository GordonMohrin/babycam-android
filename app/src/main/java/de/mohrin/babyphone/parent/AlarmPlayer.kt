package de.mohrin.babyphone.parent

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Build
import android.os.SystemClock
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.Log

/**
 * Loud alarm: a looping synthesised tone ([AlarmTone]) with USAGE_ALARM, so it follows the
 * alarm volume (independent of media volume and of the ringer being silent), plus a repeating
 * vibration with alarm usage. Thread-safe.
 *
 * An alarm must never be silent by accident:
 * - [start] raises the alarm stream to at least [VolumeCheck.ALARM_MIN_PERCENT] of its maximum
 *   (restored on [stop] if the user did not change it meanwhile);
 * - [ensurePlaying] (called on every supervision tick while the alarm is on) recreates the tone
 *   if creating it failed or it stopped playing, at most every [RETRY_MS];
 * - [soundOk] tells the caller whether the tone really plays, so it can fall back to a
 *   notification with its own sound.
 *
 * With [silent] (debug test hook) start/stop only log; no sound, no vibration, no volume change.
 */
class AlarmPlayer(context: Context) {
    private val appContext = context.applicationContext
    private val audio = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    private var track: AudioTrack? = null
    private var active = false
    private var vibrating = false
    @Volatile var silent = false
    private var released = false
    private var lastAttemptAt = 0L
    /** Alarm volume before we raised it, and the value we set; -1 if not changed. */
    private var savedVolume = -1
    private var setVolume = -1

    /** False while the alarm is on but its tone does not play (creation failed / stopped). */
    @Volatile var soundOk = true
        private set

    val isPlaying: Boolean @Synchronized get() = active

    @Synchronized
    fun start() {
        if (released || active) return
        active = true
        if (silent) {
            Log.i(TAG, "alarm start (silent test mode: no sound, no vibration)")
            soundOk = true
            return
        }
        Log.i(TAG, "alarm start")
        raiseVolume()
        startTone()
        vibrate()
    }

    /**
     * While the alarm is on: retries the tone if it is not playing. Returns [soundOk]. Any thread.
     */
    @Synchronized
    fun ensurePlaying(): Boolean {
        if (!active || silent || released) return soundOk
        val t = track
        val playing = t != null && isTrackPlaying(t)
        if (!playing && SystemClock.elapsedRealtime() - lastAttemptAt >= RETRY_MS) {
            Log.w(TAG, "alarm tone not playing, retrying")
            releaseTrack()
            raiseVolume()
            startTone()
            if (!vibrating) vibrate()
        } else {
            soundOk = playing
        }
        return soundOk
    }

    @Synchronized
    fun stop() {
        val wasActive = active
        active = false
        releaseTrack()
        if (vibrating) {
            vibrating = false
            vibrator()?.cancel()
        }
        restoreVolume()
        soundOk = true
        if (wasActive) Log.i(TAG, "alarm stop")
    }

    /** Stops and refuses any later [start] (service is being destroyed). */
    @Synchronized
    fun release() {
        stop()
        released = true
    }

    private fun startTone() {
        lastAttemptAt = SystemClock.elapsedRealtime()
        track = createTrack()
        soundOk = track?.let { isTrackPlaying(it) } == true
    }

    private fun isTrackPlaying(t: AudioTrack): Boolean = try {
        t.state == AudioTrack.STATE_INITIALIZED && t.playState == AudioTrack.PLAYSTATE_PLAYING
    } catch (_: Exception) {
        false
    }

    private fun releaseTrack() {
        val t = track ?: return
        track = null
        try {
            t.pause()
            t.flush()
            t.stop()
        } catch (e: IllegalStateException) {
            Log.w(TAG, "alarm track stop", e)
        }
        t.release()
    }

    /** An alarm at volume 0 is no alarm: raise the alarm stream (no UI, the screen may be off). */
    private fun raiseVolume() {
        val am = audio ?: return
        try {
            val vol = am.getStreamVolume(AudioManager.STREAM_ALARM)
            val max = am.getStreamMaxVolume(AudioManager.STREAM_ALARM)
            val target = VolumeCheck.alarmStartTarget(vol, max) ?: return
            am.setStreamVolume(AudioManager.STREAM_ALARM, target, 0)
            if (savedVolume < 0) savedVolume = vol
            setVolume = target
            Log.w(TAG, "alarm volume raised $vol -> $target of $max")
        } catch (e: SecurityException) {
            // Do-not-disturb policy may forbid it; vibration and the sound notification remain.
            Log.w(TAG, "raising the alarm volume not allowed", e)
        } catch (e: RuntimeException) {
            Log.w(TAG, "raising the alarm volume failed", e)
        }
    }

    private fun restoreVolume() {
        val am = audio
        val saved = savedVolume
        val set = setVolume
        savedVolume = -1
        setVolume = -1
        if (am == null || saved < 0) return
        try {
            // Only if the user did not change it while the alarm sounded.
            if (am.getStreamVolume(AudioManager.STREAM_ALARM) == set) {
                am.setStreamVolume(AudioManager.STREAM_ALARM, saved, 0)
            }
        } catch (e: RuntimeException) {
            Log.w(TAG, "restoring the alarm volume failed", e)
        }
    }

    private fun createTrack(): AudioTrack? = try {
        val pcm = AlarmTone.pcm()
        val t = AudioTrack.Builder()
            .setAudioAttributes(alarmAttributes())
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(AlarmTone.SAMPLE_RATE)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build(),
            )
            .setTransferMode(AudioTrack.MODE_STATIC)
            .setBufferSizeInBytes(pcm.size * 2)
            .build()
        try {
            check(t.state == AudioTrack.STATE_INITIALIZED) { "alarm track not initialized" }
            val n = t.write(pcm, 0, pcm.size)
            check(n == pcm.size) { "alarm tone write returned $n" }
            t.setLoopPoints(0, pcm.size, -1)
            t.setVolume(1f)
            t.play()
        } catch (e: Exception) {
            t.release()
            throw e
        }
        t
    } catch (e: Exception) {
        // Retried by ensurePlaying(); meanwhile vibration and the sound notification.
        Log.e(TAG, "alarm sound failed", e)
        null
    }

    private fun vibrate() {
        val v = vibrator() ?: return
        if (!v.hasVibrator()) return
        vibrating = true
        try {
            if (Build.VERSION.SDK_INT >= 33) {
                v.vibrate(
                    VibrationEffect.createWaveform(VIBRATION_PATTERN, 0),
                    VibrationAttributes.createForUsage(VibrationAttributes.USAGE_ALARM),
                )
            } else if (Build.VERSION.SDK_INT >= 26) {
                @Suppress("DEPRECATION")
                v.vibrate(VibrationEffect.createWaveform(VIBRATION_PATTERN, 0), alarmAttributes())
            } else {
                @Suppress("DEPRECATION")
                v.vibrate(VIBRATION_PATTERN, 0, alarmAttributes())
            }
        } catch (e: Exception) {
            Log.w(TAG, "vibration failed", e)
        }
    }

    private fun vibrator(): Vibrator? = if (Build.VERSION.SDK_INT >= 31) {
        appContext.getSystemService(VibratorManager::class.java)?.defaultVibrator
    } else {
        @Suppress("DEPRECATION")
        appContext.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
    }

    companion object {
        private const val TAG = "BabyphoneAlarm"
        private val VIBRATION_PATTERN = longArrayOf(0, 700, 400)
        /** A failed / stopped alarm tone is recreated at most this often. */
        const val RETRY_MS = 2_000L

        fun alarmAttributes(): AudioAttributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ALARM)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()
    }
}
