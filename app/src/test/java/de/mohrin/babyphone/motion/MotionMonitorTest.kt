package de.mohrin.babyphone.motion

import de.mohrin.babyphone.motion.MotionFrameResult.Kind
import de.mohrin.babyphone.motion.MotionPauseReason.AUDIO_ONLY
import de.mohrin.babyphone.motion.MotionPauseReason.BACKGROUND
import de.mohrin.babyphone.motion.MotionPauseReason.NOT_CONNECTED
import de.mohrin.babyphone.motion.MotionPauseReason.NO_PICTURE
import de.mohrin.babyphone.parent.ParentState
import de.mohrin.babyphone.protocol.BabyCameras
import de.mohrin.babyphone.protocol.BabyStatus
import de.mohrin.babyphone.protocol.CameraLight
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.util.Collections
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.abs

class MotionMonitorTest {
    private val base = Scene.background()
    private val rng = TestRandom(9)
    private var now = 100_000L
    private val wall = 1_700_000_000_000L
    private val changes = ArrayList<MotionChange>()
    private var last = MotionStatus()

    private fun makeMonitor(
        area: MotionArea = MotionArea(0.25, 0.25, 0.5, 0.5),
        sensitivity: MotionSensitivity = MotionSensitivity.MEDIUM,
    ): MotionMonitor {
        val m = MotionMonitor(clock = { now }, wallClock = { wall + now })
        m.onChange = { s, c ->
            changes.add(c)
            last = s
        }
        m.tick(context = MotionContext())
        m.configure(true, sensitivity, area)
        return m
    }

    /** One frame (raw 80x60 picture), 200 ms later the next. */
    private fun frame(m: MotionMonitor, obj: Pair<Int, Int>? = null, rotation: Int = 0, raw: LumaImage = base): MotionFrameResult? {
        val r = m.submit(Scene.frame(raw, rng, 2.0, obj), rotation, now)
        now += 200
        return r
    }

    private fun settle(m: MotionMonitor, rotation: Int = 0, raw: LumaImage = base) {
        repeat(40) { if (frame(m, rotation = rotation, raw = raw)?.kind == Kind.QUIET) return }
        fail("monitor did not settle")
    }

    /** Motion for [ms]: an object moving back and forth inside the area. */
    private fun move(m: MotionMonitor, ms: Long, area: Triple<Int, Int, Int> = Triple(22, 18, 30)) {
        val end = now + ms
        var i = 0
        while (now < end) {
            val x = area.first + abs((i * 3) % (2 * area.third) - area.third)
            frame(m, x to area.second)
            i++
        }
    }

    private fun still(m: MotionMonitor, ms: Long) {
        val end = now + ms
        while (now < end) frame(m)
    }

    private val detected get() = changes.filterIsInstance<MotionChange.Detected>()
    private val repeats get() = changes.filterIsInstance<MotionChange.Repeated>().map { it.event }
    private val ended get() = changes.filterIsInstance<MotionChange.Ended>().map { it.event }
    private val pausedNotices get() = changes.filterIsInstance<MotionChange.PausedTooLong>().map { it.reason }

    /**
     * The encoder stepping its resolution (480x360 -> 320x240, bandwidth adaptation) changes
     * every edge of a still picture although the grid stays 80x60: that must not alert. The
     * background restarts instead.
     */
    @Test
    fun decodedSizeStepRestartsTheBackground() {
        val m = makeMonitor(MotionArea.WHOLE)
        fun sized(w: Int, h: Int, img: LumaImage): MotionFrameResult? {
            val r = m.submit(Scene.frame(img, rng, 2.0), 0, now, w, h)
            now += 200
            return r
        }
        for (i in 0 until 40) if (sized(480, 360, base)?.kind == Kind.QUIET) break
        assertEquals(MotionPhase.Active, m.currentStatus.phase)
        // The softer picture after the step, as a block of changed cells (well above 48).
        val soft = base.copy()
        for (y in 20 until 32) for (x in 20 until 32) soft.pixels[y * soft.width + x] += 60f
        changes.clear()
        assertEquals(Kind.GRACE, sized(320, 240, soft)?.kind)
        assertEquals(MotionPhase.Grace, m.currentStatus.phase)
        for (i in 0 until 40) if (sized(320, 240, soft)?.kind == Kind.QUIET) break
        assertEquals(MotionPhase.Active, m.currentStatus.phase)
        assertTrue("resolution step alerted", detected.isEmpty())
        // The same change without a size step is motion (control).
        assertEquals(true, sized(320, 240, base)?.isMotionFrame)
        assertEquals(Kind.TRIGGERED, sized(320, 240, base)?.kind)
        // Unknown size (0) never restarts.
        assertEquals(Kind.TRIGGERED, m.submit(base, 0, now)?.kind)
    }

