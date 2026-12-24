package com.jetsetslow.omniterm

import android.app.Application
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.NetworkShareEntity
import com.jetsetslow.omniterm.data.PortProbe
import com.jetsetslow.omniterm.data.TunnelEntity
import com.jetsetslow.omniterm.data.TunnelKinds
import com.jetsetslow.omniterm.data.shares.ShareRoute
import com.jetsetslow.omniterm.data.ssh.SshCredentials
import com.jetsetslow.omniterm.data.ssh.SshTransport
import com.jetsetslow.omniterm.data.ssh.TerminalSession
import com.jetsetslow.omniterm.data.tunnel.CurrentWifi
import com.jetsetslow.omniterm.data.tunnel.GoTunnelEngine
import com.jetsetslow.omniterm.data.tunnel.HostRoute
import com.jetsetslow.omniterm.data.tunnel.LiveRoutes
import com.jetsetslow.omniterm.data.tunnel.RunningTunnel
import com.jetsetslow.omniterm.data.tunnel.SocketLink
import com.jetsetslow.omniterm.data.tunnel.TunnelEngine
import com.jetsetslow.omniterm.data.tunnel.TunnelLink
import com.jetsetslow.omniterm.data.tunnel.TunnelManager
import com.jetsetslow.omniterm.data.tunnel.TunnelNetworks
import com.jetsetslow.omniterm.data.tunnel.TunnelNode
import com.jetsetslow.omniterm.data.tunnel.TunnelStates
import com.jetsetslow.omniterm.ui.AppViewModel
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import kotlin.concurrent.thread

