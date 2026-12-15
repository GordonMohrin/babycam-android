package de.mohrin.babyphone.rtc

import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.graphics.SurfaceTexture
import android.util.Log
import de.mohrin.babyphone.protocol.CameraFacing
import de.mohrin.babyphone.protocol.CameraInfo
import org.webrtc.Camera1Enumerator
import java.util.Locale
import kotlin.math.atan
import kotlin.math.sqrt

/**
 * What the baby unit knows about one camera before opening it (read from its characteristics).
 *
 * @param focalLengthMm the lens' focal length (the first one listed), null if unknown
 * @param sensorWidthMm / [sensorHeightMm] physical sensor size, null if unknown
 * @param sensorOrientation 0/90/180/270
 */
data class CameraSpec(
    val id: String,
    val facing: CameraFacing,
    val focalLengthMm: Float? = null,
    val sensorWidthMm: Float? = null,
    val sensorHeightMm: Float? = null,
    val sensorOrientation: Int = 90,
)

/** Words for the camera labels (string resources on the device, [CameraCatalog.ENGLISH] in tests and stats). */
data class CameraWords(
    val back: String,
    val front: String,
    val external: String,
    /** "%1$s (wide)" */
    val wide: String,
    /** "%1$s %2$d" */
    val numbered: String,
)

/**
 * The baby unit's cameras with human labels (pure, unit-tested).
 *
 * "Wide": a camera's diagonal field of view (from focal length and sensor size) is at least
 * [WIDE_FACTOR] times the reference: the narrower of the two main cameras (the first back and
 * the first front camera Android lists; if there is neither, the first camera). So a wide-angle
 * front camera next to a normal back camera is "Front (wide)", and vice versa. Only the main
 * cameras count as reference, so a telephoto lens never turns the normal lens into a "wide"
 * one. Cameras without the needed characteristics are never "wide" (and no reference).
 *
 * Duplicates: cameras that would get the same label (same facing and "wide") are numbered
 * 1, 2, ... in Android's order ("Back 1", "Back 2"); a unique label gets no number.
 */
object CameraCatalog {
    /** 15 % more diagonal field of view counts as "wide". */
    const val WIDE_FACTOR = 1.15

    val ENGLISH = CameraWords("Back", "Front", "External", "%1\$s (wide)", "%1\$s %2\$d")

    /** Diagonal field of view in degrees, null if a value is missing or implausible. */
    fun diagonalFovDeg(focalMm: Float?, widthMm: Float?, heightMm: Float?): Double? {
        if (focalMm == null || widthMm == null || heightMm == null) return null
        if (!(focalMm > 0f) || !(widthMm > 0f) || !(heightMm > 0f)) return null
        val diag = sqrt(widthMm.toDouble() * widthMm + heightMm.toDouble() * heightMm)
        val fov = Math.toDegrees(2 * atan(diag / (2 * focalMm.toDouble())))
        return fov.takeIf { it.isFinite() && it > 0 && it < 180 }
    }

    fun fovOf(spec: CameraSpec): Double? = diagonalFovDeg(spec.focalLengthMm, spec.sensorWidthMm, spec.sensorHeightMm)

    /** Labels in [specs] order. Ids that occur twice keep only the first entry. */
    fun build(specs: List<CameraSpec>): List<CameraInfo> {
        val unique = specs.distinctBy { it.id }
        val mains = listOfNotNull(
            unique.firstOrNull { it.facing == CameraFacing.BACK },
            unique.firstOrNull { it.facing == CameraFacing.FRONT },
        ).ifEmpty { listOfNotNull(unique.firstOrNull()) }
        val reference = mains.mapNotNull { fovOf(it) }.minOrNull()
        val flagged = unique.map { s ->
            val fov = fovOf(s)
            val wide = reference != null && fov != null && fov >= reference * WIDE_FACTOR
            CameraInfo(s.id, s.facing, wide, 0)
        }
        val groups = flagged.groupBy { it.facing to it.wide }
        val seen = HashMap<Pair<CameraFacing, Boolean>, Int>()
        return flagged.map { c ->
            val key = c.facing to c.wide
            if ((groups[key]?.size ?: 0) < 2) c else c.copy(number = (seen[key] ?: 0).plus(1).also { seen[key] = it })
        }
    }

