package de.mohrin.babyphone.light

import de.mohrin.babyphone.protocol.CameraLight

/**
 * What the small text under the brightness slider says is active, e.g.
 * "camera +2 EV · low-light mode: fewer pictures per second (from 5 fps) · display ×1.5".
 * Pure; the UI turns it into localized text.
 */
data class BrightnessSummary(
    /** Nothing is changed: normal auto exposure, display ×1. */
    val auto: Boolean,
    /** Exposure compensation the baby's camera applies, EV (0 = none). */
    val cameraEv: Double = 0.0,
    val lowLight: Boolean = false,
    /** Minimum frame rate in low-light mode, -1 unknown. */
    val minFps: Int = -1,
    val night: Boolean = false,
    /** Digital gain of this display (1 = none). */
    val displayGain: Double = 1.0,
    /** The slider asks for camera brightness, but the baby's camera cannot be adjusted (old version / fallback). */
    val cameraNotAdjustable: Boolean = false,
    /** Low-light mode asked for, but the camera offers no lower frame rate / night mode. */
    val cameraAtLimit: Boolean = false,
    /** The baby unit has not confirmed the level yet. */
    val waiting: Boolean = false,
    /** The baby's camera is off (nobody watches video): the level applies when it runs again. */
    val cameraOff: Boolean = false,
)

object BrightnessSummaries {
    /**
     * @param slider this parent's slider position
     * @param cameraControl the baby's camera follows the slider
     * @param light the baby's latest `status.light`, null if none (not connected / old baby)
     * @param displayGain this display's current gain
     * @param cameraOff the baby reports its camera as off (`status.camera` = off)
     */
    fun summarize(
        slider: Int,
        cameraControl: Boolean,
        light: CameraLight?,
        displayGain: Double,
        cameraOff: Boolean = false,
    ): BrightnessSummary {
        val s = Brightness.clampSlider(slider)
        val digital = displayGain > 1.001
        val camLevel = Brightness.cameraLevel(s)
        if (!cameraControl || light == null || !light.control) {
            return BrightnessSummary(
                auto = s == 0,
                displayGain = displayGain,
                cameraNotAdjustable = s > 0 && (!cameraControl || light?.control == false),
                waiting = s > 0 && cameraControl && light == null,
            )
        }
        if (!light.applied) {
            // Nothing of the level is in effect yet: the camera is off, or the settings are on
            // their way to it. Say so instead of showing the old values as a limit.
            return BrightnessSummary(
                auto = s == 0 && !digital,
                displayGain = displayGain,
                cameraOff = cameraOff && s > 0,
                waiting = !cameraOff && (s > 0 || light.level != camLevel),
            )
        }
        val confirmed = light.level == camLevel
        val ev = if (light.ev > 0.001) light.ev else 0.0
        // The camera does less than the level asks for: no compensation for 1-4, no lower frame
        // rate / night mode for 5-6 (or it refused the settings and runs normally).
        val atLimit = confirmed && light.level > 0 &&
            (if (light.level >= Brightness.LOW_LIGHT_LEVEL) !light.lowLight else ev == 0.0)
        return BrightnessSummary(
            auto = s == 0 && ev == 0.0 && !light.lowLight && !digital,
            cameraEv = ev,
            lowLight = light.lowLight,
            minFps = if (light.lowLight) light.minFps else -1,
            night = light.night,
            displayGain = displayGain,
            cameraAtLimit = atLimit,
            waiting = !confirmed,
        )
    }

    /** "+1.5", "+2", "+0.67" (EV with at most two decimals, no trailing zeros). */
    fun formatEv(ev: Double): String {
        val r = Math.round(ev * 100) / 100.0
        val txt = if (r == Math.floor(r)) r.toLong().toString() else r.toString().trimEnd('0')
        return (if (r > 0) "+" else "") + txt
    }

    /** "1.5", "2" (gain with one decimal, no trailing zero). */
    fun formatGain(g: Double): String {
        val r = Math.round(g * 10) / 10.0
        return if (r == Math.floor(r)) r.toLong().toString() else r.toString()
    }
}
