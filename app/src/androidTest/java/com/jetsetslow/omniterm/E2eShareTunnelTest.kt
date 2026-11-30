package com.jetsetslow.omniterm

import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.NetworkShareEntity
import com.jetsetslow.omniterm.data.TunnelKinds
import com.jetsetslow.omniterm.data.shares.ShareRoute
import com.jetsetslow.omniterm.data.shares.ShareTunnelSockets
import com.jetsetslow.omniterm.data.tunnel.CurrentWifi
import com.jetsetslow.omniterm.data.tunnel.TailscaleSettings
import com.jetsetslow.omniterm.data.tunnel.TunnelManager
import com.jetsetslow.omniterm.ui.AppViewModel
import kotlinx.coroutines.runBlocking
import org.apache.commons.net.ftp.FTPClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import java.io.IOException

/**
 * Network shares through each kind of VPN tunnel, against the repository's `shares` fixture (SMB,
 * FTP and WebDAV on one seeded folder) and, for SFTP, internal-a's SSH. The fixture is on the
 * internal network too, which only the tunnels reach (scripts/test-hosts/docker-compose.yml), so a
 * share at an address inside a tunnel answers only through it. As a user would see it:
 * - each share is checked and browsed through its tunnel, never directly, and its card and the
 *   open share's header show the tunnel's badge;
 * - FTP goes through in passive mode, and active mode is refused with the reason;
 * - a share whose tunnel's peer never answers is "Offline (tunnel down)" with the tunnel's reason;
 *   on a Wi-Fi that tunnel is not needed on it is checked again directly at once, without a
 *   refresh, and shows no badge; taken off that list, it is behind its tunnel again;
 * - a tunnel a share still uses cannot be deleted.
 * WireGuard, every check: `./scripts/test-hosts.sh suite E2eShareTunnelTest
 * omniterm_e2e_share_tunnels=yes wg_client_key wg_server_pub user pass network_host`.
 * Tailscale: `... omniterm_e2e_share_tailscale=yes ts_key shares_behind user pass` (after
 * `test-hosts.sh tailnet`). Nebula: `... omniterm_e2e_share_nebula=yes nebula_config user pass`
 * (after `test-hosts.sh nebula`). Screenshots `share-tunnel-*` in the app's files folder.
 * Everything it adds is removed again.
 */
class E2eShareTunnelTest {
    @get:Rule val composeRule = createAndroidComposeRule<MainActivity>()

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val repository by lazy { AppRepository(AppDatabase.getDatabase(context)) }
    private val stamp = System.currentTimeMillis().toString().takeLast(6)
    private val addedShares = mutableListOf<Int>()

