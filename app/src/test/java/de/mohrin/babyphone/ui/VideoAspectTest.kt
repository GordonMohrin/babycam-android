package de.mohrin.babyphone.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class VideoAspectTest {
    @Test
    fun aspectFollowsTheReceivedPicture() {
        assertEquals(4f / 3f, videoAspect(640, 480), 1e-6f)
        assertEquals(16f / 9f, videoAspect(1280, 720), 1e-6f)
        assertEquals(4f / 3f, videoAspect(0, 0), 1e-6f) // unknown
        assertEquals(4f / 3f, videoAspect(-1, 480), 1e-6f)
        assertEquals(0.75f, videoAspect(480, 640), 1e-6f) // an old baby unit may still send portrait
        assertEquals(4f, videoAspect(10_000, 10), 1e-6f) // clamped
    }
}
