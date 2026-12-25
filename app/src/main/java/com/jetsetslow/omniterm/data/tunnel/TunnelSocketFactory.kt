package com.jetsetslow.omniterm.data.tunnel

import com.jcraft.jsch.JSchException
import com.jcraft.jsch.SocketFactory
import com.jetsetslow.omniterm.data.AppRepository
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import okhttp3.OkHttpClient

/**
 * How the phone reaches a host that has a tunnel. Every client that dials the host asks here, so
 * SSH, SFTP, shares and HTTP all follow the same rule: only through the tunnel, never directly,
 * even when the tunnel is down. Through the tunnel the host is dialled at its tunnel address when
 * it has one (a Tailscale 100.x or MagicDNS name), else at its own.
 *
 * The one exception is a rule the user sets, the home Wi-Fi list ([TunnelNetworks]): on a Wi-Fi it
 * names, the hosts of every tunnel dial their own address. [tunnelNow] decides it for every kind of tunnel.
 */
object HostRoute {
    /**
     * How long a connection through a tunnel may take to open: the first may wait for the tunnel
     * to start, and a Tailscale one to sign in and find its peer (15 s on the device suite's
     * Headscale fixture).
     */
    const val TUNNEL_CONNECT_MS = 30_000

    /** The name of the Wi-Fi the phone is on, or null: the phone's, unless a test sets its own. */
    @Volatile internal var wifiName: suspend () -> String? = { CurrentWifi.name() }

    /**
     * The tunnel a host that picked [tunnelId] goes through right now: that tunnel, or none (null)
     * when it picked none or the phone is on a home Wi-Fi. A tunnel that no
     * longer exists stays the answer, so the dial fails and says so instead of going direct.
     */
    suspend fun tunnelNow(repository: AppRepository, tunnelId: Int?): Int? {
        tunnelId ?: return null
        // Read from the database for each decision: a list that is not read yet can never be a guess.
        val homeWifi = repository.homeWifiFor(tunnelId)
        if (homeWifi.isNullOrEmpty()) return tunnelId
        return if (TunnelNetworks.goesDirect(homeWifi, wifiName())) null else tunnelId
    }

    /**
     * [tunnelNow], with the tunnel manager attached to [repository] when the answer is a tunnel, so
     * the dial finds and starts it. A client that dials straight after deciding asks here.
     */
    suspend fun routeNow(repository: AppRepository, tunnelId: Int?): Int? =
        tunnelNow(repository, tunnelId)?.also { TunnelManager.attach(repository) }

    /**
     * [builder] for a server at [host]: with tunnel [tunnelId], every connection goes through it
     * (at [tunnelHost] when that is set) and the phone looks no name up ([TunnelDns]); with none,
     * [builder] as it is. Every OkHttp client that can take a tunnel is wired here.
     */
    internal fun http(
        builder: OkHttpClient.Builder,
        tunnelId: Int?,
        host: String,
        tunnelHost: String = "",
        timeoutMs: Int = TunnelSocket.DEFAULT_TIMEOUT_MS,
        owner: TunnelOwner = TunnelOwner.HOST,
    ): OkHttpClient.Builder {
        tunnelId ?: return builder
        return builder.socketFactory(TunnelHttpSocketFactory(tunnelId, rename(host.trim(), tunnelHost), timeoutMs, owner)).dns(TunnelDns)
    }

    /**
     * A plain TCP connection to [host]:[port]: through tunnel [tunnelId] when set, and then never
     * directly, even when the tunnel is down; directly when null. Waits up to [timeoutMs].
     */
    internal fun connect(tunnelId: Int?, host: String, port: Int, timeoutMs: Int, owner: TunnelOwner = TunnelOwner.HOST): Socket {
        val socket = if (tunnelId != null) TunnelSocketFactory.javaSocket(tunnelId, TunnelUse.OTHER, owner) else Socket()
        val address = if (tunnelId != null) InetSocketAddress.createUnresolved(host, port) else InetSocketAddress(host, port)
        try {
            socket.connect(address, timeoutMs)
        } catch (e: IOException) {
            runCatching { socket.close() }
            throw e
        }
        return socket
    }

    /** JSch's dialer for a host, or null when it has no tunnel and dials as before. */
    internal fun socketFactory(host: String, tunnelId: Int?, tunnelHost: String, owner: TunnelOwner = TunnelOwner.HOST, jumpHost: Boolean = false): SocketFactory? =
        tunnelId?.let { TunnelSocketFactory(it, TunnelAddress(host, tunnelHost), owner = owner, jumpHost = jumpHost) }

