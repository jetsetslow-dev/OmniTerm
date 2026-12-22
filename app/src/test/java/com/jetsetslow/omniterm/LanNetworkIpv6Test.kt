package com.jetsetslow.omniterm

import com.jetsetslow.omniterm.data.LanNetwork
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LanNetworkIpv6Test {
    @Test
    fun compressedEmbeddedIpv4AndZonedAddressesExpandToEightGroups() {
        assertEquals(
            listOf(0x2001, 0xdb8, 0, 0, 0, 0xff00, 0x42, 0x8329),
            LanNetwork.ipv6Groups("2001:0db8:0000:0000:0000:ff00:0042:8329"),
        )
        assertEquals(
            listOf(0x2001, 0xdb8, 0, 0, 0, 0, 0, 1),
            LanNetwork.ipv6Groups("2001:db8::1"),
        )
        assertEquals(List(8) { 0 }, LanNetwork.ipv6Groups("::"))
        assertEquals(
            listOf(0, 0, 0, 0, 0, 0xffff, 0xc000, 0x0201),
            LanNetwork.ipv6Groups("::ffff:192.0.2.1"),
        )
        val zoned = listOf(0xfe80, 0, 0, 0, 0, 0, 0, 1)
        assertEquals(zoned, LanNetwork.ipv6Groups("fe80::1%wlan0"))
        assertEquals(zoned, LanNetwork.ipv6Groups("[fe80::1%wlan0]"))
    }

    @Test
    fun malformedGroupCountsDigitsAndCompressionAreRejected() {
        for (address in listOf(
            "1:2:3:4:5:6:7:8:9",
            "1:2:3:4:5:6:7::8",
            "2001:db8::12345",
            ":::",
            "2001::db8::1",
            "::ffff:192.0.2.300",
        )) {
            assertNull(address, LanNetwork.ipv6Groups(address))
        }
    }

    @Test
    fun theAddressPredicateAcceptsOnlyInputsWithEightParsedGroups() {
        assertTrue(LanNetwork.isIpv6Address("2001:db8::1"))
        assertTrue(LanNetwork.isIpv6Address("[fe80::1%wlan0]"))
        assertFalse(LanNetwork.isIpv6Address("192.0.2.1"))
        assertFalse(LanNetwork.isIpv6Address("2001:db8::12345"))
        assertFalse(LanNetwork.isIpv6Address(":::"))
    }
}
