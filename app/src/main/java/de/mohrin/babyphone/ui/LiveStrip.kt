package de.mohrin.babyphone.ui

import de.mohrin.babyphone.parent.AlarmState
import de.mohrin.babyphone.parent.BabyWarning
import de.mohrin.babyphone.parent.ParentState
import de.mohrin.babyphone.parent.SupervisionLevel

/**
 * What the replay overlay must still say about the LIVE situation (pure, unit-tested).
 *
 * The overlay covers the live renderer and its hints completely, so everything live that is not
 * OK has to be repeated on it: a supervision warning or alarm, the emergency channel, and - even
 * at level OK, because the supervisor keeps a video-only stall at OK while the sound flows - a
 * stale live picture and a failed camera on the baby unit. Silence must never look like "all good".
 */
data class LiveStrip(
    /** A supervision problem (warning, alarm, muted alarm) is shown. */
    val supervision: Boolean,
    /** The sound arrives only over the emergency channel (and there is no alarm). */
    val emergency: Boolean,
    /** Supervision line in red (alarm) instead of yellow (warning). */
    val bad: Boolean,
    /** The live picture is stale (video on): show its age. */
    val videoStale: Boolean,
    /** Age of the live picture in ms, -1 if no picture arrived yet. */
    val frameAgeMs: Long,
    /** The baby unit reports a failed camera. */
    val cameraFailed: Boolean,
) {
    val visible: Boolean get() = supervision || emergency || videoStale || cameraFailed

    /**
     * The live SOUND is not OK (warning, alarm, emergency channel): the replay footer must then
     * not say "the sound is live", which reads like "all good" while nothing can be heard.
     */
    val soundProblem: Boolean get() = supervision || emergency

    companion object {
        fun of(state: ParentState): LiveStrip {
            val emergency = state.fallbackActive && state.level != SupervisionLevel.ALARM
            val supervision = state.level != SupervisionLevel.OK || state.alarm != AlarmState.OFF
            // Same rule as the live video box: audio-only with a baby that switched video off is no stall.
            val audioOnlyEffective = state.audioOnly && state.babyVideoControl != false
            return LiveStrip(
                supervision = supervision && !emergency,
                emergency = emergency,
                bad = state.level == SupervisionLevel.ALARM || state.alarm != AlarmState.OFF,
                videoStale = state.videoStale && !audioOnlyEffective,
                frameAgeMs = state.frameAgeMs,
                cameraFailed = !audioOnlyEffective && BabyWarning.CAMERA_FAILED in state.babyWarnings,
            )
        }
    }
}