    @Test fun sharesBehindAWireGuardTunnelAreReachedOnlyThroughIt() {
        assumeTrue(E2eArgs.on("omniterm_e2e_share_tunnels"))
        val clientKey = E2eArgs.require("wg_client_key")
        val serverPub = E2eArgs.require("wg_server_pub")
        val user = E2eArgs.require("user")
        val pass = E2eArgs.require("pass")
        val networkHost = E2eArgs.require("network_host")
        withModel { vm ->
            val tunnelName = "E2E share WireGuard $stamp"
            val tunnelId = saveTunnel(vm, tunnelName, wireGuardTestConf(clientKey, serverPub, endpoint = "10.0.2.2:51820", dns = "10.77.0.1"), TunnelKinds.WIREGUARD)
            // Names only the tunnel's DNS knows (lab.vpn is 10.77.0.1 inside it), for each protocol.
            throughTunnel(
                vm, tunnelId, tunnelName, user, pass, address = "shares.lab.vpn", sftpAddress = "internal-a.lab.vpn", sftpPort = 22,
                shot = "share-tunnel-wireguard",
            )

            // Active FTP cannot cross a tunnel: refused with the reason, before anything is opened.
            val active = FTPClient()
            try {
                ShareTunnelSockets.connectFtp(active, "shares.lab.vpn", 21, ShareRoute(tunnelId))
                assertTrue("logged in through the tunnel", active.login(user, pass))
                active.enterLocalActiveMode()
                val refused = runCatching { active.listFiles("/") }.exceptionOrNull()
                assertTrue("$refused", refused is IOException)
                assertEquals(ShareTunnelSockets.ACTIVE_REFUSED, refused!!.message)
            } finally {
                runCatching { active.disconnect() }
            }

            // A tunnel whose peer never answers: nothing answers at its Endpoint.
            val brokenName = "E2E share broken $stamp"
            val brokenId = saveTunnel(vm, brokenName, wireGuardTestConf(clientKey, serverPub, endpoint = "10.0.2.2:51829", dns = null), TunnelKinds.WIREGUARD)
            // Directly it is this machine's published SMB port; through the tunnel, 10.77.0.1 is inside
            // its AllowedIPs, so the dial waits on the silent peer instead of being refused at once.
            val stranded = addShare(
                NetworkShareEntity(
                    name = "E2E share stranded $stamp", protocol = "SMB", address = networkHost, port = 445, sharePath = "fixture",
                    username = user, password = pass, anonymous = false, tunnelId = brokenId, tunnelHost = "10.77.0.1",
                ),
            )
            assertTrue(
                "never reached directly while behind its tunnel",
                checkUntil(vm, stranded, 150_000) { downReason(vm, stranded.id)?.contains("is not answering") == true }
                    .startsWith("${stranded.name}: unreachable through tunnel \"$brokenName\""),
            )
            composeRule.assertShareTunnelDown(vm, stranded.id, shot = "share-tunnel-down")
            assertTrue(runBlocking { repository.getAllNetworkShares() }.single { it.id == stranded.id }.lastStatus == "unreachable")

            // On a Wi-Fi the tunnel is not needed on, the share is checked again directly, at once: the
            // tunnel cannot connect, so an answer can only have come the direct way.
            val wifi = composeRule.currentWifiName()
            saveWifiList(vm, brokenId, brokenName, listOf(wifi))
            composeRule.waitUntil(60_000) { downReason(vm, stranded.id) == null && statusOf(stranded.id) == "online" }
            composeRule.assertNoShareTunnelBadge(vm, stranded.id, brokenName, shot = "share-tunnel-home-wifi")
            val home = composeRule.browseShare(vm, stranded, tunnelId = null, tunnelName = null, shot = "share-tunnel-home-wifi-browse")
            assertTrue("$home", home.getOrThrow().contains("fixture.txt"))

            // Off the list again: behind its tunnel, checked again there, and never direct.
            saveWifiList(vm, brokenId, brokenName, emptyList())
            composeRule.waitUntil(150_000) { downReason(vm, stranded.id) != null || statusOf(stranded.id) == "unreachable" }
            assertTrue("never direct once off the list", statusOf(stranded.id) != "online")
            val away = composeRule.browseShare(vm, stranded, tunnelId = null, tunnelName = null)
            assertTrue("the browser fails instead of going direct: $away", away.isFailure)

            // A tunnel a share still uses cannot be deleted.
            var refusal: String? = "pending"
            composeRule.runOnUiThread { vm.deleteTunnel(brokenId) { refusal = it } }
            composeRule.waitUntil(15_000) { refusal != "pending" }
            assertNotNull(refusal)
            assertTrue(refusal!!, refusal!!.contains(stranded.name))
        }
    }

    @Test fun sharesBehindATailnetAreReachedOnlyThroughIt() {
        assumeTrue(E2eArgs.on("omniterm_e2e_share_tailscale"))
        val authKey = E2eArgs.require("ts_key")
        val behind = E2eArgs.require("shares_behind")
        val user = E2eArgs.require("user")
        val pass = E2eArgs.require("pass")
        withModel { vm ->
            val tunnelName = "E2E share Tailnet $stamp"
            val config = TailscaleSettings("http://10.0.2.2:8085", authKey, "omniterm-e2e-shares-$stamp").toConfig()
            val tunnelId = saveTunnel(vm, tunnelName, config, TunnelKinds.TAILSCALE)
            // The fixture's address on the internal network, which the tailnet's subnet router routes.
            throughTunnel(vm, tunnelId, tunnelName, user, pass, address = behind, sftpAddress = null, sftpPort = 0, shot = "share-tunnel-tailscale", firstContact = true)
        }
    }

