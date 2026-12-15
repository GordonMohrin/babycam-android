package de.mohrin.babyphone.parent

import de.mohrin.babyphone.protocol.Role
import de.mohrin.babyphone.net.ConnectError
import de.mohrin.babyphone.net.ConnectErrors
import de.mohrin.babyphone.protocol.Message
import de.mohrin.babyphone.protocol.Protocol
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class StopNoticeTest {
    private val caps = Protocol.CAPS

    private fun bye(json: String) = Protocol.decode(json) as Message.Bye

    @Test
    fun onlyTheExactReasonOnAnEstablishedConnectionCounts() {
        val ok = bye("""{"type":"bye","reason":"stopped_by_user"}""")
        assertEquals("stopped_by_user", ok.rawReason)
        assertTrue(StopNotice.isUserStop(ok, helloCompleted = true, babyCaps = caps))
        // Not established (no hello processed), or a baby without the capability: alarm as before.
        assertFalse(StopNotice.isUserStop(ok, helloCompleted = false, babyCaps = caps))
        assertFalse(StopNotice.isUserStop(ok, helloCompleted = true, babyCaps = caps - Protocol.CAP_STOP_NOTICE))
        assertFalse(StopNotice.isUserStop(ok, helloCompleted = true, babyCaps = emptySet()))
        // No bye at all (EOF, reset, timeout): alarm.
        assertFalse(StopNotice.isUserStop(null, helloCompleted = true, babyCaps = caps))
    }

    @Test
    fun anyOtherByeStillAlarms() {
        for (json in listOf(
            """{"type":"bye","reason":"stopped"}""",
            """{"type":"bye","reason":"audio_failed"}""",
            """{"type":"bye","reason":"not_ready"}""",
            """{"type":"bye","reason":" stopped_by_user"}""", // cleaned would match: raw does not
            """{"type":"bye","reason":"stopped_by_user\t"}""",
            """{"type":"bye","reason":"STOPPED_BY_USER"}""",
            """{"type":"bye","reason":"stopped_by_user_x"}""",
            """{"type":"bye","reason":""}""",
            """{"type":"bye"}""",
            """{"type":"bye","reason":["stopped_by_user"]}""",
            """{"type":"bye","reason":null}""",
        )) {
            assertFalse(json, StopNotice.isUserStop(bye(json), helloCompleted = true, babyCaps = caps))
        }
        // A non-string reason is never "exact".
        assertNull(bye("""{"type":"bye","reason":5}""").rawReason)
    }

    @Test
    fun cleanedReasonStaysForLogsAndWireFormatRoundTrips() {
        val b = bye("""{"type":"bye","reason":" stopped_by_user"}""")
        assertEquals("stopped_by_user", b.reason)
        assertEquals(" stopped_by_user", b.rawReason)
        val sent = Message.Bye(Protocol.BYE_STOPPED_BY_USER)
        val back = Protocol.decode(Protocol.encode(sent)) as Message.Bye
        assertEquals(sent, back)
        assertTrue(StopNotice.isUserStop(back, true, caps))
        assertTrue(Protocol.CAP_STOP_NOTICE in Protocol.CAPS)
    }

    @Test
    fun closeReasonTextIsBabyStopped() {
        assertEquals(ConnectError.BABY_STOPPED, ConnectErrors.classifyClose("peer said bye: stopped_by_user"))
        // Our own close with that text never claims the baby stopped.
        assertNull(ConnectErrors.classifyClose("stopped_by_user"))
    }

    @Test
    fun noticeToneIsShortAndClickFree() {
        val pcm = NoticeTone.pcm()
        assertTrue(pcm.size < NoticeTone.SAMPLE_RATE) // < 1 s
        assertEquals(0, pcm.first().toInt())
        assertTrue(abs(pcm.last().toInt()) < 50)
        val peak = pcm.maxOf { abs(it.toInt()) }
        assertTrue("peak $peak", peak <= (NoticeTone.AMPLITUDE * Short.MAX_VALUE).toInt() + 1)
        var maxStep = 0
        for (i in 1 until pcm.size) maxStep = maxOf(maxStep, abs(pcm[i] - pcm[i - 1]))
        assertTrue("step $maxStep", maxStep < 3_000)
    }

    @Test
    fun helloAcceptedOnlyForVersion1Babies() {
        assertTrue(StopNotice.helloAccepted(Message.Hello(Protocol.VERSION, Role.BABY, "b", setOf(Protocol.CAP_STOP_NOTICE))))
        assertFalse(StopNotice.helloAccepted(Message.Hello(Protocol.VERSION, Role.PARENT, "p")))
        assertFalse(StopNotice.helloAccepted(Message.Hello(Protocol.VERSION + 1, Role.BABY, "b")))
    }

    @Test
    fun noticeIsRepeatedWithPauses() {
        val one = NoticeTone.pcm()
        val all = NoticeTone.noticePcm()
        val pause = NoticeTone.PAUSE_MS * NoticeTone.SAMPLE_RATE / 1000
        assertEquals(one.size * NoticeTone.REPEATS + pause * (NoticeTone.REPEATS - 1), all.size)
        for (r in 0 until NoticeTone.REPEATS) {
            val off = r * (one.size + pause)
            for (i in one.indices) assertEquals(one[i], all[off + i])
            if (r < NoticeTone.REPEATS - 1) for (i in 0 until pause) assertEquals(0, all[off + one.size + i].toInt())
        }
        assertTrue(NoticeTone.durationMs() in 2_000L..4_000L)
        assertEquals(one.size, NoticeTone.noticePcm(repeats = 0).size) // at least once
    }
}
