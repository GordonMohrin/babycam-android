package de.mohrin.babyphone.motion

import android.content.Context
import androidx.annotation.StringRes
import de.mohrin.babyphone.R
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

/**
 * UI texts of the motion alert. The strings live in `res/values/strings.xml` (English) and
 * `res/values-de/strings.xml` (German) like every other text of the app; [key] is the
 * resource name.
 */
enum class MotionText(val key: String, @StringRes val res: Int) {
    TITLE("motion_title", R.string.motion_title),
    TOGGLE("motion_toggle", R.string.motion_toggle),
    SENSITIVITY("motion_sensitivity", R.string.motion_sensitivity),
    SENSITIVITY_LOW("motion_sensitivity_low", R.string.motion_sensitivity_low),
    SENSITIVITY_MEDIUM("motion_sensitivity_medium", R.string.motion_sensitivity_medium),
    SENSITIVITY_HIGH("motion_sensitivity_high", R.string.motion_sensitivity_high),
    AREA_LABEL("motion_area_label", R.string.motion_area_label),
    AREA_WHOLE("motion_area_whole", R.string.motion_area_whole),
    AREA_CHOOSE("motion_area_choose", R.string.motion_area_choose),
    AREA_CHOSEN("motion_area_chosen", R.string.motion_area_chosen),
    STATE_OFF("motion_state_off", R.string.motion_state_off),
    STATE_STARTING("motion_state_starting", R.string.motion_state_starting),
    STATE_ACTIVE("motion_state_active", R.string.motion_state_active),
    STATE_MOVING("motion_state_moving", R.string.motion_state_moving),
    STATE_PAUSED_NO_PICTURE("motion_state_paused_no_picture", R.string.motion_state_paused_no_picture),
    STATE_PAUSED_AUDIO_ONLY("motion_state_paused_audio_only", R.string.motion_state_paused_audio_only),
    STATE_PAUSED_STANDBY("motion_state_paused_standby", R.string.motion_state_paused_standby),
    STATE_PAUSED_BACKGROUND("motion_state_paused_background", R.string.motion_state_paused_background),
    STATE_PAUSED_NOT_CONNECTED("motion_state_paused_not_connected", R.string.motion_state_paused_not_connected),
    HINT("motion_hint", R.string.motion_hint),
    NIGHT_VIEW("motion_night_view", R.string.motion_night_view),
    NIGHT_VIEW_STATUS("motion_night_view_status", R.string.motion_night_view_status),
    NIGHT_VIEW_STATUS_PAUSED("motion_night_view_status_paused", R.string.motion_night_view_status_paused),
    NIGHT_VIEW_LEAVE("motion_night_view_leave", R.string.motion_night_view_leave),
    BANNER_DETECTED("motion_banner_detected", R.string.motion_banner_detected),
    BANNER_STILL_MOVING("motion_banner_still_moving", R.string.motion_banner_still_moving),
    BANNER_LOOKBACK("motion_banner_lookback", R.string.motion_banner_lookback),
    BANNER_DISMISS("motion_banner_dismiss", R.string.motion_banner_dismiss),
    EVENTS_TITLE("motion_events_title", R.string.motion_events_title),
    EVENT_ROW("motion_event_row", R.string.motion_event_row),
    EVENT_ROW_OPEN("motion_event_row_open", R.string.motion_event_row_open),
    EDITOR_TITLE("motion_editor_title", R.string.motion_editor_title),
    EDITOR_HELP("motion_editor_help", R.string.motion_editor_help),
    EDITOR_DONE("motion_editor_done", R.string.motion_editor_done),
    EDITOR_CANCEL("motion_editor_cancel", R.string.motion_editor_cancel),
    EDITOR_PRESETS("motion_editor_presets", R.string.motion_editor_presets),
    EDITOR_ADJUST_HINT("motion_editor_adjust_hint", R.string.motion_editor_adjust_hint),
    PRESET_WHOLE("motion_preset_whole", R.string.motion_preset_whole),
    PRESET_LEFT("motion_preset_left", R.string.motion_preset_left),
    PRESET_RIGHT("motion_preset_right", R.string.motion_preset_right),
    PRESET_TOP("motion_preset_top", R.string.motion_preset_top),
    PRESET_BOTTOM("motion_preset_bottom", R.string.motion_preset_bottom),
    PRESET_CENTRE("motion_preset_centre", R.string.motion_preset_centre),
    EDITOR_NO_PICTURE("motion_editor_no_picture", R.string.motion_editor_no_picture),
    EDITOR_HANDLE_TOP_LEFT("motion_editor_handle_top_left", R.string.motion_editor_handle_top_left),
    EDITOR_HANDLE_TOP_RIGHT("motion_editor_handle_top_right", R.string.motion_editor_handle_top_right),
    EDITOR_HANDLE_BOTTOM_LEFT("motion_editor_handle_bottom_left", R.string.motion_editor_handle_bottom_left),
    EDITOR_HANDLE_BOTTOM_RIGHT("motion_editor_handle_bottom_right", R.string.motion_editor_handle_bottom_right),
    BACKGROUND_NOTICE("motion_background_notice", R.string.motion_background_notice),
    PAUSED_NOTICE("motion_paused_notice", R.string.motion_paused_notice),
    DURATION_SECONDS("motion_duration_seconds", R.string.motion_duration_seconds),
    DURATION_MINUTES("motion_duration_minutes", R.string.motion_duration_minutes),
    DURATION_HOURS("motion_duration_hours", R.string.motion_duration_hours);

