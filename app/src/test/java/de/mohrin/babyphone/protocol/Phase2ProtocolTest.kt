package de.mohrin.babyphone.protocol

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import kotlin.random.Random

class Phase2ProtocolTest {
    private val samples = listOf(
        Message.Hello(1, Role.PARENT, "Pixel 7a", Protocol.CAPS, video = false),
        Message.Hello(1, Role.BABY, "Pixel 3", setOf(Protocol.CAP_STATUS)),
        Message.Status(BabyStatus(57, true, 31.5, DeviceHealth.OK, DeviceHealth.OFF, 2, false)),
        Message.Status(BabyStatus(batteryPercent = -1, temperatureC = null, mic = DeviceHealth.FAILED, camera = DeviceHealth.FAILED, parents = 0)),
        Message.Video(false),
        Message.Video(true),
        Message.Fallback(true),
        Message.Fallback(false),
        Message.Audio(42, Protocol.FALLBACK_CODEC, 8_000, ByteArray(800) { (it * 7).toByte() }),
        Message.Audio(1, Protocol.FALLBACK_CODEC, 8_000, ByteArray(0)),
        Message.Restart("no WebRTC audio for 5 s"),
    )

    @Test
    fun roundTripPhase2Messages() {
        for (m in samples) {
            val line = Protocol.encode(m)
            assertFalse(line.contains('\n'))
            assertEquals(m, Protocol.decode(line))
        }
    }

    @Test
    fun phase1HelloHasNoCapsAndVideoOn() {
        val h = Protocol.decode("""{"type":"hello","proto":1,"role":"parent","name":"old"}""") as Message.Hello
        assertTrue(h.caps.isEmpty())
        assertTrue(h.video)
        // ... and a hello without caps encodes exactly like phase 1 (no extra fields).
        val line = Protocol.encode(Message.Hello(1, Role.PARENT, "old"))
        assertFalse(line, line.contains("caps") || line.contains("video"))
    }

    @Test
    fun unknownCapsAreKept() {
        val h = Protocol.decode("""{"type":"hello","proto":1,"role":"baby","name":"x","caps":["status","future_thing"]}""") as Message.Hello
        assertEquals(setOf("status", "future_thing"), h.caps)
    }

    @Test
    fun statusWithMissingFieldsUsesDefaults() {
        val st = (Protocol.decode("""{"type":"status","battery":250}""") as Message.Status).status
        assertEquals(100, st.batteryPercent) // clamped
        assertFalse(st.charging)
        assertNull(st.temperatureC)
        assertEquals(DeviceHealth.UNKNOWN, st.mic)
        assertEquals(DeviceHealth.UNKNOWN, st.camera)
        assertEquals(-1, st.parents)
        assertTrue(st.video)
        val weird = (Protocol.decode("""{"type":"status","mic":"exploded","tempC":null}""") as Message.Status).status
        assertEquals(DeviceHealth.UNKNOWN, weird.mic)
        assertNull(weird.temperatureC)
    }

    @Test
    fun malformedPhase2MessagesAreProtocolErrors() {
        val bad = listOf(
            """{"type":"video"}""",
            """{"type":"fallback","enabled":"maybe"}""",
            """{"type":"audio","seq":1,"codec":"pcmu","rate":8000,"data":"@@@@"}""",
            """{"type":"audio","seq":1,"codec":"pcmu","rate":8000,"data":"abc"}""",
            """{"type":"audio","seq":1,"codec":"pcmu","rate":8000}""",
            """{"type":"audio","codec":"pcmu","rate":8000,"data":""}""",
        )
        for (line in bad) {
            try {
                Protocol.decode(line)
                fail("expected ProtocolException for $line")
            } catch (_: ProtocolException) {
            }
        }
    }

    @Test
    fun oversizedAudioFrameIsRejected() {
        val line = Protocol.encode(Message.Audio(1, "pcmu", 8_000, ByteArray(Protocol.MAX_AUDIO_BYTES + 1)))
        try {
            Protocol.decode(line)
            fail("expected ProtocolException")
        } catch (_: ProtocolException) {
        }
    }

    @Test
    fun audioMessageFitsComfortablyInALine() {
        val line = Protocol.encode(Message.Audio(123_456, "pcmu", 8_000, ByteArray(Protocol.FALLBACK_FRAME_SAMPLES) { 0x7f }))
        assertTrue("line ${line.length} chars", line.length < 1_300)
    }

    @Test
    fun base64MatchesTheJdkImplementation() {
        val rnd = Random(7)
        for (n in 0..300) {
            val data = ByteArray(n) { rnd.nextInt().toByte() }
            val ours = Base64Codec.encode(data)
            assertEquals(java.util.Base64.getEncoder().encodeToString(data), ours)
            assertArrayEquals(data, Base64Codec.decode(ours))
        }
    }

    @Test
    fun base64RejectsGarbage() {
        assertNull(Base64Codec.decode("abc"))
        assertNull(Base64Codec.decode("ab!d"))
        assertNull(Base64Codec.decode("aé=="))
        assertNull(Base64Codec.decode("a=bc"))
        assertArrayEquals(ByteArray(0), Base64Codec.decode(""))
    }
}
