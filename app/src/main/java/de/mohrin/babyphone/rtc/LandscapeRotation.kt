package de.mohrin.babyphone.rtc

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.sqrt

/**
 * "The baby unit always sends a landscape picture" (pure, unit-tested).
 *
 * WebRTC's camera capturer derives the frame rotation from the DISPLAY rotation. The lock
 * screen forces the display to portrait, so a phone lying in landscape suddenly sent a portrait
 * picture as soon as it was locked. Instead, the frame rotation is chosen here, independent of
 * display, lock state and activity orientation:
 *
 * - Only rotations that make the picture landscape (width > height after rotation) are allowed.
 *   The camera delivers its buffer in sensor orientation (landscape on phones), so that means
 *   0 or 180 degrees relative to the buffer.
 * - The device's physical orientation (gravity sensor) only decides WHICH of the two landscape
 *   variants is upright, so the picture is never upside down.
 * - If the phone stands in portrait or lies flat, the previous landscape choice is kept
 *   (default: the natural landscape, device rotation 90 = top of the phone to the left). Held
 *   upright, the picture is then simply rotated by 90 degrees - accepted.
 *
 * Conventions: "device rotation" uses the display-rotation convention (0, 90, 180, 270; 90 =
 * the device is turned 90 degrees counter-clockwise from its natural orientation, like
 * `Surface.ROTATION_90`). Gravity is in device coordinates as Android reports it (x right,
 * y up, z out of the screen; at rest the vector points UP, e.g. (0, 9.81, 0) standing upright).
 * Frame rotation follows WebRTC's Camera1/Camera2 session formula, so a display that matches
 * the physical orientation gives the same result as WebRTC would.
 */
object LandscapeRotation {
    /** Natural landscape of a phone: top of the device to the left. */
    const val DEFAULT_DEVICE_ROTATION = 90
    /** Default candidates, natural landscape first (phones: 90; tablets with sensor 0: 0). */
    private val DEFAULT_ORDER = intArrayOf(90, 0, 270, 180)
    /** A landscape orientation is recognised within this many degrees of its exact angle. */
    const val WINDOW_DEG = 30.0
    /**
     * The in-plane part of gravity must be at least this fraction of the total (the phone is
     * tilted at least 30 degrees out of the horizontal); flatter counts as "lying flat".
     */
    const val MIN_IN_PLANE = 0.5
    /** Readings far from 1 g (shaking, broken sensor) are ignored. */
    const val MIN_G = 4.0
    const val MAX_G = 16.0

    /** Rounds any angle to 0, 90, 180 or 270. */
    fun normalize(deg: Int): Int {
        val q = Math.floorMod(Math.round(deg / 90.0).toInt(), 4)
        return q * 90
    }

    /**
     * The frame rotation (clockwise degrees the receiver turns the buffer) that makes the
     * picture upright for a device held at [deviceRotation]; WebRTC's formula: back camera
     * `sensor - device`, front camera (buffer already mirrored) `sensor + device`.
     */
    fun frameRotation(sensorOrientation: Int, front: Boolean, deviceRotation: Int): Int {
        val s = normalize(sensorOrientation)
        val d = normalize(deviceRotation)
        return if (front) (s + d) % 360 else Math.floorMod(s - d, 360)
    }

    /** Whether a buffer turned by [rotation] is landscape. */
    fun isLandscape(bufferLandscape: Boolean, rotation: Int): Boolean =
        if (normalize(rotation) % 180 == 0) bufferLandscape else !bufferLandscape

    /** Device rotations for which the sent picture is landscape, natural landscape first. */
    fun landscapeDeviceRotations(sensorOrientation: Int, front: Boolean, bufferLandscape: Boolean): List<Int> =
        DEFAULT_ORDER.filter { isLandscape(bufferLandscape, frameRotation(sensorOrientation, front, it)) }

    /**
     * The device's physical rotation from a gravity vector, or -1 if it is not clearly in one
     * of the four orientations (lying flat, between two orientations, implausible reading).
     */
    fun physicalRotation(gravity: FloatArray?, windowDeg: Double = WINDOW_DEG): Int {
        if (gravity == null || gravity.size < 3) return -1
        val x = gravity[0].toDouble()
        val y = gravity[1].toDouble()
        val z = gravity[2].toDouble()
        if (x.isNaN() || y.isNaN() || z.isNaN()) return -1
        val total = sqrt(x * x + y * y + z * z)
        if (total < MIN_G || total > MAX_G) return -1
        val inPlane = sqrt(x * x + y * y)
        if (inPlane < MIN_IN_PLANE * total) return -1
        // 0 = upright, 90 = top to the left (x points up), 180 = upside down, 270 = top right.
        val angle = Math.floorMod(Math.round(Math.toDegrees(atan2(x, y))).toInt(), 360)
        val nearest = normalize(angle)
        val diff = abs(angle - nearest).let { if (it > 180) 360 - it else it }
        return if (diff <= windowDeg) nearest else -1
    }

