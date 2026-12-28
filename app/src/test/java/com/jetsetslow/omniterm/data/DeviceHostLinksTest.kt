package com.jetsetslow.omniterm.data

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** What an SNMP device or Proxmox server linked to a saved host takes from it, and what stays its own. */
class DeviceHostLinksTest {
    private val host = ServerEntity(id = 5, name = "lab", host = "lab.invalid", port = 2222, username = "admin", authPassword = "fixture-host-secret", tunnelId = 3, tunnelHost = "100.64.0.9")
    private val device = SnmpDeviceEntity(id = 1, name = "switch", host = "old.invalid", port = 1161, community = "fixture-community", tunnelId = 8, hostId = 5)
    private val server = ProxmoxServerEntity(
        id = 2, name = "pve", host = "old.invalid", port = 8443, tokenId = "monitor@pve!phone", tokenSecret = "fixture-token", fingerprint = "AA:BB", tunnelId = 8, tunnelHost = "old.tail", hostId = 5,
    )

    @Test
    fun aLinkedEntryIsWrittenWithoutAnAddressOrTunnel() {
        assertThat(DeviceHostLinks.stored(device)).isEqualTo(device.copy(host = "", tunnelId = null))
        assertThat(DeviceHostLinks.stored(server)).isEqualTo(server.copy(host = "", tunnelId = null, tunnelHost = ""))
        assertThat(DeviceHostLinks.stored(device.copy(hostId = null))).isEqualTo(device.copy(hostId = null))
        assertThat(DeviceHostLinks.stored(server.copy(hostId = null))).isEqualTo(server.copy(hostId = null))
    }

    @Test
    fun itShowsTheHostsAddressAndTunnelAndKeepsItsPortCredentialsAndCertificate() {
        assertThat(DeviceHostLinks.shown(device, listOf(host))).isEqualTo(device.copy(host = "lab.invalid", tunnelId = 3))
        assertThat(DeviceHostLinks.shown(server, listOf(host))).isEqualTo(server.copy(host = "lab.invalid", tunnelId = 3, tunnelHost = "100.64.0.9"))
        val direct = DeviceHostLinks.shown(server, listOf(host.copy(tunnelId = null)))
        assertThat(direct).isEqualTo(server.copy(host = "lab.invalid", tunnelId = null, tunnelHost = ""))
    }

    @Test
    fun withItsHostGoneItShowsNoAddressAtAll() {
        assertThat(DeviceHostLinks.shown(device, emptyList()).host).isEmpty()
        assertThat(DeviceHostLinks.shown(server, emptyList()).host).isEmpty()
        assertThat(DeviceHostLinks.problem(5, emptyList())).isEqualTo(DeviceHostLinks.Problem.HOST_GONE)
    }

    @Test
    fun aHostReachedThroughAJumpHostOrProxyCannotCarryIt() {
        val jump = ServerEntity(id = 6, name = "bastion", host = "bastion.invalid", username = "admin")
        val behind = host.copy(proxyType = "ssh", proxyHost = "bastion.invalid", jumpHostId = 6)
        assertThat(DeviceHostLinks.problem(5, listOf(behind, jump))).isEqualTo(DeviceHostLinks.Problem.HOST_BEHIND_HOP)
        assertThat(DeviceHostLinks.problem(5, listOf(host.copy(proxyType = "socks5", proxyHost = "proxy.invalid", proxyPort = 1080)))).isEqualTo(DeviceHostLinks.Problem.HOST_BEHIND_HOP)
        assertThat(DeviceHostLinks.problem(5, listOf(host))).isNull()
        assertThat(DeviceHostLinks.problem(null, emptyList())).isNull()
    }

    @Test
    fun unlinkingKeepsWhatItShowed() {
        assertThat(DeviceHostLinks.unlinked(device, listOf(host))).isEqualTo(device.copy(host = "lab.invalid", tunnelId = 3, hostId = null))
        assertThat(DeviceHostLinks.unlinked(server, listOf(host))).isEqualTo(server.copy(host = "lab.invalid", tunnelId = 3, tunnelHost = "100.64.0.9", hostId = null))
        assertThat(DeviceHostLinks.unlinked(server, emptyList())).isEqualTo(server.copy(hostId = null))
    }
}