    /** "Back", "Front (wide)", "Back 2" ... */
    fun label(c: CameraInfo, w: CameraWords = ENGLISH): String {
        val base = when (c.facing) {
            CameraFacing.BACK -> w.back
            CameraFacing.FRONT -> w.front
            CameraFacing.EXTERNAL -> w.external
        }
        val numbered = if (c.number > 0) String.format(Locale.ROOT, w.numbered, base, c.number) else base
        return if (c.wide) String.format(Locale.ROOT, w.wide, numbered) else numbered
    }

    /** Stats value without spaces: "0:Back|1:Front_(wide)". */
    fun statsList(list: List<CameraInfo>): String =
        if (list.isEmpty()) "-" else list.joinToString("|") { "${it.id}:${statsLabel(it)}" }

    fun statsLabel(c: CameraInfo?): String = c?.let { label(it).replace(' ', '_') } ?: "-"

    /**
     * The camera list as announced in `status.cameras`: at most [max] entries (parents read no
     * more), in Android's order, always including [currentId] (it replaces the last entry if it
     * would fall outside).
     */
    fun forWire(list: List<CameraInfo>, currentId: String?, max: Int): List<CameraInfo> {
        if (max <= 0) return emptyList()
        if (list.size <= max) return list
        val head = list.take(max)
        val current = list.firstOrNull { it.id == currentId } ?: return head
        return if (current in head) head else head.take(max - 1) + current
    }

    /**
     * Synthetic cameras (debug test mode): a back camera like before (sensor 90) and a wide front
     * camera (sensor 270, front formula, so the landscape logic is exercised for both). With
     * [withBroken] a third one that never starts (tests the fall-back to the previous camera).
     */
    fun syntheticSpecs(withBroken: Boolean): List<CameraSpec> = buildList {
        add(CameraSpec(SYNTHETIC_BACK, CameraFacing.BACK, 4.4f, 5.6f, 4.2f, 90))
        add(CameraSpec(SYNTHETIC_FRONT, CameraFacing.FRONT, 2.5f, 5.6f, 4.2f, 270))
        if (withBroken) add(CameraSpec(SYNTHETIC_BROKEN, CameraFacing.EXTERNAL, null, null, null, 90))
    }

    const val SYNTHETIC_BACK = "synthetic-back"
    const val SYNTHETIC_FRONT = "synthetic-front"
    const val SYNTHETIC_BROKEN = "synthetic-broken"
}

/** Which camera to use (pure, unit-tested). */
object CameraChoice {
    /** The default camera: the first back camera, else the first front camera, else the first one. */
    fun default(list: List<CameraInfo>): CameraInfo? =
        list.firstOrNull { it.facing == CameraFacing.BACK }
            ?: list.firstOrNull { it.facing == CameraFacing.FRONT }
            ?: list.firstOrNull()

    /**
     * The camera to start with. [storedMissing] = a camera was stored but no longer exists (the
     * default is used and the user is told).
     */
    data class Resolved(val camera: CameraInfo?, val storedMissing: Boolean)

    fun resolve(stored: String?, list: List<CameraInfo>): Resolved {
        val s = stored?.takeIf { it.isNotBlank() } ?: return Resolved(default(list), false)
        list.firstOrNull { it.id == s }?.let { return Resolved(it, false) }
        return Resolved(default(list), storedMissing = true)
    }

