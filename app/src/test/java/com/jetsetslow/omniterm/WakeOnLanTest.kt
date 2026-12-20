package com.jetsetslow.omniterm

import com.jetsetslow.omniterm.ui.UiText
import com.jetsetslow.omniterm.ui.WakeOnLan
import com.jetsetslow.omniterm.ui.wolTargetError
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/** The magic-packet bytes and broadcast derivation Wake-on-LAN sends and prefills. */
class WakeOnLanTest {
    private val macBytes = byteArrayOf(0x00, 0x11, 0x22, 0x33, 0x44, 0x55)

    @Test
    fun packetIsSixSyncBytesThenTheMacSixteenTimes() {
        val packet = WakeOnLan.packet("00:11:22:33:44:55")!!
        assertEquals(102, packet.size)
        assertArrayEquals(ByteArray(6) { 0xff.toByte() }, packet.copyOfRange(0, 6))
        for (repeat in 0 until 16) {
            assertArrayEquals(macBytes, packet.copyOfRange(6 + repeat * 6, 12 + repeat * 6))
        }
    }

    @Test
    fun packetAppendsASixByteSecureOnPassword() {
        val packet = WakeOnLan.packet("00-11-22-33-44-55", "A1:B2:C3:D4:E5:F6")!!
        assertEquals(108, packet.size)
        assertArrayEquals(byteArrayOf(0xa1.toByte(), 0xb2.toByte(), 0xc3.toByte(), 0xd4.toByte(), 0xe5.toByte(), 0xf6.toByte()), packet.copyOfRange(102, 108))
        // The stored twelve-digit form builds the same packet.
        assertArrayEquals(packet, WakeOnLan.packet("00:11:22:33:44:55", "a1b2c3d4e5f6"))
    }

    @Test
    fun invalidMacOrPasswordBuildsNoPacket() {
        assertNull(WakeOnLan.packet("00:11:22:33:44"))
        assertNull(WakeOnLan.packet("zz:11:22:33:44:55"))
        assertNull(WakeOnLan.packet(""))
        assertNull(WakeOnLan.packet("00:11:22:33:44:55", "a1b2"))
        assertNull(WakeOnLan.packet("00:11:22:33:44:55", "a1b2c3d4e5fg"))
    }

    @Test
    fun secureOnPasswordNormalizesToTwelveLowercaseHexDigits() {
        assertEquals("a1b2c3d4e5f6", WakeOnLan.normalizeSecureOn("A1:B2-C3-D4-E5-F6"))
        assertEquals("a1b2c3d4e5f6", WakeOnLan.normalizeSecureOn("A1B2C3D4E5F6"))
        assertNull(WakeOnLan.normalizeSecureOn(""))
        assertNull(WakeOnLan.normalizeSecureOn("a1b2"))
    }

    @Test
    fun directedBroadcastUsesTheSubnetPrefixNotAnAssumedSlash24() {
        assertEquals("192.168.1.255", WakeOnLan.directedBroadcast("192.168.1.42"))
        assertEquals("192.168.5.255", WakeOnLan.directedBroadcast("192.168.4.9", prefixLength = 23))
        assertEquals("10.255.255.255", WakeOnLan.directedBroadcast("10.1.2.3", prefixLength = 8))
        assertEquals("192.168.1.3", WakeOnLan.directedBroadcast("192.168.1.2", prefixLength = 30))
        assertEquals("192.168.1.42", WakeOnLan.directedBroadcast("192.168.1.42", prefixLength = 32))
    }

    @Test
    fun directedBroadcastNeverFabricatesA255ForIpv6OrGarbage() {
        // IPv6 has no broadcast: the address itself (a unicast packet to the host).
        assertEquals("fe80::1", WakeOnLan.directedBroadcast("fe80::1"))
        assertEquals("2001:db8::5", WakeOnLan.directedBroadcast("[2001:db8::5]"))
        assertNull(WakeOnLan.directedBroadcast("not-an-address"))
        assertNull(WakeOnLan.directedBroadcast("999.1.1.1"))
        assertNull(WakeOnLan.directedBroadcast(""))
        assertNull(WakeOnLan.directedBroadcast("192.168.1.1", prefixLength = 33))
    }

    @Test
    fun wolTargetErrorNamesTheFirstProblemInFieldOrder() {
        assertEquals(UiText.Res(R.string.validation_wol_name), wolTargetError("", "00:11:22:33:44:55", "192.168.1.255", 9, ""))
        assertEquals(UiText.Res(R.string.validation_wol_mac), wolTargetError("pc", "bad", "192.168.1.255", 9, ""))
        assertNotNull(wolTargetError("pc", "00:11:22:33:44:55", "", 9, ""))
        assertEquals(UiText.Res(R.string.validation_wol_broadcast), wolTargetError("pc", "00:11:22:33:44:55", "nas.lan", 9, ""))
        assertEquals(UiText.Res(R.string.validation_wol_port), wolTargetError("pc", "00:11:22:33:44:55", "192.168.1.255", 0, ""))
        assertEquals(UiText.Res(R.string.validation_wol_secure_on), wolTargetError("pc", "00:11:22:33:44:55", "192.168.1.255", 9, "a1b2"))
        assertNull(wolTargetError("pc", "00:11:22:33:44:55", "192.168.1.255", 9, ""))
        assertNull(wolTargetError("pc", "00:11:22:33:44:55", "192.168.1.255", 9, "a1b2c3d4e5f6"))
    }

    @Test
    fun wolTargetErrorAcceptsAnIpv6UnicastTargetAndRefusesLoopback() {
        // A scanned IPv6 host prefills its own address ([WakeOnLan.directedBroadcast] returns
        // it as itself) and must be saveable: the packet goes unicast to it.
        assertNull(wolTargetError("pc", "00:11:22:33:44:55", "2001:db8::5", 9, ""))
        assertNull(wolTargetError("pc", "00:11:22:33:44:55", "fe80::1", 9, ""))
        assertNotNull(wolTargetError("pc", "00:11:22:33:44:55", "127.0.0.1", 9, ""))
        assertNotNull(wolTargetError("pc", "00:11:22:33:44:55", "::1", 9, ""))
    }
}
