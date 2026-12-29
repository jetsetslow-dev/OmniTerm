package com.jetsetslow.omniterm.data.shares

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.hierynomus.smbj.SmbConfig
import com.jetsetslow.omniterm.data.TunnelEntity
import com.jetsetslow.omniterm.data.TunnelKinds
import com.jetsetslow.omniterm.data.ssh.SshCredentials
import com.jetsetslow.omniterm.data.tunnel.CloudflareAccessSettings
import com.jetsetslow.omniterm.data.tunnel.GoTunnelEngine
import com.jetsetslow.omniterm.data.tunnel.RunningTunnel
import com.jetsetslow.omniterm.data.tunnel.SocketLink
import com.jetsetslow.omniterm.data.tunnel.TunnelCannotCarry
import com.jetsetslow.omniterm.data.tunnel.TunnelEngine
import com.jetsetslow.omniterm.data.tunnel.TunnelLink
import com.jetsetslow.omniterm.data.tunnel.TunnelManager
import com.jetsetslow.omniterm.data.tunnel.TunnelNode
import com.jetsetslow.omniterm.data.tunnel.TunnelOwner
import com.jetsetslow.omniterm.data.tunnel.TunnelTiming
import com.jetsetslow.omniterm.data.tunnel.TunnelUse
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.apache.commons.net.ftp.FTPClient
import org.junit.After
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import kotlin.concurrent.thread

/**
 * The share clients through a VPN tunnel, against a stand-in for the Go library that hands every
 * dial to a server on loopback: SMB, FTP (control and passive data) and WebDAV each go through the
 * tunnel to the share's address, or its tunnel address, and never anywhere directly. The share
 * addresses here never resolve (`.invalid`) or are never routed (192.0.2.0/24), so a direct dial
 * or a lookup on the phone could not have reached the servers.
 */
@RunWith(RobolectricTestRunner::class) // Android's JSON: an Access tunnel's hostnames are read from its settings.
@Config(sdk = [35])
class ShareTunnelSocketsTest {
    /** Records each dial as host:port and connects it to loopback: [ports] maps a dialled port to a local one, else the same port. */
    private inner class LoopbackEngine : TunnelEngine {
        val dials = CopyOnWriteArrayList<String>()
        val ports = mutableMapOf<Int, Int>()
        override fun check(kind: String, config: String): String? = null
        override fun start(kind: String, config: String, resolve: (String) -> List<String>, node: TunnelNode): RunningTunnel = object : RunningTunnel {
            override fun dial(host: String, port: Int, timeoutMs: Int): TunnelLink {
                dials += "$host:$port"
                return SocketLink(Socket(InetAddress.getLoopbackAddress(), ports[port] ?: port))
            }
            override val connections = 0
            override val lastHandshake = 1L
            override val bytesIn = 0L
            override val bytesOut = 0L
            override fun close() {}
        }
    }

    private val engine = LoopbackEngine()
    private val tunnels = mutableMapOf<Int, TunnelEntity>()

    @Before
    fun setUp() {
        TunnelManager.stopAll()
        TunnelManager.engine = engine
        TunnelManager.attachSource({ tunnels[it] })
        tunnels[TUNNEL] = TunnelEntity(id = TUNNEL, name = "Home", kind = TunnelKinds.WIREGUARD, config = "conf")
        val access = CloudflareAccessSettings(listOf("ssh.example.com"), "fixture-id", "fixture-secret").toConfig()
        tunnels[ACCESS] = TunnelEntity(id = ACCESS, name = "Edge", kind = TunnelKinds.CLOUDFLARE_ACCESS, config = access)
    }

    @After
    fun tearDown() {
        TunnelManager.stopAll()
        TunnelManager.engine = GoTunnelEngine
    }

    @Test
    fun ftpThroughATunnelSendsItsControlAndPassiveDataThroughIt() {
        FakeFtp().use { ftp ->
            engine.ports[21] = ftp.port
            val client = FtpFsClient("files.invalid", 21, "lab", "pw", anonymous = false, route = ShareRoute(TUNNEL))
            try {
                val names = runBlocking { client.list("/") }.map { it.name }
                assertThat(names).containsExactly("hello.txt")
            } finally {
                client.close()
            }
            assertWithMessage("the control connection and the passive one, both to the share by name").that(engine.dials)
                .containsExactly("files.invalid:21", "files.invalid:${ftp.lastDataPort}").inOrder()
            assertWithMessage("the passive reply's own address was never dialled").that(engine.dials.none { it.startsWith("192.0.2.9") }).isTrue()
        }
    }

