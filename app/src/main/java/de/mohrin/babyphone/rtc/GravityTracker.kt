package de.mohrin.babyphone.rtc

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import de.mohrin.babyphone.diag.DiagLog

/**
 * Latest gravity vector of the device, for choosing which landscape is upright
 * ([LandscapeRotation]). Uses TYPE_GRAVITY, or the accelerometer with a low-pass filter if the
 * device has no gravity sensor. Events arrive on an own thread, so neither the main thread nor
 * the WebRTC thread is involved.
 *
 * Screen off / locked: the baby unit runs as a foreground service (camera|microphone) with a
 * partial wake lock, so its uid is never "idle" and continuous sensors keep reporting (Android 9+
 * stops them only for idle background apps). If a device still pauses the sensor, the last
 * vector stays - and with it the last landscape choice; the picture never turns portrait.
 *
 * Only runs while the camera runs ([start]/[stop] from [VideoCaptureController]).
 */
class GravityTracker(context: Context) {
    private val sensorManager = context.applicationContext.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
    private var thread: HandlerThread? = null
    private var sensor: Sensor? = null
    @Volatile private var latest: FloatArray? = null
    @Volatile private var lastEventAt = 0L
    private val filtered = FloatArray(3)
    private var haveFiltered = false

    /** "gravity", "accel", "none" or "override" (debug hook). */
    @Volatile var source: String = "none"
        private set

    private val listener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent) {
            val v = event.values
            if (v.size < 3) return
            if (event.sensor.type == Sensor.TYPE_GRAVITY) {
                latest = floatArrayOf(v[0], v[1], v[2])
            } else {
                // Accelerometer: low-pass to suppress shocks (alpha 0.8 at ~5 Hz = ~1 s).
                if (!haveFiltered) {
                    v.copyInto(filtered, 0, 0, 3)
                    haveFiltered = true
                } else {
                    for (i in 0 until 3) filtered[i] = ALPHA * filtered[i] + (1 - ALPHA) * v[i]
                }
                latest = filtered.copyOf()
            }
            lastEventAt = SystemClock.elapsedRealtime()
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
    }

    /** The vector to use now (a copy), or null if none is known. Any thread. */
    fun current(): FloatArray? = override?.copyOf() ?: latest?.copyOf()

    /** ms since the last sensor event, -1 if none (0 with the debug override). */
    fun ageMs(): Long = when {
        override != null -> 0L
        lastEventAt == 0L -> -1L
        else -> SystemClock.elapsedRealtime() - lastEventAt
    }

    @Synchronized
    fun start() {
        if (thread != null) return
        if (override != null) {
            source = "override"
            return
        }
        val sm = sensorManager
        val s = sm?.getDefaultSensor(Sensor.TYPE_GRAVITY) ?: sm?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        if (sm == null || s == null) {
            source = "none"
            DiagLog.log("CAMERA", "no gravity/accelerometer sensor: picture stays in the natural landscape")
            return
        }
        val t = HandlerThread("gravity").apply { start() }
        haveFiltered = false
        val ok = try {
            sm.registerListener(listener, s, SensorManager.SENSOR_DELAY_NORMAL, Handler(t.looper))
        } catch (e: RuntimeException) {
            Log.w(TAG, "sensor registration failed", e)
            false
        }
        if (!ok) {
            // Nothing stays behind: no idle thread, and the next start() (camera restart) retries.
            t.quitSafely()
            DiagLog.log("CAMERA", "orientation sensor could not be registered: picture keeps its last landscape (retried on the next camera start)")
            source = "none"
            return
        }
        thread = t
        sensor = s
        source = if (s.type == Sensor.TYPE_GRAVITY) "gravity" else "accel"
    }

    @Synchronized
    fun stop() {
        val t = thread ?: return
        thread = null
        try {
            sensorManager?.unregisterListener(listener)
        } catch (e: RuntimeException) {
            Log.w(TAG, "sensor unregister failed", e)
        }
        t.quitSafely()
        sensor = null
        // A vector from before the pause says nothing about how the phone lies now.
        latest = null
        lastEventAt = 0L
        if (override == null) source = "none"
    }

    companion object {
        private const val TAG = "GravityTracker"
        private const val ALPHA = 0.8f

        /** Debug test hook (BabyService extra `gravity`): fixed vector instead of the sensor. */
        @Volatile var override: FloatArray? = null
    }
}
