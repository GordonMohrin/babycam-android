package de.mohrin.babyphone.lookback

import android.content.ComponentCallbacks2
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer

class LookbackLogicTest {
    private var nextId = 0L
    private val wallOffset = 1_700_000_000_000L

    private fun frame(at: Long, bytes: Int = 1000) =
        LookbackFrame(nextId++, at, wallOffset + at, ByteArray(bytes), 640, 480, 0)

    /** Timeline filled with one frame every 100 ms from [from] to [to] (inclusive). */
    private fun filled(from: Long, to: Long, maxBytes: Long = LookbackPolicy.DEFAULT_MAX_BYTES): LookbackTimeline {
        val t = LookbackTimeline(maxBytes = maxBytes)
        var at = from
        while (at <= to) {
            t.add(frame(at), at)
            at += 100
        }
        return t
    }

    // --- buffer ---

    @Test
    fun bufferKeepsOnlyTheLastMinute() {
        val t = filled(0, 120_000)
        val oldest = t.buffer.oldestAt!!
        // The frame at exactly now-60 s stays (it shows the picture at the cutoff).
        assertEquals(60_000L, oldest)
        assertEquals(601, t.buffer.size)
        assertEquals(601_000L, t.buffer.totalBytes)
        t.buffer.prune(125_000)
        assertEquals(65_000L, t.buffer.oldestAt)
    }

    @Test
    fun bufferIsBoundedByBytesToo() {
        val t = filled(0, 30_000, maxBytes = 50_000)
        assertEquals(50, t.buffer.size)
        assertTrue(t.buffer.totalBytes <= 50_000)
        assertEquals(30_000L, t.buffer.newestAt)
        // Byte cap: the buffer reaches back only 5 s, so a jump stops there.
        assertEquals(25_100L, t.buffer.oldestAt)
        assertTrue(t.jumpBack(30_000))
        assertEquals(25_100L, t.cursor.position(30_000))
    }

    @Test
    fun oversizedOrOutOfOrderFramesAreRefused() {
        val b = LookbackBuffer(maxBytes = 500)
        assertFalse(b.add(frame(0, bytes = 501), 0))
        assertFalse(b.add(frame(0, bytes = 0), 0))
        assertTrue(b.add(frame(100, bytes = 100), 100))
        assertFalse(b.add(frame(50, bytes = 100), 100))
        assertEquals(1, b.size)
    }

    @Test
    fun frameAtFindsTheNewestEarlierFrameAndReportsGaps() {
        val b = LookbackBuffer()
        val f1 = frame(1_000).also { b.add(it, 1_000) }
        val f2 = frame(1_100).also { b.add(it, 1_100) }
        // picture stopped for 8 s (stall / audio-only)
        val f3 = frame(9_100).also { b.add(it, 9_100) }
        assertNull(b.frameAt(999))
        assertSame(f1, b.frameAt(1_050))
        assertSame(f2, b.frameAt(1_100))
        assertSame(f2, b.frameAt(3_100)) // 2 s still counts as the same picture
        assertNull(b.frameAt(3_101)) // "no picture in this stretch"
        assertNull(b.frameAt(9_000))
        assertSame(f3, b.frameAt(9_100))
    }

    @Test
    fun aBreakEndsTheLastFrameAtOnce() {
        val b = LookbackBuffer()
        val f1 = frame(1_000).also { b.add(it, 1_000) }
        b.markBreak(1_200) // reconnect: new PeerConnection
        assertSame(f1, b.frameAt(1_199))
        assertNull(b.frameAt(1_200))
        assertNull(b.frameAt(1_500))
        val f2 = frame(2_000).also { b.add(it, 2_000) }
        assertSame(f2, b.frameAt(2_500))
    }

    // --- cursor / seek ---

    @Test
    fun jumpBackGoesTenSecondsBackFromLiveAndPlaysForward() {
        val t = filled(0, 60_000)
        assertTrue(t.jumpBack(60_000))
        assertFalse(t.cursor.isLive)
        assertEquals(50_000L, t.cursor.position(60_000))
        assertEquals(10_000L, t.cursor.delayMs(60_000))
        // Plays forward at normal speed: the delay stays the same.
        assertEquals(53_000L, t.cursor.position(63_000))
        assertEquals(10_000L, t.cursor.delayMs(63_000))
    }

