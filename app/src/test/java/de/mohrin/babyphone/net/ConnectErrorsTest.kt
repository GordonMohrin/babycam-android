package de.mohrin.babyphone.net

import de.mohrin.babyphone.diag.DiagBuffer
import de.mohrin.babyphone.diag.DiagEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ConnectErrorsTest {
    private val wifi = listOf(LocalAddress("192.168.178.63", 24))

    @Test
    fun refusedPortIsRecognised() {
        assertEquals(
            ConnectError.REFUSED,
            ConnectErrors.classifyConnect("ConnectException", "failed to connect to /192.168.178.61 (port 47900) after 4000ms: isConnected failed: ECONNREFUSED (Connection refused)", "192.168.178.61", wifi),
        )
    }

    @Test
    fun timeoutInOwnSubnetIsWrongAddressOrOff() {
        assertEquals(
            ConnectError.TIMEOUT,
            ConnectErrors.classifyConnect("SocketTimeoutException", "failed to connect to /192.168.178.99 (port 47900) after 4000ms", "192.168.178.99", wifi),
        )
        assertEquals(
            ConnectError.HOST_UNREACHABLE,
            ConnectErrors.classifyConnect("NoRouteToHostException", "failed to connect: EHOSTUNREACH (No route to host)", "192.168.178.99", wifi),
        )
    }

    @Test
    fun addressOutsideOurNetworkMeansDifferentWifi() {
        assertEquals(
            ConnectError.OTHER_NETWORK,
            ConnectErrors.classifyConnect("SocketTimeoutException", "after 4000ms", "10.0.2.17", wifi),
        )
        assertEquals(
            ConnectError.OTHER_NETWORK,
            ConnectErrors.classifyConnect("ConnectException", "EHOSTUNREACH (No route to host)", "192.168.1.20", wifi),
        )
    }

    @Test
    fun noLocalAddressMeansNoNetwork() {
        assertEquals(ConnectError.NO_NETWORK, ConnectErrors.classifyConnect("ConnectException", "ENETUNREACH (Network is unreachable)", "192.168.178.61", emptyList()))
        assertEquals(ConnectError.NO_NETWORK, ConnectErrors.classifyConnect("ConnectException", "ENETUNREACH", "192.168.178.61", wifi))
    }

    @Test
    fun invalidAddress() {
        assertEquals(ConnectError.INVALID_ADDRESS, ConnectErrors.classifyConnect("UnknownHostException", "nope", "foo.bar", wifi))
        assertEquals(ConnectError.INVALID_ADDRESS, ConnectErrors.classifyConnect("IllegalArgumentException", "port out of range", "x", wifi))
        assertEquals(ConnectError.OTHER, ConnectErrors.classifyConnect("IOException", "something", "192.168.178.61", wifi))
    }

    @Test
    fun byeReasonsAreClassified() {
        assertEquals(ConnectError.PROTOCOL_MISMATCH, ConnectErrors.classifyClose("peer said bye: unsupported_protocol"))
        assertEquals(ConnectError.PROTOCOL_MISMATCH, ConnectErrors.classifyClose("unsupported_protocol"))
        assertEquals(ConnectError.TOO_MANY_PARENTS, ConnectErrors.classifyClose("peer said bye: too_many_parents"))
        assertEquals(ConnectError.BABY_NOT_READY, ConnectErrors.classifyClose("peer said bye: not_ready"))
        assertEquals(ConnectError.BABY_STOPPED, ConnectErrors.classifyClose("peer said bye: stopped"))
        assertNull("our own stop is not an error", ConnectErrors.classifyClose("stopped"))
        // Our own not_ready close (this phone's WebRTC not ready) must not blame the baby unit.
        assertNull(ConnectErrors.classifyClose("not_ready"))
        assertNull(ConnectErrors.classifyClose("too_many_parents"))
        assertEquals(ConnectError.CONNECTION_LOST, ConnectErrors.classifyClose("timeout: no data from peer for 6 s"))
        assertEquals(ConnectError.CONNECTION_LOST, ConnectErrors.classifyClose("read failed: Connection reset"))
        assertNull(ConnectErrors.classifyClose("reconnect: no WebRTC audio for 5 s"))
    }

    @Test
    fun subnetMath() {
        assertTrue(ConnectErrors.sameSubnet("10.0.2.17", LocalAddress("10.0.2.16", 24)))
        assertFalse(ConnectErrors.sameSubnet("10.0.3.17", LocalAddress("10.0.2.16", 24)))
        assertTrue(ConnectErrors.sameSubnet("10.0.3.17", LocalAddress("10.0.2.16", 16)))
        assertTrue(ConnectErrors.sameSubnet("1.2.3.4", LocalAddress("10.0.2.16", 0)))
        assertFalse(ConnectErrors.sameSubnet("10.0.2.17", LocalAddress("10.0.2.16", 32)))
        assertFalse(ConnectErrors.isIpv4("256.1.1.1"))
        assertFalse(ConnectErrors.isIpv4("babyphone.local"))
        assertTrue(ConnectErrors.isIpv4("192.168.0.1"))
    }

    @Test
    fun diagBufferKeepsTheNewestEntries() {
        val b = DiagBuffer(3)
        for (i in 1..5) b.add(DiagEntry(i.toLong(), "T", "e$i"))
        assertEquals(listOf("e3", "e4", "e5"), b.snapshot().map { it.text })
        assertEquals(3, b.size())
        assertEquals("already formatted", DiagEntry(0, "", "already formatted").format())
        assertTrue(DiagEntry(1_000, "CONN", "x").format().endsWith("CONN   x"))
    }
}