    /**
     * The device rotation to use: the physical one if it is a landscape candidate, otherwise
     * the previous choice (if still a candidate), otherwise the default. Never returns a
     * rotation that makes the picture portrait.
     */
    fun chooseDeviceRotation(
        sensorOrientation: Int,
        front: Boolean,
        bufferLandscape: Boolean,
        gravity: FloatArray?,
        previousDeviceRotation: Int,
    ): Int {
        val candidates = landscapeDeviceRotations(sensorOrientation, front, bufferLandscape)
        val physical = physicalRotation(gravity)
        return when {
            physical in candidates -> physical
            previousDeviceRotation in candidates -> previousDeviceRotation
            else -> candidates.first()
        }
    }

    /**
     * The requested pure function: (sensor orientation, facing, gravity, previous choice) ->
     * frame rotation. [previousDeviceRotation] -1 = none yet.
     */
    fun choose(
        sensorOrientation: Int,
        front: Boolean,
        gravity: FloatArray?,
        previousDeviceRotation: Int,
        bufferLandscape: Boolean = true,
    ): Int = frameRotation(
        sensorOrientation, front,
        chooseDeviceRotation(sensorOrientation, front, bufferLandscape, gravity, previousDeviceRotation),
    )

    /**
     * Synthetic source only: the direction in which "up in the world" lies in the camera BUFFER
     * (clockwise degrees from the buffer's top: 0 up, 90 right, 180 down, 270 left) for a back
     * camera with [sensorOrientation] on a device at physical [deviceRotation]. A real camera
     * sees the world turned like that; the receiver turns the buffer by the frame rotation, so
     * a correctly chosen rotation shows this marker pointing up. -1 (unknown) = [fallback].
     */
    fun worldUpInBuffer(
        sensorOrientation: Int,
        deviceRotation: Int,
        fallback: Int = DEFAULT_DEVICE_ROTATION,
        /** Synthetic front camera (0.2.4): the buffer is already un-mirrored, so the front formula applies. */
        front: Boolean = false,
    ): Int {
        val d = if (deviceRotation < 0) fallback else deviceRotation
        return Math.floorMod(-frameRotation(sensorOrientation, front, d), 360)
    }

    /** "x,y,z" (debug hook) -> vector, null if malformed. */
    fun parseGravity(s: String?): FloatArray? {
        val parts = s?.split(',')?.map { it.trim().toFloatOrNull() } ?: return null
        if (parts.size != 3 || parts.any { it == null || it.isNaN() }) return null
        return FloatArray(3) { parts[it]!! }
    }

    /** Sensor orientation from a Camera1Enumerator device name ("Camera 0, Facing back, Orientation 90"). */
    fun orientationFromCamera1Name(name: String): Int? =
        Regex("Orientation (\\d+)").find(name)?.groupValues?.get(1)?.toIntOrNull()?.let { normalize(it) }
}

/**
 * [LandscapeRotation] with time hysteresis: a new physical landscape orientation is taken over
 * only after it was seen for [holdMs] without interruption, so carrying or briefly tilting the
 * phone does not flip the picture. The first choice (or a camera whose candidates changed) is
 * taken at once. After [restart] (a new capture start) the first physical landscape reading is
 * taken at once too: the kept/seeded choice is only a guess from before the pause, and the phone
 * may have been turned meanwhile. Pure; the caller feeds a monotonic clock. Not thread-safe.
 */
class LandscapeChooser(initialDeviceRotation: Int = -1, private val holdMs: Long = HOLD_MS) {
    /** Current device rotation choice, -1 before the first frame. */
    var deviceRotation: Int = initialDeviceRotation
        private set
    private var pending = -1
    private var pendingSince = 0L
    /** No fresh landscape reading since the start / [restart]: the next one is taken at once. */
    @Volatile var awaitingFresh = true
        private set

    /**
     * A new capture start: forget the pending change and take the next physical landscape
     * reading immediately (until then the kept choice stays, never portrait).
     */
    fun restart() {
        pending = -1
        awaitingFresh = true
    }

    /** Returns the frame rotation to apply now. */
    fun update(nowMs: Long, sensorOrientation: Int, front: Boolean, bufferLandscape: Boolean, gravity: FloatArray?): Int {
        val candidates = LandscapeRotation.landscapeDeviceRotations(sensorOrientation, front, bufferLandscape)
        val physical = LandscapeRotation.physicalRotation(gravity)
        if (awaitingFresh && physical in candidates) {
            deviceRotation = physical
            pending = -1
            awaitingFresh = false
        } else if (deviceRotation !in candidates) {
            deviceRotation = LandscapeRotation.chooseDeviceRotation(sensorOrientation, front, bufferLandscape, gravity, deviceRotation)
            pending = -1
        } else {
            if (physical in candidates && physical != deviceRotation) {
                if (pending != physical) {
                    pending = physical
                    pendingSince = nowMs
                } else if (nowMs - pendingSince >= holdMs) {
                    deviceRotation = physical
                    pending = -1
                }
            } else {
                pending = -1
            }
        }
        return LandscapeRotation.frameRotation(sensorOrientation, front, deviceRotation)
    }

    companion object {
        const val HOLD_MS = 1_000L
    }
}
