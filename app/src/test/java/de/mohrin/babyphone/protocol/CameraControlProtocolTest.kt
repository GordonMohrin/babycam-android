package de.mohrin.babyphone.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CameraControlProtocolTest {
    @Test
    fun capIsAnnounced() {
        assertTrue(Protocol.CAP_CAMERA_CONTROL in Protocol.CAPS)
        assertEquals("camera_control", Protocol.CAP_CAMERA_CONTROL)
    }

    @Test
    fun cameraMessageRoundTripAndWireFormat() {
        for (level in 0..Protocol.MAX_CAMERA_BRIGHTNESS) {
            val m = Message.CameraControl(level)
            assertEquals(m, Protocol.decode(Protocol.encode(m)))
        }
        val o = org.json.JSONObject(Protocol.encode(Message.CameraControl(3)))
        assertEquals("camera", o.getString("type"))
        assertEquals(3, o.getInt("brightness"))
        assertEquals(2, o.length())
    }

    @Test
    fun cameraLevelIsClampedAndAMalformedOneIsIgnored() {
        assertEquals(Message.CameraControl(6), Protocol.decode("""{"type":"camera","brightness":42}"""))
        assertEquals(Message.CameraControl(0), Protocol.decode("""{"type":"camera","brightness":-5}"""))
        // A long beyond Int range is clamped, not wrapped (getInt would give 3 here).
        assertEquals(Message.CameraControl(6), Protocol.decode("""{"type":"camera","brightness":4294967299}"""))
        assertEquals(Message.CameraControl(0), Protocol.decode("""{"type":"camera","brightness":-4294967299}"""))
        // Missing / null / non-numeric: ignored like an unknown message, the connection stays up.
        for (bad in listOf("""{"type":"camera"}""", """{"type":"camera","brightness":null}""", """{"type":"camera","brightness":"high"}""", """{"type":"camera","brightness":true}""")) {
            assertEquals(bad, Message.Unknown("camera"), Protocol.decode(bad))
        }
    }

    @Test
    fun lightAppliedAndSeqRoundTripWithDefaultsForOlderBabies() {
        val light = CameraLight(level = 2, control = true, ev = 1.0, evMax = 2.0, applied = false, seq = 7)
        val st = Message.Status(BabyStatus(light = light))
        assertEquals(st, Protocol.decode(Protocol.encode(st)))
        val old = Protocol.decode("""{"type":"status","light":{"level":3,"control":true}}""") as Message.Status
        assertTrue(old.status.light!!.applied)
        assertEquals(-1, old.status.light!!.seq)
    }

    @Test
    fun statusWithLightRoundTrip() {
        val light = CameraLight(level = 5, control = true, ev = 2.0, evMax = 2.0, lowLight = true, minFps = 5, maxFps = 30, night = false)
        val st = Message.Status(BabyStatus(57, true, 31.5, DeviceHealth.OK, DeviceHealth.OK, 2, true, light))
        assertEquals(st, Protocol.decode(Protocol.encode(st)))
        assertTrue(Protocol.encode(st).contains(""""light":{"""))
    }

    @Test
    fun statusWithoutLightFromAnOlderBaby() {
        val st = Protocol.decode("""{"type":"status","battery":50,"charging":false,"mic":"ok","camera":"ok","parents":1,"video":true}""") as Message.Status
        assertNull(st.status.light)
        assertFalse(Protocol.encode(Message.Status(BabyStatus())).contains("light"))
    }

    @Test
    fun malformedLightFieldsFallBackInsteadOfFailing() {
        val st = Protocol.decode(
            """{"type":"status","battery":50,"light":{"level":"x","control":"yes","ev":"a","minFps":9999,"night":true}}""",
        ) as Message.Status
        val l = st.status.light!!
        assertEquals(0, l.level)
        assertFalse(l.control)
        assertEquals(0.0, l.ev, 1e-9)
        assertEquals(240, l.minFps)
        assertTrue(l.night)
    }

    @Test
    fun olderPeersIgnoreTheCameraMessageAsAnUnknownType() {
        // A parent-side decoder from before 0.2.3 would see an unknown type; ours knows it.
        val m = Protocol.decode("""{"type":"camera","brightness":1,"future":"field"}""")
        assertEquals(Message.CameraControl(1), m)
    }
}