    @Test
    fun ftpThroughATunnelGoesToItsTunnelAddress() {
        FakeFtp().use { ftp ->
            engine.ports[21] = ftp.port
            val client = FtpFsClient("files.invalid", 21, "lab", "pw", anonymous = false, route = ShareRoute(TUNNEL, " 10.77.0.9 "))
            try {
                runBlocking { client.list("/") }
            } finally {
                client.close()
            }
            assertThat(engine.dials).containsExactly("10.77.0.9:21", "10.77.0.9:${ftp.lastDataPort}").inOrder()
        }
    }

    @Test
    fun ftpOptsUtf8AcceptedStaysOnOneConnection() {
        FakeFtp().use { ftp ->
            engine.ports[21] = ftp.port
            val client = FtpFsClient("files.invalid", 21, "lab", "pw", anonymous = false, route = ShareRoute(TUNNEL))
            try {
                val names = runBlocking { client.list("/") }.map { it.name }
                assertThat(names).containsExactly("hello.txt")
            } finally {
                client.close()
            }
            assertWithMessage("OPTS UTF8 ON asked once, before listing").that(ftp.optsCommands).isEqualTo(1)
            assertWithMessage("one control connection").that(ftp.connections).isEqualTo(1)
        }
    }

    @Test
    fun ftpOptsUtf8RejectedRedialsInTheDefaultEncoding() {
        FakeFtp().use { ftp ->
            ftp.optsReply = "504 Unknown option"
            ftp.pasvAddress = "127,0,0,1"
            // Direct to the fake on loopback: no tunnel involved in the encoding negotiation.
            val client = FtpFsClient("127.0.0.1", ftp.port, "lab", "pw", anonymous = false)
            try {
                val names = runBlocking { client.list("/") }.map { it.name }
                assertThat(names).containsExactly("hello.txt")
            } finally {
                client.close()
            }
            assertWithMessage("OPTS UTF8 ON attempted once").that(ftp.optsCommands).isEqualTo(1)
            assertWithMessage("redialled once in the default encoding, then listed").that(ftp.connections).isEqualTo(2)
        }
    }

    @Test
    fun ftpCancelClosesTheDataStreamAndUnblocksAStalledDownload() {
        // U2-13: the fake RETR sends a few bytes then never sends more and never closes, so
        // the client's copy loop blocks reading the data socket. Cancelling must close that
        // data stream (disconnecting the control socket alone does not wake it).
        FakeFtp().use { ftp ->
            ftp.pasvAddress = "127,0,0,1"
            ftp.stallDownload = true
            val client = FtpFsClient("127.0.0.1", ftp.port, "lab", "pw", anonymous = false)
            var outcome: Result<Long>? = null
            try {
                outcome = runBlocking {
                    // Detached scope: if the cancel does not unblock the download, the timed
                    // await below must be able to give up without runBlocking waiting on the
                    // still-stalled child.
                    val scope = kotlinx.coroutines.CoroutineScope(Dispatchers.IO + kotlinx.coroutines.SupervisorJob())
                    val job = scope.async {
                        runCatching { client.downloadTo("/big.bin", ByteArrayOutputStream()) }
                    }
                    assertThat(ftp.downloadStarted.await(10, java.util.concurrent.TimeUnit.SECONDS)).isTrue()
                    client.cancelActiveTransfers()
                    withTimeoutOrNull(5_000) { job.await() }
                }
            } finally {
                // Release the stall from the server side too, so a failure above cannot hang teardown.
                runCatching { ftp.stalledDataSocket?.close() }
                client.close()
            }
            assertWithMessage("cancel unblocked the stalled download instead of waiting out the socket timeout")
                .that(outcome).isNotNull()
        }
    }

    @Test
    fun ftpCancelIsNeverLostWhileTheDownloadIsStarting() {
        // The cancel lands at a slightly different moment each round, around the one at which the
        // client gets its data stream: a lost one would leave the download waiting on a silent server.
        repeat(300) { round ->
            FakeFtp().use { ftp ->
                ftp.pasvAddress = "127,0,0,1"
                ftp.stallDownload = true
                val client = FtpFsClient("127.0.0.1", ftp.port, "lab", "pw", anonymous = false)
                val ended = CountDownLatch(1)
                thread(isDaemon = true) {
                    runCatching { runBlocking { client.downloadTo("/big.bin", ByteArrayOutputStream()) } }
                    ended.countDown()
                }
                try {
                    assertThat(ftp.retrCommandReceived.await(10, java.util.concurrent.TimeUnit.SECONDS)).isTrue()
                    val until = System.nanoTime() + (round % 100) * 5_000L
                    while (System.nanoTime() < until) Thread.onSpinWait()
                    client.cancelActiveTransfers()
                    assertWithMessage("round $round: the cancel ended the download")
                        .that(ended.await(10, java.util.concurrent.TimeUnit.SECONDS)).isTrue()
                } finally {
                    runCatching { ftp.stalledDataSocket?.close() }
                    client.close()
                }
            }
        }
    }

