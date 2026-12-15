package de.mohrin.babyphone.rtc

import android.content.Context
import de.mohrin.babyphone.light.Brightness
import de.mohrin.babyphone.light.CameraTuning
import de.mohrin.babyphone.light.FpsRange
import de.mohrin.babyphone.light.LightCaps
import org.webrtc.CapturerObserver
import org.webrtc.JavaI420Buffer
import org.webrtc.SurfaceTextureHelper
import org.webrtc.VideoCapturer
import org.webrtc.VideoFrame
import org.webrtc.audio.JavaAudioDeviceModule
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import kotlin.math.PI
import kotlin.math.sin

/**
 * Test-only video source: a moving test pattern (debug builds, `--ez synthetic true`).
 *
 * Pattern: horizontal luma gradient scrolling to the right, a white square bouncing around,
 * and a row of 16 black/white blocks at the top that encode the frame counter in binary
 * (MSB left), so a receiver screenshot can prove frames are moving.
 *
 * Up marker: a black arrow on a white square in the middle points to where "up in the world"
 * would appear in a real back camera's buffer (sensor orientation 90) for the device's current
 * physical orientation ([upInBuffer], from the gravity sensor). If the baby unit chooses the
 * frame rotation correctly, the parent shows the arrow pointing UP in both landscapes. The
 * counter row stays at the top of the buffer, so it moves with the buffer (bottom = turned 180).
 *
 * Brightness (0.2.3): the source behaves like a tunable camera ([TunableCapturer], caps
 * [SYNTHETIC_CAPS]) so the brightness control can be tested end to end on emulators. The luma of
 * the picture (everything except the counter row) is multiplied by [SyntheticLight.factor]:
 * 2^EV, ×(normal min fps / low-light min fps) in low-light mode (a longer exposure), ×1.5 in
 * night mode - and by [darkRoom] (0.15 with the debug extra `darkRoom`, else 1). In low-light
 * mode the frames come at the range's minimum frame rate, as a real camera's would in the dark.
 *
 * Scenes (debug, motion alert tests; [SyntheticScene]): `normal` is the pattern above. `still`
 * is a static dim gradient only (no scrolling, no bouncing square, no up marker, no frame
 * counter, constant tint). `stillClock` adds a ticking clock (HH:MM:SS.D) in the top-left corner
 * of the picture as the parent displays it. `move` draws a bright square (luma 235, before the
 * brightness simulation) moving inside a normalized rect given in DISPLAY coordinates: the
 * capturer maps them through the frame rotation the baby unit currently sets ([displayRotation],
 * 0 or 180 for this landscape buffer). `flash` multiplies the final luma by 1.8, `freeze` stops
 * delivering frames (the tone keeps running).
 */
