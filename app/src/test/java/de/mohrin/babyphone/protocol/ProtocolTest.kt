package de.mohrin.babyphone.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream

class ProtocolTest {

    private val samples = listOf(
        Message.Hello(1, Role.PARENT, "Pixel 3"),
        Message.Hello(1, Role.BABY, "Nursery \"blue\" room ünïcødé"),
        Message.Offer("v=0\r\no=- 123 2 IN IP4 127.0.0.1\r\ns=-\r\nm=audio 9 UDP/TLS/RTP/SAVPF 111\r\n"),
        Message.Answer("v=0\r\na=fmtp:111 minptime=10;useinbandfec=1\r\n"),
        Message.Ice("0", 0, "candidate:1 1 udp 2122260223 10.0.2.16 45123 typ host generation 0"),
        Message.Ice(null, 1, "candidate:2 1 tcp 1518280447 10.0.2.16 9 typ host tcptype active"),
        Message.Ping(7, 1_732_700_000_000),
        Message.Pong(7, 1_732_700_000_000),
        Message.Bye("stopped"),
    )

    @Test
    fun roundTripAllMessages() {
        for (m in samples) {
            val line = Protocol.encode(m)
            assertFalse("encoded message must be one line: $line", line.contains('\n') || line.contains('\r'))
            assertEquals(m, Protocol.decode(line))
        }
    }

    @Test
    fun encodesTypeField() {
        assertTrue(Protocol.encode(Message.Ping(1, 2)).contains("\"type\":\"ping\""))
        assertTrue(Protocol.encode(Message.Hello(1, Role.PARENT, "x")).contains("\"proto\":1"))
    }

    @Test
    fun decodesHandWrittenJson() {
        val m = Protocol.decode("""{"type":"hello","proto":1,"role":"baby","name":"N","extra":42}""")
        assertEquals(Message.Hello(1, Role.BABY, "N"), m)
    }

    @Test
    fun unknownTypeIsIgnorableNotAnError() {
        assertEquals(Message.Unknown("battery"), Protocol.decode("""{"type":"battery","level":80}"""))
    }

    @Test
    fun malformedInputThrows() {
        val bad = listOf(
            "not json",
            "{}",
            """{"type":""}""",
            """{"type":"hello","proto":1,"role":"grandma","name":"x"}""",
            """{"type":"hello","role":"baby"}""",
            """{"type":"offer"}""",
            """{"type":"offer","sdp":""}""",
            """{"type":"ice","mid":"0","candidate":"c"}""",
            """{"type":"ping","seq":"abc","ts":1}""",
            "[1,2,3]",
        )
        for (b in bad) {
            try {
                Protocol.decode(b)
                fail("expected ProtocolException for $b")
            } catch (_: ProtocolException) {
            }
        }
    }

    @Test
    fun lineReaderSplitsLinesAndStripsCr() {
        val data = "a\r\nbb\n\nccc\n".toByteArray()
        val r = LineReader(ByteArrayInputStream(data))
        assertEquals("a", r.readLine())
        assertEquals("bb", r.readLine())
        assertEquals("", r.readLine())
        assertEquals("ccc", r.readLine())
        assertNull(r.readLine())
    }

    @Test
    fun lineReaderHandlesLinesLongerThanItsBuffer() {
        val long = "x".repeat(50_000)
        val r = LineReader(ByteArrayInputStream("$long\nend\n".toByteArray()))
        assertEquals(long, r.readLine())
        assertEquals("end", r.readLine())
    }

    @Test
    fun lineReaderDecodesUtf8AcrossChunks() {
        val text = "ä".repeat(10_000) // 2 bytes each, crosses 8 KiB buffer boundaries
        val r = LineReader(ByteArrayInputStream("$text\n".toByteArray(Charsets.UTF_8)))
        assertEquals(text, r.readLine())
    }

    @Test(expected = ProtocolException::class)
    fun lineReaderRejectsTooLongLines() {
        val r = LineReader(ByteArrayInputStream(("y".repeat(2_000) + "\n").toByteArray()), maxLineBytes = 1_000)
        r.readLine()
    }

    @Test
    fun streamOfEncodedMessagesDecodes() {
        val wire = samples.joinToString("") { Protocol.encode(it) + "\n" }
        val r = LineReader(ByteArrayInputStream(wire.toByteArray(Charsets.UTF_8)))
        val decoded = generateSequence { r.readLine() }.map { Protocol.decode(it) }.toList()
        assertEquals(samples, decoded)
    }
}
