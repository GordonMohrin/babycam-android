package de.mohrin.babyphone.util

import de.mohrin.babyphone.ui.parseHostPort
import org.junit.Assert.assertEquals
import org.junit.Test

class BackoffTest {
    @Test
    fun growsToCapAndResets() {
        val b = Backoff(1_000, 10_000)
        assertEquals(listOf(1_000L, 2_000L, 4_000L, 8_000L, 10_000L, 10_000L), List(6) { b.next() })
        b.reset()
        assertEquals(1_000L, b.next())
    }

    @Test
    fun parsesManualAddress() {
        assertEquals("192.168.1.20" to 47900, parseHostPort(" 192.168.1.20 "))
        assertEquals("192.168.1.20" to 5000, parseHostPort("192.168.1.20:5000"))
        assertEquals("10.0.2.16" to 47900, parseHostPort("10.0.2.16:99999"))
    }
}