class SyntheticVideoCapturer(
    /** Clockwise degrees (0/90/180/270) of world-up in the buffer; see [LandscapeRotation.worldUpInBuffer]. */
    private val upInBuffer: () -> Int = { 0 },
    /** Scene brightness: 1 = the normal test pattern, < 1 = a dark room (debug extra `darkRoom`). */
    private val darkRoom: Double = 1.0,
    /** Debug (camera switch tests): a camera that never starts (reports onCapturerStarted(false)). */
    private val failStart: Boolean = false,
    /** Frame rotation the receiver applies (the baby unit's last choice; -1 unknown = 0), for scene coordinates. */
    private val displayRotation: () -> Int = { 0 },
) : VideoCapturer, TunableCapturer {
    override val lightCaps: LightCaps = SYNTHETIC_CAPS
    @Volatile private var tuning: CameraTuning = Brightness.tuning(0, SYNTHETIC_CAPS)
    @Volatile override var appliedTuning: CameraTuning? = null
        private set
    /** Mean luma (0..255) of the last frame's picture area (stats `synthLuma`), -1 none yet. */
    @Volatile var lastLuma: Int = -1
        private set
    private var lastDeliveredNs = 0L
    private var lutFactor = Double.NaN
    private var lut = IntArray(256) { it }

    override fun applyTuning(tuning: CameraTuning) {
        this.tuning = tuning
        if (timer != null) appliedTuning = tuning
    }
    private var observer: CapturerObserver? = null
    private var timer: ScheduledExecutorService? = null
    @Volatile private var width = 640
    @Volatile private var height = 480
    private var frameNo = 0L

    override fun initialize(helper: SurfaceTextureHelper?, context: Context?, observer: CapturerObserver) {
        this.observer = observer
    }

    @Synchronized
    override fun startCapture(width: Int, height: Int, fps: Int) {
        if (timer != null) return
        if (failStart) {
            observer?.onCapturerStarted(false)
            return
        }
        this.width = width and 1.inv()
        this.height = height and 1.inv()
        val t = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "synthetic-video") }
        timer = t
        appliedTuning = tuning
        lastDeliveredNs = 0L
        observer?.onCapturerStarted(true)
        val period = 1_000_000L / fps.coerceIn(1, 60)
        t.scheduleWithFixedDelay({ produceFrame() }, 0, period, TimeUnit.MICROSECONDS)
    }

    @Synchronized
    override fun stopCapture() {
        val t = timer ?: return
        timer = null
        appliedTuning = null
        t.shutdownNow()
        t.awaitTermination(2, TimeUnit.SECONDS)
        observer?.onCapturerStopped()
    }

    override fun changeCaptureFormat(width: Int, height: Int, fps: Int) {
        stopCapture()
        startCapture(width, height, fps)
    }

    override fun dispose() {
        stopCapture()
        observer = null
    }

    override fun isScreencast(): Boolean = false

    private fun produceFrame() {
        val obs = observer ?: return
        val scene = SyntheticScene.snapshot()
        // Debug `freeze`: no frames at all (the video track stays, the tone continues).
        if (scene.frozen) return
        val t = tuning
        // Low-light: a real camera in the dark delivers only the range's minimum frame rate.
        val fps = SyntheticLight.deliveredFps(t)
        val nowNs = System.nanoTime()
        if (lastDeliveredNs != 0L && nowNs - lastDeliveredNs < 1_000_000_000L / fps - 20_000_000L) return
        lastDeliveredNs = nowNs
        val w = width
        val h = height
        val buffer = JavaI420Buffer.allocate(w, h)
        val n = frameNo++
        drawFrame(buffer, w, h, n, scene)
        // WebRTC's clock is CLOCK_MONOTONIC, which is what System.nanoTime() uses on Android.
        val frame = VideoFrame(buffer, 0, System.nanoTime())
        obs.onFrameCaptured(frame)
        frame.release()
    }

    private fun drawFrame(b: JavaI420Buffer, w: Int, h: Int, n: Long, scene: SyntheticScene.Snapshot) {
        val y = b.dataY
        val sy = b.strideY
        val normal = scene.mode == SyntheticScene.Mode.NORMAL
        val row = ByteArray(w)
        if (normal) {
            val shift = (n * 4).toInt()
            for (x in 0 until w) row[x] = (((x + shift) * 255 / w) % 256).toByte()
        } else {
            // Still: a static dim gradient (30..110), so a bright moving square stands out everywhere.
            for (x in 0 until w) row[x] = (30 + x * 80 / w).toByte()
        }
        for (r in 0 until h) {
            y.position(r * sy)
            y.put(row, 0, w)
        }
        if (normal) {
            // Bouncing square.
            val size = h / 6
            val px = bounce(n * 7, w - size)
            val py = bounce(n * 5, h - size)
            for (r in py until py + size) for (c in px until px + size) y.put(r * sy + c, 235.toByte())
            drawUpArrow(y, sy, w, h, upInBuffer())
        }
        val map = if (scene.move != null || scene.mode == SyntheticScene.Mode.STILL_CLOCK) {
            DisplayMap(w, h, displayRotation().coerceAtLeast(0))
        } else null
        scene.move?.let { rect ->
            val m = map!!
            val (left, top, side) = SyntheticScene.moveSquare(rect, scene.moveT, m.dw, m.dh).let { Triple(it[0], it[1], it[2]) }
            fillDisplayRect(y, sy, m, left, top, side, side, 235)
        }
        applyBrightness(y, sy, w, h)
        if (normal) {
            // Frame counter: 16 blocks (after the brightness, so it stays readable).
            val block = w / 16
            val bh = h / 16
            for (bit in 0 until 16) {
                val on = (n shr (15 - bit)) and 1L == 1L
                val v = (if (on) 235 else 16).toByte()
                for (r in 0 until bh) for (c in bit * block until (bit + 1) * block) y.put(r * sy + c, v)
            }
        }
        if (scene.mode == SyntheticScene.Mode.STILL_CLOCK) drawClock(y, sy, map!!)
        if (scene.flashing) multiplyLuma(y, sy, w, h, SyntheticScene.FLASH_GAIN)
        // Chroma: slowly rotating tint (constant in the still scenes).
        val tintN = if (normal) n else 0L
        val u = (128 + 60 * sin(tintN / 30.0)).toInt().toByte()
        val v = (128 + 60 * sin(tintN / 30.0 + PI / 2)).toInt().toByte()
        fillPlane(b.dataU, b.strideU, (w + 1) / 2, (h + 1) / 2, u)
        fillPlane(b.dataV, b.strideV, (w + 1) / 2, (h + 1) / 2, v)
        y.position(0)
    }

    /** Simulated exposure: luma × [SyntheticLight.factor] (clamped to 255), and the mean luma for the stats. */
    private fun applyBrightness(y: ByteBuffer, sy: Int, w: Int, h: Int) {
        val f = SyntheticLight.factor(tuning) * darkRoom
        if (f != lutFactor) {
            lutFactor = f
            lut = IntArray(256) { (it * f).toInt().coerceIn(0, 255) }
        }
        val l = lut
        val identity = f == 1.0
        val row = ByteArray(w)
        var sum = 0L
        var n = 0
        for (r in 0 until h) {
            y.position(r * sy)
            y.get(row, 0, w)
            if (!identity) for (c in 0 until w) row[c] = l[row[c].toInt() and 0xff].toByte()
            if (r % 8 == 0) for (c in 0 until w step 8) {
                sum += row[c].toInt() and 0xff
                n++
            }
            if (!identity) {
                y.position(r * sy)
                y.put(row, 0, w)
            }
        }
        y.position(0)
        lastLuma = if (n > 0) (sum / n).toInt() else -1
    }

    /** Black arrow on a white square in the centre, tip towards [dirDeg] (clockwise from buffer-up). */
    private fun drawUpArrow(y: ByteBuffer, sy: Int, w: Int, h: Int, dirDeg: Int) {
        val half = h / 5
        val cx = w / 2
        val cy = h / 2
        val (tx, ty) = when (Math.floorMod(dirDeg, 360)) {
            90 -> 1 to 0
            180 -> 0 to 1
            270 -> -1 to 0
            else -> 0 to -1
        }
        val box = half + 8
        for (dy in -box..box) {
            val r = cy + dy
            if (r < 0 || r >= h) continue
            for (dx in -box..box) {
                val c = cx + dx
                if (c < 0 || c >= w) continue
                val along = dx * tx + dy * ty
                val across = kotlin.math.abs(dx * ty - dy * tx)
                val head = along in 0..half && across <= half - along
                val stem = along in -half..0 && across <= half / 4
                y.put(r * sy + c, (if (head || stem) 16 else 235).toByte())
            }
        }
    }

    /** Fills a rect given in display pixels (clipped) with luma [value]. */
    private fun fillDisplayRect(y: ByteBuffer, sy: Int, m: DisplayMap, left: Int, top: Int, rw: Int, rh: Int, value: Int) {
        val b = value.toByte()
        for (dy in top until top + rh) for (dx in left until left + rw) {
            val i = m.index(dx, dy, sy)
            if (i >= 0) y.put(i, b)
        }
    }

    /**
     * Ticking clock `HH:MM:SS.D` (local time) on a black box in the display's top-left corner,
     * readable as the parent displays it. Box: x 0..~0.38, y 0..~0.09 of the display at 640x480.
     */
    private fun drawClock(y: ByteBuffer, sy: Int, m: DisplayMap) {
        val now = java.time.LocalTime.now()
        val text = String.format(java.util.Locale.ROOT, "%02d:%02d:%02d.%d", now.hour, now.minute, now.second, now.nano / 100_000_000)
        val scale = (minOf(m.dw, m.dh) / 96).coerceAtLeast(1)
        val pad = 2 * scale
        val boxW = pad * 2 + text.length * 4 * scale - scale
        val boxH = pad * 2 + 5 * scale
        fillDisplayRect(y, sy, m, 0, 0, boxW, boxH, 16)
        var x0 = pad
        for (ch in text) {
            val glyph = CLOCK_FONT[ch]
            if (glyph != null) for (gr in 0 until 5) for (gc in 0 until 3) {
                if (glyph[gr * 3 + gc] == '#') fillDisplayRect(y, sy, m, x0 + gc * scale, pad + gr * scale, scale, scale, 235)
            }
            x0 += 4 * scale
        }
    }

    /** Debug `flash`: every luma value × [gain] (clamped), a global light jump. */
    private fun multiplyLuma(y: ByteBuffer, sy: Int, w: Int, h: Int, gain: Double) {
        val lut = ByteArray(256) { (it * gain).toInt().coerceIn(0, 255).toByte() }
        val row = ByteArray(w)
        for (r in 0 until h) {
            y.position(r * sy)
            y.get(row, 0, w)
            for (c in 0 until w) row[c] = lut[row[c].toInt() and 0xff]
            y.position(r * sy)
            y.put(row, 0, w)
        }
        y.position(0)
    }

    private fun fillPlane(p: ByteBuffer, stride: Int, w: Int, h: Int, value: Byte) {
        val row = ByteArray(w) { value }
        for (r in 0 until h) {
            p.position(r * stride)
            p.put(row, 0, w)
        }
        p.position(0)
    }

    private fun bounce(t: Long, range: Int): Int {
        if (range <= 0) return 0
        val period = range * 2L
        val m = (t % period).toInt()
        return if (m < range) m else (period - m).toInt()
    }
}