    @Test
    fun shortStepsAndForwardJumps() {
        val t = filled(0, 60_000)
        // Forward is impossible while live.
        assertFalse(t.canJumpForward())
        assertFalse(t.jump(60_000, Lookback.SHORT_STEP_MS))
        assertTrue(t.cursor.isLive)
        // -5 s, -10 s: 15 s behind live.
        assertTrue(t.jump(60_000, -Lookback.SHORT_STEP_MS))
        assertEquals(55_000L, t.cursor.position(60_000))
        assertTrue(t.jump(60_000, -Lookback.STEP_MS))
        assertEquals(45_000L, t.cursor.position(60_000))
        assertTrue(t.canJumpForward())
        assertTrue(t.view(60_000, wallOffset + 60_000).canJumpForward)
        // +5 s: 10 s behind; plays on at normal speed and returns to live at the moment of the tap.
        assertTrue(t.jump(60_000, Lookback.SHORT_STEP_MS))
        assertEquals(50_000L, t.cursor.position(60_000))
        assertEquals(10_000L, t.cursor.delayMs(60_000))
        assertEquals(53_000L, t.cursor.position(63_000))
        // +10 s from 10 s behind: live again (no jump into the future).
        assertTrue(t.jump(63_000, Lookback.STEP_MS))
        assertTrue(t.cursor.isLive)
        assertFalse(t.view(63_000, wallOffset + 63_000).canJumpForward)
    }

    @Test
    fun forwardCloserThanOneSecondToLiveGoesLive() {
        val t = filled(0, 60_000)
        assertTrue(t.jump(60_000, -5_500)) // 5.5 s behind
        assertTrue(t.jump(60_000, Lookback.SHORT_STEP_MS)) // would be 0.5 s behind -> live
        assertTrue(t.cursor.isLive)
        assertFalse(t.jump(60_000, 0))
    }

    @Test
    fun repeatedTapsGoFurtherBackFromTheCurrentReplayPosition() {
        val t = filled(0, 60_000)
        assertTrue(t.jumpBack(60_000)) // -> 50 s
        assertTrue(t.jumpBack(60_500)) // replay at 50.5 s -> 40.5 s
        assertEquals(40_500L, t.cursor.position(60_500))
        assertEquals(20_000L, t.cursor.delayMs(60_500))
        // Playing on for 4 s, then another tap: from 44.5 s to 34.5 s.
        val now = 64_500L
        for (at in 60_100L..now step 100) t.add(frame(at), at)
        assertTrue(t.jumpBack(now))
        assertEquals(34_500L, t.cursor.position(now))
        assertEquals(30_000L, t.cursor.delayMs(now))
    }

    @Test
    fun jumpsAreClampedToSixtySecondsAndToTheBuffer() {
        val t = filled(0, 100_000)
        var n = 0
        while (t.jumpBack(100_000)) n++
        assertEquals(6, n)
        assertEquals(60_000L, t.cursor.delayMs(100_000))
        assertFalse(t.canJumpBack(100_000))

        // Buffer reaches back only 25 s: 10, 20, then 25.
        val short = filled(75_000, 100_000)
        assertTrue(short.jumpBack(100_000))
        assertTrue(short.jumpBack(100_000))
        assertTrue(short.jumpBack(100_000))
        assertEquals(25_000L, short.cursor.delayMs(100_000))
        assertFalse(short.jumpBack(100_000))
    }

    @Test
    fun nothingBufferedMeansNoJump() {
        val t = LookbackTimeline()
        assertFalse(t.canJumpBack(10_000))
        assertFalse(t.jumpBack(10_000))
        assertTrue(t.cursor.isLive)
        val v = t.view(10_000, wallOffset + 10_000)
        assertTrue(v.live)
        assertFalse(v.canJumpBack)
        assertEquals(0L, v.bufferedMs)
        // Less than MIN_JUMP_MS buffered: not offered either.
        t.add(frame(9_500), 9_500)
        assertFalse(t.canJumpBack(10_000))
        assertTrue(t.canJumpBack(10_500))
    }

    @Test
    fun replayReturnsToLiveByItselfAtTheMomentOfTheTap() {
        val t = filled(0, 60_000)
        t.jumpBack(60_000) // 10 s back
        t.jumpBack(60_000) // 20 s back, end = 60 s
        assertFalse(t.tick(79_900))
        assertFalse(t.cursor.isLive)
        val v = t.view(75_000, wallOffset + 75_000)
        assertEquals(5_000L, v.remainingMs)
        assertTrue(t.tick(80_000))
        assertTrue(t.cursor.isLive)
        assertEquals(1, t.autoReturns)
        assertEquals(0L, t.cursor.delayMs(80_000))
    }

