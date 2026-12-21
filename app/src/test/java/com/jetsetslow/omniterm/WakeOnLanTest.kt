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

    // ── The MAC lookup a host's Wake-on-LAN setup runs over SSH ──

    private val ipAddr = """
        1: lo    inet 127.0.0.1/8 scope host lo\       valid_lft forever preferred_lft forever
        2: eth0    inet 192.168.1.20/24 brd 192.168.1.255 scope global dynamic eth0\       valid_lft 86350sec preferred_lft 86350sec
        3: wlan0    inet 192.168.1.21/24 brd 192.168.1.255 scope global wlan0\       valid_lft forever preferred_lft forever
        4: br0    inet 192.168.1.30/24 brd 192.168.1.255 scope global br0\       valid_lft forever preferred_lft forever
        5: eth0.10@eth0    inet 192.168.10.2/24 brd 192.168.10.255 scope global eth0.10\       valid_lft forever preferred_lft forever
        6: eth9    inet 192.168.1.2/24 brd 192.168.1.255 scope global eth9\       valid_lft forever preferred_lft forever
    """.trimIndent()

    private val ipLink = """
        1: lo: <LOOPBACK,UP,LOWER_UP> mtu 65536 qdisc noqueue state UNKNOWN mode DEFAULT group default qlen 1000\    link/loopback 00:00:00:00:00:00 brd 00:00:00:00:00:00
        2: eth0: <BROADCAST,MULTICAST,UP,LOWER_UP> mtu 1500 qdisc fq_codel state UP mode DEFAULT group default qlen 1000\    link/ether 00:11:22:33:44:55 brd ff:ff:ff:ff:ff:ff
        3: wlan0: <BROADCAST,MULTICAST,UP,LOWER_UP> mtu 1500 qdisc noqueue state UP mode DORMANT group default qlen 1000\    link/ether aa:bb:cc:dd:ee:ff brd ff:ff:ff:ff:ff:ff
        4: br0: <BROADCAST,MULTICAST,UP,LOWER_UP> mtu 1500 qdisc noqueue state UP mode DEFAULT group default qlen 1000\    link/ether 02:42:ac:11:00:02 brd ff:ff:ff:ff:ff:ff
        5: eth0.10@eth0: <BROADCAST,MULTICAST,UP,LOWER_UP> mtu 1500 qdisc noqueue state UP mode DEFAULT group default qlen 1000\    link/ether 66:77:88:99:aa:bb brd ff:ff:ff:ff:ff:ff
    """.trimIndent()

    @Test
    fun linuxAddressListFindsOnlyTheInterfaceCarryingTheExactAddress() {
        // Several interfaces are up; the match is exact (192.168.1.2 is not 192.168.1.20).
        assertEquals(listOf("eth0"), WakeOnLan.linuxInterfaces(ipAddr, "192.168.1.20"))
        assertEquals(listOf("wlan0"), WakeOnLan.linuxInterfaces(ipAddr, "192.168.1.21"))
        assertEquals(listOf("eth9"), WakeOnLan.linuxInterfaces(ipAddr, "192.168.1.2"))
        assertEquals(emptyList<String>(), WakeOnLan.linuxInterfaces(ipAddr, "192.168.1.22"))
        assertEquals(emptyList<String>(), WakeOnLan.linuxInterfaces(ipAddr, "10.9.9.9"))
    }

    @Test
    fun linuxLinkListGivesTheMacOfABridgeOrVlanByName() {
        assertEquals(listOf("00:11:22:33:44:55"), WakeOnLan.linuxLinkMacs(ipLink, listOf("eth0")))
        // A bridge's own link address, and a VLAN's name as `ip` prints it (eth0.10@eth0).
        assertEquals(listOf("02:42:ac:11:00:02"), WakeOnLan.linuxLinkMacs(ipLink, listOf("br0")))
        assertEquals(listOf("66:77:88:99:aa:bb"), WakeOnLan.linuxLinkMacs(ipLink, listOf("eth0.10")))
        assertEquals(emptyList<String>(), WakeOnLan.linuxLinkMacs(ipLink, listOf("eth9")))
    }

    private val ifconfigOut = """
        |lo0: flags=8049<UP,LOOPBACK,RUNNING,MULTICAST> mtu 16384
        |	options=1203<RXCSUM,TXCSUM,TXSTATUS,SW_TIMESTAMP>
        |	inet 127.0.0.1 netmask 0xff000000
        |	inet6 ::1 prefixlen 128
        |	inet6 fe80::1%lo0 prefixlen 64 scopeid 0x1
        |	nd6 options=201<PERFORMNUD,DAD>
        |gif0: flags=8010<POINTOPOINT,MULTICAST> mtu 1280
        |en0: flags=8863<UP,BROADCAST,SMART,RUNNING,SIMPLEX,MULTICAST> mtu 1500
        |	ether a4:83:e7:11:22:33
        |	inet6 fe80::1c2b:3c4d:5e6f:7081%en0 prefixlen 64 secured scopeid 0x4
        |	inet 192.168.1.20 netmask 0xffffff00 broadcast 192.168.1.255
        |	nd6 options=201<PERFORMNUD,DAD>
        |	media: autoselect
        |	status: active
        |en1: flags=8863<UP,BROADCAST,SMART,RUNNING,SIMPLEX,MULTICAST> mtu 1500
        |	ether a4:83:e7:11:22:44
        |	inet 192.168.1.21 netmask 0xffffff00 broadcast 192.168.1.255
    """.trimMargin()

    @Test
    fun ifconfigTakesTheEtherOfTheBlockThatCarriesTheAddress() {
        assertEquals(listOf("a4:83:e7:11:22:33"), WakeOnLan.ifconfigMacs(ifconfigOut, "192.168.1.20"))
        // The second adapter has its own MAC: never the first block's.
        assertEquals(listOf("a4:83:e7:11:22:44"), WakeOnLan.ifconfigMacs(ifconfigOut, "192.168.1.21"))
        assertEquals(emptyList<String>(), WakeOnLan.ifconfigMacs(ifconfigOut, "10.0.0.1"))
    }

    @Test
    fun windowsPowershellMacLinesAreNormalisedAndJunkIsIgnored() {
        val out = """
            AA-BB-CC-DD-EE-FF
            Get-NetIPAddress : No matching MSFT_NetIPAddress objects found.
            12-22-33-44-55-66
        """.trimIndent()
        assertEquals(listOf("aa:bb:cc:dd:ee:ff", "12:22:33:44:55:66"), WakeOnLan.powershellMacs(out))
        assertEquals(emptyList<String>(), WakeOnLan.powershellMacs(""))
    }

    private val ipconfigOut = """
        Windows IP Configuration

           Host Name . . . . . . . . . . . . : DESKTOP-ABC
           Node Type . . . . . . . . . . . . : Hybrid

        Ethernet adapter Ethernet:

           Connection-specific DNS Suffix  . :
           Description . . . . . . . . . . . : Realtek PCIe GbE Family Controller
           Physical Address. . . . . . . . . : AA-BB-CC-DD-EE-FF
           DHCP Enabled. . . . . . . . . . . : Yes
           IPv4 Address. . . . . . . . . . . : 192.168.1.20(Preferred)
           Subnet Mask . . . . . . . . . . . : 255.255.255.0

        Wireless LAN adapter Wi-Fi:

           Physical Address. . . . . . . . . : 12-22-33-44-55-66
           IPv4 Address. . . . . . . . . . . : 192.168.1.50(Preferred)
           Subnet Mask . . . . . . . . . . . : 255.255.255.0
    """.trimIndent()

    @Test
    fun ipconfigTakesThePhysicalAddressOfTheAdapterCarryingTheAddress() {
        assertEquals(listOf("aa:bb:cc:dd:ee:ff"), WakeOnLan.ipconfigMacs(ipconfigOut, "192.168.1.20"))
        assertEquals(listOf("12:22:33:44:55:66"), WakeOnLan.ipconfigMacs(ipconfigOut, "192.168.1.50"))
        assertEquals(emptyList<String>(), WakeOnLan.ipconfigMacs(ipconfigOut, "10.0.0.1"))
    }

    @Test
    fun aMacIsStoredLowercaseColonSeparatedAndAnUnusableOneIsDropped() {
        assertEquals("aa:bb:cc:dd:ee:ff", WakeOnLan.normaliseMac("AA-BB-CC-DD-EE-FF"))
        assertEquals("00:11:22:33:44:55", WakeOnLan.normaliseMac("00:11:22:33:44:55\n"))
        assertNull(WakeOnLan.normaliseMac("not-a-mac"))
        // An all-zero address is no adapter's address.
        assertNull(WakeOnLan.normaliseMac("00:00:00:00:00:00"))
        assertNull(WakeOnLan.normaliseMac(""))
    }

    @Test
    fun aMulticastBroadcastOrZeroMacIsNeverTakenForAnAdapter() {
        assertNull(WakeOnLan.normaliseMac("ff:ff:ff:ff:ff:ff"))
        assertNull(WakeOnLan.normaliseMac("FF-FF-FF-FF-FF-FF"))
        assertNull(WakeOnLan.normaliseMac("01:00:5e:00:00:fb"))
        assertNull(WakeOnLan.normaliseMac("33-33-00-00-00-01"))
        assertEquals("02:42:ac:11:00:02", WakeOnLan.normaliseMac("02-42-AC-11-00-02"))
        assertEquals(emptyList<String>(), WakeOnLan.powershellMacs("FF-FF-FF-FF-FF-FF\n00-00-00-00-00-00\nodd \u0000 output\n"))
    }

    @Test
    fun linuxAddressListReadsIpv6AndDropsUnsafeInterfaceNames() {
        val out = """
            2: eth0    inet 192.168.1.20/24 brd 192.168.1.255 scope global eth0\       valid_lft forever preferred_lft forever
            2: eth0    inet6 fd00::20/64 scope global \       valid_lft forever preferred_lft forever
            7: ev;il$(id)    inet 192.168.1.20/24 scope global x
            8: ../../etc/passwd    inet 192.168.1.20/24 scope global x
            garbage
            inet
        """.trimIndent()
        assertEquals(listOf("eth0"), WakeOnLan.linuxInterfaces(out, "192.168.1.20"))
        assertEquals(listOf("eth0"), WakeOnLan.linuxInterfaces(out, "FD00::20"))
        assertEquals(emptyList<String>(), WakeOnLan.linuxInterfaces("", "192.168.1.20"))
    }

    @Test
    fun ifconfigNeverPairsOneBlocksEtherWithAnotherBlocksAddress() {
        // en2 has an address but no ether line, and en3 an ether but a different address.
        val out = "en2: flags=1 mtu 1500\n\tinet 10.0.0.2 netmask 0xff000000\nen3: flags=1 mtu 1500\n\tether 02:00:00:00:00:03\n\tinet 10.0.0.3 netmask 0xff000000\n"
        assertEquals(emptyList<String>(), WakeOnLan.ifconfigMacs(out, "10.0.0.2"))
        assertEquals(listOf("02:00:00:00:00:03"), WakeOnLan.ifconfigMacs(out, "10.0.0.3"))
    }

    @Test
    fun ipconfigReadsALocalizedWindowsAndASecondAddressOnTheSameAdapter() {
        val german = """
            Windows-IP-Konfiguration

               Hostname  . . . . . . . . . . . . : PC1

            Ethernet-Adapter Ethernet:

               Beschreibung. . . . . . . . . . . : Intel(R) Ethernet
               Physische Adresse . . . . . . . . : AA-BB-CC-DD-EE-FF
               DHCPv6-Client-DUID. . . . . . . . : 00-01-00-01-2A-3B-4C-5D-AA-BB-CC-DD-EE-FF
               IPv6-Adresse. . . . . . . . . . . : fd00::20(Bevorzugt)
               IPv4-Adresse  . . . . . . . . . . : 192.168.1.20(Bevorzugt)
                                                   192.168.1.30(Bevorzugt)

            Ethernet-Adapter vEthernet (WSL):

               Physische Adresse . . . . . . . . : 00-15-5D-01-02-03
               IPv4-Adresse  . . . . . . . . . . : 172.20.0.1(Bevorzugt)
        """.trimIndent()
        assertEquals(listOf("aa:bb:cc:dd:ee:ff"), WakeOnLan.ipconfigMacs(german, "192.168.1.30"))
        assertEquals(listOf("aa:bb:cc:dd:ee:ff"), WakeOnLan.ipconfigMacs(german, "fd00::20"))
        assertEquals(listOf("00:15:5d:01:02:03"), WakeOnLan.ipconfigMacs(german, "172.20.0.1"))
        assertEquals(emptyList<String>(), WakeOnLan.ipconfigMacs("Ethernet adapter X:\n\n   Physical Address. : zz\n", "1.2.3.4"))
    }
}
