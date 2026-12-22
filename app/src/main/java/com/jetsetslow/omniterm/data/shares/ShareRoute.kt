package com.jetsetslow.omniterm.data.shares

import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.NetworkShareEntity
import com.jetsetslow.omniterm.data.ssh.SshCredentials
import com.jetsetslow.omniterm.data.tunnel.HostRoute
import com.jetsetslow.omniterm.data.tunnel.TunnelManager
import com.jetsetslow.omniterm.data.tunnel.TunnelAddress
import com.jetsetslow.omniterm.data.tunnel.TunnelOwner
import com.jetsetslow.omniterm.data.tunnel.TunnelRules
import com.jetsetslow.omniterm.data.tunnel.TunnelUse
import java.util.Locale

/**
 * Which way a network share is reached now, decided as a host's is ([HostRoute.tunnelNow]): with a
 * tunnel picked, only through it and never directly, even while it is down, except on a Wi-Fi the
 * tunnel is not needed on, where the share is dialled at its own address. [tunnelId] null is
 * direct. Through the tunnel the share is dialled at [tunnelHost] when that is set. A tunnel that
 * no longer exists is named as [owner]'s, the share's.
 *
 * Plain data, no network library: the clients hand it to their library through
 * [ShareTunnelSockets], the one share file that does.
 */
data class ShareRoute(val tunnelId: Int?, val tunnelHost: String = "", val owner: TunnelOwner = TunnelOwner.share("")) {
    /** How long a connection may take to open: longer through a tunnel, which may be starting. */
    val connectTimeoutMs: Int get() = if (tunnelId != null) TUNNEL_CONNECT_MS else DIRECT_CONNECT_MS

    /** The address dialled for a share whose own address is [address]: its tunnel address through a tunnel, when it has one. */
    fun dialHost(address: String): String =
        if (tunnelId != null && tunnelHost.isNotBlank()) tunnelHost.trim() else address.trim()

    /** Where the share's own [address] goes inside the tunnel ([TunnelRules.dialHost]). */
    fun address(address: String): TunnelAddress = TunnelAddress(address.trim(), tunnelHost)

    /** An SFTP share's SSH login, taking this route as a host's session does (HostRoute.socketFactory). */
    fun ssh(creds: SshCredentials): SshCredentials =
        creds.copy(tunnelId = tunnelId, tunnelHost = if (tunnelId != null) tunnelHost.trim() else "", tunnelOwner = owner)

    companion object {
        val DIRECT = ShareRoute(null)

        /** FTP's and WebDAV's connect timeout as before; SMB's is smbj's own. */
        const val DIRECT_CONNECT_MS = 10_000

        /** As Proxmox VE's through a tunnel: the first connection may wait for the tunnel to start. */
        const val TUNNEL_CONNECT_MS = 30_000

        /** How long an availability check through a tunnel waits; a direct one keeps its 1.2 s. */
        const val TUNNEL_CHECK_MS = 15_000

        /**
         * [share]'s route now. Through a tunnel, the tunnel manager is attached to [repository]
         * first, so the tunnel is found and started, as a host's connection does.
         */
        suspend fun now(repository: AppRepository, share: NetworkShareEntity): ShareRoute {
            val tunnel = HostRoute.tunnelNow(repository, share.tunnelId) ?: return DIRECT
            TunnelManager.attach(repository)
            return forTunnel(share, tunnel)
        }

        /**
         * [share]'s route through tunnel [tunnelId] (or direct when null): the one construction
         * every caller shares. Building a route by hand anywhere else drifts — a trimmed
         * tunnelHost here but not there, an owner of `share("")` instead of the share's — and a
         * drifted route no longer matches the pooled SFTP session a share opened over the real
         * one, so evicting "the old route" (leaveShareRoute) silently misses it. Route-change
         * handling therefore asks here for the old route instead of assembling a ShareRoute.
         */
        fun forTunnel(share: NetworkShareEntity, tunnelId: Int?): ShareRoute =
            if (tunnelId == null) DIRECT else ShareRoute(tunnelId, share.tunnelHost.trim(), TunnelOwner.share(share.name))

        /** What [protocol]'s connections are to a tunnel: an SFTP share's are SSH, every other share's plain TCP. */
        fun use(protocol: String): TunnelUse =
            if (protocol.uppercase(Locale.ROOT) == "SFTP") TunnelUse.SSH else TunnelUse.OTHER

        /**
         * Why a [protocol] share cannot go through tunnel [tunnelName] of [kind], or null when it
         * can. A Cloudflare Access tunnel carries one SSH service ([TunnelManager.dial] refuses
         * anything else), so an SFTP share can use it, at its Access hostname, and SMB, FTP and
         * WebDAV cannot.
         */
        fun cannotCarry(protocol: String, kind: String?, tunnelName: String): String? {
            val shown = protocol.uppercase(Locale.ROOT).let { if (it == "WEBDAV") "WebDAV" else it }
            // SMB and FTP are said letter by letter: "an SMB", "an FTP"; "a WebDAV".
            val article = if (shown.firstOrNull()?.let { it in "AEFHILMNORSX" } == true) "an" else "a"
            return TunnelRules.cannotCarry(kind, use(protocol), tunnelName, "$article $shown share")
        }
    }
}
