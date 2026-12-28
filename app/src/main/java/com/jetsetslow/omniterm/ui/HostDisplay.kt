package com.jetsetslow.omniterm.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.jetsetslow.omniterm.data.CredentialProfileEntity
import com.jetsetslow.omniterm.data.HostCredentials
import com.jetsetslow.omniterm.data.NetworkShareEntity
import com.jetsetslow.omniterm.data.ProxmoxServerEntity
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.data.SnmpDeviceEntity

/**
 * App-wide "Hide sensitive info" switch: when on, saved endpoints are identified by their
 * user-given names instead of IPs/hostnames (screen-share/screenshot safe). Display-only:
 * connections always use the real host.
 *
 * A Compose-observable singleton (synced from AppViewModel's persisted setting) so deep
 * leaf composables don't all need the ViewModel threaded through for a label.
 */
object HostDisplay {
    var hideSensitiveInfo by mutableStateOf(false)

    /** Address-position text for a server: its name when sensitive info is hidden. */
    fun host(srv: ServerEntity): String =
        if (hideSensitiveInfo) srv.name.ifBlank { "host" } else srv.host

    /** Name-position text for a server (blank names fall back to the address when allowed). */
    fun name(srv: ServerEntity): String =
        srv.name.ifBlank { if (hideSensitiveInfo) "host" else srv.host }

    /** Name-position text for a network share (blank names fall back to the address when allowed). */
    fun shareName(share: NetworkShareEntity): String =
        share.name.ifBlank { if (hideSensitiveInfo) "share" else share.address }

    /** The usual "user@host" line for the user [srv] signs in as, honouring the hide-sensitive-info mode. */
    fun userAtHost(srv: ServerEntity, profiles: List<CredentialProfileEntity>): String =
        "${HostCredentials.loginName(srv, profiles.find { it.id == srv.authProfileId })}@${host(srv)}"

    /** Address-position text for a network share. */
    fun address(share: NetworkShareEntity): String =
        if (hideSensitiveInfo) share.name.ifBlank { "share" } else share.address.ifBlank { share.name }

    /** Address-position text for an SNMP device or Proxmox server, its own or its linked host's. */
    fun address(device: SnmpDeviceEntity): String = deviceAddress(device.name, device.host)
    fun address(server: ProxmoxServerEntity): String = deviceAddress(server.name, server.host)

    private fun deviceAddress(name: String, address: String): String = if (!hideSensitiveInfo) address else name.takeIf { it != address } ?: sensitive(address)

    /** What went wrong ([text]) with an SNMP device or Proxmox server, without its address when sensitive info is hidden. */
    fun problem(device: SnmpDeviceEntity, text: String): String = withoutAddresses(text, address(device), device.host)
    fun problem(server: ProxmoxServerEntity, text: String): String = withoutAddresses(text, address(server), server.host, server.tunnelHost)

    /** [text] with [shown] once for each of [addresses], with the IP a connection error adds after a name, and for any other IP. */
    private fun withoutAddresses(text: String, shown: String, vararg addresses: String): String {
        if (!hideSensitiveInfo) return text
        val known = addresses.filter { it.isNotBlank() }.joinToString("") { "|/?${Regex.escape(it)}(?:/$IP)?" }
        return text.replace(Regex("/?$IP$known")) { shown }
    }

    /** That a host's address changed; without the addresses when sensitive info is hidden. */
    fun addressChanged(from: String, to: String): String =
        if (hideSensitiveInfo) "Host address changed." else "Host address changed from $from to $to."

    private const val IPV4 = "[0-9]{1,3}(?:[.][0-9]{1,3}){3}\\b"
    private const val HEX = "[0-9a-fA-F]{1,4}"

    /** An IPv4 or IPv6 address, the latter whole or shortened with "::", bare or in brackets. A port between colons is neither. */
    private const val IP = "(?:\\b$IPV4|\\[?(?:(?:$HEX:){7}$HEX|(?:$HEX(?::$HEX)*)?::(?:(?:$HEX:)*(?:$IPV4|$HEX))?)\\]?)"

    /** Generic mask for sensitive values with no name to substitute (MACs, tunnel endpoints). */
    fun sensitive(value: String): String = if (hideSensitiveInfo) "•••" else value
}