    @Test
    fun liveButtonEndsTheReplay() {
        val t = filled(0, 60_000)
        t.jumpBack(60_000)
        t.goLive()
        assertTrue(t.cursor.isLive)
        assertEquals(0, t.autoReturns)
        assertTrue(t.view(60_100, 0).live)
    }

    @Test
    fun clearingTheBufferEndsTheReplay() {
        val t = filled(0, 60_000)
        t.jumpBack(60_000)
        t.clear()
        assertTrue(t.cursor.isLive)
        assertEquals(0, t.buffer.size)
        assertEquals(0L, t.buffer.totalBytes)
        assertFalse(t.canJumpBack(60_000))
    }

    @Test
    fun viewLabelsPositionsWithWallClockAndShowsGaps() {
        val t = LookbackTimeline()
        for (at in 0L..10_000L step 100) t.add(frame(at), at)
        t.buffer.markBreak(10_050) // reconnect from 10.05 s to 20 s: no picture
        for (at in 20_000L..30_000L step 100) t.add(frame(at), at)
        assertTrue(t.jumpBack(30_000)) // -> 20 s: picture
        var v = t.view(30_000, wallOffset + 30_000)
        assertFalse(v.live)
        assertNotNull(v.frame)
        assertFalse(v.inGap)
        assertEquals(wallOffset + 20_000, v.positionWallMs)
        assertEquals(10_000L, v.delayMs)
        assertEquals(30_000L, v.bufferedMs)
        assertEquals(20_000f / 30_000f, v.progress, 0.001f)
        assertTrue(t.jumpBack(30_000)) // -> 10 s: still the last frame before the break
        assertEquals(wallOffset + 10_000, t.view(30_000, wallOffset + 30_000).frame!!.wallMs)
        // 1 s later the replay is at 11 s: inside the reconnect gap.
        v = t.view(31_000, wallOffset + 31_000)
        assertTrue(v.inGap)
        assertNull(v.frame)
        assertEquals(wallOffset + 11_000, v.positionWallMs)
        // ... and picture again once it reaches 20 s.
        v = t.view(40_000, wallOffset + 40_000)
        assertFalse(v.inGap)
        assertEquals(wallOffset + 20_000, v.frame!!.wallMs)
    }

    // --- rate gate, policy, conversion ---

    @Test
    fun rateGateLetsTenOfFifteenFramesPerSecondThrough() {
        val g = FrameRateGate(100)
        var accepted = 0
        for (i in 0 until 150) { // 10 s at 15 fps
            if (g.accept(i * 1000L / 15)) accepted++
        }
        assertTrue("accepted $accepted", accepted in 95..101)
        // After a pause the next frame is taken at once.
        assertTrue(g.accept(60_000))
        assertFalse(g.accept(60_050))
        assertTrue(g.accept(60_100))
    }

    @Test
    fun capIsAtMost48MegabytesAndAQuarterOfTheHeap() {
        assertEquals(48L * 1024 * 1024, LookbackPolicy.capBytes(512L * 1024 * 1024))
        assertEquals(32L * 1024 * 1024, LookbackPolicy.capBytes(128L * 1024 * 1024))
        assertEquals(4L * 1024 * 1024, LookbackPolicy.capBytes(8L * 1024 * 1024))
        assertEquals(LookbackPolicy.DEFAULT_MAX_BYTES, LookbackPolicy.capBytes(Long.MAX_VALUE))
    }

    @Suppress("DEPRECATION")
    @Test
    fun onlyRealMemoryPressureDropsTheBuffer() {
        assertTrue(LookbackPolicy.shouldDrop(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW))
        assertTrue(LookbackPolicy.shouldDrop(ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL))
        assertTrue(LookbackPolicy.shouldDrop(ComponentCallbacks2.TRIM_MEMORY_MODERATE))
        assertTrue(LookbackPolicy.shouldDrop(ComponentCallbacks2.TRIM_MEMORY_COMPLETE))
        // Screen off / app left: the buffer must keep running exactly then.
        assertFalse(LookbackPolicy.shouldDrop(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN))
        assertFalse(LookbackPolicy.shouldDrop(ComponentCallbacks2.TRIM_MEMORY_BACKGROUND))
        assertFalse(LookbackPolicy.shouldDrop(ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE))
    }

