package de.mohrin.babyphone.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NetworkWatchTest {
    private val v4 = "fe80::1/64,10.0.2.16/24"

    @Test
    fun noPreviousListReportsNothing() {
        assertNull(NetworkWatch.classifyAddressChange("", v4))
    }

    @Test
    fun sameAddressesInOtherOrderReportNothing() {
        assertNull(NetworkWatch.classifyAddressChange(v4, "10.0.2.16/24,fe80::1/64"))
    }

    @Test
    fun ipv6AddedAfterIpv4IsOnlyAnAddition() {
        // Seen on the emulator a moment after Wi-Fi came back: must not tear down a fresh connection.
        assertEquals(
            NetworkWatch.REASON_ADDRESSES_ADDED,
            NetworkWatch.classifyAddressChange(v4, "$v4,fec0::2/64,fec0::3/64"),
        )
    }

    @Test
    fun replacedIpv4IsAChange() {
        assertEquals(
            NetworkWatch.REASON_ADDRESSES_CHANGED,
            NetworkWatch.classifyAddressChange(v4, "fe80::1/64,192.168.1.20/24"),
        )
    }

    @Test
    fun removedAddressIsAChange() {
        assertEquals(NetworkWatch.REASON_ADDRESSES_CHANGED, NetworkWatch.classifyAddressChange(v4, "fe80::1/64"))
    }
}
