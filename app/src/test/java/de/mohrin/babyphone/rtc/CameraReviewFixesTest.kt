package de.mohrin.babyphone.rtc

import de.mohrin.babyphone.parent.Supervisor
import de.mohrin.babyphone.protocol.BabyCameras
import de.mohrin.babyphone.protocol.BabyStatus
import de.mohrin.babyphone.protocol.CameraFacing
import de.mohrin.babyphone.protocol.CameraInfo
import de.mohrin.babyphone.protocol.Message
import de.mohrin.babyphone.protocol.Protocol
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Review fixes of the camera switch (0.2.4). */
class CameraReviewFixesTest {
    private val back = CameraInfo("0", CameraFacing.BACK)
    private val front = CameraInfo("1", CameraFacing.FRONT)
    private val frontWide = CameraInfo("2", CameraFacing.FRONT, wide = true)
    private val list = listOf(back, front, frontWide)

    @Test
    fun startFallbackIsTheLastGoodCamera() {
        // Chosen camera never delivered a picture: the last good one is the fall-back.
        assertEquals("1", CameraChoice.startFallback("2", "1", list))
        // The chosen camera is the good one: nothing to fall back to.
        assertNull(CameraChoice.startFallback("1", "1", list))
        // No good camera known: the default (back) one, unless that is the chosen one.
        assertEquals("0", CameraChoice.startFallback("2", null, list))
        assertNull(CameraChoice.startFallback("0", null, list))
        // A good camera that no longer exists counts as unknown.
        assertEquals("0", CameraChoice.startFallback("2", "9", list))
        assertNull(CameraChoice.startFallback(null, "1", list))
        assertNull(CameraChoice.startFallback("0", null, emptyList()))
    }

    @Test
    fun wireListIsCappedButKeepsTheCurrentCamera() {
        val many = (0 until 11).map { CameraInfo("$it", if (it % 2 == 0) CameraFacing.BACK else CameraFacing.FRONT) }
        assertEquals(list, CameraCatalog.forWire(list, "2", 8))
        val head = CameraCatalog.forWire(many, "3", 8)
        assertEquals((0 until 8).map { "$it" }, head.map { it.id })
        val withCurrent = CameraCatalog.forWire(many, "10", 8)
        assertEquals(8, withCurrent.size)
        assertEquals(listOf("0", "1", "2", "3", "4", "5", "6", "10"), withCurrent.map { it.id })
        assertEquals(8, CameraCatalog.forWire(many, "unknown", 8).size)
        assertTrue(CameraCatalog.forWire(many, "1", 0).isEmpty())
    }

    @Test
    fun wireListSurvivesTheParentsDecoder() {
        val many = (0 until 11).map { CameraInfo("cam$it", CameraFacing.BACK, number = it + 1) }
        val cams = BabyCameras(current = "cam10", list = CameraCatalog.forWire(many, "cam10", Protocol.MAX_CAMERAS))
        val st = (Protocol.decode(Protocol.encode(Message.Status(BabyStatus(batteryPercent = 1, cameras = cams)))) as Message.Status).status
        val decoded = st.cameras!!
        assertTrue(decoded.list.any { it.id == decoded.current })
    }

    @Test
    fun camera1NamesFitTheIdLimit() {
        val name = "Camera 0, Facing back, Orientation 90"
        assertEquals(Message.CameraSelect(name), Protocol.decode(Protocol.encode(Message.CameraSelect(name))))
        val cams = BabyCameras(current = name, list = listOf(CameraInfo(name, CameraFacing.BACK), CameraInfo("Camera 1, Facing front, Orientation 270", CameraFacing.FRONT)))
        val st = (Protocol.decode(Protocol.encode(Message.Status(BabyStatus(batteryPercent = 1, cameras = cams)))) as Message.Status).status
        assertEquals(cams, st.cameras)
        // The baby resolves the parent's id exactly.
        assertEquals(name, CameraChoice.parseRequest(name, null, cams.list)?.id)
    }

    @Test
    fun nextIsSentAsIsAndResolvedFromTheBabysCurrentCamera() {
        assertEquals(Message.CameraSelect("next"), Protocol.decode("""{"type":"camera_select","id":"next"}"""))
        // Two quick "next" requests on the baby: A -> B -> C (each resolved from the camera in use).
        val first = CameraChoice.parseRequest("next", "0", list)!!
        val second = CameraChoice.parseRequest("next", first.id, list)!!
        assertEquals(listOf("1", "2"), listOf(first.id, second.id))
    }

    @Test
    fun staleTimeIsLongerWhileTheBabySwitchesCameras() {
        assertEquals(2_000L, Supervisor.cameraSwitchStaleMs(2_000L, switching = false))
        assertEquals(Supervisor.CAMERA_SWITCH_STALE_MS, Supervisor.cameraSwitchStaleMs(2_000L, switching = true))
        // A longer low-light value is kept.
        assertEquals(20_000L, Supervisor.cameraSwitchStaleMs(20_000L, switching = true))
        // 3 x the stale time is far beyond the old camera's close + 5 s first-frame timeout + revert.
        assertTrue(Supervisor.CAMERA_SWITCH_STALE_MS * 3 > 5_000L + 3_000L + 3_000L)
    }
}