    /**
     * The fall-back for a start with [startId]: if it is not the last camera that delivered a
     * picture ([goodId]), that one is kept to go back to should [startId] fail before its first
     * frame; with no known good camera, the default one. Null = nothing to fall back to.
     */
    fun startFallback(startId: String?, goodId: String?, list: List<CameraInfo>): String? {
        if (startId == null) return null
        val good = goodId?.takeIf { g -> list.any { it.id == g } }
        val back = good ?: default(list)?.id
        return back?.takeIf { it != startId }
    }

    /** The camera after [currentId] (cyclic); the default if [currentId] is unknown; null if there is none. */
    fun next(currentId: String?, list: List<CameraInfo>): CameraInfo? {
        if (list.isEmpty()) return null
        val i = list.indexOfFirst { it.id == currentId }
        return if (i < 0) default(list) else list[(i + 1) % list.size]
    }

    /** A request ("next" or a camera id) -> the camera, null if unknown. */
    fun parseRequest(request: String?, currentId: String?, list: List<CameraInfo>): CameraInfo? {
        val r = request?.trim().orEmpty()
        if (r.isEmpty()) return null
        if (r.equals(NEXT, ignoreCase = true)) return next(currentId, list)
        return list.firstOrNull { it.id == r }
    }

    const val NEXT = "next"
}

/** Reads the device's cameras (Android). */
object CameraEnumeration {
    private const val TAG = "CameraEnumeration"

    /**
     * Camera2: every id of [CameraManager.getCameraIdList] that can deliver a normal picture
     * (BACKWARD_COMPATIBLE capability and SurfaceTexture output sizes; depth-only or other
     * special cameras are skipped). Physical cameras behind a logical multi-camera are NOT listed
     * separately (opening them needs a physical-stream setup our capturer does not do); a device
     * that exposes them as separate ids gets them here.
     */
    fun camera2(context: Context): List<CameraSpec> {
        val cm = context.applicationContext.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        val ids = try {
            cm.cameraIdList.toList()
        } catch (e: Exception) {
            Log.w(TAG, "camera list unavailable", e)
            return emptyList()
        }
        return ids.mapNotNull { id ->
            try {
                val c = cm.getCameraCharacteristics(id)
                val caps = c.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)
                if (caps != null && CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_BACKWARD_COMPATIBLE !in caps) return@mapNotNull null
                val sizes = c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)?.getOutputSizes(SurfaceTexture::class.java)
                if (sizes.isNullOrEmpty()) return@mapNotNull null
                val facing = when (c.get(CameraCharacteristics.LENS_FACING)) {
                    CameraCharacteristics.LENS_FACING_BACK -> CameraFacing.BACK
                    CameraCharacteristics.LENS_FACING_FRONT -> CameraFacing.FRONT
                    else -> CameraFacing.EXTERNAL
                }
                val physical = c.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)
                CameraSpec(
                    id = id,
                    facing = facing,
                    focalLengthMm = c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.firstOrNull(),
                    sensorWidthMm = physical?.width,
                    sensorHeightMm = physical?.height,
                    sensorOrientation = LandscapeRotation.normalize(c.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90),
                )
            } catch (e: Exception) {
                Log.w(TAG, "camera $id skipped", e)
                null
            }
        }
    }

    /** Camera1 devices (no Camera2 support): WebRTC's device names are the ids; no lens data, so never "wide". */
    fun camera1(): List<CameraSpec> = try {
        val e = Camera1Enumerator(true)
        e.deviceNames.map { name ->
            CameraSpec(
                id = name,
                facing = if (e.isFrontFacing(name)) CameraFacing.FRONT else if (e.isBackFacing(name)) CameraFacing.BACK else CameraFacing.EXTERNAL,
                sensorOrientation = LandscapeRotation.orientationFromCamera1Name(name) ?: if (e.isFrontFacing(name)) 270 else 90,
            )
        }
    } catch (e: Exception) {
        Log.w(TAG, "camera1 list unavailable", e)
        emptyList()
    }
}