    @Test
    fun disabledMonitorIgnoresFrames() {
        val m = MotionMonitor(clock = { now })
        assertFalse(m.wantsFrames)
        assertNull(m.submit(base, 0, now))
        assertEquals(MotionPhase.Off, m.currentStatus.phase)
        assertEquals(-1L, m.currentStatus.lastAnalysedMs)
    }

    @Test
    fun phasesGraceThenActive() {
        val m = makeMonitor()
        assertEquals(MotionPhase.Grace, last.phase)
        assertTrue(MotionChange.Settings in changes)
        settle(m)
        assertEquals(MotionPhase.Active, m.currentStatus.phase)
        assertEquals(MotionPhase.Active, last.phase)
        assertFalse(m.currentStatus.moving)
    }

    @Test
    fun motionOpensAnEventWithChime() {
        val m = makeMonitor()
        settle(m)
        changes.clear()
        move(m, 1_000)
        assertEquals(1, detected.size)
        assertTrue(detected.first().chime)
        val s = m.currentStatus
        assertTrue(s.moving)
        assertEquals(1, s.events.size)
        val e = s.lastEvent!!
        assertEquals(1, e.id)
        assertEquals(wall + e.startMono, e.startWall)
        assertTrue(e.isOpen)
        assertTrue(e.cells >= e.neededCells)
        assertTrue(MotionChange.Moving in changes)
        // "moving" holds 2 s, the event ends 5 s after the last motion frame.
        val lastMotion = e.lastMotionMono
        m.tick(lastMotion + 1_900, MotionContext())
        assertTrue(m.currentStatus.moving)
        m.tick(lastMotion + 2_000, MotionContext())
        assertFalse(m.currentStatus.moving)
        assertTrue(m.currentStatus.lastEvent!!.isOpen)
        now = lastMotion + 2_200
        still(m, 3_000)
        assertEquals(1, ended.size)
        assertEquals(lastMotion + 5_000, ended.first().endMono)
        assertFalse(m.currentStatus.lastEvent!!.isOpen)
    }

    @Test
    fun cooldownTwoEventsOneChime() {
        val m = makeMonitor()
        settle(m)
        changes.clear()
        move(m, 1_000)
        still(m, 9_000)
        move(m, 1_000)
        assertEquals(listOf(true, false), detected.map { it.chime })
        assertEquals(listOf(2, 1), m.currentStatus.events.map { it.id })
        assertEquals(listOf(false, true), m.currentStatus.events.map { it.chimed })
        // After the cooldown a new event chimes again.
        still(m, 25_000)
        move(m, 1_000)
        assertEquals(listOf(true, false, true), detected.map { it.chime })
    }

    @Test
    fun continuousMotionRemindsAfterCooldownInOneEvent() {
        val m = makeMonitor()
        settle(m)
        changes.clear()
        move(m, 25_000)
        assertEquals(1, detected.size)
        assertEquals(1, repeats.size)
        val start = detected[0].event.startMono
        val reminder = repeats[0]
        assertEquals(detected[0].event.id, reminder.id)
        assertTrue(reminder.lastMotionMono - start >= MotionConfig.COOLDOWN_MS)
        assertTrue(reminder.lastMotionMono - start < MotionConfig.COOLDOWN_MS + 1_000)
        assertEquals(1, m.currentStatus.events.size)
        assertEquals(1, m.currentStatus.lastEvent?.repeats)
        assertTrue(m.currentStatus.lastEvent!!.isOpen)
    }

    @Test
    fun motionOutsideAreaIsQuiet() {
        val m = makeMonitor(MotionArea(0.0, 0.0, 0.5, 1.0))
        settle(m)
        changes.clear()
        move(m, 4_000, Triple(50, 20, 20))
        assertEquals(0, detected.size)
        assertEquals(0, m.currentStatus.events.size)
    }