    @Test
    fun ftpCancelBeforeReply150UnblocksTheDownload() {
        // U2-13: cancel before the 150 reply arrives means activeDataStream was never set;
        // the control disconnect must still unblock retrieveFileStream().
        FakeFtp().use { ftp ->
            ftp.pasvAddress = "127,0,0,1"
            ftp.stallBeforeReply150 = true
            val client = FtpFsClient("127.0.0.1", ftp.port, "lab", "pw", anonymous = false)
            var outcome: Result<Long>? = null
            try {
                outcome = runBlocking {
                    val scope = kotlinx.coroutines.CoroutineScope(Dispatchers.IO + kotlinx.coroutines.SupervisorJob())
                    val job = scope.async {
                        runCatching { client.downloadTo("/big.bin", ByteArrayOutputStream()) }
                    }
                    assertThat(ftp.retrCommandReceived.await(10, java.util.concurrent.TimeUnit.SECONDS)).isTrue()
                    client.cancelActiveTransfers()
                    withTimeoutOrNull(5_000) { job.await() }
                }
            } finally {
                ftp.reply150MaySend.countDown()
                client.close()
            }
            assertWithMessage("cancel before the 150 reply unblocked the download").that(outcome).isNotNull()
            assertThat(outcome!!.isFailure).isTrue()
        }
    }

    @Test
    fun activeFtpThroughATunnelIsRefusedWithTheReason() {
        FakeFtp().use { ftp ->
            engine.ports[21] = ftp.port
            val client = FTPClient()
            try {
                ShareTunnelSockets.connectFtp(client, "files.invalid", 21, ShareRoute(TUNNEL))
                assertThat(client.login("lab", "pw")).isTrue()
                client.enterLocalActiveMode()
                val refused = assertThrows(IOException::class.java) { client.listFiles("/") }
                assertThat(refused.message).isEqualTo(ShareTunnelSockets.ACTIVE_REFUSED)
            } finally {
                runCatching { client.disconnect() }
            }
            assertWithMessage("no data connection was asked for").that(ftp.dataConnections).isEqualTo(0)
        }
    }

    /** A cached folder hid the app's own changes on Samba 4.22+ (a new folder never appeared). */
    @Test
    fun smbNeverAnswersAListingFromItsFolderCache() {
        for (route in listOf(ShareRoute.DIRECT, ShareRoute(TUNNEL, "10.77.0.9"))) {
            val config = ShareTunnelSockets.smb(SmbConfig.builder(), "192.0.2.10", route).build()
            assertWithMessage("folder cache over $route").that(config.isDirectoryLeasingEnabled).isFalse()
        }
    }

    @Test
    fun smbThroughATunnelDialsOnlyThroughItAtItsTunnelAddress() {
        // A server that hangs up: the connection fails, but only after it went through the tunnel.
        val server = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
        thread(isDaemon = true) { while (!server.isClosed) runCatching { server.accept().close() } }
        server.use {
            engine.ports[445] = server.localPort
            val client = SmbFsClient("192.0.2.10", 445, "media", "", "lab", "pw", anonymous = false, route = ShareRoute(TUNNEL, "10.77.0.9"))
            try {
                assertThrows(Exception::class.java) { runBlocking { client.list("/") } }
            } finally {
                client.close()
            }
        }
        assertWithMessage("smbj dialled through the tunnel, at the tunnel address").that(engine.dials.first()).isEqualTo("10.77.0.9:445")
        assertThat(engine.dials.all { it == "10.77.0.9:445" }).isTrue()
    }