    /** This text with [args] (strings, numbers or nested [MotionUiText]s). */
    fun ui(vararg args: Any): MotionUiText = MotionUiText(this, args.toList())
}

/**
 * A text still to be resolved: [text] formatted with [args] (an argument may itself be a
 * [MotionUiText]), followed by [then] if set. Keeps the composition pure and testable;
 * [resolve] with a [Context] gives the displayed string.
 */
data class MotionUiText(val text: MotionText, val args: List<Any> = emptyList(), val then: MotionUiText? = null) {
    /** Resolves with [format] (template of a text + resolved arguments -> string). */
    fun resolve(format: (MotionText, Array<Any>) -> String): String {
        val resolved = args.map { if (it is MotionUiText) it.resolve(format) else it }.toTypedArray()
        return format(text, resolved) + (then?.resolve(format) ?: "")
    }

    fun resolve(context: Context): String =
        resolve { t, a -> if (a.isEmpty()) context.getString(t.res) else context.getString(t.res, *a) }
}

/** Composed motion texts for the UI. */
object MotionTexts {
    fun sensitivity(s: MotionSensitivity): MotionText = when (s) {
        MotionSensitivity.LOW -> MotionText.SENSITIVITY_LOW
        MotionSensitivity.MEDIUM -> MotionText.SENSITIVITY_MEDIUM
        MotionSensitivity.HIGH -> MotionText.SENSITIVITY_HIGH
    }

    /** The state line under the toggle. */
    fun state(s: MotionStatus): MotionText = when (val p = s.phase) {
        MotionPhase.Off -> MotionText.STATE_OFF
        MotionPhase.Grace -> MotionText.STATE_STARTING
        MotionPhase.Active -> if (s.moving) MotionText.STATE_MOVING else MotionText.STATE_ACTIVE
        is MotionPhase.Paused -> paused(p.reason)
    }

    fun paused(reason: MotionPauseReason): MotionText = when (reason) {
        MotionPauseReason.NO_PICTURE -> MotionText.STATE_PAUSED_NO_PICTURE
        MotionPauseReason.AUDIO_ONLY -> MotionText.STATE_PAUSED_AUDIO_ONLY
        MotionPauseReason.STANDBY -> MotionText.STATE_PAUSED_STANDBY
        MotionPauseReason.BACKGROUND -> MotionText.STATE_PAUSED_BACKGROUND
        MotionPauseReason.NOT_CONNECTED -> MotionText.STATE_PAUSED_NOT_CONNECTED
    }

    /** The one dim line of night view. */
    fun nightStatus(s: MotionStatus): MotionText =
        if (s.phase == MotionPhase.Active || s.phase == MotionPhase.Grace) MotionText.NIGHT_VIEW_STATUS else MotionText.NIGHT_VIEW_STATUS_PAUSED

    /** "Movement detected 21:43:07" (+ " · still moving"). */
    fun banner(e: MotionEvent, moving: Boolean, timeZone: TimeZone = TimeZone.getDefault()): MotionUiText {
        val text = MotionText.BANNER_DETECTED.ui(clockTime(e.startWall, timeZone))
        return if (moving && e.isOpen) text.copy(then = MotionText.BANNER_STILL_MOVING.ui()) else text
    }

    /** A row of the event list: "21:43:07 · 6 s" or "21:43:07 · moving". */
    fun eventRow(e: MotionEvent, timeZone: TimeZone = TimeZone.getDefault()): MotionUiText {
        val time = clockTime(e.startWall, timeZone)
        if (e.isOpen) return MotionText.EVENT_ROW_OPEN.ui(time)
        return MotionText.EVENT_ROW.ui(time, duration(maxOf(e.durationMs, 1_000)))
    }

    /** "Motion alert was paused for 12 min while the app was in the background". */
    fun backgroundNotice(pausedMs: Long): MotionUiText = MotionText.BACKGROUND_NOTICE.ui(duration(pausedMs))

    /** "45 s", "12 min", "1 h 5 min". */
    fun duration(ms: Long): MotionUiText {
        val s = maxOf(ms, 0) / 1000
        if (s < 60) return MotionText.DURATION_SECONDS.ui(s.toInt())
        val min = s / 60
        if (min < 60) return MotionText.DURATION_MINUTES.ui(min.toInt())
        return MotionText.DURATION_HOURS.ui((min / 60).toInt(), (min % 60).toInt())
    }

    /** HH:mm:ss of a wall-clock ms time. */
    fun clockTime(wallMs: Long, timeZone: TimeZone = TimeZone.getDefault()): String {
        val c = Calendar.getInstance(timeZone, Locale.ROOT)
        c.timeInMillis = wallMs
        return String.format(Locale.ROOT, "%02d:%02d:%02d", c.get(Calendar.HOUR_OF_DAY), c.get(Calendar.MINUTE), c.get(Calendar.SECOND))
    }
}