    @Test
    fun eventListIsBoundedAndClearable() {
        val m = makeMonitor()
        settle(m)
        repeat(MotionConfig.MAX_EVENTS + 3) {
            move(m, 600)
            still(m, 6_000)
        }
        val s = m.currentStatus
        assertEquals(MotionConfig.MAX_EVENTS, s.events.size)
        assertEquals(MotionConfig.MAX_EVENTS + 3, s.events.first().id)
        changes.clear()
        m.clearEvents()
        assertEquals(0, m.currentStatus.events.size)
        assertNull(m.currentStatus.lastEvent)
        assertTrue(MotionChange.Cleared in changes)
        move(m, 600)
        assertEquals(MotionConfig.MAX_EVENTS + 4, m.currentStatus.lastEvent?.id)
        // After clearEvents the cooldown restarts: the next event chimes.
        assertTrue(detected.last().chime)
    }

    @Test
    fun pauseWithoutFramesAndResume() {
        val m = makeMonitor()
        settle(m)
        val lastFrame = m.currentStatus.lastAnalysedMs
        m.tick(lastFrame + 3_000, MotionContext())
        assertEquals(MotionPhase.Active, m.currentStatus.phase)
        changes.clear()
        m.tick(lastFrame + 3_001, MotionContext())
        assertEquals(MotionPhase.Paused(NO_PICTURE), m.currentStatus.phase)
        assertTrue(MotionChange.Phase in changes)
        m.tick(lastFrame + 13_001, MotionContext())
        assertEquals(10_000L, m.currentStatus.pausedForMs)
        // Frames again: grace (gap > 3 s), then active.
        now = lastFrame + 14_000
        assertEquals(Kind.GRACE, frame(m)?.kind)
        assertEquals(MotionPhase.Grace, m.currentStatus.phase)
        assertEquals(0L, m.currentStatus.pausedForMs)
        settle(m)
        assertEquals(MotionPhase.Active, m.currentStatus.phase)
    }

    @Test
    fun pauseReasons() {
        val m = makeMonitor()
        settle(m)
        val t0 = m.currentStatus.lastAnalysedMs
        m.tick(t0 + 4_000, MotionContext(foreground = false))
        assertEquals(MotionPhase.Paused(BACKGROUND), m.currentStatus.phase)
        m.tick(t0 + 4_100, MotionContext(connected = false, foreground = false))
        assertEquals(MotionPhase.Paused(NOT_CONNECTED), m.currentStatus.phase)
        m.tick(t0 + 4_200, MotionContext(audioOnly = true))
        assertEquals(MotionPhase.Paused(AUDIO_ONLY), m.currentStatus.phase)
        // Audio only wins even while frames are fresh.
        now = t0 + 5_000
        frame(m)
        m.tick(now, MotionContext(audioOnly = true))
        assertEquals(MotionPhase.Paused(AUDIO_ONLY), m.currentStatus.phase)
        // Not connected right after enabling: paused at once, no 3 s wait.
        val m2 = MotionMonitor(clock = { now })
        m2.tick(context = MotionContext(connected = false))
        m2.configure(true, MotionSensitivity.MEDIUM, MotionArea.WHOLE)
        assertEquals(MotionPhase.Paused(NOT_CONNECTED), m2.currentStatus.phase)
        // Connected but no picture yet: grace, paused after 3 s.
        val m3 = MotionMonitor(clock = { now })
        m3.configure(true, MotionSensitivity.MEDIUM, MotionArea.WHOLE)
        assertEquals(MotionPhase.Grace, m3.currentStatus.phase)
        m3.tick(now + 3_001, MotionContext())
        assertEquals(MotionPhase.Paused(NO_PICTURE), m3.currentStatus.phase)
    }