    @Test fun sharesBehindANebulaNodeAreReachedOnlyThroughIt() {
        assumeTrue(E2eArgs.on("omniterm_e2e_share_nebula"))
        val config = E2eArgs.privateFile("nebula_config")
        val user = E2eArgs.require("user")
        val pass = E2eArgs.require("pass")
        withModel { vm ->
            val tunnelName = "E2E share Nebula $stamp"
            val tunnelId = saveTunnel(vm, tunnelName, config, TunnelKinds.NEBULA)
            // The fixture node forwards its share ports to the shares fixture, and :22 to internal-a.
            throughTunnel(vm, tunnelId, tunnelName, user, pass, address = "10.88.0.3", sftpAddress = "10.88.0.3", sftpPort = 22, shot = "share-tunnel-nebula")
        }
    }

    /**
     * SMB, FTP and WebDAV shares at [address] (and SFTP at [sftpAddress], when given) through tunnel
     * [tunnelId]: each is checked through it, shows its badge, and lists the fixture's files. With
     * [firstContact] the first check is the tunnel's first traffic ([firstContactCheck]).
     */
    private fun throughTunnel(
        vm: AppViewModel, tunnelId: Int, tunnelName: String, user: String, pass: String,
        address: String, sftpAddress: String?, sftpPort: Int, shot: String, firstContact: Boolean = false,
    ) {
        fun share(protocol: String, at: String, port: Int, path: String) = NetworkShareEntity(
            name = "E2E share $protocol $stamp", protocol = protocol, address = at, port = port, sharePath = path,
            username = user, password = pass, anonymous = false, tunnelId = tunnelId,
        )
        val shares = listOfNotNull(
            share("SMB", address, 445, "fixture"),
            share("FTP", address, 21, "/"),
            // The fixture's WebDAV is plain HTTP on 8080 inside the lab (8082 on this machine).
            share("WEBDAV", address, 8080, "/fixture"),
            sftpAddress?.let { share("SFTP", it, sftpPort, "/") },
        ).map(::addShare)
        for (share in shares) {
            val online = "${share.name}: online through tunnel \"$tunnelName\" on ${share.address}:${share.port}."
            val message = if (firstContact && share == shares.first()) firstContactCheck(vm, share, tunnelId, online) else check(vm, share)
            assertEquals(online, message)
            val protocol = share.protocol.lowercase()
            composeRule.assertShareTunnelBadge(vm, share.id, tunnelId, tunnelName, shot = "$shot-$protocol-card")
            val listed = composeRule.browseShare(vm, share, tunnelId, tunnelName, shot = "$shot-$protocol-browse")
            val names = listed.getOrElse { throw AssertionError("${share.name}: ${it.message}", it) }
            if (share.protocol != "SFTP") assertTrue("${share.name}: $names", "fixture.txt" in names)
        }
    }

    private fun withModel(body: (AppViewModel) -> Unit) {
        val vm = ViewModelProvider(composeRule.activity)[AppViewModel::class.java]
        composeRule.runOnUiThread { vm.isAppLocked = false }
        val screenshotsBlocked = composeRule.allowE2eScreenshots(vm)
        try {
            body(vm)
        } finally {
            // What Android reports, after the location permission a suite may have given.
            CurrentWifi.refresh()
            runCatching { composeRule.blockE2eScreenshots(vm, screenshotsBlocked) }
            composeRule.runOnUiThread { vm.closeShareBrowser() }
            runBlocking {
                repository.getAllNetworkShares().filter { it.id in addedShares }.forEach { repository.deleteNetworkShare(it) }
            }
            vm.tunnels.value.filter { it.name.endsWith(stamp) }.forEach { t ->
                var done: String? = "pending"
                composeRule.runOnUiThread { vm.deleteTunnel(t.id) { done = it } }
                composeRule.waitUntil(15_000) { done != "pending" }
            }
            TunnelManager.stopAll()
        }
    }

