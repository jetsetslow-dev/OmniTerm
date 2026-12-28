package com.jetsetslow.omniterm.data

/**
 * An SNMP device's or Proxmox server's link to a saved host ([SnmpDeviceEntity.hostId],
 * [ProxmoxServerEntity.hostId]). The row keeps its own name, port, credentials and trusted
 * certificate ([stored]); its address and tunnel are the host's, filled in each time it is read
 * ([shown]), so an edit to the host reaches it. The host's SSH login is never used for it.
 */
object DeviceHostLinks {
    /** A linked entry cannot be reached as its host is now; [message] says why, for the user. */
    class Unusable(override val message: String) : Exception(message)

    /** Why a linked entry cannot be reached at all. */
    enum class Problem {
        /** The host it uses is gone. */
        HOST_GONE,

        /** The host is reached through a jump host or proxy, which carries SSH sessions only. */
        HOST_BEHIND_HOP,
    }

    /** [device] as it is written: a linked one without an address or tunnel, so no old copy can ever be dialled. */
    fun stored(device: SnmpDeviceEntity): SnmpDeviceEntity =
        if (device.hostId == null) device else device.copy(host = "", tunnelId = null)

    fun stored(server: ProxmoxServerEntity): ProxmoxServerEntity =
        if (server.hostId == null) server else server.copy(host = "", tunnelId = null, tunnelHost = "")

    /** [device] as the app reads it: a linked one with its host's address and tunnel as they are now among [servers], both blank when that host is gone. */
    fun shown(device: SnmpDeviceEntity, servers: List<ServerEntity>): SnmpDeviceEntity {
        val host = hostOf(device.hostId, servers) ?: return stored(device)
        return device.copy(host = host.host, tunnelId = host.tunnelId)
    }

    fun shown(server: ProxmoxServerEntity, servers: List<ServerEntity>): ProxmoxServerEntity {
        val host = hostOf(server.hostId, servers) ?: return stored(server)
        return server.copy(host = host.host, tunnelId = host.tunnelId, tunnelHost = if (host.tunnelId != null) host.tunnelHost else "")
    }

    /**
     * Why an entry linked to [hostId] cannot be reached, with the hosts as they are now in [servers];
     * null when it can, or is not linked. It is never reached another way instead.
     */
    fun problem(hostId: Int?, servers: List<ServerEntity>): Problem? {
        if (hostId == null) return null
        val host = hostOf(hostId, servers) ?: return Problem.HOST_GONE
        return Problem.HOST_BEHIND_HOP.takeIf { JumpHostLinks.firstHop(host, servers).viaHop }
    }

    /** [device] with its host's address and tunnel as they are now for its own; what it shows is kept when that host is gone. */
    fun unlinked(device: SnmpDeviceEntity, servers: List<ServerEntity>): SnmpDeviceEntity =
        (if (hostOf(device.hostId, servers) == null) device else shown(device, servers)).copy(hostId = null)

    fun unlinked(server: ProxmoxServerEntity, servers: List<ServerEntity>): ProxmoxServerEntity =
        (if (hostOf(server.hostId, servers) == null) server else shown(server, servers)).copy(hostId = null)

    private fun hostOf(hostId: Int?, servers: List<ServerEntity>): ServerEntity? =
        hostId?.let { id -> servers.firstOrNull { it.id == id } }
}