/** 3x5 pixel font of the [SyntheticScene] clock ('#' = on, row by row). */
private val CLOCK_FONT: Map<Char, String> = mapOf(
    '0' to "####.##.##.####", '1' to ".#.##..#..#.###", '2' to "###..#####..###",
    '3' to "###..####..####", '4' to "#.##.####..#..#", '5' to "####..###..####",
    '6' to "####..####.####", '7' to "###..#..#..#..#", '8' to "####.#####.####",
    '9' to "####.####..####", ':' to "....#.....#....", '.' to "............#..",
)

/** Capabilities of the synthetic "camera": like a typical phone (±2 EV in 1/3 steps, night scene). */
val SYNTHETIC_CAPS = LightCaps(
    compMin = -6,
    compMax = 6,
    compStepEv = 1.0 / 3.0,
    fpsRanges = listOf(FpsRange(15, 15), FpsRange(24, 24), FpsRange(7, 30), FpsRange(5, 30), FpsRange(3, 30), FpsRange(30, 30)),
    nightScene = true,
)

/** How the synthetic source simulates the camera settings (pure). */
object SyntheticLight {
    /** Luma multiplier for [t]: 2^EV, longer exposure in low-light mode, ×1.5 in night mode. */
    fun factor(t: CameraTuning): Double {
        var f = Math.pow(2.0, t.ev)
        val min = t.fps?.min ?: Brightness.NORMAL_FPS
        if (t.lowLight && min in 1 until Brightness.NORMAL_FPS) f *= Brightness.NORMAL_FPS.toDouble() / min
        if (t.night) f *= 1.5
        return f
    }