    /**
     * An unwanted pause (no picture, background, not connected) longer than 60 s gives exactly
     * one notice per episode; the episode survives reason changes but not a watching phase.
     */
    @Test
    fun unwantedPauseNoticeOncePerEpisode() {
        val m = makeMonitor()
        settle(m)
        val t0 = m.currentStatus.lastAnalysedMs
        changes.clear()
        // Paused (noPicture) from t0 + 3_001.
        var t = t0 + 3_001
        m.tick(t, MotionContext())
        assertEquals(MotionPhase.Paused(NO_PICTURE), m.currentStatus.phase)
        val start = t
        // A video restart (new media session) mid-pause shows grace for up to 3 s without
        // frames: the episode goes on.
        m.tick(start + 20_000, MotionContext(mediaSession = 1))
        assertEquals(MotionPhase.Grace, m.currentStatus.phase)
        m.tick(start + 23_001, MotionContext(mediaSession = 1))
        assertEquals(MotionPhase.Paused(NO_PICTURE), m.currentStatus.phase)
        t = start + 23_001
        while (t < start + MotionConfig.PAUSED_NOTICE_MS) {
            t += 1_000
            m.tick(minOf(t, start + MotionConfig.PAUSED_NOTICE_MS), MotionContext(mediaSession = 1))
        }
        assertEquals("notice at exactly 60 s", emptyList<MotionPauseReason>(), pausedNotices)
        // Reason changes within the episode do not restart it.
        m.tick(start + MotionConfig.PAUSED_NOTICE_MS + 1, MotionContext(foreground = false, mediaSession = 1))
        assertEquals(MotionPhase.Paused(BACKGROUND), m.currentStatus.phase)
        assertEquals(listOf(BACKGROUND), pausedNotices)
        for (s in 1..120) {
            m.tick(start + MotionConfig.PAUSED_NOTICE_MS + s * 1_000L, MotionContext(connected = false, mediaSession = 1))
        }
        assertEquals("more than one notice in one episode", listOf(BACKGROUND), pausedNotices)
        // Frames again: the episode ends; a new pause needs another full minute.
        now = start + 200_000
        m.tick(now, MotionContext())
        settle(m)
        assertEquals(MotionPhase.Active, m.currentStatus.phase)
        val t1 = m.currentStatus.lastAnalysedMs
        m.tick(t1 + 3_001, MotionContext())
        m.tick(t1 + 3_001 + 30_000, MotionContext())
        assertEquals(MotionPhase.Paused(NO_PICTURE), m.currentStatus.phase)
        assertEquals(1, pausedNotices.size)
        m.tick(t1 + 3_001 + 60_001, MotionContext())
        assertEquals(listOf(BACKGROUND, NO_PICTURE), pausedNotices)
    }

    /** "Picture switched off" is the parent's choice: never a notice, and it ends an episode. */
    @Test
    fun audioOnlyPauseGivesNoNotice() {
        val m = makeMonitor()
        settle(m)
        val t0 = m.currentStatus.lastAnalysedMs
        changes.clear()
        m.tick(t0 + 1_000, MotionContext(audioOnly = true))
        assertEquals(MotionPhase.Paused(AUDIO_ONLY), m.currentStatus.phase)
        for (s in 1..300) m.tick(t0 + 1_000 + s * 1_000L, MotionContext(audioOnly = true))
        assertEquals(emptyList<MotionPauseReason>(), pausedNotices)
        // Unwanted pause for 50 s, then audio only for a moment, then 50 s more: no notice
        // (two episodes of 50 s each).
        var t = t0 + 400_000
        m.tick(t, MotionContext(connected = false))
        assertEquals(MotionPhase.Paused(NOT_CONNECTED), m.currentStatus.phase)
        t += 50_000
        m.tick(t, MotionContext(connected = false))
        m.tick(t + 1, MotionContext(connected = false, audioOnly = true))
        t += 1_000
        m.tick(t, MotionContext(connected = false))
        t += 50_000
        m.tick(t, MotionContext(connected = false))
        assertEquals(emptyList<MotionPauseReason>(), pausedNotices)
        t += 10_001
        m.tick(t, MotionContext(connected = false))
        assertEquals(listOf(NOT_CONNECTED), pausedNotices)
        // Switched off: no notice, and switching on again starts from zero.
        m.configure(false, MotionSensitivity.MEDIUM, MotionArea.WHOLE)
        now = t + 1_000
        m.tick(now, MotionContext(connected = false))
        m.tick(now + 120_000, MotionContext(connected = false))
        assertEquals(1, pausedNotices.size)
    }