    @Test
    fun webDavThroughATunnelReachesTheServerByNameWithNoLookupOnThePhone() {
        val server = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
        val request = StringBuilder()
        val responder = thread {
            server.accept().use { socket ->
                val reader = socket.getInputStream().bufferedReader()
                while (true) {
                    val line = reader.readLine() ?: break
                    if (line.isEmpty()) break
                    request.appendLine(line)
                }
                socket.getOutputStream().write("HTTP/1.1 201 Created\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
            }
        }
        server.use {
            engine.ports[8080] = server.localPort
            val client = WebDavFsClient("dav.invalid", 8080, https = false, username = "lab", password = "pw", anonymous = false, route = ShareRoute(TUNNEL))
            runBlocking { client.mkdir("/new") }
            responder.join(5_000)
        }
        val lines = request.lines()
        assertThat(lines.first()).isEqualTo("MKCOL /new/ HTTP/1.1")
        assertWithMessage("the request names the share").that(lines.any { it.equals("Host: dav.invalid:8080", ignoreCase = true) }).isTrue()
        assertThat(engine.dials).containsExactly("dav.invalid:8080")
    }

    @Test
    fun aShareWithoutATunnelNeverAsksTheTunnels() {
        val server = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
        val responder = thread {
            server.accept().use { socket ->
                val reader = socket.getInputStream().bufferedReader()
                while ((reader.readLine() ?: "").isNotEmpty()) Unit
                socket.getOutputStream().write("HTTP/1.1 201 Created\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
            }
        }
        server.use {
            val client = WebDavFsClient("127.0.0.1", server.localPort, https = false, username = "", password = "", anonymous = true)
            runBlocking { client.mkdir("/direct") }
            responder.join(5_000)
        }
        assertThat(engine.dials).isEmpty()
    }

    @Test
    fun aCheckThroughATunnelSaysWhatItCarriesAndCloudflareAccessCarriesOnlySftp() {
        val server = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
        thread(isDaemon = true) { while (!server.isClosed) runCatching { server.accept().close() } }
        server.use {
            engine.ports[445] = server.localPort
            engine.ports[22] = server.localPort
            assertThat(ShareTunnelSockets.reach(ShareRoute(TUNNEL), "SMB", "10.77.0.9", 445, 2_000)).isNull()
            // Access opens the one SSH service it publishes, whatever is asked: an SMB check through
            // it would find "open" because the WebSocket opened, so it is refused before it dials.
            val refused = assertThrows(TunnelCannotCarry::class.java) { ShareTunnelSockets.reach(ShareRoute(ACCESS), "SMB", "ssh.example.com", 445, 2_000) }
            assertThat(refused.message).contains("Cloudflare Access")
            assertThat(ShareTunnelSockets.reach(ShareRoute(ACCESS), "sftp", "ssh.example.com", 22, 2_000)).isNull()
        }
        assertThat(engine.dials).containsExactly("10.77.0.9:445", "ssh.example.com:22").inOrder()
    }

    @Test
    fun aSharesRouteIsPlainData() {
        val direct = ShareRoute.DIRECT
        assertThat(direct.dialHost(" nas.lan ")).isEqualTo("nas.lan")
        assertThat(direct.connectTimeoutMs).isEqualTo(ShareRoute.DIRECT_CONNECT_MS)
        val through = ShareRoute(TUNNEL, "10.77.0.9")
        assertThat(through.dialHost("nas.lan")).isEqualTo("10.77.0.9")
        assertThat(ShareRoute(TUNNEL).dialHost("nas.lan")).isEqualTo("nas.lan")
        assertThat(through.connectTimeoutMs).isEqualTo(TunnelTiming.TUNNEL_CONNECT_MS)

        val login = SshCredentials("nas.lan", 22, "lab", password = "pw")
        assertThat(through.ssh(login).tunnelId).isEqualTo(TUNNEL)
        assertThat(through.ssh(login).tunnelHost).isEqualTo("10.77.0.9")
        assertThat(ShareRoute(null, "10.77.0.9").ssh(login).tunnelHost).isEmpty()
        assertWithMessage("an SFTP share's login names the share when its tunnel is gone")
            .that(ShareRoute(TUNNEL, owner = TunnelOwner.share("media")).ssh(login).tunnelOwner).isEqualTo(TunnelOwner.share("media"))
        assertThat(login.tunnelOwner).isEqualTo(TunnelOwner.HOST)

        assertThat(ShareRoute.use("SFTP")).isEqualTo(TunnelUse.SSH)
        assertThat(ShareRoute.use("WebDAV")).isEqualTo(TunnelUse.OTHER)
        for ((protocol, shown) in listOf("SMB" to "an SMB", "FTP" to "an FTP", "WEBDAV" to "a WebDAV")) {
            assertWithMessage(protocol).that(ShareRoute.cannotCarry(protocol, TunnelKinds.CLOUDFLARE_ACCESS, "Edge"))
                .isEqualTo("\"Edge\" is a Cloudflare Access tunnel: it carries SSH only, so $shown share cannot go through it. Pick another tunnel, or None (direct).")
            assertWithMessage(protocol).that(ShareRoute.cannotCarry(protocol, TunnelKinds.WIREGUARD, "Home")).isNull()
        }
        assertThat(ShareRoute.cannotCarry("SFTP", TunnelKinds.CLOUDFLARE_ACCESS, "Edge")).isNull()
        assertWithMessage("a tunnel that is gone is the dial's to refuse").that(ShareRoute.cannotCarry("SMB", null, "")).isNull()
    }

    /**
     * Just enough of an FTP server for a login, a passive LIST and a QUIT. Its passive reply names
     * 192.0.2.9, an address never routed, as a server behind NAT names its own private one.
     */
    private class FakeFtp : AutoCloseable {
        private val control = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
        val port get() = control.localPort
        @Volatile var lastDataPort = 0
        @Volatile var dataConnections = 0
        @Volatile var optsReply = "200 UTF8 OK"
        @Volatile var pasvAddress = "192,0,2,9"
        @Volatile var optsCommands = 0
        @Volatile var connections = 0
        @Volatile var stallDownload = false
        val downloadStarted = CountDownLatch(1)
        @Volatile var stalledDataSocket: Socket? = null
        @Volatile var stallBeforeReply150 = false
        val retrCommandReceived = CountDownLatch(1)
        val reply150MaySend = CountDownLatch(1)

        init {
            thread(isDaemon = true) {
                while (!control.isClosed) {
                    val socket = runCatching { control.accept() }.getOrNull() ?: break
                    thread(isDaemon = true) { runCatching { serve(socket) } }
                }
            }
        }

        private fun serve(socket: Socket) = socket.use {
            connections++
            val input = socket.getInputStream().bufferedReader()
            val output = socket.getOutputStream()
            fun reply(line: String) = output.write("$line\r\n".toByteArray())
            var data: ServerSocket? = null
            reply("220 fixture ready")
            while (true) {
                val line = input.readLine() ?: break
                val command = line.substringBefore(' ').uppercase()
                when (command) {
                    "USER" -> reply("331 password please")
                    "PASS" -> reply("230 logged in")
                    "OPTS" -> { optsCommands++; reply(optsReply) }
                    "TYPE" -> reply("200 type set")
                    "SYST" -> reply("215 UNIX Type: L8")
                    "PWD" -> reply("257 \"/\"")
                    "NOOP" -> reply("200 ok")
                    "PASV" -> {
                        val listener = ServerSocket(0, 1, InetAddress.getLoopbackAddress())
                        data = listener
                        lastDataPort = listener.localPort
                        reply("227 Entering Passive Mode ($pasvAddress,${listener.localPort / 256},${listener.localPort % 256})")
                    }
                    "LIST" -> {
                        val listener = data
                        if (listener == null) {
                            reply("425 use PASV first")
                        } else {
                            reply("150 here it comes")
                            listener.accept().use { dataSocket ->
                                dataConnections++
                                dataSocket.getOutputStream().write("-rw-r--r--   1 lab      lab             5 Nov 24 10:00 hello.txt\r\n".toByteArray())
                            }
                            listener.close()
                            data = null
                            reply("226 done")
                        }
                    }
                    "RETR" -> {
                        val listener = data
                        if (listener == null) {
                            reply("425 use PASV first")
                        } else {
                            retrCommandReceived.countDown()
                            if (stallBeforeReply150) {
                                reply150MaySend.await(10, java.util.concurrent.TimeUnit.SECONDS)
                            }
                            reply("150 here it comes")
                            val dataSocket = listener.accept()
                            dataConnections++
                            stalledDataSocket = dataSocket
                            dataSocket.getOutputStream().write("abc".toByteArray())
                            dataSocket.getOutputStream().flush()
                            downloadStarted.countDown()
                            if (stallDownload) {
                                // Never send more and never close: block until the client
                                // closes its end or the test tears the socket down.
                                runCatching { dataSocket.getInputStream().read() }
                            }
                            runCatching { dataSocket.close() }
                            listener.close()
                            data = null
                            reply("226 done")
                        }
                    }
                    "QUIT" -> { reply("221 bye"); break }
                    else -> reply("502 not here")
                }
            }
        }

        override fun close() = control.close()
    }

    private companion object {
        const val TUNNEL = 1
        const val ACCESS = 2
    }
}
