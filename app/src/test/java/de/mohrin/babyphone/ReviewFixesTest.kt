package de.mohrin.babyphone

import de.mohrin.babyphone.baby.FallbackAudioTap
import de.mohrin.babyphone.baby.MicWatch
import de.mohrin.babyphone.diag.DiagLog
import de.mohrin.babyphone.parent.StallWatch
import de.mohrin.babyphone.parent.VolumeCheck
import de.mohrin.babyphone.parent.WatchdogPolicy
import de.mohrin.babyphone.protocol.Message
import de.mohrin.babyphone.protocol.Protocol
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure logic added for the phase 2 review findings. */
class ReviewFixesTest {
    @Test
    fun remoteTextsAreCappedAndStrippedOfControlCharacters() {
        assertEquals("a b c", Protocol.cleanText("a\rb\nc", 100))
        assertEquals("abc", Protocol.cleanText("  abc\u0000", 100))
        assertEquals(64, Protocol.cleanText("x".repeat(250_000), Protocol.MAX_NAME_CHARS).length)
        // A surrogate pair is never cut in half.
        val s = Protocol.cleanText("ab😀", 3)
        assertEquals("ab", s)
    }

    @Test
    fun decodedHelloAndByeAreBounded() {
        val huge = "y".repeat(100_000)
        val caps = (1..100).joinToString(",") { "\"cap$it\"" }
        val hello = Protocol.decode("""{"type":"hello","proto":1,"role":"baby","name":"$huge\r\nforged","caps":[$caps]}""") as Message.Hello
        assertEquals(Protocol.MAX_NAME_CHARS, hello.name.length)
        assertFalse(hello.name.contains('\r'))
        assertEquals(Protocol.MAX_CAPS, hello.caps.size)
        val bye = Protocol.decode("""{"type":"bye","reason":"$huge"}""") as Message.Bye
        assertEquals(Protocol.MAX_REASON_CHARS, bye.reason.length)
        val restart = Protocol.decode("""{"type":"restart","reason":"a\nb"}""") as Message.Restart
        assertEquals("a b", restart.reason)
    }

    @Test
    fun diagEntriesAreSingleBoundedLines() {
        val t = DiagLog.sanitize("one\rtwo\nthree" + "z".repeat(5_000))
        assertFalse(t.contains('\r') || t.contains('\n'))
        assertEquals(DiagLog.MAX_ENTRY_CHARS + 3, t.length)
    }

    @Test
    fun alarmVolumeIsRaisedButNeverLowered() {
        assertEquals(5, VolumeCheck.alarmStartTarget(0, 7)) // 70 % of 7, rounded up
        assertEquals(5, VolumeCheck.alarmStartTarget(2, 7))
        assertNull(VolumeCheck.alarmStartTarget(5, 7))
        assertNull(VolumeCheck.alarmStartTarget(7, 7))
        assertNull(VolumeCheck.alarmStartTarget(-1, 7))
        assertNull(VolumeCheck.alarmStartTarget(3, 0))
    }

    @Test
    fun stallWatchReportsEdgesOnce() {
        val w = StallWatch(8_000)
        assertEquals(StallWatch.Edge.NONE, w.update(5_000, 0))
        assertEquals(StallWatch.Edge.STALLED, w.update(8_001, 0))
        assertEquals(StallWatch.Edge.NONE, w.update(20_000, 0))
        assertTrue(w.stalled)
        assertEquals(StallWatch.Edge.RESUMED, w.update(20_500, 20_000))
        assertEquals(StallWatch.Edge.NONE, w.update(21_000, 20_500))
        // Longer threshold before the first tick.
        assertEquals(StallWatch.Edge.NONE, w.update(40_000, 30_000, thresholdOverrideMs = 15_000))
    }

    @Test
    fun watchdogRestartsOnlyAnActiveParentWithAStaleHeartbeat() {
        assertEquals(WatchdogPolicy.Decision.NOTHING, WatchdogPolicy.decide(false, 0, 100_000))
        assertEquals(WatchdogPolicy.Decision.RESCHEDULE, WatchdogPolicy.decide(true, 90_000, 100_000))
        assertEquals(WatchdogPolicy.Decision.RESTART, WatchdogPolicy.decide(true, 30_000, 100_000))
        assertEquals(WatchdogPolicy.Decision.RESTART, WatchdogPolicy.decide(true, 0, 100_000))
        // Heartbeat "in the future": the phone rebooted (elapsedRealtime restarted).
        assertEquals(WatchdogPolicy.Decision.RESTART, WatchdogPolicy.decide(true, 500_000, 100_000))
    }

    @Test
    fun micWatchDetectsStalledAndDigitallySilentRecording() {
        assertEquals(MicWatch.Problem.NONE, MicWatch.check(100_000, -1, 0, 0)) // not recording
        // Recording just started: grace period.
        assertEquals(MicWatch.Problem.NONE, MicWatch.check(10_000, 9_000, 0, 0))
        assertEquals(MicWatch.Problem.NONE, MicWatch.check(10_000, 1_000, 9_990, 9_990))
        assertEquals(MicWatch.Problem.STALLED, MicWatch.check(10_000, 1_000, 7_000, 7_000))
        assertEquals(MicWatch.Problem.SILENT, MicWatch.check(10_000, 1_000, 9_990, 5_000))
        assertEquals(MicWatch.Problem.NONE, MicWatch.check(10_000, 1_000, 9_990, 5_001))
    }

    @Test
    fun nonZeroDetection() {
        assertFalse(FallbackAudioTap.hasNonZero(ByteArray(320), 320))
        val b = ByteArray(320)
        b[301] = 1
        assertTrue(FallbackAudioTap.hasNonZero(b, 320))
        assertFalse("only the valid bytes count", FallbackAudioTap.hasNonZero(b, 300))
    }
}