    @Test
    fun pauseEndsTheOpenEvent() {
        val m = makeMonitor()
        settle(m)
        changes.clear()
        move(m, 1_000)
        assertTrue(m.currentStatus.lastEvent!!.isOpen)
        m.tick(now + 3_500, MotionContext())
        assertEquals(MotionPhase.Paused(NO_PICTURE), m.currentStatus.phase)
        assertFalse(m.currentStatus.moving)
        assertEquals(1, ended.size)
    }

    @Test
    fun backgroundPausedTimeIsAccumulated() {
        val m = makeMonitor()
        settle(m)
        val t0 = m.currentStatus.lastAnalysedMs
        val bg = MotionContext(foreground = false)
        m.tick(t0 + 1_000, bg)
        m.tick(t0 + 4_000, bg) // paused(background) from here
        for (s in 1..10) m.tick(t0 + 4_000 + s * 1_000L, bg)
        // Back in the foreground, still no picture.
        m.tick(t0 + 15_000, MotionContext())
        assertEquals(11_000L, m.takeBackgroundPausedMs())
        assertEquals(0L, m.takeBackgroundPausedMs())
        // Paused in the foreground does not count.
        m.tick(t0 + 25_000, MotionContext())
        assertEquals(0L, m.currentStatus.backgroundPausedMs)
    }

    @Test
    fun framesInTheBackgroundKeepItActive() {
        val m = makeMonitor()
        settle(m)
        m.tick(now, MotionContext(foreground = false))
        still(m, 5_000)
        m.tick(now, MotionContext(foreground = false))
        assertEquals(MotionPhase.Active, m.currentStatus.phase)
        changes.clear()
        move(m, 1_000)
        assertEquals(1, detected.size)
    }

    @Test
    fun contextChangesRestartGrace() {
        val toTry = listOf(
            MotionContext(brightness = 3) to MotionResetReason.BRIGHTNESS,
            MotionContext(cameraSwitching = true) to MotionResetReason.CAMERA_SWITCH,
            MotionContext(lightLevel = 2) to MotionResetReason.LIGHT,
            MotionContext(lowLight = true) to MotionResetReason.LIGHT,
            MotionContext(night = true) to MotionResetReason.LIGHT,
            MotionContext(mediaSession = 1) to MotionResetReason.SESSION,
            MotionContext(connected = false) to MotionResetReason.SESSION,
            MotionContext(audioOnly = true) to MotionResetReason.OTHER,
        )
        for ((ctx, reason) in toTry) {
            assertEquals(reason, MotionMonitor.resetReason(MotionContext(), ctx))
            if (!ctx.connected || ctx.audioOnly) continue // those pause instead (tested above)
            val m = makeMonitor()
            settle(m)
            m.tick(now, ctx)
            assertEquals("$reason", MotionPhase.Grace, m.currentStatus.phase)
            // Motion during that grace is ignored.
            changes.clear()
            move(m, 2_000)
            assertEquals("$reason", 0, detected.size)
            settle(m)
            assertEquals(MotionPhase.Active, m.currentStatus.phase)
        }
        // Foreground alone does not restart anything.
        assertNull(MotionMonitor.resetReason(MotionContext(), MotionContext(foreground = false)))
    }

    @Test
    fun settingsChangesRestartGraceAndDisableEndsEvent() {
        val m = makeMonitor()
        settle(m)
        m.configure(true, MotionSensitivity.HIGH, MotionArea(0.25, 0.25, 0.5, 0.5))
        assertEquals(MotionPhase.Grace, m.currentStatus.phase)
        settle(m)
        m.configure(true, MotionSensitivity.HIGH, MotionArea(0.0, 0.0, 0.5, 0.5))
        assertEquals(MotionPhase.Grace, m.currentStatus.phase)
        assertEquals(MotionArea(0.0, 0.0, 0.5, 0.5), m.currentStatus.area)
        settle(m)
        // Same settings: nothing happens.
        changes.clear()
        m.configure(true, MotionSensitivity.HIGH, MotionArea(0.0, 0.0, 0.5, 0.5))
        assertEquals(emptyList<MotionChange>(), changes)
        assertEquals(MotionPhase.Active, m.currentStatus.phase)
        move(m, 1_000, Triple(5, 5, 20))
        assertTrue(m.currentStatus.moving)
        changes.clear()
        m.configure(false, MotionSensitivity.HIGH, MotionArea(0.0, 0.0, 0.5, 0.5))
        assertEquals(MotionPhase.Off, m.currentStatus.phase)
        assertFalse(m.currentStatus.moving)
        assertEquals(1, ended.size)
        assertFalse(m.wantsFrames)
        assertNull(frame(m))
    }

