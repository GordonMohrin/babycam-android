package de.mohrin.babyphone.motion

/** Parsing of the parent's motion debug hooks (`--ez motion`, `--es motionSens`, `--es motionArea`). */
object MotionDebugArgs {
    /** `full` / `whole` -> whole picture, `x,y,w,h` (normalized) -> that area (clamped); null if invalid. */
    fun parseArea(text: String?): MotionArea? {
        val s = text?.trim()?.lowercase() ?: return null
        if (s == "full" || s == "whole") return MotionArea.WHOLE
        val parts = s.split(',', ' ', ';').filter { it.isNotBlank() }.map { it.toDoubleOrNull() ?: return null }
        if (parts.size != 4 || parts.any { !it.isFinite() }) return null
        if (parts[2] <= 0 || parts[3] <= 0) return null
        return MotionArea(parts[0], parts[1], parts[2], parts[3]).clamped()
    }

    /** [current] with the given hook values applied (null = unchanged). */
    fun apply(current: MotionSettings, enabled: Boolean?, sensitivity: String?, area: String?): MotionSettings {
        val sens = MotionSensitivity.fromKey(sensitivity?.trim()?.lowercase()) ?: current.sensitivity
        val a = parseArea(area)
        return current.copy(
            enabled = enabled ?: current.enabled,
            sensitivity = sens,
            area = if (a == null) current.area else if (a.isWhole) null else a,
        )
    }
}
