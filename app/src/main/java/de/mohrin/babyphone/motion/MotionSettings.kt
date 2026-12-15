package de.mohrin.babyphone.motion

import android.content.SharedPreferences
import org.json.JSONObject

/**
 * The motion alert settings stored per baby unit as JSON
 * `{"enabled":..,"sensitivity":"low|medium|high","area":{"x":..,"y":..,"w":..,"h":..} | null}`
 * (null area = whole picture). Defaults: off, medium, whole picture.
 */
class MotionSettings(
    val enabled: Boolean = false,
    val sensitivity: MotionSensitivity = MotionSensitivity.DEFAULT,
    area: MotionArea? = null,
) {
    /** The chosen area, clamped; null = whole picture. */
    val area: MotionArea? = area?.let { if (it.isWhole) null else it.clamped() }

    /** The area to watch (whole picture if none is chosen). */
    val effectiveArea: MotionArea get() = area ?: MotionArea.WHOLE

    fun copy(enabled: Boolean = this.enabled, sensitivity: MotionSensitivity = this.sensitivity, area: MotionArea? = this.area) =
        MotionSettings(enabled, sensitivity, area)

    fun toJson(): String {
        val o = JSONObject()
        o.put("enabled", enabled)
        o.put("sensitivity", sensitivity.key)
        val a = area
        if (a == null) {
            o.put("area", JSONObject.NULL)
        } else {
            o.put("area", JSONObject().put("x", a.x).put("y", a.y).put("w", a.w).put("h", a.h))
        }
        return o.toString()
    }

    /** Log form: `enabled=1 sens=medium area=full|0.10,0.20,0.50,0.40`. */
    val logValue: String get() = "enabled=${if (enabled) 1 else 0} sens=${sensitivity.key} area=${effectiveArea.logValue}"

    override fun equals(other: Any?): Boolean =
        other is MotionSettings && other.enabled == enabled && other.sensitivity == sensitivity && other.area == area

    override fun hashCode(): Int = (enabled.hashCode() * 31 + sensitivity.hashCode()) * 31 + (area?.hashCode() ?: 0)

    override fun toString(): String = "MotionSettings($logValue)"

    companion object {
        /** Preference key prefix; the key is the prefix + the unit name as shown. */
        const val KEY_PREFIX = "parent.motion."

        fun key(unit: String): String = KEY_PREFIX + unit

        /**
         * Parses [toJson]'s form. Broken JSON gives the defaults; an unknown sensitivity (newer
         * app version) the default sensitivity; a broken area the whole picture.
         */
        fun fromJson(json: String?): MotionSettings {
            if (json.isNullOrEmpty()) return MotionSettings()
            val o = try {
                JSONObject(json)
            } catch (_: Exception) {
                return MotionSettings()
            }
            val enabled = o.opt("enabled") as? Boolean ?: false
            val sens = MotionSensitivity.fromKey(o.opt("sensitivity") as? String) ?: MotionSensitivity.DEFAULT
            val area = (o.opt("area") as? JSONObject)?.let { a ->
                val x = number(a, "x")
                val y = number(a, "y")
                val w = number(a, "w")
                val h = number(a, "h")
                if (x != null && y != null && w != null && h != null) MotionArea(x, y, w, h) else null
            }
            return MotionSettings(enabled, sens, area)
        }

        private fun number(o: JSONObject, name: String): Double? = (o.opt(name) as? Number)?.toDouble()
    }
}

/**
 * Reads and writes [MotionSettings] per baby unit (key = unit name as shown, see
 * [MotionSettings.key]) through plain string accessors, so it works on [SharedPreferences] and
 * on a map in tests.
 */
class MotionSettingsStore(
    private val read: (String) -> String?,
    private val write: (String, String) -> Unit,
) {
    fun get(unit: String): MotionSettings = MotionSettings.fromJson(read(MotionSettings.key(unit)))

    fun set(unit: String, settings: MotionSettings) = write(MotionSettings.key(unit), settings.toJson())

    companion object {
        fun of(prefs: SharedPreferences): MotionSettingsStore = MotionSettingsStore(
            read = { prefs.getString(it, null) },
            write = { k, v -> prefs.edit().putString(k, v).apply() },
        )
    }
}
