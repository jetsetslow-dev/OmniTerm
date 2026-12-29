package com.jetsetslow.omniterm.data.tunnel

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.jcraft.jsch.JSchException
import com.jetsetslow.omniterm.data.AlertRuleEntity
import com.jetsetslow.omniterm.data.EndpointChecks
import com.jetsetslow.omniterm.data.PhoneEndpointChecks
import com.jetsetslow.omniterm.data.KubeApi
import com.jetsetslow.omniterm.data.KubeClusterEntity
import com.jetsetslow.omniterm.data.PingEngine
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.data.TunnelEntity
import com.jetsetslow.omniterm.data.TunnelKinds
import com.jetsetslow.omniterm.data.shares.ShareRoute
import com.jetsetslow.omniterm.data.shares.ShareTunnelSockets
import com.jetsetslow.omniterm.data.tunnel.TunnelTiming
import com.jetsetslow.omniterm.data.ssh.SshCredentials
import com.jetsetslow.omniterm.data.ssh.socketFactoryFor
import com.jetsetslow.omniterm.data.telnet.TelnetSession
import com.jetsetslow.omniterm.ui.BulkHostEdit
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/**
 * Which way a host is dialled, and the tunnels' lifecycle, with a stand-in for the Go library.
 * Robolectric for Android's JSON: an Access tunnel's hostnames are read from it at each start.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class TunnelRoutingTest {
    /** A TCP echo on loopback: "inside the tunnel" for the fake engine, or the host's direct address. */
    private class Echo : AutoCloseable {
        val server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        val accepted = AtomicInteger()
        init {
            thread(isDaemon = true) {
                while (!server.isClosed) {
                    val s = runCatching { server.accept() }.getOrNull() ?: break
                    accepted.incrementAndGet()
                    thread(isDaemon = true) { s.use { runCatching { it.getInputStream().copyTo(it.getOutputStream()) } } }
                }
            }
        }
        val port get() = server.localPort

        /**
         * How many connections were accepted, once [count] were or [waitMs] passed. A connect returns
         * as soon as the system queues it, before this server's thread takes it, so reading [accepted]
         * at once raced that thread (and lost on a slow CI runner, PR #147).
         */
        fun acceptedOnce(count: Int, waitMs: Long = 5_000): Int {
            val deadline = System.nanoTime() + waitMs * 1_000_000
            while (accepted.get() < count && System.nanoTime() < deadline) Thread.sleep(10)
            return accepted.get()
        }

        /** Connections accepted after a short wait, so a stray one that is still queued is counted. */
        fun acceptedSoFar(): Int = acceptedOnce(1, waitMs = 300)

        override fun close() = server.close()
    }

    /** Dials everything at the echo, and records what it was asked for. */
    private inner class FakeEngine : TunnelEngine {
        val starts = mutableListOf<String>()
        val kinds = mutableListOf<String>()
        val dials = mutableListOf<String>()
        var failStart: String? = null
        /** A non-IO failure from [start] or [node], as the Go bridge throws. */
        var failWith: Throwable? = null
        var failNodeWith: Throwable? = null
        val slowDialEntered = java.util.concurrent.CountDownLatch(1)
        val slowDialRelease = java.util.concurrent.CountDownLatch(1)
        val open = mutableListOf<SocketLink>()
        var closed = 0
        /** The state a started tunnel reports, as a Tailscale one signing in would. */
        @Volatile var state = TunnelStates.RUNNING
        /** When the peer last answered, in Unix seconds; 0 before it ever has. */
        @Volatile var handshake = 1L
        var node: TunnelNode? = null
        override fun check(kind: String, config: String): String? = if (config == "bad") "Line 1: nope." else null
        /** Every Nebula configuration here is one node, as one Nebula address under other settings. */
        override fun node(kind: String, config: String): String {
            failNodeWith?.let { throw it }
            return if (kind == TunnelKinds.NEBULA) "nebula:phone" else ""
        }
        override fun start(kind: String, config: String, resolve: (String) -> List<String>, node: TunnelNode): RunningTunnel {
            failWith?.let { throw it }
            failStart?.let { throw IOException(it) }
            starts += config
            kinds += kind
            this.node = node
            return object : RunningTunnel {
                override val state: String get() = this@FakeEngine.state
                override val authUrl: String get() = if (this@FakeEngine.state == TunnelStates.NEEDS_LOGIN) "https://login.example/a/1" else ""
                override fun dial(host: String, port: Int, timeoutMs: Int): TunnelLink {
                    dials += "$host:$port/$timeoutMs"
                    if (host == "slow.inside") {
                        slowDialEntered.countDown()
                        slowDialRelease.await(10, java.util.concurrent.TimeUnit.SECONDS)
                    }
                    if (host == "refused.inside") throw IOException("Connection refused through the tunnel")
                    // What the Go library says when nothing answered within the timeout.
                    if (host == "silent.inside") throw IOException("timeout: socket is not established")
                    // A peer that answers the tunnel's first handshake late: the dial that started it
                    // timed out, and by the next one the peer has answered.
                    if (host == "late.inside" && handshake <= 0L) {
                        handshake = now / 1000
                        throw IOException("timeout: socket is not established")
                    }
                    return SocketLink(Socket("127.0.0.1", inside.port)).also { synchronized(open) { open += it } }
                }
                override val connections: Int get() = synchronized(open) { open.count { !it.socket.isClosed } }
                override val lastHandshake: Long get() = handshake
                override val bytesIn = 2L
                override val bytesOut = 3L
                override fun close() { closed++ }
            }
        }
    }

    private val inside = Echo()
    private val engine = FakeEngine()
    private val tunnels = mutableMapOf<Int, TunnelEntity>()
    private var now = 1_000_000L

    @Before
    fun setUp() {
        TunnelManager.stopAll()
        TunnelManager.engine = engine
        TunnelManager.clock = { now }
        TunnelManager.attachSource({ tunnels[it] })
        tunnels[1] = TunnelEntity(id = 1, name = "Home", kind = TunnelKinds.WIREGUARD, config = "conf-1")
    }

    @After
    fun tearDown() {
        TunnelManager.stopAll()
        TunnelManager.engine = GoTunnelEngine
        TunnelManager.clock = System::currentTimeMillis
        inside.close()
    }

    private fun roundTrip(socket: Socket): String {
        socket.getOutputStream().write("ping\n".toByteArray())
        return socket.getInputStream().bufferedReader().readLine()
    }

    @Test
    fun aHostWithATunnelIsDialledOnlyThroughIt() = assertTunnelOnly(TunnelKinds.WIREGUARD)

    @Test
    fun aNebulaHostNeverUsesItsDirectAddress() = assertTunnelOnly(TunnelKinds.NEBULA)

    @Test fun anAccessHostNeverUsesItsDirectAddress() = assertTunnelOnly(TunnelKinds.CLOUDFLARE_ACCESS, tunnelHost = "ssh.example.com")
    @Test fun anAccessCarrierUsesTheSharedIdleLifecycle() = assertLifecycle(
        TunnelKinds.CLOUDFLARE_ACCESS, "ssh.example.com", accessConfig("ssh.example.com"), accessConfig("ssh.example.com", "nas.example.com"),
    )

    /**
     * One Access tunnel (one service token), several hosts: each is dialled at the hostname of the
     * tunnel it picked, and a jump host or host address that is not one of them gets no connection.
     */
    @Test
    fun anAccessHostIsDialledAtAHostnameOfItsTunnelOnly() {
        accessTunnel("ssh.example.com", "nas.example.com")
        val nas = SshCredentials("nas.lan", 2222, "u", tunnelId = 1, tunnelHost = " nas.example.com ")
        socketFactoryFor(nas).createSocket("NAS.lan", 2222).close()
        // A jump host at an Access hostname, which worked before a tunnel could have several.
        socketFactoryFor(nas).createSocket("ssh.example.com", 22).close()
        assertThat(engine.dials.map { it.substringBefore('/') }).containsExactly("nas.example.com:2222", "ssh.example.com:22").inOrder()

        fun refused(creds: SshCredentials, host: String) = assertThrows(JSchException::class.java) { socketFactoryFor(creds).createSocket(host, 22) }.message
        assertThat(refused(nas, "bastion.example")).contains("\"bastion.example\" is not one of them")
        assertThat(refused(nas.copy(tunnelHost = "evil.example.org"), "nas.lan")).contains("\"evil.example.org\" is not one of the Access hostnames")
        assertThat(refused(nas.copy(tunnelHost = ""), "nas.lan")).contains("No Access hostname of tunnel \"Edge\" is chosen for \"nas.lan\"")
        assertWithMessage("nothing was dialled for them").that(engine.dials).hasSize(2)
        assertWithMessage("and the refused ones do not hold the tunnel open").that(TunnelManager.statuses.value.getValue(1).connections).isEqualTo(0)
    }

    /**
     * A linked jump host on the same tunnel is dialled at its own address through it. The session asks
     * for the jump host's own address, which its host key is checked under, and only the dial is renamed.
     */
    @Test
    fun aLinkedJumpHostIsDialledAtItsOwnAddressThroughTheTunnel() {
        accessTunnel("ssh.example.com", "nas.example.com")
        val inner = SshCredentials(
            "inner.lan", 22, "u", tunnelId = 1, tunnelHost = "nas.example.com",
            proxyType = "ssh", proxyHost = "bastion.lan", proxyPort = 2203, jumpTunnelHost = "ssh.example.com",
        )
        fun dial(creds: SshCredentials) = socketFactoryFor(creds).createSocket(creds.proxyHost, creds.proxyPort).close()
        dial(inner)
        assertThat(engine.dials.map { it.substringBefore('/') }).containsExactly("ssh.example.com:2203")

        // Not on this tunnel: its own address, which the token must not go to. Neither may a
        // hostname the tunnel does not list, nor the host's own choice for a typed jump host.
        fun refused(creds: SshCredentials) = assertThrows(JSchException::class.java) { dial(creds) }.message
        assertThat(refused(inner.copy(jumpTunnelHost = ""))).contains("jump host \"bastion.lan\" is not one of them")
        assertThat(refused(inner.copy(jumpTunnelHost = "evil.example.org"))).contains("jump host \"evil.example.org\" is not one of them")
        assertThat(refused(inner.copy(jumpTunnelHost = null))).contains("jump host \"bastion.lan\" is not one of them")
        assertWithMessage("nothing was dialled for them").that(engine.dials).hasSize(1)
    }

    /**
     * A tunnel with one Access hostname put on two hosts at once: that hostname is one server, so
     * neither may be sent to it for want of a choice, where one host's login and commands would reach
     * the other's machine.
     */
    @Test
    fun aBulkEditCannotSendTwoHostsToOneAccessHostname() {
        accessTunnel("ssh.example.com")
        for (name in listOf("nas.lan", "pi.lan")) {
            val host = ServerEntity(name = name, host = name, username = "u", authType = "password")
            val edited = BulkHostEdit(tunnelTouched = true, tunnelId = 1).applyTo(host)
            val creds = SshCredentials(edited.host, edited.port, "u", tunnelId = edited.tunnelId, tunnelHost = edited.tunnelHost)
            val outcome = runCatching { socketFactoryFor(creds).createSocket(creds.host, creds.port).close() }
            assertWithMessage("dialled for $name").that(engine.dials).isEmpty()
            assertThat(outcome.exceptionOrNull()).hasMessageThat().contains("is chosen for \"$name\", so nothing was sent")
        }
    }

    private fun accessTunnel(vararg hostnames: String) {
        tunnels[1] = tunnels.getValue(1).copy(name = "Edge", kind = TunnelKinds.CLOUDFLARE_ACCESS, config = accessConfig(*hostnames))
    }

    private fun accessConfig(vararg hostnames: String) = CloudflareAccessSettings(hostnames.toList(), "fixture-id", "fixture-secret").toConfig()

    private fun assertTunnelOnly(kind: String, tunnelHost: String = "") {
        if (kind == TunnelKinds.CLOUDFLARE_ACCESS) accessTunnel(tunnelHost) else tunnels[1] = tunnels.getValue(1).copy(kind = kind)
        Echo().use { direct ->
            val creds = SshCredentials("127.0.0.1", direct.port, "u", tunnelId = 1, tunnelHost = tunnelHost)
            val socket = socketFactoryFor(creds).createSocket(creds.host, creds.port)
            assertThat(roundTrip(socket)).isEqualTo("ping")
            socket.close()
            assertThat(engine.dials).containsExactly("${tunnelHost.ifEmpty { "127.0.0.1" }}:${direct.port}/${TunnelSocket.DEFAULT_TIMEOUT_MS}")
            assertWithMessage("nothing reached the direct address").that(direct.acceptedSoFar()).isEqualTo(0)
        }
    }

    @Test
    fun aTunnelThatIsDownNeverFallsBackToTheDirectAddress() {
        Echo().use { direct ->
            engine.failStart = "The peer's Endpoint vpn.example could not be found."
            val creds = SshCredentials("127.0.0.1", direct.port, "u", tunnelId = 1)
            val e = assertThrows(JSchException::class.java) { socketFactoryFor(creds).createSocket(creds.host, creds.port) }
            assertThat(e.message).isEqualTo("Tunnel \"Home\" could not start: The peer's Endpoint vpn.example could not be found.")
            engine.failStart = null
            val refused = SshCredentials("refused.inside", direct.port, "u", tunnelId = 1)
            assertThrows(JSchException::class.java) { socketFactoryFor(refused).createSocket(refused.host, refused.port) }
            tunnels.remove(1)
            val gone = assertThrows(JSchException::class.java) { socketFactoryFor(creds).createSocket(creds.host, creds.port) }
            assertThat(gone.message).contains("no longer exists")
            assertWithMessage("a selected tunnel never goes direct").that(direct.acceptedSoFar()).isEqualTo(0)
        }
    }

    /**
     * A WireGuard tunnel whose peer never answers starts without complaint (WireGuard has no
     * connection to fail), so each dial through it timed out like a host that is down. With no
     * handshake from the peer for longer than WireGuard keeps a session (180 s), it is the tunnel
     * that is down, in its name; the host is "Offline (tunnel down)" with that reason.
     */
    @Test
    fun aWireGuardPeerThatDoesNotAnswerIsTheTunnelDownNotTheHost() {
        val silent = SshCredentials("silent.inside", 22, "u", tunnelId = 1)
        fun dialFailure(): String = assertThrows(JSchException::class.java) {
            socketFactoryFor(silent).createSocket(silent.host, silent.port)
        }.message.orEmpty()

        engine.handshake = 0
        val never = dialFailure()
        assertThat(never).isEqualTo(
            "Tunnel \"Home\" is not answering: its WireGuard peer has not replied since the tunnel started. " +
                "Check the peer's Endpoint and that WireGuard runs there.",
        )
        assertThat(TunnelManager.isTunnelDown(never)).isTrue()

        engine.handshake = now / 1000 - 300
        val stale = dialFailure()
        assertThat(stale).startsWith("Tunnel \"Home\" is not answering: its WireGuard peer last replied 5 min ago.")
        assertThat(TunnelManager.isTunnelDown(stale)).isTrue()

        // The peer answered a minute ago: the tunnel is up, the host behind it is not answering.
        engine.handshake = now / 1000 - 60
        val host = dialFailure()
        assertThat(host).contains("timeout")
        assertThat(TunnelManager.isTunnelDown(host)).isFalse()

        // Other kinds have no handshake to go by.
        tunnels[1] = tunnels.getValue(1).copy(kind = TunnelKinds.NEBULA)
        engine.handshake = 0
        assertThat(TunnelManager.isTunnelDown(dialFailure())).isFalse()
    }

    /**
     * The first dial through a new tunnel starts its first handshake, and the peer can answer late (a
     * tailnet's subnet router answers once its control server has told it about the new node). That
     * dial timed out, so a share's first check said "unreachable" and a host's first connect failed,
     * and the next was fine. A dial that timed out before any handshake, in the tunnel's first
     * minute, is now made again, at most twice; after a handshake, or later, a timeout is the answer.
     */
    @Test
    fun theFirstDialThroughATunnelWaitsForItsFirstHandshake() {
        val check = ShareRoute.TUNNEL_CHECK_MS
        for (kind in listOf(TunnelKinds.WIREGUARD, TunnelKinds.TAILSCALE)) {
            TunnelManager.stopAll()
            tunnels[1] = tunnels.getValue(1).copy(kind = kind)
            engine.handshake = 0
            engine.dials.clear()
            val answer = ShareTunnelSockets.reach(ShareRoute(1), "SMB", "late.inside", 445, check)
            assertWithMessage("$kind: a share's first check").that(answer).isNull()
            assertThat(engine.dials).containsExactly("late.inside:445/$check", "late.inside:445/$check").inOrder()

            engine.handshake = 0
            val host = SshCredentials("late.inside", 22, "u", tunnelId = 1)
            socketFactoryFor(host).createSocket(host.host, host.port).close()
        }

        // After a handshake, a timeout is the host's: one dial.
        TunnelManager.stopAll()
        tunnels[1] = tunnels.getValue(1).copy(kind = TunnelKinds.WIREGUARD)
        val silent = SshCredentials("silent.inside", 22, "u", tunnelId = 1)
        engine.handshake = now / 1000 - 60
        engine.dials.clear()
        assertThrows(JSchException::class.java) { socketFactoryFor(silent).createSocket(silent.host, silent.port) }
        assertThat(engine.dials).hasSize(1)

        // A peer that never answers: the first dial and two more, then the tunnel is down.
        engine.handshake = 0
        engine.dials.clear()
        val never = assertThrows(JSchException::class.java) { socketFactoryFor(silent).createSocket(silent.host, silent.port) }
        assertThat(engine.dials).hasSize(1 + TunnelManager.FIRST_HANDSHAKE_REDIALS)
        assertThat(TunnelManager.isTunnelDown(never.message.orEmpty())).isTrue()
        // A minute after the tunnel started, it is no longer waited for: one timeout per dial.
        now += TunnelManager.FIRST_HANDSHAKE_WINDOW_MS
        engine.dials.clear()
        assertThrows(JSchException::class.java) { socketFactoryFor(silent).createSocket(silent.host, silent.port) }
        assertThat(engine.dials).hasSize(1)

        // Nebula reports no handshakes, so nothing tells a slow first one from a host that is down.
        TunnelManager.stopAll()
        tunnels[1] = tunnels.getValue(1).copy(kind = TunnelKinds.NEBULA)
        engine.dials.clear()
        assertThrows(JSchException::class.java) { socketFactoryFor(silent).createSocket(silent.host, silent.port) }
        assertThat(engine.dials).hasSize(1)
    }

    @Test
    fun aHostWithoutATunnelDialsDirectlyAsBefore() {
        Echo().use { direct ->
            val creds = SshCredentials("127.0.0.1", direct.port, "u")
            val socket = socketFactoryFor(creds).createSocket(creds.host, creds.port)
            assertThat(roundTrip(socket)).isEqualTo("ping")
            socket.close()
            assertThat(engine.starts).isEmpty()
            assertThat(direct.acceptedOnce(1)).isEqualTo(1)
        }
    }

    @Test
    fun theTunnelAddressReplacesOnlyTheHostsOwnName() {
        val creds = SshCredentials("nas.lan", 22, "u", tunnelId = 1, tunnelHost = " 100.64.0.7 ")
        socketFactoryFor(creds).createSocket("NAS.lan", 22).close()
        socketFactoryFor(creds).createSocket("bastion.example", 2222).close()
        assertThat(engine.dials.map { it.substringBefore('/') }).containsExactly("100.64.0.7:22", "bastion.example:2222").inOrder()
        assertThat(HostRoute.socketFactory("h", null, "x")).isNull()
    }

    @Test
    fun aTunnelStartsOnceRestartsOnANewConfigurationAndStopsWhenIdle() = assertLifecycle(TunnelKinds.WIREGUARD)

    @Test
    fun aNebulaTunnelStartsOnUseAndStopsWhenIdle() = assertLifecycle(TunnelKinds.NEBULA)

    private fun assertLifecycle(kind: String, host: String = "10.0.0.5", first: String = "conf-1", changed: String = "conf-2") {
        tunnels[1] = tunnels.getValue(1).copy(kind = kind, config = first)
        val link = TunnelManager.dial(1, host, 22, 1_000, TunnelUse.SSH)
        TunnelManager.dial(1, host, 22, 1_000, TunnelUse.SSH).close()
        assertThat(engine.starts).containsExactly(first)
        TunnelManager.refresh()
        assertThat(TunnelManager.statuses.value[1]?.connections).isEqualTo(1)

        now += TunnelManager.IDLE_STOP_MS * 2
        TunnelManager.stopIdle()
        assertWithMessage("an open connection keeps it up").that(TunnelManager.statuses.value).containsKey(1)

        link.close()
        TunnelManager.stopIdle()
        assertWithMessage("idle for long enough").that(TunnelManager.statuses.value).doesNotContainKey(1)
        assertThat(engine.closed).isEqualTo(1)

        TunnelManager.dial(1, host, 22, 1_000, TunnelUse.SSH).close()
        tunnels[1] = tunnels[1]!!.copy(config = changed)
        TunnelManager.dial(1, host, 22, 1_000, TunnelUse.SSH).close()
        assertThat(engine.starts).containsExactly(first, first, changed).inOrder()
        assertThat(engine.closed).isEqualTo(2)
        now += TunnelManager.IDLE_STOP_MS - 1
        TunnelManager.stopIdle()
        assertWithMessage("not idle yet").that(TunnelManager.statuses.value).containsKey(1)
        TunnelManager.stop(1)
        assertThat(TunnelManager.statuses.value).isEmpty()
        assertThat(TunnelManager.check(TunnelKinds.WIREGUARD, "bad")).isEqualTo("Line 1: nope.")
    }

    @Test
    fun anIdleStopSkipsATunnelWithADialInFlight() {
        val link = arrayOfNulls<TunnelLink>(1)
        val failure = arrayOfNulls<Throwable>(1)
        val dialling = thread(isDaemon = true) {
            runCatching { TunnelManager.dial(1, "slow.inside", 22, 1_000, TunnelUse.SSH) }
                .onSuccess { link[0] = it }
                .onFailure { failure[0] = it }
        }
        assertThat(engine.slowDialEntered.await(10, java.util.concurrent.TimeUnit.SECONDS)).isTrue()
        now += TunnelManager.IDLE_STOP_MS * 2
        TunnelManager.stopIdle()
        assertWithMessage("a dial in flight keeps it up").that(TunnelManager.statuses.value).containsKey(1)
        engine.slowDialRelease.countDown()
        dialling.join(10_000)
        assertThat(failure[0]).isNull()
        link[0]?.close()
        now += TunnelManager.IDLE_STOP_MS * 2
        TunnelManager.stopIdle()
        assertWithMessage("idle once the dial finished").that(TunnelManager.statuses.value).doesNotContainKey(1)
    }

    /**
     * A dial that has its tunnel but has not yet marked itself in flight must keep an idle
     * stop from closing that tunnel under it. The dial is held in its clock read — where it
     * marks used and claims its flight — while an idle stop runs: the stop must wait for
     * the claim, not close the tunnel ahead of it.
     */
    @Test
    fun aDialNotYetMarkedInFlightKeepsItsTunnelFromAnIdleStop() {
        TunnelManager.start(1)
        now += TunnelManager.IDLE_STOP_MS * 2
        val entered = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        val armed = AtomicInteger(1)
        TunnelManager.clock = {
            if (Thread.currentThread().name == "tunnel-dial-under-test" && armed.getAndSet(0) == 1) {
                entered.countDown()
                release.await(10, java.util.concurrent.TimeUnit.SECONDS)
            }
            now
        }
        val dialFailure = arrayOfNulls<Throwable>(1)
        val dialling = thread(name = "tunnel-dial-under-test", isDaemon = true) {
            runCatching { TunnelManager.dial(1, "10.0.0.5", 22, 1_000, TunnelUse.SSH).close() }
                .exceptionOrNull()?.let { dialFailure[0] = it }
        }
        assertThat(entered.await(10, java.util.concurrent.TimeUnit.SECONDS)).isTrue()
        val stopper = thread(name = "tunnel-idle-stopper", isDaemon = true) { TunnelManager.stopIdle() }
        // Long enough for an unclaimed tunnel's stop to run to completion; a claimed one's
        // stop is still waiting on the per-tunnel lock when this returns.
        stopper.join(1_000)
        release.countDown()
        dialling.join(10_000)
        stopper.join(10_000)
        assertThat(dialFailure[0]).isNull()
        assertWithMessage("the dial's tunnel was not closed under it").that(engine.closed).isEqualTo(0)
        assertThat(TunnelManager.statuses.value).containsKey(1)
    }

    @Test
    fun aNonIoStartFailureIsRecordedAsTheTunnelsProblem() {
        engine.failWith = IllegalStateException("gomobile exploded")
        val refused = assertThrows(IOException::class.java) { TunnelManager.start(1) }
        assertThat(refused.message).contains("gomobile exploded")
        assertThat(TunnelManager.problems.value[1]).isEqualTo(refused.message)
        assertThat(TunnelManager.isTunnelDown(refused.message.orEmpty())).isTrue()
    }

    @Test
    fun aFailingNodeLookupIsRecordedAsTheTunnelsProblem() {
        engine.failNodeWith = RuntimeException("node boom")
        val refused = assertThrows(IOException::class.java) { TunnelManager.start(1) }
        assertThat(refused.message).contains("node boom")
        assertThat(TunnelManager.problems.value[1]).isEqualTo(refused.message)
    }

    @Test
    fun endpointChecksOfATunnelledHostGoThroughItOrDoNotRunAtAll() {
        Echo().use { direct ->
            val asked = mutableListOf<String>()
            val tunnel = { TunnelSocket { h, p, _ -> asked += "$h:$p"; SocketLink(Socket("127.0.0.1", inside.port)) } }
            fun rule(metric: String, target: String) =
                AlertRuleEntity(serverId = 1, metricName = metric, thresholdValue = 1f, severity = "WARNING", target = target)

            // The host's own port: through the tunnel, at the host's address inside it.
            val own = PhoneEndpointChecks.run(rule(EndpointChecks.TCP_PORT, "22"), "nas.lan", tunnel = tunnel, tunnelHost = "10.9.0.7")
            assertWithMessage(own.summary).that(own.value!!).isAtLeast(0f)
            assertThat(asked).containsExactly("10.9.0.7:22")

            // Ping cannot go through it yet, so the host is not pinged directly instead, and the
            // reason names the tunnel. Nothing is pinged: the engine would fail the test.
            val ping = PhoneEndpointChecks.run(
                rule(EndpointChecks.PING, ""), "nas.lan", tunnel = tunnel, tunnelHost = "10.9.0.7", tunnelName = "home-wg",
                pings = object : PingEngine {
                    override fun echo(target: String, count: Int, timeoutMs: Int, ttl: Int?) = error("pinged $target directly")
                    override suspend fun reachable(target: String, timeoutMs: Int) = error("probed $target directly")
                },
            )
            assertThat(ping.value).isNull()
            assertThat(ping.summary).isEqualTo(
                "Not checked: ping through home-wg isn't available yet. TCP port and certificate checks go through it.",
            )

            // Another address the rule names is checked as before, directly.
            val other = PhoneEndpointChecks.run(rule(EndpointChecks.TCP_PORT, "127.0.0.1:${direct.port}"), "nas.lan", tunnel = tunnel, tunnelHost = "10.9.0.7")
            assertWithMessage(other.summary).that(other.value!!).isAtLeast(0f)
            assertThat(asked).hasSize(1)
            assertThat(direct.acceptedOnce(1)).isEqualTo(1)
        }
    }

    @Test
    fun anAccessTunnelCarriesOnlyTheHostsSshSession() {
        accessTunnel("ssh.example.com")
        fun rule(metric: String, target: String) =
            AlertRuleEntity(serverId = 1, metricName = metric, thresholdValue = 1f, severity = "WARNING", target = target)
        val viaTunnel = { TunnelSocketFactory.javaSocket(1, TunnelUse.OTHER) }

        // The SSH session goes through it.
        val creds = SshCredentials("nas.lan", 22, "u", tunnelId = 1, tunnelHost = "ssh.example.com")
        socketFactoryFor(creds).createSocket(creds.host, creds.port).use { assertThat(roundTrip(it)).isEqualTo("ping") }

        // A port check must not find the port open because the WebSocket opened: it is not run,
        // and says why, so no alert fires either way.
        for (check in listOf(rule(EndpointChecks.TCP_PORT, "8080"), rule(EndpointChecks.TCP_PORT, "22"), rule(EndpointChecks.TLS_EXPIRY, ""))) {
            val result = PhoneEndpointChecks.run(check, "nas.lan", tunnel = viaTunnel, tunnelHost = "ssh.example.com")
            assertWithMessage(check.metricName).that(result.value).isNull()
            assertThat(result.summary).isEqualTo(
                "Not checked: \"Edge\" is a Cloudflare Access tunnel: it carries SSH only, so this connection cannot go through it. " +
                    "Pick another tunnel, or None (direct).",
            )
        }
        // Nor does a web client, such as Proxmox VE's, get a connection.
        assertThrows(TunnelCannotCarry::class.java) { TunnelHttpSocketFactory(1).createSocket("pve.lan", 8006) }
        assertWithMessage("only the SSH session reached the tunnel").that(engine.dials).hasSize(1)

        // Another kind carries them, so the refusal is Access's alone.
        tunnels[1] = tunnels.getValue(1).copy(kind = TunnelKinds.WIREGUARD)
        val open = PhoneEndpointChecks.run(rule(EndpointChecks.TCP_PORT, "8080"), "nas.lan", tunnel = viaTunnel, tunnelHost = "10.9.0.7")
        assertWithMessage(open.summary).that(open.value!!).isAtLeast(0f)
    }

    /**
     * A saved Telnet host with a tunnel is reached only through it, like an SSH host (OB-1: it used
     * a plain Socket and always went direct); with none, directly, as before.
     */
    @Test
    fun aTelnetHostWithATunnelIsDialledOnlyThroughIt() = runBlocking<Unit> {
        Echo().use { direct ->
            val session = TelnetSession.open("telnet.lan", direct.port, cols = 80, rows = 24, tunnelId = 1)
            session.close()
            assertThat(engine.dials).containsExactly("telnet.lan:${direct.port}/${TunnelTiming.TUNNEL_CONNECT_MS}")
            assertWithMessage("nothing reached the direct address").that(direct.acceptedSoFar()).isEqualTo(0)

            TelnetSession.open("127.0.0.1", direct.port, cols = 80, rows = 24).close()
            assertWithMessage("with no tunnel it goes direct").that(direct.acceptedOnce(1)).isEqualTo(1)
            assertThat(engine.dials).hasSize(1)
        }
    }

    /** A tunnel that is down fails the Telnet connection; it never falls back to the direct address. */
    @Test
    fun aTelnetHostsTunnelThatIsDownNeverFallsBackToDirect() = runBlocking<Unit> {
        Echo().use { direct ->
            engine.failStart = "The peer's Endpoint vpn.example could not be found."
            assertThrows(IOException::class.java) { runBlocking { TelnetSession.open("127.0.0.1", direct.port, 80, 24, tunnelId = 1) } }
            assertWithMessage("a selected tunnel never goes direct").that(direct.acceptedSoFar()).isEqualTo(0)
        }
    }

    /**
     * A saved Kubernetes cluster with a tunnel is asked only through it (OB-1: its client was a
     * plain OkHttpClient() and always went direct), and the phone looks its name up nowhere.
     */
    @Test
    fun aKubernetesClusterWithATunnelIsAskedOnlyThroughIt() = runBlocking<Unit> {
        Echo().use { direct ->
            val cluster = KubeClusterEntity(name = "lab", server = "https://kube.lan:${direct.port}", token = "t")
            // The echo is no Kubernetes API, so the request fails after the connection opened.
            assertThrows(Exception::class.java) { runBlocking { KubeApi(cluster, tunnelId = 1).namespaces() } }
            assertThat(engine.dials).isNotEmpty()
            assertThat(engine.dials.map { it.substringBefore('/') }.toSet()).containsExactly("kube.lan:${direct.port}")
            assertWithMessage("nothing reached the direct address").that(direct.acceptedSoFar()).isEqualTo(0)

            val directCluster = cluster.copy(server = "https://127.0.0.1:${direct.port}")
            assertThrows(Exception::class.java) { runBlocking { KubeApi(directCluster, tunnelId = null).namespaces() } }
            assertWithMessage("with no tunnel it goes direct").that(direct.acceptedOnce(1)).isAtLeast(1)
            assertThat(engine.dials.map { it.substringBefore('/') }.toSet()).containsExactly("kube.lan:${direct.port}")
        }
    }

    /** Cloudflare Access reaches one published SSH service, so neither a Telnet host nor a cluster goes through it. */
    @Test
    fun anAccessTunnelCarriesNoTelnetOrKubernetesConnection() = runBlocking<Unit> {
        tunnels[1] = tunnels.getValue(1).copy(name = "Edge", kind = TunnelKinds.CLOUDFLARE_ACCESS)
        Echo().use { direct ->
            assertThrows(TunnelCannotCarry::class.java) { runBlocking { TelnetSession.open("telnet.lan", direct.port, 80, 24, tunnelId = 1) } }
            val cluster = KubeClusterEntity(name = "lab", server = "https://kube.lan:${direct.port}", token = "t")
            val refused = assertThrows(Exception::class.java) { runBlocking { KubeApi(cluster, tunnelId = 1).namespaces() } }
            assertThat(generateSequence<Throwable>(refused) { it.cause }.any { it is TunnelCannotCarry }).isTrue()
            assertThat(engine.dials).isEmpty()
            assertWithMessage("nothing reached the direct address").that(direct.acceptedSoFar()).isEqualTo(0)
        }
    }

    /**
     * Every place that dials through a host's tunnel, and what it says it carries. A new one must
     * be added here, deciding first whether a Cloudflare Access tunnel can carry it.
     */
    @Test
    fun everyDialThroughATunnelSaysWhatItCarries() {
        val root = listOf(File("src/main/java"), File("app/src/main/java")).first { it.isDirectory }
        val calls = Regex("""TunnelManager\.dial\([^\n]*|javaSocket\([^\n]*|Tunnel(Http)?SocketFactory\([^\n]*|TunnelProbe\.\w+\(""")
        val found = root.walkTopDown().filter { it.extension == "kt" }.flatMap { file ->
            calls.findAll(file.readText()).map { file.relativeTo(root).invariantSeparatorsPath.substringAfter("omniterm/") + ": " + it.value.trim() }
        }.toSortedSet()
        assertThat(found).containsExactly(
            // Endpoint checks of a tunnelled host: TCP port and certificate.
            "ui/AppViewModel.kt: javaSocket(id, com.jetsetslow.omniterm.data.tunnel.TunnelUse.OTHER) } },",
            // Network shares: smbj, commons-net (control and passive data) and OkHttp for WebDAV, as
            // plain TCP, which Cloudflare Access refuses; and the share list's check, which says per
            // protocol (an SFTP share's is SSH). SFTP itself is the SSH session's, below.
            "data/shares/ShareTunnelSockets.kt: TunnelHttpSocketFactory(tunnelId, rename, route.connectTimeoutMs, route.owner)",
            "data/shares/ShareTunnelSockets.kt: javaSocket(tunnelId, use, route.owner, route.address(own)) }",
            // The SSH session, SFTP, jump hosts and proxies, through JSch.
            "data/tunnel/TunnelSocketFactory.kt: TunnelSocketFactory(it, TunnelAddress(host, tunnelHost), owner = owner, jumpHost = jumpHost) }",
            "data/tunnel/TunnelSocketFactory.kt: TunnelSocketFactory(",
            "data/tunnel/TunnelSocketFactory.kt: javaSocket(tunnelId, TunnelUse.SSH, owner, address, jumpHost)",
            "data/tunnel/TunnelSocketFactory.kt: javaSocket(tunnelId: Int, use: TunnelUse, owner: TunnelOwner = TunnelOwner.HOST, address: TunnelAddress? = null, jumpHost: Boolean = false): Socket =",
            "data/tunnel/TunnelSocketFactory.kt: TunnelManager.dial(tunnelId, host, port, timeout, use, owner, address ?: TunnelAddress(host, \"\"), jumpHost) }",
            "data/tunnel/TunnelSocketFactory.kt: TunnelManager.dial(tunnelId, rename(host), port, timeout, TunnelUse.OTHER, owner) }",
            "data/tunnel/TunnelSocketFactory.kt: TunnelHttpSocketFactory(",
            // HostRoute.http: every OkHttp client that takes a tunnel (Proxmox VE, WebDAV shares,
            // Kubernetes), as plain TCP, which Cloudflare Access refuses.
            "data/tunnel/TunnelSocketFactory.kt: TunnelHttpSocketFactory(tunnelId, rename(host.trim(), tunnelHost), timeoutMs, owner)).dns(TunnelDns)",
            // HostRoute.connect: a plain TCP connection (Telnet), which Cloudflare Access refuses.
            "data/tunnel/TunnelSocketFactory.kt: javaSocket(tunnelId, TunnelUse.OTHER, owner) else Socket()",
            // A Nebula configuration's Test, through the tunnel already running it.
            "data/tunnel/TunnelProbe.kt: TunnelManager.dial(id, host.trim(), port, TIMEOUT_MS, TunnelUse.OTHER).close()",
            // The editors' Test buttons, which start their own test tunnel.
            "ui/NebulaConfigTest.kt: TunnelProbe.nebula(",
            "ui/VpnTunnelsScreen.kt: TunnelProbe.access(",
        )
    }

    /**
     * Test in a Nebula tunnel's editor while that tunnel runs: a second node with its certificate
     * would take its place at its peers and drop its connections, so the test goes through the
     * running tunnel and the open session keeps working. Other settings for the same Nebula
     * address are refused instead of started.
     */
    @Test
    fun aNebulaTestWhileItsTunnelRunsKeepsTheOpenSession() {
        tunnels[1] = tunnels.getValue(1).copy(name = "Lab", kind = TunnelKinds.NEBULA)
        val session = TunnelSocketFactory(1).createSocket("10.88.0.3", 22)
        assertThat(roundTrip(session)).isEqualTo("ping")

        assertThat(TunnelProbe.nebula("conf-1", "10.88.0.3", 22, engine)).isTrue()
        assertWithMessage("no second node was started").that(engine.starts).containsExactly("conf-1")
        assertThat(engine.closed).isEqualTo(0)
        assertWithMessage("the open session still works").that(roundTrip(session)).isEqualTo("ping")
        assertThat(engine.dials.map { it.substringBefore('/') }).containsExactly("10.88.0.3:22", "10.88.0.3:22")

        val other = assertThrows(IOException::class.java) { TunnelProbe.nebula("conf-1\ncipher: chachapoly", "10.88.0.3", 22, engine) }
        assertThat(other.message).startsWith("Tunnel \"Lab\" is running with this certificate's Nebula address.")
        assertThat(engine.starts).containsExactly("conf-1")
        assertThat(roundTrip(session)).isEqualTo("ping")
        session.close()

        // Once it is down, a test starts its own tunnel and stops it again.
        TunnelManager.stop(1)
        assertThat(TunnelProbe.nebula("conf-1", "10.88.0.3", 22, engine)).isFalse()
        assertThat(engine.starts).containsExactly("conf-1", "conf-1").inOrder()
        assertThat(engine.closed).isEqualTo(2)
    }

    /**
     * Two saved Nebula tunnels whose certificates have one Nebula address: the second is refused
     * while the first runs, by the rule Test uses, and the first one's open session keeps working.
     * Once the first stops, the second starts. Kinds without a node identity run side by side.
     */
    @Test
    fun twoSavedNebulaTunnelsWithOneAddressNeverRunAtOnce() {
        tunnels[1] = tunnels.getValue(1).copy(name = "Lab", kind = TunnelKinds.NEBULA)
        tunnels[2] = TunnelEntity(id = 2, name = "Lab from the laptop", kind = TunnelKinds.NEBULA, config = "conf-1\ncipher: chachapoly")
        tunnels[3] = TunnelEntity(id = 3, name = "Lab again", kind = TunnelKinds.NEBULA, config = "conf-1")
        val session = TunnelSocketFactory(1).createSocket("10.88.0.3", 22)
        assertThat(roundTrip(session)).isEqualTo("ping")

        for (id in listOf(2, 3)) {
            val refused = assertThrows(IOException::class.java) { TunnelManager.dial(id, "10.88.0.3", 22, 1_000, TunnelUse.SSH) }
            val name = tunnels.getValue(id).name
            assertThat(refused.message).isEqualTo(
                "Tunnel \"$name\" could not start: tunnel \"Lab\" is running with this certificate's Nebula address. Running both would drop each other's connections: stop \"Lab\" under Tools, VPN tunnels, first.",
            )
            assertWithMessage("the tunnels list says why").that(TunnelManager.problems.value[id]).isEqualTo(refused.message)
            assertThrows(IOException::class.java) { TunnelManager.start(id) }
        }
        assertWithMessage("no second node was started").that(engine.starts).containsExactly("conf-1")
        assertThat(engine.closed).isEqualTo(0)
        assertWithMessage("the open session still works").that(roundTrip(session)).isEqualTo("ping")
        session.close()

        // Once the first is down, the second starts and holds the address in turn.
        TunnelManager.stop(1)
        TunnelManager.dial(2, "10.88.0.3", 22, 1_000, TunnelUse.SSH).close()
        assertThat(engine.starts).containsExactly("conf-1", "conf-1\ncipher: chachapoly").inOrder()
        assertThat(TunnelManager.problems.value).doesNotContainKey(2)
        val back = assertThrows(IOException::class.java) { TunnelManager.dial(1, "10.88.0.3", 22, 1_000, TunnelUse.SSH) }
        assertThat(back.message).contains("tunnel \"Lab from the laptop\" is running with this certificate's Nebula address.")

        // Stopped for being idle, it gives the address back too.
        now += TunnelManager.IDLE_STOP_MS * 2
        TunnelManager.stopIdle()
        TunnelManager.dial(1, "10.88.0.3", 22, 1_000, TunnelUse.SSH).close()
        assertThat(engine.starts).hasSize(3)

        // A tunnel that failed to start holds nothing.
        TunnelManager.stop(1)
        engine.failStart = "no route"
        assertThrows(IOException::class.java) { TunnelManager.dial(3, "10.88.0.3", 22, 1_000, TunnelUse.SSH) }
        engine.failStart = null
        TunnelManager.dial(2, "10.88.0.3", 22, 1_000, TunnelUse.SSH).close()
        TunnelManager.stop(2)
        TunnelManager.stop(3)

        // WireGuard tunnels have no node identity: two run side by side.
        tunnels[4] = TunnelEntity(id = 4, name = "Home", kind = TunnelKinds.WIREGUARD, config = "conf-1")
        tunnels[5] = TunnelEntity(id = 5, name = "Office", kind = TunnelKinds.WIREGUARD, config = "conf-1")
        TunnelManager.dial(4, "10.0.0.5", 22, 1_000, TunnelUse.SSH).close()
        TunnelManager.dial(5, "10.0.0.5", 22, 1_000, TunnelUse.SSH).close()
        assertThat(TunnelManager.statuses.value.keys).containsExactly(4, 5)
    }

    @Test
    fun aPooledSessionIsNeverSharedAcrossRoutes() {
        val pool = com.jetsetslow.omniterm.data.ssh.SshSessionPool(connectTimeoutMs = 1_000)
        val direct = SshCredentials("nas.lan", 22, "u")
        val viaHome = direct.copy(tunnelId = 1)
        val keys = listOf(direct, viaHome, direct.copy(tunnelId = 2), viaHome.copy(tunnelHost = "10.9.0.7"), viaHome.copy(jumpTunnelHost = "10.9.0.7")).map(pool::key)
        assertWithMessage("a direct session, and each tunnel and address inside it, are separate").that(keys.toSet()).hasSize(5)
        assertThat(pool.key(viaHome.copy())).isEqualTo(pool.key(viaHome))
    }

    @Test
    fun aTunnelSocketBehavesAsASocketForTheClientsThatUseIt() {
        var asked: Triple<String, Int, Int>? = null
        var link: SocketLink? = null
        val socket = TunnelSocket { h, p, t -> asked = Triple(h, p, t); SocketLink(Socket("127.0.0.1", inside.port)).also { link = it } }
        assertThrows(SocketException::class.java) { socket.getInputStream() }
        socket.soTimeout = 700
        socket.tcpNoDelay = true
        socket.keepAlive = true
        socket.connect(InetSocketAddress.createUnresolved("box.lab", 2222), 4_000)
        assertThat(asked).isEqualTo(Triple("box.lab", 2222, 4_000))
        assertThat(link!!.socket.soTimeout).isEqualTo(700)
        assertThat(socket.isConnected).isTrue()
        assertThat(socket.port).isEqualTo(2222)
        assertThat(roundTrip(socket)).isEqualTo("ping")
        assertThrows(SocketException::class.java) { socket.connect(InetSocketAddress.createUnresolved("x", 1)) }
        socket.close()
        assertThat(socket.isClosed).isTrue()
        assertThat(link!!.socket.isClosed).isTrue()
        assertThrows(SocketException::class.java) { socket.getOutputStream() }
        val unset = TunnelSocket { h, p, t -> asked = Triple(h, p, t); SocketLink(Socket("127.0.0.1", inside.port)) }
        unset.connect(InetSocketAddress.createUnresolved("y", 1))
        assertWithMessage("no timeout given uses the dial default").that(asked!!.third).isEqualTo(TunnelSocket.DEFAULT_TIMEOUT_MS)
        unset.close()
    }

    @Test
    fun aTailscaleTunnelThatIsNotSignedInFailsClosedAndDirectHostsAreUntouched() {
        tunnels[2] = TunnelEntity(id = 2, name = "Tailnet", kind = TunnelKinds.TAILSCALE, config = "{}")
        Echo().use { direct ->
            engine.state = TunnelStates.NEEDS_LOGIN
            val creds = SshCredentials("127.0.0.1", direct.port, "u", tunnelId = 2)
            val e = assertThrows(JSchException::class.java) { socketFactoryFor(creds).createSocket(creds.host, creds.port) }
            assertThat(e.message).isEqualTo("Tunnel \"Tailnet\" is not signed in. Sign it in under Tools, VPN tunnels.")
            assertThat(engine.kinds).containsExactly(TunnelKinds.TAILSCALE)
            assertWithMessage("nothing is dialled inside a tunnel that is not signed in").that(engine.dials).isEmpty()
            assertThat(TunnelManager.statuses.value[2]?.authUrl).isEqualTo("https://login.example/a/1")

            engine.state = TunnelStates.NEEDS_APPROVAL
            val waiting = assertThrows(JSchException::class.java) { socketFactoryFor(creds).createSocket(creds.host, creds.port) }
            assertThat(waiting.message).contains("waiting for its tailnet's admin")
            assertWithMessage("a selected tunnel never goes direct").that(direct.acceptedSoFar()).isEqualTo(0)

            // Once signed in, the same tunnel carries the connection, without starting again.
            engine.state = TunnelStates.RUNNING
            val socket = socketFactoryFor(creds).createSocket(creds.host, creds.port)
            assertThat(roundTrip(socket)).isEqualTo("ping")
            socket.close()
            assertThat(engine.starts).hasSize(1)
            assertThat(direct.acceptedSoFar()).isEqualTo(0)

            // A host without a tunnel still connects directly.
            val plain = SshCredentials("127.0.0.1", direct.port, "u")
            socketFactoryFor(plain).createSocket(plain.host, plain.port).close()
            assertThat(direct.acceptedOnce(1)).isEqualTo(1)
        }
    }

    @Test
    fun aTailscaleTunnelKeepsItsNodeInTheStoreItIsGiven() {
        val kept = mutableMapOf(2 to "before")
        val folder = java.nio.file.Files.createTempDirectory("omniterm-node").toFile()
        TunnelManager.attachSource({ tunnels[it] }, TunnelManager.NodeStates({ kept[it].orEmpty() }, { id, state -> kept[id] = state }, { java.io.File(folder, "node-$it") }))
        tunnels[2] = TunnelEntity(id = 2, name = "Tailnet", kind = TunnelKinds.TAILSCALE, config = "{}")
        TunnelManager.start(2)
        val node = engine.node!!
        assertThat(node.load()).isEqualTo("before")
        node.save("after")
        assertThat(kept[2]).isEqualTo("after")
        assertThat(node.scratch).isEqualTo(java.io.File(folder, "node-2"))
        assertWithMessage("a tunnel started without a host is up").that(TunnelManager.statuses.value).containsKey(2)
        folder.deleteRecursively()
    }
}
