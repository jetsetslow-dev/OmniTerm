package com.jetsetslow.omniterm.data.shares

import com.hierynomus.smbj.SmbConfig
import com.jetsetslow.omniterm.data.PhoneEndpointChecks
import com.jetsetslow.omniterm.data.tunnel.HostRoute
import com.jetsetslow.omniterm.data.tunnel.TunnelHttpSocketFactory
import com.jetsetslow.omniterm.data.tunnel.TunnelSocketFactory
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import javax.net.ServerSocketFactory
import okhttp3.OkHttpClient
import org.apache.commons.net.ftp.FTPClient

/**
 * The share clients' one way into a VPN tunnel: smbj, commons-net and OkHttp are each handed the
 * tunnel's socket factory here and nowhere else, so a later engine (the Go core's) replaces this
 * file alone. SFTP needs nothing here: its SSH session takes the tunnel as a host's does.
 *
 * Through a tunnel nothing is dialled directly. FTP and WebDAV also look no name up on the phone;
 * smbj makes an `InetSocketAddress` from the share's name before it asks the factory, so for a
 * share saved by name the phone's resolver is asked (and its answer unused): the connection still
 * goes through the tunnel, by name.
 */
internal object ShareTunnelSockets {
    /**
     * smbj's settings for [host], with every connection through [route]'s tunnel when it has one.
     *
     * smbj's folder cache (directory leases, on by default, granted by Samba 4.22 and newer) stays
     * off: after this client's own mkdir/delete it answered the next listing from the old cache, so
     * the change did not show, and its handling of the server's "folder changed" notice could stall
     * the connection until the request timeout.
     */
    fun smb(config: SmbConfig.Builder, host: String, route: ShareRoute): SmbConfig.Builder {
        config.withDirectoryLeasingEnabled(false)
        val tunnelId = route.tunnelId ?: return config
        return config.withSocketFactory(factory(tunnelId, HostRoute.rename(host.trim(), route.tunnelHost), route))
    }

    /** OkHttp for a WebDAV share at [host]: through [route]'s tunnel when it has one, and no lookup on the phone. */
    fun http(builder: OkHttpClient.Builder, host: String, route: ShareRoute): OkHttpClient.Builder =
        HostRoute.http(builder, route.tunnelId, host, route.tunnelHost, route.connectTimeoutMs, route.owner)

    /**
     * Connects [client] to the FTP share at [host]:[port], through [route]'s tunnel when it has
     * one. Then the control connection and every passive data connection go to the share's address
     * through the tunnel ([ShareRoute.dialHost]): a passive reply names the server's own view of
     * its address (a private one, or 127.0.0.1 behind NAT), which only the share's address reaches
     * through the tunnel. Active mode, where the server dials the phone, cannot cross a tunnel and
     * is refused with [ACTIVE_REFUSED].
     */
    fun connectFtp(client: FTPClient, host: String, port: Int, route: ShareRoute) {
        val tunnelId = route.tunnelId ?: return client.connect(host, port)
        val target = route.dialHost(host)
        client.setSocketFactory(factory(tunnelId, { target }, route))
        client.setServerSocketFactory(NoActiveMode)
        // Each data connection's socket names the passive reply's address, the control
        // connection's the placeholder below; both go to [target] through the tunnel.
        client.setRemoteVerificationEnabled(false)
        // A placeholder that keeps the name, as TunnelDns gives OkHttp: the phone looks nothing up.
        client.connect(InetAddress.getByAddress(target, ByteArray(4)), port)
    }

    /**
     * Opens and closes one connection to the share at [host]:[port] (its own address) through
     * [route]'s tunnel, at its tunnel address there, for a [protocol] share: null when it answered,
     * else why not. Throws [com.jetsetslow.omniterm.data.tunnel.TunnelCannotCarry] when the tunnel
     * cannot carry it.
     */
    fun reach(route: ShareRoute, protocol: String, host: String, port: Int, timeoutMs: Int): String? {
        val tunnelId = route.tunnelId ?: error("reach is for a share with a tunnel")
        val use = ShareRoute.use(protocol)
        val own = host.trim()
        val (_, why) = PhoneEndpointChecks.connect(own, port, timeoutMs) { TunnelSocketFactory.javaSocket(tunnelId, use, route.owner, route.address(own)) }
        return why
    }

    private fun factory(tunnelId: Int, rename: (String) -> String, route: ShareRoute) =
        TunnelHttpSocketFactory(tunnelId, rename, route.connectTimeoutMs, route.owner)

    const val ACTIVE_REFUSED =
        "FTP through a VPN tunnel works in passive mode only: in active mode the server would connect back to the phone, which the tunnel cannot carry."

    /** Every listening socket refused, so active FTP fails with [ACTIVE_REFUSED] instead of opening one on the phone. */
    internal object NoActiveMode : ServerSocketFactory() {
        override fun createServerSocket(): ServerSocket = throw IOException(ACTIVE_REFUSED)
        override fun createServerSocket(port: Int): ServerSocket = throw IOException(ACTIVE_REFUSED)
        override fun createServerSocket(port: Int, backlog: Int): ServerSocket = throw IOException(ACTIVE_REFUSED)
        override fun createServerSocket(port: Int, backlog: Int, ifAddress: InetAddress?): ServerSocket = throw IOException(ACTIVE_REFUSED)
    }
}
