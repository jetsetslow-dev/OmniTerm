package com.jetsetslow.omniterm.data

import com.google.common.truth.Truth.assertThat
import com.jetsetslow.omniterm.data.LanNetwork.Kind
import com.jetsetslow.omniterm.data.LanNetwork.Link
import com.jetsetslow.omniterm.data.LanNetwork.Scope
import org.junit.Test

/**
 * What Host Scan and the share scan sweep: the Wi-Fi or Ethernet network the phone is on, at its
 * real prefix length. Host Scan used to take the first IPv4 interface and assume a /24, so with
 * mobile data listed first it swept the carrier's network, and on a /23 it missed half the LAN.
 */
class LanNetworkTest {
    private fun subnet(scope: Scope): Scope.Subnet {
        assertThat(scope).isInstanceOf(Scope.Subnet::class.java)
        return scope as Scope.Subnet
    }

    @Test
    fun theWiFiTheAppIsOnIsSweptAtItsRealPrefixNotTheFirstInterfaceAsA24() {
        val links = listOf(
            Link(Kind.CELLULAR, "10.20.30.40", 24),
            Link(Kind.VPN, "10.8.0.2", 24),
            Link(Kind.WIFI, "192.168.4.20", 23, active = true),
        )
        val wifi = subnet(LanNetwork.scope(links))
        assertThat(wifi.cidr).isEqualTo("192.168.4.0/23")
        assertThat(wifi.address).isEqualTo("192.168.4.20")
        assertThat(wifi.hosts).hasSize(510)
        assertThat(wifi.hosts.first()).isEqualTo("192.168.4.1")
        assertThat(wifi.hosts).contains("192.168.5.7")
        assertThat(wifi.hosts.last()).isEqualTo("192.168.5.254")
        assertThat(wifi.hosts).containsNoneOf("192.168.4.0", "192.168.5.255")
    }

    @Test
    fun ethernetCountsAndTheActiveNetworkWinsOverAnotherLan() {
        val links = listOf(Link(Kind.WIFI, "192.168.1.9", 24), Link(Kind.ETHERNET, "172.16.8.3", 22, active = true))
        val lan = subnet(LanNetwork.scope(links))
        assertThat(lan.cidr).isEqualTo("172.16.8.0/22")
        assertThat(lan.hosts).hasSize(1022)
        // Not routed over either (another app's VPN is): still the phone's own LAN, never the VPN.
        val behindVpn = listOf(Link(Kind.VPN, "10.8.0.2", 24, active = true), Link(Kind.WIFI, "192.168.1.9", 24))
        assertThat(subnet(LanNetwork.scope(behindVpn)).cidr).isEqualTo("192.168.1.0/24")
    }

    @Test
    fun mobileDataAndVpnAloneAreNeverSwept() {
        val refused = LanNetwork.scope(listOf(Link(Kind.CELLULAR, "10.20.30.40", 24, active = true), Link(Kind.VPN, "10.8.0.2", 24)))
        assertThat(refused).isEqualTo(Scope.Refused(LanNetwork.NO_LAN))
        assertThat(LanNetwork.scope(emptyList())).isEqualTo(Scope.Refused(LanNetwork.NO_LAN))
    }

    @Test
    fun aNetworkWiderThanA22IsRefusedWithTheReason() {
        assertThat(subnet(LanNetwork.subnet("10.1.2.3", 22)).hosts).hasSize(1022)
        val wide = LanNetwork.scope(listOf(Link(Kind.WIFI, "10.1.2.3", 16, active = true)))
        assertThat(wide).isEqualTo(
            Scope.Refused("This network is a /16 (65,536 addresses), wider than the /22 (1,022 addresses) a scan covers, so it was not scanned."),
        )
        assertThat(LanNetwork.subnet("10.1.2.3", 21)).isInstanceOf(Scope.Refused::class.java)
        assertThat(subnet(LanNetwork.subnet("10.1.2.3", 30)).hosts).containsExactly("10.1.2.1", "10.1.2.2").inOrder()
        assertThat(LanNetwork.subnet("10.1.2.3", 31)).isInstanceOf(Scope.Refused::class.java)
    }

    @Test
    fun aTypedShareScanTargetIsOneAddressOrASubnetFromA22ToA30() {
        val links = listOf(Link(Kind.WIFI, "192.168.4.20", 23, active = true))
        assertThat(subnet(LanNetwork.targets("", links)).cidr).isEqualTo("192.168.4.0/23")
        assertThat(subnet(LanNetwork.targets("10.0.0.5", links)).hosts).containsExactly("10.0.0.5")
        assertThat(subnet(LanNetwork.targets(" 192.168.9.77/24 ", links)).hosts).hasSize(254)
        assertThat(subnet(LanNetwork.targets("192.168.8.0/23", links)).hosts).hasSize(510)
        assertThat(LanNetwork.targets("10.0.0.0/16", links)).isInstanceOf(Scope.Refused::class.java)
        assertThat(LanNetwork.targets("nas.local/24", links)).isInstanceOf(Scope.Refused::class.java)
        assertThat(LanNetwork.targets("300.1.1.1", links)).isInstanceOf(Scope.Refused::class.java)
    }

    @Test
    fun broadcastAndMembershipComeFromTheRealPrefix() {
        assertThat(LanNetwork.isIpv4Address("192.168.1.255")).isTrue()
        assertThat(LanNetwork.isIpv4Address("192.168.1.300")).isFalse()
        assertThat(LanNetwork.isIpv4Address("nas.lan")).isFalse()
        assertThat(LanNetwork.broadcastAddress("192.168.4.20", 23)).isEqualTo("192.168.5.255")
        assertThat(LanNetwork.broadcastAddress("192.168.4.20", 24)).isEqualTo("192.168.4.255")
        assertThat(LanNetwork.broadcastAddress("10.1.2.3", 16)).isEqualTo("10.1.255.255")
        assertThat(LanNetwork.broadcastAddress("nas.lan", 24)).isNull()
        assertThat(LanNetwork.broadcastAddress("192.168.4.20", 33)).isNull()
        assertThat(LanNetwork.broadcastForCidr("192.168.4.0/23")).isEqualTo("192.168.5.255")
        assertThat(LanNetwork.broadcastForCidr("192.168.4.0")).isNull()
        assertThat(LanNetwork.contains("192.168.4.0/23", "192.168.5.7")).isTrue()
        assertThat(LanNetwork.contains("192.168.4.0/23", "192.168.6.7")).isFalse()
        assertThat(LanNetwork.contains("192.168.4.0/23", "2001:db8::1")).isFalse()
    }
}