    /** Maps the host's own name to its tunnel address; anything else (a proxy, a jump host) keeps its name. */
    internal fun rename(host: String, tunnelHost: String): (String) -> String = { dialled -> TunnelRules.renamed(dialled, host, tunnelHost) }
}

/**
 * JSch's dialer through tunnel [tunnelId]. Proxies and jump hosts are dialled through it too. The
 * host's own name is dialled at its tunnel address ([address], see [TunnelRules.dialHost]), and so
 * is a linked jump host's when [jumpHost] says the address is that one's.
 */
internal class TunnelSocketFactory(
    private val tunnelId: Int,
    private val address: TunnelAddress? = null,
    private val timeoutMs: Int = TunnelSocket.DEFAULT_TIMEOUT_MS,
    private val owner: TunnelOwner = TunnelOwner.HOST,
    private val jumpHost: Boolean = false,
) : SocketFactory {
    override fun createSocket(host: String, port: Int): Socket {
        // JSch dials the host's SSH session, and its jump host or proxy, through here.
        val socket = javaSocket(tunnelId, TunnelUse.SSH, owner, address, jumpHost)
        try {
            socket.connect(InetSocketAddress.createUnresolved(host, port), timeoutMs)
        } catch (e: IOException) {
            runCatching { socket.close() }
            throw JSchException(e.message ?: e.toString(), e)
        }
        return socket
    }

    override fun getInputStream(socket: Socket): InputStream = socket.getInputStream()
    override fun getOutputStream(socket: Socket): OutputStream = socket.getOutputStream()

    companion object {
        /**
         * An unconnected socket that connects through tunnel [tunnelId] for [use], for clients that
         * connect it themselves; to [address]'s tunnel address when it connects to its own name.
         */
        fun javaSocket(tunnelId: Int, use: TunnelUse, owner: TunnelOwner = TunnelOwner.HOST, address: TunnelAddress? = null, jumpHost: Boolean = false): Socket =
            TunnelSocket { host, port, timeout -> TunnelManager.dial(tunnelId, host, port, timeout, use, owner, address ?: TunnelAddress(host, ""), jumpHost) }
    }
}

/**
 * An HTTP client's dialer through tunnel [tunnelId] (OkHttp's `socketFactory`), with [rename]
 * mapping the server's own name to its tunnel address. Use it with [TunnelDns], so the phone never
 * looks the name up itself. The share clients take it too (smbj, commons-net). A client that has
 * the factory connect for it ([createSocket] with a host) waits up to [timeoutMs].
 */
internal class TunnelHttpSocketFactory(
    private val tunnelId: Int,
    private val rename: (String) -> String = { it },
    private val timeoutMs: Int = TunnelSocket.DEFAULT_TIMEOUT_MS,
    private val owner: TunnelOwner = TunnelOwner.HOST,
) : javax.net.SocketFactory() {
    override fun createSocket(): Socket =
        TunnelSocket { host, port, timeout -> TunnelManager.dial(tunnelId, rename(host), port, timeout, TunnelUse.OTHER, owner) }
    override fun createSocket(host: String, port: Int): Socket =
        createSocket().apply { connect(InetSocketAddress.createUnresolved(host, port), timeoutMs) }
    override fun createSocket(host: String, port: Int, localHost: java.net.InetAddress?, localPort: Int): Socket = createSocket(host, port)
    override fun createSocket(host: java.net.InetAddress, port: Int): Socket = createSocket(nameOf(host), port)
    override fun createSocket(address: java.net.InetAddress, port: Int, localAddress: java.net.InetAddress?, localPort: Int): Socket =
        createSocket(nameOf(address), port)

    // The name it was made with, else its address: never a reverse lookup on the phone.
    private fun nameOf(address: java.net.InetAddress) = address.toString().substringBefore('/').ifEmpty { address.hostAddress.orEmpty() }
}

/**
 * Name lookups for a client that dials through a tunnel: none on the phone. Each name comes back
 * as a placeholder address that keeps the name, which [TunnelSocket] dials by name, so the tunnel
 * resolves it (a MagicDNS name, say) and the phone's own resolver never sees it.
 */
internal object TunnelDns : okhttp3.Dns {
    override fun lookup(hostname: String): List<java.net.InetAddress> = listOf(java.net.InetAddress.getByAddress(hostname, ByteArray(4)))
}
