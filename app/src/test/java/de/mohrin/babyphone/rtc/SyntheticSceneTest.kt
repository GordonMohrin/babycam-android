package de.mohrin.babyphone.rtc

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class SyntheticSceneTest {
    private var now = 1_000_000_000L

    @Before
    fun setUp() {
        SyntheticScene.clockNs = { now }
        SyntheticScene.reset()
    }

    @After
    fun tearDown() {
        SyntheticScene.reset()
        SyntheticScene.clockNs = { System.nanoTime() }
    }

    @Test
    fun scenesParse() {
        assertEquals("ok scene still", SyntheticScene.command("scene still"))
        assertEquals(SyntheticScene.Mode.STILL, SyntheticScene.snapshot().mode)
        assertEquals("ok scene stillClock", SyntheticScene.setScene("stillClock"))
        assertEquals("ok scene stillClock", SyntheticScene.command("scene still clock"))
        assertEquals("ok scene normal", SyntheticScene.command("SCENE Normal"))
        assertTrue(SyntheticScene.command("scene dark").startsWith("error"))
        assertEquals(SyntheticScene.Mode.NORMAL, SyntheticScene.snapshot().mode)
    }

    @Test
    fun moveRunsForItsDurationThenEnds() {
        assertTrue(SyntheticScene.command("move 0.4 0.4 0.2 0.2").startsWith("ok move"))
        now += 3_900_000_000L
        val s = SyntheticScene.snapshot()
        assertEquals(SyntheticScene.Rect(0.4, 0.4, 0.2, 0.2), s.move)
        assertEquals(3.9, s.moveT, 1e-9)
        now += 200_000_000L
        assertNull(SyntheticScene.snapshot().move)
        assertTrue(SyntheticScene.command("move 0 0 1 1 30").startsWith("ok"))
    }

    @Test
    fun moveRejectsBadInput() {
        for (c in listOf("move", "move 0.1 0.1 0.2", "move 0.9 0.1 0.2 0.2", "move 0.1 0.1 0 0.2", "move a b c d", "move 0 0 0.5 0.5 0.5", "move 0 0 0.5 0.5 31")) {
            assertTrue(c, SyntheticScene.command(c).startsWith("error"))
        }
        assertNull(SyntheticScene.snapshot().move)
    }

    @Test
    fun flashFreezeAndReset() {
        assertEquals("ok flash x1.8 for 2.0 s", SyntheticScene.command("flash"))
        assertTrue(SyntheticScene.snapshot().flashing)
        now += 2_100_000_000L
        assertFalse(SyntheticScene.snapshot().flashing)
        assertTrue(SyntheticScene.command("flash 0.1").startsWith("error"))
        assertEquals("ok freeze", SyntheticScene.command("freeze"))
        assertTrue(SyntheticScene.snapshot().frozen)
        assertEquals("scene=normal moving=0 flash=0 frozen=1", SyntheticScene.stats())
        assertEquals("ok unfreeze", SyntheticScene.command("unfreeze"))
        SyntheticScene.command("scene still")
        SyntheticScene.command("freeze")
        SyntheticScene.command("reset")
        assertEquals("scene=normal moving=0 flash=0 frozen=0", SyntheticScene.stats())
        assertTrue(SyntheticScene.command("jump").startsWith("error"))
    }

    @Test
    fun squareStaysInsideRect() {
        val r = SyntheticScene.Rect(0.4, 0.4, 0.2, 0.2)
        var t = 0.0
        while (t < 5.0) {
            val (left, top, side) = SyntheticScene.moveSquare(r, t, 640, 480).toList()
            assertEquals(48, side) // 0.5 * min(128, 96)
            assertTrue(left >= 256 && left + side <= 384)
            assertTrue(top >= 192 && top + side <= 288)
            t += 0.05
        }
    }

    @Test
    fun displayMapFollowsFrameRotation() {
        val stride = 1000
        // 0: identity.
        DisplayMap(640, 480, 0).let {
            assertEquals(640, it.dw)
            assertEquals(5 * stride + 10, it.index(10, 5, stride))
        }
        // 180: the parent shows the buffer upside down, so display top-left = buffer bottom-right.
        DisplayMap(640, 480, 180).let {
            assertEquals(479 * stride + 639, it.index(0, 0, stride))
            assertEquals(0, it.index(639, 479, stride))
        }
        // 90 clockwise: display is 480 x 640; display top-right = buffer top-left.
        DisplayMap(640, 480, 90).let {
            assertEquals(480, it.dw)
            assertEquals(640, it.dh)
            assertEquals(0, it.index(479, 0, stride))
            assertEquals(479 * stride, it.index(0, 0, stride))
        }
        // 270: display bottom-left = buffer top-left.
        DisplayMap(640, 480, 270).let {
            assertEquals(0, it.index(0, 639, stride))
            assertEquals(639, it.index(0, 0, stride))
        }
        assertEquals(-1, DisplayMap(640, 480, 0).index(640, 0, stride))
    }
}