    @Test
    fun rotationMapsTheAreaUpright() {
        // Raw landscape frames turned 90 degrees clockwise: the upright top-left comes from
        // the raw bottom-left; area = upright top-left quarter.
        val area = MotionArea(0.0, 0.0, 0.5, 0.5)
        for ((rotation, inside, outside) in listOf(Triple(90, 4 to 44, 4 to 4), Triple(270, 66 to 4, 66 to 44))) {
            val m = makeMonitor(area)
            settle(m, rotation)
            changes.clear()
            for (i in 0 until 6) frame(m, outside.first + i to outside.second, rotation)
            assertEquals("rotation $rotation outside", 0, detected.size)
            for (i in 0 until 6) frame(m, inside.first + i to inside.second, rotation)
            assertEquals("rotation $rotation inside", 1, detected.size)
        }
    }

    @Test
    fun globalChangeIsReportedAtMostEveryFiveSeconds() {
        val m = makeMonitor()
        settle(m)
        changes.clear()
        for (i in 0 until 8) {
            m.submit(Scene.frame(base, rng, 2.0, offset = if (i % 2 == 0) 50f else 0f), 0, now)
            now += 1_200 // past the 1 s global grace each time
        }
        assertEquals(2, changes.count { it == MotionChange.GlobalChange }) // at 0 s and at 6 s
        assertEquals(0, detected.size)
    }

    @Test
    fun callbackExecutorDeliversAsyncInOrder() {
        val ex = Executors.newSingleThreadExecutor()
        try {
            val m = MotionMonitor(clock = { 0L }, callbackExecutor = ex)
            val got = Collections.synchronizedList(ArrayList<MotionChange>())
            val threads = Collections.synchronizedSet(HashSet<Thread>())
            m.onChange = { _, c ->
                got.add(c)
                threads.add(Thread.currentThread())
            }
            m.configure(true, MotionSensitivity.LOW, MotionArea.WHOLE)
            ex.submit {}.get(5, TimeUnit.SECONDS)
            assertEquals(listOf(MotionChange.Settings, MotionChange.Phase), got.toList())
            assertFalse(Thread.currentThread() in threads)
        } finally {
            ex.shutdownNow()
        }
    }

    @Test
    fun captureCopyIsSubmittedWithItsRotationAndSize() {
        val m = makeMonitor()
        val bytes = ByteArray(160 * 120) { 80 }
        val r = m.submit(LumaCopy(160, 120, bytes, rotation = 0, sourceWidth = 640, sourceHeight = 480), now)
        assertEquals(Kind.GRACE, r?.kind)
        assertEquals(now, m.currentStatus.lastAnalysedMs)
    }

    @Test
    fun contextFromParentState() {
        val s = ParentState(
            running = true,
            ice = "CONNECTED",
            brightness = 4,
            babyStatus = BabyStatus(
                light = CameraLight(level = 2, lowLight = true, night = true),
                cameras = BabyCameras(current = "0", list = emptyList(), switching = true),
            ),
        )
        assertEquals(
            MotionContext(
                connected = true, audioOnly = false, foreground = false, cameraSwitching = true, brightness = 4,
                lightLevel = 2, lowLight = true, night = true, mediaSession = 3,
            ),
            MotionContext.from(s, mediaSession = 3, foreground = false),
        )
        assertTrue(MotionContext.from(s.copy(ice = "COMPLETED"), 0, true).connected)
        assertFalse(MotionContext.from(s.copy(ice = "CHECKING"), 0, true).connected)
        assertFalse(MotionContext.from(s.copy(running = false), 0, true).connected)
        assertTrue(MotionContext.from(s.copy(audioOnly = true), 0, true).audioOnly)
        // An older baby unit without light / camera fields.
        val old = MotionContext.from(s.copy(babyStatus = null), 0, true)
        assertEquals(0, old.lightLevel)
        assertFalse(old.cameraSwitching)
    }
}
