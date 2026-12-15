package de.mohrin.babyphone.rtc

/**
 * When the baby unit gives up its own Camera2 capturer ([LightCamera2Capturer]) for WebRTC's,
 * and when it tries its own again (pure, unit-tested).
 *
 * Only failures that speak against our capturer itself count: the camera refused the capture
 * session or the request ([incompatible]), or the session ran but no frame came within the
 * no-frame timeout. Transient camera trouble (camera in use by another app, disconnected while
 * opening, device/service errors, open errors) is restarted with backoff like before but never
 * counts - WebRTC's capturer would not fare better there.
 *
 * The fallback is not permanent: our capturer is tried again when the camera is wanted again
 * (a parent turns video back on / reconnects) and when a parent raises the brightness level,
 * at most once per [RETRY_MIN_INTERVAL_MS].
 */
object OwnCapturerPolicy {
    /** Counted failures in a row before falling back to WebRTC's capturer. */
    const val MAX_FAILURES = 2
    const val RETRY_MIN_INTERVAL_MS = 60_000L

    /**
     * A restart is being scheduled: does it count as a failure of our own capturer?
     *
     * @param ownCapturer our capturer was running
     * @param gotFrame it delivered a frame on this start (then nothing counts)
     * @param incompatible it reported a session-configuration or request error
     * @param sessionStarted the session was configured and the request accepted
     * @param noFrameTimeout the restart comes from the "no frames for 5 s" watchdog
     */
    fun countsAsFailure(
        ownCapturer: Boolean,
        gotFrame: Boolean,
        incompatible: Boolean,
        sessionStarted: Boolean,
        noFrameTimeout: Boolean,
    ): Boolean = ownCapturer && !gotFrame && (incompatible || (sessionStarted && noFrameTimeout))

    /** Try our capturer again after a fallback? [lastRetryAt] 0 = never retried. */
    fun retryOwn(fallbackActive: Boolean, now: Long, lastRetryAt: Long): Boolean =
        fallbackActive && (lastRetryAt == 0L || now - lastRetryAt >= RETRY_MIN_INTERVAL_MS)
}
