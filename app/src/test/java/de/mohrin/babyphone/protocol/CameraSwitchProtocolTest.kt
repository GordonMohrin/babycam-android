package de.mohrin.babyphone.protocol

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CameraSwitchProtocolTest {
    private val cams = BabyCameras(
        current = "2",
        list = listOf(
            CameraInfo("0", CameraFacing.BACK),
            CameraInfo("1", CameraFacing.FRONT),
            CameraInfo("2", CameraFacing.FRONT, wide = true, number = 0),
        ),
        switching = true,
        switches = 3,
        failedId = "1",
        failReason = Protocol.CAMERA_FAIL_OPEN,
    )

    @Test
    fun capIsAnnounced() {
        assertEquals("camera_switch", Protocol.CAP_CAMERA_SWITCH)
        assertTrue(Protocol.CAP_CAMERA_SWITCH in Protocol.CAPS)
    }

    @Test
    fun selectRoundTripAndWireFormat() {
        val m = Message.CameraSelect("1")
        assertEquals(m, Protocol.decode(Protocol.encode(m)))
        val o = JSONObject(Protocol.encode(m))
        assertEquals("camera_select", o.getString("type"))
        assertEquals("1", o.getString("id"))
        assertEquals(2, o.length())
    }

    @Test
    fun malformedSelectIsIgnoredNotAnError() {
        for (bad in listOf(
            """{"type":"camera_select"}""",
            """{"type":"camera_select","id":null}""",
            """{"type":"camera_select","id":""}""",
            """{"type":"camera_select","id":"   "}""",
            """{"type":"camera_select","id":7}""",
            """{"type":"camera_select","id":["0"]}""",
        )) {
            assertEquals(bad, Message.Unknown("camera_select"), Protocol.decode(bad))
        }
        // Control characters are cleaned, long ids cut.
        assertEquals(Message.CameraSelect("a b"), Protocol.decode("""{"type":"camera_select","id":"a\nb"}"""))
        val long = "x".repeat(100)
        assertEquals(Protocol.MAX_CAMERA_ID_CHARS, (Protocol.decode("""{"type":"camera_select","id":"$long"}""") as Message.CameraSelect).id.length)
    }

    @Test
    fun statusCamerasRoundTrip() {
        val st = BabyStatus(batteryPercent = 50, cameras = cams)
        assertEquals(st, (Protocol.decode(Protocol.encode(Message.Status(st))) as Message.Status).status)
        val noFail = st.copy(cameras = cams.copy(failedId = null, failReason = null, switching = false))
        val json = JSONObject(Protocol.encode(Message.Status(noFail))).getJSONObject("cameras")
        assertTrue(!json.has("failed") && !json.has("failReason"))
        assertEquals(noFail, (Protocol.decode(Protocol.encode(Message.Status(noFail))) as Message.Status).status)
        // Without cameras (older baby): no field, decodes as null.
        val old = BabyStatus(batteryPercent = 50)
        assertTrue(!JSONObject(Protocol.encode(Message.Status(old))).has("cameras"))
        assertNull((Protocol.decode(Protocol.encode(Message.Status(old))) as Message.Status).status.cameras)
    }

    private fun decodeCams(cameras: String): BabyCameras? =
        (Protocol.decode("""{"type":"status","battery":40,"cameras":$cameras}""") as Message.Status).status.cameras

    @Test
    fun malformedStatusCamerasAreDroppedButTheStatusSurvives() {
        val st = Protocol.decode("""{"type":"status","battery":40,"cameras":"nope"}""") as Message.Status
        assertEquals(40, st.status.batteryPercent)
        assertNull(st.status.cameras)
        assertNull(decodeCams("""{"list":[{"id":"0"}]}""")) // no current
        assertNull(decodeCams("""{"current":5,"list":[{"id":"0"}]}"""))
        assertNull(decodeCams("""{"current":"0"}""")) // no list
        assertNull(decodeCams("""{"current":"0","list":[]}"""))
        assertNull(decodeCams("""{"current":"0","list":[1,"x",{"id":""},{"id":3}]}"""))
    }

    @Test
    fun lenientEntries() {
        val c = decodeCams(
            """{"current":"0","switching":"yes","switches":-4,"failed":12,"failReason":"open_failed",""" +
                """"list":[{"id":"0","facing":"sideways","wide":"maybe","n":1000},{"id":"0","facing":"front"},null,{"id":"1","facing":"front","wide":true,"n":2}]}""",
        )!!
        assertEquals(listOf("0", "1"), c.list.map { it.id }) // duplicates and junk dropped
        assertEquals(CameraFacing.EXTERNAL, c.list[0].facing) // unknown facing
        assertEquals(false, c.list[0].wide)
        assertEquals(99, c.list[0].number)
        assertEquals(CameraInfo("1", CameraFacing.FRONT, true, 2), c.list[1])
        assertEquals(false, c.switching)
        assertEquals(0, c.switches)
        assertNull(c.failedId) // not a string
        // At most MAX_CAMERAS entries.
        val many = (0 until 20).joinToString(",") { """{"id":"$it"}""" }
        assertEquals(Protocol.MAX_CAMERAS, decodeCams("""{"current":"0","list":[$many]}""")!!.list.size)
    }

    @Test
    fun oldPeersIgnoreTheNewMessage() {
        // An unknown type is Unknown for every receiver; "camera" without brightness stays ignored too.
        assertEquals(Message.Unknown("camera"), Protocol.decode("""{"type":"camera","id":"1"}"""))
    }
}