    @Test
    fun modeFollowsAudioOnlyAndLowMemory() {
        assertEquals(LookbackMode.ON, LookbackPolicy.mode(audioOnly = false, lowMemoryUntilMs = 0, nowMs = 1_000))
        assertEquals(LookbackMode.AUDIO_ONLY, LookbackPolicy.mode(audioOnly = true, lowMemoryUntilMs = 0, nowMs = 1_000))
        assertEquals(LookbackMode.LOW_MEMORY, LookbackPolicy.mode(audioOnly = true, lowMemoryUntilMs = 2_000, nowMs = 1_000))
        assertEquals(LookbackMode.ON, LookbackPolicy.mode(audioOnly = false, lowMemoryUntilMs = 2_000, nowMs = 2_000))
    }

    @Test
    fun fitSizeKeepsNativeUpTo640x480AndStaysEven() {
        assertEquals(640 to 480, LookbackPolicy.fitSize(640, 480))
        assertEquals(480 to 640, LookbackPolicy.fitSize(480, 640))
        assertEquals(320 to 240, LookbackPolicy.fitSize(320, 240))
        assertEquals(640 to 360, LookbackPolicy.fitSize(1280, 720))
        assertEquals(640 to 480, LookbackPolicy.fitSize(1920, 1440))
        assertEquals(320 to 240, LookbackPolicy.fitSize(321, 241))
        assertEquals(0 to 0, LookbackPolicy.fitSize(0, 480))
    }

    @Test
    fun i420ToNv21InterleavesVuAndRespectsStrides() {
        val w = 4
        val h = 2
        // Y with stride 6 (2 padding bytes per row), U/V with stride 3.
        val y = ByteBuffer.wrap(byteArrayOf(1, 2, 3, 4, 0, 0, 5, 6, 7, 8, 0, 0))
        val u = ByteBuffer.wrap(byteArrayOf(10, 11, 0))
        val v = ByteBuffer.wrap(byteArrayOf(20, 21, 0))
        val out = ByteArray(Yuv.nv21Size(w, h))
        Yuv.i420ToNv21(y, 6, u, 3, v, 3, w, h, out)
        assertArrayEquals(byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8, 20, 10, 21, 11), out)
        // The source buffers' positions are untouched (WebRTC owns them).
        assertEquals(0, y.position())
        assertEquals(0, u.position())
    }

    @Test
    fun uiSnapshotIsCoarseWhileLive() {
        val t = filled(0, 30_000)
        val a = t.view(30_000, wallOffset + 30_000).forUi()
        t.add(frame(30_100), 30_100)
        val b = t.view(30_150, wallOffset + 30_150).forUi()
        // Live: clock, counters and sub-second buffer growth do not make the snapshots differ.
        assertTrue(a.live)
        assertEquals(a, b)
        assertEquals(30_000L, a.bufferedMs)
        assertEquals(0L, a.positionWallMs)
        // A whole second later the buffered seconds change.
        t.add(frame(31_000), 31_000)
        assertEquals(31_000L, t.view(31_000, wallOffset + 31_000).forUi().bufferedMs)
    }

    @Test
    fun uiSnapshotKeepsEverythingInReplay() {
        val t = filled(0, 30_000)
        assertTrue(t.jumpBack(30_000))
        val v = t.view(30_050, wallOffset + 30_050)
        assertFalse(v.live)
        assertSame(v, v.forUi())
    }

    // --- seek (motion banner "Look back") ---

    @Test
    fun seekGoesToTheMomentAndPlaysForward() {
        val t = filled(0, 60_000)
        assertTrue(t.seekTo(60_000, 45_000))
        assertFalse(t.cursor.isLive)
        assertEquals(45_000L, t.cursor.position(60_000))
        assertEquals(47_000L, t.cursor.position(62_000))
    }

    @Test
    fun seekIsClampedToTheOldestFrameAndCloseToLiveIsLive() {
        val t = filled(30_000, 60_000)
        assertTrue(t.seekTo(60_000, 10_000))
        assertEquals(30_000L, t.cursor.position(60_000))
        assertTrue(t.seekTo(60_000, 59_500))
        assertTrue(t.cursor.isLive)
        assertFalse(LookbackTimeline().seekTo(60_000, 50_000))
    }
}
