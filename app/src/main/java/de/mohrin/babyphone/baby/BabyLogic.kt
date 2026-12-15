package de.mohrin.babyphone.baby

import de.mohrin.babyphone.protocol.BabyStatus
import kotlin.math.abs

/**
 * When to send a `status` message to a parent: at least every [intervalMs], and at once when
 * something relevant changes (battery percent, charging, mic, camera, parents, video, or the
 * temperature by >= [tempStepC]). Pure.
 */
object StatusSendPolicy {
    const val INTERVAL_MS = 5_000L
    const val TEMP_STEP_C = 1.0

    fun shouldSend(
        lastSent: BabyStatus?,
        lastSentAtMs: Long,
        current: BabyStatus,
        nowMs: Long,
        intervalMs: Long = INTERVAL_MS,
        tempStepC: Double = TEMP_STEP_C,
    ): Boolean {
        if (lastSent == null) return true
        if (nowMs - lastSentAtMs >= intervalMs) return true
        if (lastSent.copy(temperatureC = null) != current.copy(temperatureC = null)) return true
        val a = lastSent.temperatureC
        val b = current.temperatureC
        if ((a == null) != (b == null)) return true
        return a != null && b != null && abs(a - b) >= tempStepC
    }
}

/**
 * Baby-side hint "nobody is listening": zero parents for [thresholdMs] - counted from the last
 * parent leaving, or from the start if no parent ever connected - shows a prominent hint, and
 * (if enabled) a quiet double beep every [beepIntervalMs]. A baby unit that nobody ever
 * connects to is the most dangerous case of all (the parents think it works), so it is not
 * exempt. Pure; the caller feeds its monotonic clock.
 */
class NobodyListeningWatch(var thresholdMs: Long = DEFAULT_THRESHOLD_MS, private val beepIntervalMs: Long = BEEP_INTERVAL_MS) {
    data class Result(
        /** Show the prominent "nobody is listening" hint. */
        val alert: Boolean,
        /** Play the double beep now (edge-triggered). */
        val beep: Boolean,
        /** ms with zero parents (since the last one left, or since start), -1 while a parent is connected. */
        val nobodyForMs: Long,
    )

    var everConnected = false
        private set
    private var emptySince = -1L
    private var lastBeepAt = Long.MIN_VALUE

    fun update(nowMs: Long, parents: Int, beepEnabled: Boolean): Result {
        if (parents > 0) {
            everConnected = true
            emptySince = -1L
            lastBeepAt = Long.MIN_VALUE
            return Result(alert = false, beep = false, nobodyForMs = -1)
        }
        if (emptySince < 0) emptySince = nowMs
        val empty = nowMs - emptySince
        val alert = empty >= thresholdMs
        var beep = false
        if (alert && beepEnabled && (lastBeepAt == Long.MIN_VALUE || nowMs - lastBeepAt >= beepIntervalMs)) {
            beep = true
            lastBeepAt = nowMs
        }
        return Result(alert, beep, empty)
    }

    companion object {
        const val DEFAULT_THRESHOLD_MS = 120_000L
        const val BEEP_INTERVAL_MS = 30_000L
        /** Choices offered in the baby unit's settings, in minutes. */
        val THRESHOLD_CHOICES_MIN = listOf(1, 2, 5, 10)
    }
}

/**
 * Decides when a battery broadcast (ACTION_BATTERY_CHANGED, which Android sends often, e.g. on
 * every voltage change) should trigger an immediate `status` to the parents: only when percent
 * or charging changed or the temperature moved by >= [StatusSendPolicy.TEMP_STEP_C] since the
 * last triggering value, and at most once per [minIntervalMs]. A change that is rate-limited
 * here still goes out with the next once-per-second status check ([StatusSendPolicy]). Pure.
 */
class BatteryChangeGate(private val minIntervalMs: Long = MIN_INTERVAL_MS) {
    private var last: BatteryInfo? = null
    private var lastTriggerAt = Long.MIN_VALUE

    /** Returns true if a status should be sent now for [info]. */
    fun onBattery(nowMs: Long, info: BatteryInfo): Boolean {
        val prev = last
        if (prev != null && !relevantChange(prev, info)) return false
        if (lastTriggerAt != Long.MIN_VALUE && nowMs - lastTriggerAt < minIntervalMs) return false
        last = info
        lastTriggerAt = nowMs
        return prev != null // the very first value is only the baseline (the periodic status carries it)
    }

    companion object {
        const val MIN_INTERVAL_MS = 1_000L

        fun relevantChange(a: BatteryInfo, b: BatteryInfo): Boolean {
            if (a.percent != b.percent || a.charging != b.charging) return true
            val ta = a.temperatureC
            val tb = b.temperatureC
            if ((ta == null) != (tb == null)) return true
            return ta != null && tb != null && abs(ta - tb) >= StatusSendPolicy.TEMP_STEP_C
        }
    }
}

/**
 * Microphone health on the baby unit. After a record error the microphone is FAILED; it is
 * probed again with backoff ([retryDelaysMs], capped at 5 s so a freed microphone is picked up
 * quickly) and only a successful probe leads to a media rebuild (so a phone call that blocks
 * the mic does not cause a reconnect loop). Pure.
 */
class MicHealth(private val retryDelaysMs: List<Long> = DEFAULT_RETRY_DELAYS_MS) {
    companion object {
        /** 2, 4, 5, 5, ... s: a probe costs ~0.4 s of recording, so 5 s is cheap enough. */
        val DEFAULT_RETRY_DELAYS_MS: List<Long> = listOf(2_000, 4_000, 5_000)
        const val MAX_RETRY_DELAY_MS = 5_000L
    }

    var failed = false
        private set
    var lastError: String? = null
        private set
    var failures = 0
        private set
    private var nextProbeAt = Long.MAX_VALUE
    private var probes = 0

    /** A record error was reported. Returns true if this is a new failure (state changed). */
    fun onError(nowMs: Long, message: String): Boolean {
        lastError = message
        val wasFailed = failed
        failed = true
        failures++
        if (!wasFailed) {
            probes = 0
            nextProbeAt = nowMs + retryDelaysMs.first()
        }
        return !wasFailed
    }

    /** True if a probe should run now. */
    fun probeDue(nowMs: Long): Boolean = failed && nowMs >= nextProbeAt

    /** Result of a probe. On success the caller rebuilds the media stack; recording then confirms. */
    fun onProbe(nowMs: Long, ok: Boolean) {
        probes++
        nextProbeAt = if (ok) {
            // Give the rebuild time; if recording does not start, probing continues.
            nowMs + retryDelaysMs.last()
        } else {
            nowMs + retryDelaysMs[(probes).coerceAtMost(retryDelaysMs.size - 1)]
        }
    }

    /** WebRTC reports that recording runs again. Returns true if the state changed. */
    fun onRecording(): Boolean {
        if (!failed) return false
        failed = false
        lastError = null
        nextProbeAt = Long.MAX_VALUE
        probes = 0
        return true
    }
}