/**
 * Network shares follow their VPN tunnel as hosts do: a share with a tunnel is checked, and Tested,
 * only through it and never directly, and its check is the share list's badge; on a Wi-Fi the
 * tunnel is not needed on it is checked directly; a tunnel that carries nothing makes it "Offline
 * (tunnel down)" with the reason; a Cloudflare Access tunnel is refused for SMB, FTP and WebDAV and
 * taken for SFTP; a tunnel a share uses cannot be deleted; and a share whose route changes, by an
 * edit or the phone joining a Wi-Fi, leaves the old one and is checked again over the new one.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@OptIn(ExperimentalCoroutinesApi::class)
class ShareTunnelRouteRobolectricTest {
    @get:Rule val keyStore = TestAndroidKeyStore()

    private val application: Application get() = ApplicationProvider.getApplicationContext()

    @Test
    fun aShareWithATunnelIsCheckedOnlyThroughItNeverDirectly() = withModel { model, main, repository ->
        val home = repository.insertTunnel(TunnelEntity(name = "Home", config = CONF))
        val share = share(repository, "media", tunnelId = home, tunnelHost = "10.77.0.9")

        withContext(main) { model.testNetworkShare(share) }
        val message = waitForMessage(model, main)
        // Availability for a browsable (SMB) share is an authenticated listing, and this
        // suite's loopback listener is not an SMB server — it accepts and hangs up, so the
        // negotiation EOFs and the share legitimately reads unreachable with no badge. (The
        // reachability tests below use NFS shares, whose check *is* reachability, to prove
        // the badge and route-change behaviour this fake endpoint can satisfy.) What this
        // test proves is the route: the probe dialled only through the tunnel, at the
        // tunnel address, and never directly.
        assertTrue(
            "probe through the tunnel, reported offline: $message",
            message.startsWith("media: unreachable through tunnel \"Home\" on 10.77.0.9:445."),
        )
        assertEquals("only through the tunnel, at its tunnel address", listOf("10.77.0.9:445"), engine.dials.distinct())
        assertTrue("never directly: ${probe.asked}", probe.asked.none { it.startsWith("nas.invalid") })
        assertNull("no badge: the fake endpoint never answered as SMB", LiveRoutes.through.value[LiveRoutes.share(share.id)])
        assertEquals("unreachable", repository.getAllNetworkShares().single { it.id == share.id }.lastStatus)
    }

    @Test
    fun onAWifiTheTunnelIsNotNeededOnTheShareIsCheckedDirectly() = withModel { model, main, repository ->
        val home = repository.insertTunnel(TunnelEntity(name = "Home", config = CONF, directWifi = TunnelNetworks.stored(listOf("Home"))))
        // NFS: a save-only protocol whose availability check is reachability — what the fake
        // direct probe and loopback listener can honestly answer (see the SMB test above).
        val share = share(repository, "media", tunnelId = home, tunnelHost = "10.77.0.9", protocol = "NFS")
        HostRoute.wifiName = { "Home" }

        withContext(main) { model.testNetworkShare(share) }
        assertEquals("media: online on nas.invalid:445.", waitForMessage(model, main))
        assertTrue("checked directly at its own address: ${probe.asked}", probe.asked.contains("nas.invalid:445"))
        assertTrue("not through the tunnel: ${engine.dials}", engine.dials.isEmpty())
        assertNull("no badge for a direct check", LiveRoutes.through.value[LiveRoutes.share(share.id)])
    }

    @Test
    fun aShareWhoseTunnelCarriesNothingIsOfflineBecauseOfItAndNeverTriedDirectly() = withModel { model, main, repository ->
        engine.state = TunnelStates.NEEDS_LOGIN
        val tailnet = repository.insertTunnel(TunnelEntity(name = "Tailnet", kind = TunnelKinds.TAILSCALE, config = TS_CONF))
        // NFS, as in the direct-check test: reachability is its check, so the loopback
        // listener answering (by accepting) is a genuine "online" once signed in.
        val share = share(repository, "media", tunnelId = tailnet, protocol = "NFS")

        withContext(main) { model.testNetworkShare(share) }
        val message = waitForMessage(model, main)
        assertTrue(message, message.startsWith("media: unreachable through tunnel \"Tailnet\" on nas.invalid:445. Tunnel \"Tailnet\" is not signed in."))
        assertTrue(withContext(main) { model.networkShareMessageIsError })
        val reason = withContext(main) { model.shareTunnelDownReasons[share.id] }
        assertTrue("its card says why: $reason", reason.orEmpty().contains("is not signed in"))
        assertTrue("never directly: ${probe.asked}", probe.asked.isEmpty())
        assertNull(LiveRoutes.through.value[LiveRoutes.share(share.id)])
        assertEquals("unreachable", repository.getAllNetworkShares().single { it.id == share.id }.lastStatus)

        // Signed in, the next check reaches it and the reason goes.
        engine.state = TunnelStates.RUNNING
        withContext(main) { model.dismissNetworkShareMessage(); model.testNetworkShare(share) }
        assertEquals("media: online through tunnel \"Tailnet\" on nas.invalid:445.", waitForMessage(model, main))
        assertFalse(withContext(main) { share.id in model.shareTunnelDownReasons })
    }

    /**
     * A browsable (SMB) share behind a tunnel whose peer never answers: the one reach dial
     * classifies it tunnel-down by itself — exactly one dial, no authenticated retry behind
     * it and no second dial to classify with. (Probing authenticated first and dialling again
     * to classify took two dial sequences through the silent peer, ~90 s on device.)
     */
    @Test
    fun aBrowsableShareWhoseTunnelPeerNeverAnswersIsClassifiedByTheOneReachDial() = withModel { model, main, repository ->
        engine.dialFailure = IOException(
            "Tunnel \"Home\" is not answering: its WireGuard peer has not replied since the tunnel started. " +
                "Check the peer's Endpoint and that WireGuard runs there.",
        )
        val home = repository.insertTunnel(TunnelEntity(name = "Home", config = CONF))
        val share = share(repository, "media", tunnelId = home)

        withContext(main) { model.testNetworkShare(share) }
        val message = waitForMessage(model, main)
        assertTrue(message, message.startsWith("media: unreachable through tunnel \"Home\" on nas.invalid:445. Tunnel \"Home\" is not answering"))
        val reason = withContext(main) { model.shareTunnelDownReasons[share.id] }
        assertTrue("its card says why: $reason", reason.orEmpty().contains("is not answering"))
        assertEquals("one dial only: ${engine.dials}", listOf("nas.invalid:445"), engine.dials.toList())
        assertTrue("never directly: ${probe.asked}", probe.asked.isEmpty())
        assertEquals("unreachable", repository.getAllNetworkShares().single { it.id == share.id }.lastStatus)
    }

    /** A share whose tunnel no longer exists (a backup's that did not come back) names the share, and is never tried directly. */
    @Test
    fun aShareWhoseTunnelNoLongerExistsSaysSoInItsOwnNameAndIsNeverTriedDirectly() = withModel { model, main, repository ->
        val share = share(repository, "media", tunnelId = 999)

        withContext(main) { model.testNetworkShare(share) }
        val message = waitForMessage(model, main)
        assertTrue(message, message.endsWith("The VPN tunnel picked for share \"media\" no longer exists. Pick another in the share's settings, or None."))
        assertFalse("not a host's: $message", "host" in message)
        val reason = withContext(main) { model.shareTunnelDownReasons[share.id] }
        assertTrue("its card says why: $reason", reason.orEmpty().contains("share \"media\" no longer exists"))
        assertTrue("never directly: ${probe.asked}", probe.asked.isEmpty())
        assertTrue("nothing dialled: ${engine.dials}", engine.dials.isEmpty())
        assertEquals("unreachable", repository.getAllNetworkShares().single { it.id == share.id }.lastStatus)
    }

    @Test
    fun aCloudflareAccessTunnelIsRefusedForSmbFtpAndWebDavAndTakenForSftp() = withModel { model, main, repository ->
        val edge = repository.insertTunnel(TunnelEntity(name = "Edge", kind = TunnelKinds.CLOUDFLARE_ACCESS, config = ACCESS_CONF))
        for (protocol in listOf("SMB", "FTP", "WEBDAV")) {
            withContext(main) {
                model.dismissNetworkShareMessage()
                model.saveNetworkShare(NetworkShareEntity(name = "media", protocol = protocol, address = "nas.invalid", port = 445, sharePath = "media", tunnelId = edge))
            }
            assertEquals(ShareRoute.cannotCarry(protocol, TunnelKinds.CLOUDFLARE_ACCESS, "Edge"), waitForMessage(model, main))
            assertTrue(withContext(main) { model.networkShareMessageIsError })
        }
        assertTrue("none was saved", repository.getAllNetworkShares().isEmpty())

        withContext(main) {
            model.dismissNetworkShareMessage()
            model.saveNetworkShare(
                NetworkShareEntity(
                    name = "files", protocol = "SFTP", address = "nas.invalid", port = 22, anonymous = false,
                    username = "lab", password = "pw-lab", tunnelId = edge, tunnelHost = " ssh.example.com ",
                ),
            )
        }
        assertEquals("Saved files.", waitForMessage(model, main))
        val saved = repository.getAllNetworkShares().single()
        assertEquals(edge, saved.tunnelId)
        assertEquals("ssh.example.com", saved.tunnelHost)
    }

    @Test
    fun aTunnelAShareUsesCannotBeDeleted() = withModel { model, main, repository ->
        val home = repository.insertTunnel(TunnelEntity(name = "Home", config = CONF))
        share(repository, "media", tunnelId = home)
        var result: String? = "pending"
        withContext(main) { model.deleteTunnel(home) { result = it } }
        assertTrue(waitUntil { result != "pending" })
        assertEquals("Still used by media. Change them to use something else, or nothing, first.", result)
        assertEquals(home, repository.getTunnel(home)?.id)
    }

    @Test
    fun aShareWhoseTunnelIsTakenAwayLeavesItAndIsCheckedDirectly() = withModel { model, main, repository ->
        val home = repository.insertTunnel(TunnelEntity(name = "Home", config = CONF))
        // NFS, as above: its reachability check is what records (and then drops) the badge.
        val share = share(repository, "media", tunnelId = home, protocol = "NFS")
        withContext(main) { model.testNetworkShare(share) }
        waitForMessage(model, main)
        assertEquals(mapOf(LiveRoutes.CHECK to home), LiveRoutes.through.value[LiveRoutes.share(share.id)])
        probe.asked.clear()

        withContext(main) { model.dismissNetworkShareMessage(); model.saveNetworkShare(share.copy(tunnelId = null, tunnelHost = "")) }
        assertEquals("Saved media.", waitForMessage(model, main))
        assertTrue("checked again, directly: ${probe.asked}", waitUntil { probe.asked.contains("nas.invalid:445") })
        assertNull("its badge went with the old route", LiveRoutes.through.value[LiveRoutes.share(share.id)])
        assertNull(repository.getAllNetworkShares().single().tunnelId)
    }

    @Test
    fun joiningTheWifiTheTunnelIsNotNeededOnChecksTheShareAgainDirectly() = withModel { model, main, repository ->
        val home = repository.insertTunnel(TunnelEntity(name = "Home", config = CONF, directWifi = TunnelNetworks.stored(listOf("Home"))))
        // NFS, as above: its reachability check is what records (and then drops) the badge.
        val share = share(repository, "media", tunnelId = home, protocol = "NFS")
        withContext(main) { model.testNetworkShare(share) }
        waitForMessage(model, main)
        assertEquals(mapOf(LiveRoutes.CHECK to home), LiveRoutes.through.value[LiveRoutes.share(share.id)])
        probe.asked.clear()

        // The phone joins Home: the tunnel's hosts and shares move off it, and the share is checked directly.
        HostRoute.wifiName = { "Home" }
        CurrentWifi.set(CurrentWifi.State(onWifi = true, name = "Home"))
        assertTrue("checked again directly: ${probe.asked}", waitUntil { probe.asked.contains("nas.invalid:445") })
        assertNull("no badge once direct", LiveRoutes.through.value[LiveRoutes.share(share.id)])
    }

    // ---- the harness ----

    /** A tunnel that connects every dial to a server on loopback that answers and hangs up, and records it. */
    private class LoopbackEngine : TunnelEngine {
        val dials = CopyOnWriteArrayList<String>()
        @Volatile var state = TunnelStates.RUNNING

        /** When set, every dial fails with it (after recording), as a silent peer's does. */
        @Volatile var dialFailure: IOException? = null
        private val server = ServerSocket(0, 50, InetAddress.getLoopbackAddress()).also { server ->
            thread(isDaemon = true) { while (!server.isClosed) runCatching { server.accept().close() } }
        }
        override fun check(kind: String, config: String): String? = null
        override fun start(kind: String, config: String, resolve: (String) -> List<String>, node: TunnelNode): RunningTunnel = object : RunningTunnel {
            override val state: String get() = this@LoopbackEngine.state
            override fun dial(host: String, port: Int, timeoutMs: Int): TunnelLink {
                dials += "$host:$port"
                dialFailure?.let { throw it }
                return SocketLink(Socket(InetAddress.getLoopbackAddress(), server.localPort))
            }
            override val connections = 0
            override val lastHandshake = 1L
            override val bytesIn = 0L
            override val bytesOut = 0L
            override fun close() {}
        }
        fun close() = server.close()
    }

    /** The direct check: every share answers, and each address asked is recorded. */
    private class RecordingProbe : PortProbe {
        val asked = CopyOnWriteArrayList<String>()
        override fun open(host: String, port: Int, timeoutMs: Int): Boolean {
            asked += "$host:$port"
            return true
        }
    }

    private class IdleTransport : SshTransport {
        override fun forgetCredentials(creds: SshCredentials) = Unit
        override suspend fun exec(creds: SshCredentials, command: String, stdin: String?): String = ""
        override suspend fun execStream(creds: SshCredentials, command: String, stdin: String?, onChunk: suspend (String) -> Unit): String = ""
        override suspend fun testConnection(creds: SshCredentials): String? = null
        override suspend fun openShell(creds: SshCredentials, cols: Int, rows: Int, onPhaseChange: ((String) -> Unit)?): TerminalSession =
            error("no terminal is opened here")
    }

    private val engine = LoopbackEngine()
    private val probe = RecordingProbe()

    private suspend fun share(
        repository: AppRepository,
        name: String,
        tunnelId: Int?,
        tunnelHost: String = "",
        protocol: String = "SMB",
    ): NetworkShareEntity {
        val share = NetworkShareEntity(name = name, protocol = protocol, address = "nas.invalid", port = 445, sharePath = name, tunnelId = tunnelId, tunnelHost = tunnelHost)
        return share.copy(id = repository.insertNetworkShare(share).toInt())
    }

    private suspend fun waitForMessage(model: AppViewModel, main: CoroutineDispatcher): String {
        var message: String? = null
        assertTrue("a message on the Shares tab", waitUntil(15_000) { withContext(main) { model.networkShareMessage }?.also { message = it } != null })
        return message!!
    }

    private suspend fun waitUntil(timeoutMs: Long = 10_000, check: suspend () -> Boolean): Boolean =
        withTimeoutOrNull(timeoutMs) {
            while (!check()) delay(25)
            true
        } ?: false

    private fun withModel(body: suspend (AppViewModel, CoroutineDispatcher, AppRepository) -> Unit) = runBlocking {
        // Real time: AppViewModel does its database work on Dispatchers.IO.
        val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        Dispatchers.setMain(main)
        val store = ViewModelStore()
        val db = AppDatabase.getDatabase(application)
        val repository = AppRepository(db)
        val phones = HostRoute.wifiName
        try {
            withContext(Dispatchers.IO) { db.clearAllTables() }
            TunnelManager.stopAll()
            LiveRoutes.clear()
            TunnelManager.engine = engine
            CurrentWifi.set(CurrentWifi.State(onWifi = true, name = "Cafe"))
            HostRoute.wifiName = { "Cafe" }
            val model = withContext(main) { AppViewModel(application, IdleTransport()) }
            store.put("shares", model)
            withContext(main) { model.portProbe = probe }
            // The share list's own first check runs 3 s after the app starts, before any share is
            // saved here; the next is a minute away. So only the test's checks, and re-checks, run.
            delay(FIRST_PROBE_MS)
            body(model, main, repository)
        } finally {
            try {
                clearViewModelsAndAwaitTerminalJobs(store, main)
            } finally {
                TunnelManager.stopAll()
                TunnelManager.engine = GoTunnelEngine
                LiveRoutes.clear()
                HostRoute.wifiName = phones
                CurrentWifi.set(CurrentWifi.State())
                engine.close()
                withContext(Dispatchers.IO) { db.clearAllTables() }
                Dispatchers.resetMain()
                main.close()
            }
        }
    }

    private companion object {
        const val FIRST_PROBE_MS = 3_500L
        const val CONF = "[Interface]\nPrivateKey = a-private-key-for-the-test\n"
        const val TS_CONF = "{\"controlUrl\":\"\",\"authKey\":\"\",\"hostname\":\"omniterm-test\"}"
        const val ACCESS_CONF = "{\"hostname\":\"ssh.example.com\"}"
    }
}
