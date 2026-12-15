package de.mohrin.babyphone

import android.app.Application
import android.content.Context
import androidx.core.content.edit
import de.mohrin.babyphone.diag.DiagLog

class BabyphoneApp : Application() {
    override fun onCreate() {
        super.onCreate()
        Notifications.createChannels(this)
        DiagLog.init(this)
    }
}

enum class UnitRole { BABY, PARENT }

/** Tiny settings store (SharedPreferences; reads are cached in memory by the platform). */
class Prefs(context: Context) {
    private val sp = context.applicationContext.getSharedPreferences("settings", Context.MODE_PRIVATE)

    /** The underlying preferences (for stores with their own keys, e.g. the motion settings). */
    val sharedPreferences: android.content.SharedPreferences get() = sp

    var lastRole: UnitRole?
        get() = sp.getString(KEY_ROLE, null)?.let { runCatching { UnitRole.valueOf(it) }.getOrNull() }
        set(v) = sp.edit { putString(KEY_ROLE, v?.name) }

    var lastHost: String
        get() = sp.getString(KEY_HOST, "") ?: ""
        set(v) = sp.edit { putString(KEY_HOST, v) }

    /** Baby: quiet double beep while nobody is listening. */
    var nobodyBeep: Boolean
        get() = sp.getBoolean(KEY_NOBODY_BEEP, true)
        set(v) = sp.edit { putBoolean(KEY_NOBODY_BEEP, v) }

    /** Baby: minutes without any parent (after one had been connected) before the hint. */
    var nobodyMinutes: Int
        get() = sp.getInt(KEY_NOBODY_MINUTES, 2)
        set(v) = sp.edit { putInt(KEY_NOBODY_MINUTES, v) }

    /**
     * Baby: the camera chosen last (camera id), empty = default (back). The synthetic test mode
     * keeps its own value, so a test never replaces the real choice.
     */
    fun babyCamera(synthetic: Boolean): String = sp.getString(if (synthetic) KEY_BABY_CAMERA_SYNTHETIC else KEY_BABY_CAMERA, "") ?: ""

    fun setBabyCamera(synthetic: Boolean, id: String) = sp.edit { putString(if (synthetic) KEY_BABY_CAMERA_SYNTHETIC else KEY_BABY_CAMERA, id) }

    /**
     * Baby: the last camera that delivered a picture (fall-back if the chosen one fails at the
     * next start before its first frame), empty = unknown. Synthetic separately, as above.
     */
    fun babyGoodCamera(synthetic: Boolean): String = sp.getString(if (synthetic) KEY_BABY_GOOD_CAMERA_SYNTHETIC else KEY_BABY_GOOD_CAMERA, "") ?: ""

    fun setBabyGoodCamera(synthetic: Boolean, id: String) = sp.edit { putString(if (synthetic) KEY_BABY_GOOD_CAMERA_SYNTHETIC else KEY_BABY_GOOD_CAMERA, id) }

    /** Parent: audio-only mode (the baby stops sending video to this parent). */
    var audioOnly: Boolean
        get() = sp.getBoolean(KEY_AUDIO_ONLY, false)
        set(v) = sp.edit { putBoolean(KEY_AUDIO_ONLY, v) }

    /** Parent: own volume of the baby's sound in percent, see parent/AppVolume.kt. */
    var appVolume: Int
        get() = de.mohrin.babyphone.parent.AppVolume.clamp(sp.getInt(KEY_APP_VOLUME, de.mohrin.babyphone.parent.AppVolume.DEFAULT))
        set(v) = sp.edit { putInt(KEY_APP_VOLUME, de.mohrin.babyphone.parent.AppVolume.clamp(v)) }

    /** Parent: brightness slider 0..10 (0 = Auto), see light/Brightness.kt. */
    var brightness: Int
        get() = sp.getInt(KEY_BRIGHTNESS, 0)
        set(v) = sp.edit { putInt(KEY_BRIGHTNESS, v) }

    /**
     * Parent: the camera level of [brightness] was changed on this phone and no baby unit has
     * confirmed it yet (then it is the newest change and is sent after the next hello).
     */
    var brightnessUnsynced: Boolean
        get() = sp.getBoolean(KEY_BRIGHTNESS_UNSYNCED, false)
        set(v) = sp.edit { putBoolean(KEY_BRIGHTNESS_UNSYNCED, v) }

    /** Parent: the last baby unit's camera could follow the slider (kept across restarts). */
    var babyCameraControl: Boolean
        get() = sp.getBoolean(KEY_BABY_CAMERA_CONTROL, true)
        set(v) = sp.edit { putBoolean(KEY_BABY_CAMERA_CONTROL, v) }

    // --- Parent unit: what to restore after the system killed the process (START_STICKY) ---

    /** A parent unit is supposed to be running (set on start, cleared on an orderly stop). */
    var parentActive: Boolean
        get() = sp.getBoolean(KEY_PARENT_ACTIVE, false)
        set(v) = sp.edit { putBoolean(KEY_PARENT_ACTIVE, v) }

    var parentHost: String
        get() = sp.getString(KEY_PARENT_HOST, "") ?: ""
        set(v) = sp.edit { putString(KEY_PARENT_HOST, v) }

    var parentPort: Int
        get() = sp.getInt(KEY_PARENT_PORT, 0)
        set(v) = sp.edit { putInt(KEY_PARENT_PORT, v) }

    var parentName: String
        get() = sp.getString(KEY_PARENT_NAME, "") ?: ""
        set(v) = sp.edit { putString(KEY_PARENT_NAME, v) }

    /** Debug test hook state that must survive a restart (no sound during automated tests). */
    var parentSilentAlarm: Boolean
        get() = sp.getBoolean(KEY_PARENT_SILENT, false)
        set(v) = sp.edit { putBoolean(KEY_PARENT_SILENT, v) }

    /** elapsedRealtime of the running parent service's last heartbeat (for the watchdog alarm). */
    var parentHeartbeat: Long
        get() = sp.getLong(KEY_PARENT_HEARTBEAT, 0L)
        set(v) = sp.edit { putLong(KEY_PARENT_HEARTBEAT, v) }

    private companion object {
        const val KEY_PARENT_ACTIVE = "parent_active"
        const val KEY_PARENT_HOST = "parent_host"
        const val KEY_PARENT_PORT = "parent_port"
        const val KEY_PARENT_NAME = "parent_name"
        const val KEY_PARENT_SILENT = "parent_silent_alarm"
        const val KEY_PARENT_HEARTBEAT = "parent_heartbeat"
        const val KEY_ROLE = "last_role"
        const val KEY_HOST = "last_host"
        const val KEY_NOBODY_BEEP = "nobody_beep"
        const val KEY_NOBODY_MINUTES = "nobody_minutes"
        const val KEY_AUDIO_ONLY = "audio_only"
        const val KEY_BRIGHTNESS = "brightness"
        const val KEY_APP_VOLUME = "app_volume"
        const val KEY_BRIGHTNESS_UNSYNCED = "brightness_unsynced"
        const val KEY_BABY_CAMERA_CONTROL = "baby_camera_control"
        const val KEY_BABY_CAMERA = "baby_camera"
        const val KEY_BABY_CAMERA_SYNTHETIC = "baby_camera_synthetic"
        const val KEY_BABY_GOOD_CAMERA = "baby_good_camera"
        const val KEY_BABY_GOOD_CAMERA_SYNTHETIC = "baby_good_camera_synthetic"
    }
}