    /** Frames per second the synthetic source delivers with [t] (a dark scene: the minimum in low-light mode). */
    fun deliveredFps(t: CameraTuning): Int {
        val min = t.fps?.min ?: Brightness.NORMAL_FPS
        return if (t.lowLight && min in 1 until Brightness.NORMAL_FPS) min else Brightness.NORMAL_FPS
    }
}

/**
 * Test-only audio source: replaces the microphone with a 440 Hz sine tone.
 *
 * Used together with `JavaAudioDeviceModule.setAudioRecordEnabled(false)`: the WebRTC record
 * thread then never opens an AudioRecord and calls this callback with a zeroed 10 ms buffer in
 * a tight loop. We fill the buffer with the tone and sleep so that buffers are produced in
 * real time (the callback is the pacing clock). The emulator microphone is therefore not needed.
 */
class SyntheticToneSource(
    private val frequencyHz: Double = 440.0,
    private val amplitude: Double = 0.3,
) : JavaAudioDeviceModule.AudioBufferCallback {
    private var phase = 0.0
    private var nextDeadlineNs = 0L

    override fun onBuffer(
        buffer: ByteBuffer,
        audioFormat: Int,
        channelCount: Int,
        sampleRate: Int,
        bytesRead: Int,
        captureTimeNs: Long,
    ): Long {
        // 16-bit PCM is the WebRTC default (ENCODING_PCM_16BIT); other formats are left silent.
        val bytesPerFrame = 2 * channelCount.coerceAtLeast(1)
        // Without an AudioRecord, WebRtcAudioRecord (webrtc-sdk 150.x) passes bytesRead = 0 and
        // afterwards hands the WHOLE buffer (capacity) to native code. Use the capacity then;
        // otherwise we would write nothing (silence) and never sleep (busy loop, ~7x real time).
        val bytes = if (bytesRead > 0) bytesRead else buffer.capacity()
        val frames = bytes / bytesPerFrame
        val bb = buffer.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        bb.position(0)
        val step = 2 * PI * frequencyHz / sampleRate.coerceAtLeast(8000)
        for (i in 0 until frames) {
            val s = (sin(phase) * amplitude * Short.MAX_VALUE).toInt().toShort()
            for (ch in 0 until channelCount.coerceAtLeast(1)) bb.putShort(s)
            phase += step
            if (phase > 2 * PI) phase -= 2 * PI
        }
        // Real-time pacing.
        val bufferNs = frames * 1_000_000_000L / sampleRate.coerceAtLeast(8000)
        val now = System.nanoTime()
        if (nextDeadlineNs == 0L || now - nextDeadlineNs > 200_000_000L) nextDeadlineNs = now
        nextDeadlineNs += bufferNs
        val sleepNs = nextDeadlineNs - System.nanoTime()
        if (sleepNs > 0) {
            try {
                Thread.sleep(sleepNs / 1_000_000L, (sleepNs % 1_000_000L).toInt())
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }
        return if (captureTimeNs != 0L) captureTimeNs else System.nanoTime()
    }
}
