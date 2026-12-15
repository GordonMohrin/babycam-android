package de.mohrin.babyphone.parent

import de.mohrin.babyphone.protocol.BabyStatus
import de.mohrin.babyphone.protocol.DeviceHealth

/** Warnings about the baby unit itself, derived from its `status` messages. */
enum class BabyWarning { LOW_BATTERY, HOT, CAMERA_FAILED }

/**
 * Turns baby status messages into warnings with hysteresis, so a value hovering at a threshold
 * does not make the parent beep again and again. Pure.
 *
 * - LOW_BATTERY: battery <= [LOW_BATTERY_PERCENT] and not charging; clears when charging or
 *   >= [LOW_BATTERY_CLEAR_PERCENT].
 * - HOT: battery temperature >= [HOT_C]; clears at <= [HOT_CLEAR_C].
 * - CAMERA_FAILED: camera reported failed (no sound for this one, the picture shows it too).
 *
 * The microphone is not here: a failed mic is an ALARM (see [Supervisor]).
 */
class BabyHealthWatch {
    var active: Set<BabyWarning> = emptySet()
        private set

    /** Returns the warnings that became active with this status (for a short notification sound). */
    fun update(status: BabyStatus?): Set<BabyWarning> {
        if (status == null) {
            active = emptySet()
            return emptySet()
        }
        val next = HashSet<BabyWarning>()
        val bat = status.batteryPercent
        val low = BabyWarning.LOW_BATTERY in active
        if (bat >= 0 && !status.charging && (bat <= LOW_BATTERY_PERCENT || (low && bat < LOW_BATTERY_CLEAR_PERCENT))) {
            next += BabyWarning.LOW_BATTERY
        }
        val t = status.temperatureC
        val hot = BabyWarning.HOT in active
        if (t != null && (t >= HOT_C || (hot && t > HOT_CLEAR_C))) next += BabyWarning.HOT
        if (status.camera == DeviceHealth.FAILED && status.video) next += BabyWarning.CAMERA_FAILED
        val added = next - active
        active = next
        return added
    }

    companion object {
        const val LOW_BATTERY_PERCENT = 15
        const val LOW_BATTERY_CLEAR_PERCENT = 20
        const val HOT_C = 45.0
        const val HOT_CLEAR_C = 42.0

        /** Warnings that deserve the short notification sound. */
        val AUDIBLE = setOf(BabyWarning.LOW_BATTERY, BabyWarning.HOT)
    }
}
