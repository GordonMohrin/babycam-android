package de.mohrin.babyphone.parent

import androidx.annotation.StringRes
import de.mohrin.babyphone.R
import de.mohrin.babyphone.net.ConnectError

/** String resources for supervision states, shared by the UI and the notifications. */
object ParentTexts {
    @StringRes
    fun causeText(cause: OutageCause): Int = when (cause) {
        OutageCause.NONE -> R.string.cause_none
        OutageCause.NO_NETWORK -> R.string.cause_no_network
        OutageCause.BABY_UNREACHABLE -> R.string.cause_baby_unreachable
        OutageCause.NEVER_CONNECTED -> R.string.cause_never_connected
        OutageCause.HEARTBEAT_LATE -> R.string.cause_heartbeat_late
        OutageCause.MEDIA_PATH -> R.string.cause_media_path
        OutageCause.NO_AUDIO -> R.string.cause_no_audio
        OutageCause.EMERGENCY_AUDIO -> R.string.cause_emergency_audio
        OutageCause.MIC_FAILED -> R.string.cause_mic_failed
        OutageCause.PLAYBACK_FAILED -> R.string.cause_playback_failed
        OutageCause.VOLUME_OFF -> R.string.cause_volume_off
        OutageCause.SILENT_SIGNAL -> R.string.cause_silent_signal
        OutageCause.UNSTABLE -> R.string.cause_unstable
    }

    /**
     * Headline for the status card and the running notification. "No sound" only when sound
     * really is missing: a warning or alarm with sound still arriving (late heartbeat, failed
     * baby mic, volume off, ...) gets a headline that does not claim silence.
     */
    @StringRes
    fun statusTitle(level: SupervisionLevel, cause: OutageCause, silenceMs: Long): Int {
        val soundMissing = silenceMs >= Supervisor.WARN_MS
        return when (level) {
            SupervisionLevel.ALARM -> when {
                cause == OutageCause.MIC_FAILED -> R.string.status_alarm_mic
                soundMissing -> R.string.status_alarm
                else -> R.string.status_alarm_other
            }
            SupervisionLevel.WARNING, SupervisionLevel.RECOVERING ->
                if (soundMissing || cause == OutageCause.NEVER_CONNECTED) levelTitle(level) else R.string.status_warning_other
            else -> levelTitle(level)
        }
    }

    /** True if the card should show "No sound for N s" (sound is really missing). */
    fun showsSilence(silenceMs: Long): Boolean = silenceMs >= Supervisor.WARN_MS

    @StringRes
    fun levelTitle(level: SupervisionLevel): Int = when (level) {
        SupervisionLevel.STARTING -> R.string.status_connecting
        SupervisionLevel.OK -> R.string.status_sound_ok
        SupervisionLevel.WARNING -> R.string.status_warning
        SupervisionLevel.RECOVERING -> R.string.status_recovering
        SupervisionLevel.ALARM -> R.string.status_alarm
    }

    /** Concrete connection error text; all take the host as %1$s (some ignore it). */
    @StringRes
    fun errorText(kind: ConnectError): Int = when (kind) {
        ConnectError.REFUSED -> R.string.err_refused
        ConnectError.TIMEOUT -> R.string.err_timeout
        ConnectError.OTHER_NETWORK -> R.string.err_other_network
        ConnectError.HOST_UNREACHABLE -> R.string.err_host_unreachable
        ConnectError.NO_NETWORK -> R.string.err_no_network
        ConnectError.INVALID_ADDRESS -> R.string.err_invalid
        ConnectError.PROTOCOL_MISMATCH -> R.string.err_protocol
        ConnectError.TOO_MANY_PARENTS -> R.string.err_too_many
        ConnectError.BABY_NOT_READY -> R.string.err_not_ready
        ConnectError.BABY_STOPPED -> R.string.err_stopped
        ConnectError.CONNECTION_LOST -> R.string.err_lost
        ConnectError.OTHER -> R.string.err_other
    }
}