    private fun addShare(share: NetworkShareEntity): NetworkShareEntity {
        val id = runBlocking { repository.insertNetworkShare(share) }.toInt()
        addedShares += id
        return share.copy(id = id)
    }

    private fun saveTunnel(vm: AppViewModel, name: String, config: String, kind: String): Int {
        var saved: String? = "pending"
        composeRule.runOnUiThread { vm.saveTunnel(null, name, config, null, kind) { saved = it } }
        composeRule.waitUntil(15_000) { saved != "pending" }
        assertEquals(null, saved)
        composeRule.waitUntil(15_000) { vm.tunnels.value.any { it.name == name } }
        return vm.tunnels.value.single { it.name == name }.id
    }

    private fun saveWifiList(vm: AppViewModel, tunnelId: Int, name: String, wifi: List<String>) {
        var saved: String? = "pending"
        composeRule.runOnUiThread { vm.saveTunnel(tunnelId, name, null, wifi) { saved = it } }
        composeRule.waitUntil(15_000) { saved != "pending" }
        assertEquals(null, saved)
    }

    /** Tests [share] as its card's Test button does: the message it shows. */
    private fun check(vm: AppViewModel, share: NetworkShareEntity, timeoutMs: Long = 60_000): String {
        composeRule.runOnUiThread { vm.dismissNetworkShareMessage(); vm.testNetworkShare(share) }
        var message: String? = null
        composeRule.waitUntil(timeoutMs) { composeRule.runOnUiThread { message = vm.networkShareMessage }; message != null }
        return message!!
    }

    /**
     * The first check through a new tailnet node. WireGuard sends nothing until something is dialled,
     * so this check starts the node's first handshake with the subnet router, and against the
     * repository's Headscale that took 10 to 20 s (answered on the second or third try), past one
     * check's 15 s ([ShareRoute.TUNNEL_CHECK_MS]). So a check that failed while the tunnel had no
     * handshake yet is made again, within [timeoutMs]; once one is done, the next answer is the
     * result. A tunnel that never shakes hands fails here, saying so.
     */
    private fun firstContactCheck(vm: AppViewModel, share: NetworkShareEntity, tunnelId: Int, online: String, timeoutMs: Long = 90_000): String {
        val until = System.currentTimeMillis() + timeoutMs
        while (true) {
            val shookHands = handshakeAt(tunnelId) > 0
            val message = check(vm, share)
            if (message == online || shookHands) return message
            assertTrue("no handshake through the tunnel in ${timeoutMs / 1000} s: $message", System.currentTimeMillis() < until)
            println("E2eShareTunnelTest: first contact before any handshake, checking again: $message")
        }
    }

    /** When [tunnelId]'s newest handshake completed (Unix seconds), as of its last connection; 0 before the first. */
    private fun handshakeAt(tunnelId: Int): Long = TunnelManager.statuses.value[tunnelId]?.lastHandshake ?: 0L

    /** Tests [share] again every 20 s until [done], within [timeoutMs]: the last message. */
    private fun checkUntil(vm: AppViewModel, share: NetworkShareEntity, timeoutMs: Long, done: () -> Boolean): String {
        val until = System.currentTimeMillis() + timeoutMs
        var message = check(vm, share)
        while (!done()) {
            assertTrue("not yet: $message", System.currentTimeMillis() < until)
            Thread.sleep(20_000)
            message = check(vm, share)
        }
        return message
    }

    private fun downReason(vm: AppViewModel, shareId: Int): String? {
        var reason: String? = null
        composeRule.runOnUiThread { reason = vm.shareTunnelDownReasons[shareId] }
        return reason
    }

    private fun statusOf(shareId: Int): String? = runBlocking { repository.getAllNetworkShares() }.firstOrNull { it.id == shareId }?.lastStatus
}
