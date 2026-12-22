package com.jetsetslow.omniterm

import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.lifecycle.ViewModelProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.data.TunnelEntity
import com.jetsetslow.omniterm.data.tunnel.CurrentWifi
import com.jetsetslow.omniterm.data.tunnel.TunnelManager
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.BroadcastStatus
import com.jetsetslow.omniterm.ui.Screen
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

/**
 * Per-host VPN tunnels against the repository's WireGuard fixture (scripts/test-hosts, service
 * `wireguard`), the only way to reach internal-a from outside. As a user sets it up:
 * - a broken configuration is refused on the screen, the fixture's is saved;
 * - a host named internal-a.lab.vpn, found only by the tunnel's DNS, is reached through it;
 * - a host that answers directly, once its tunnel is picked, is never dialled directly again: not by
 *   a pooled session from before, and not when its tunnel cannot connect;
 * - on a Wi-Fi a tunnel is listed as not needed on, its host is reached directly, and off that
 *   list it is behind the tunnel again;
 * - a bookmark on a host reached through the tunnel shows its badge in Files' Bookmarks;
 * - renamed in its editor while it runs, the tunnel's new name is on the host's badge at once;
 * - a tunnel whose peer never answers is named as the reason its host is offline ("is not
 *   answering"), and a host whose route changes (its tunnel's Wi-Fi list saved, the phone leaving
 *   or rejoining that Wi-Fi) is checked again over its new route without a refresh;
 * - a tunnel a host still uses cannot be deleted;
 * - the host list's badge names the tunnel only while a host's connection goes through it, and a
 *   host's own Ping is refused while the host is reached only through its tunnel, but runs on the
 *   Wi-Fi the tunnel is not needed on (screenshots `vpn-*` in the app's files folder);
 * - a host behind a linked jump host on the same tunnel is reached through the jump host's address
 *   inside the tunnel, with the host key already saved for that jump host.
 * Run with `./scripts/test-hosts.sh suite E2eVpnTunnelTest omniterm_e2e_vpn=yes wg_client_key
 * wg_server_pub user pass`. Everything it adds is removed again.
 */
class E2eVpnTunnelTest {
    @get:Rule val composeRule = createAndroidComposeRule<MainActivity>()

    /**
     * The bastion is 10.0.2.2:2203 outside the tunnel, which the tunnel refuses to carry (it is
     * outside AllowedIPs), and 10.77.0.1:2203 inside it. internal-a, linked to it as its jump host and
     * on the same tunnel, connects only by the address inside; off the tunnel, by the one outside.
     */
    @Test fun aHostBehindALinkedJumpHostOnTheSameTunnelIsReachedThroughIt() = runBlocking {
        assumeTrue(E2eArgs.on("omniterm_e2e_vpn"))
        val conf = wireGuardTestConf(E2eArgs.require("wg_client_key"), E2eArgs.require("wg_server_pub"), endpoint = "10.0.2.2:51820", dns = "10.77.0.1")
        val user = E2eArgs.require("user")
        val pass = E2eArgs.require("pass")
        val repository = AppRepository(AppDatabase.getDatabase(InstrumentationRegistry.getInstrumentation().targetContext))
        val vm = ViewModelProvider(composeRule.activity)[AppViewModel::class.java]
        composeRule.runOnUiThread { vm.isAppLocked = false }
        val outside = "10.0.2.2"
        val internal = "omniterm-test-internal-a"
        val names = listOf("E2E VPN inner", "E2E VPN bastion")
        val tunnel = repository.insertTunnel(TunnelEntity(name = "E2E WireGuard jump", config = conf))
        try {
            val bastion = E2eLabHosts.save(
                vm,
                ServerEntity(name = names[1], host = outside, port = 2203, username = user, authType = "password", authPassword = pass, tunnelId = tunnel, tunnelHost = "10.77.0.1"),
            )
            E2eLabHosts.connectOnce(vm, bastion)
            val inner = E2eLabHosts.save(
                vm,
                ServerEntity(
                    name = names[0], host = internal, port = 2222, username = user, authType = "password", authPassword = pass, tunnelId = tunnel,
                    proxyType = "ssh", proxyHost = outside, proxyPort = 2203, proxyUser = user, jumpHostId = bastion.id,
                ),
            )
            // Only internal-a's own key may be asked about: a question about the bastion's stays
            // unanswered here and fails the connection.
            suspend fun reached(host: ServerEntity) = E2eLabHosts.approvingHostKeys(vm, listOf(internal)) { vm.executeSshCommand(host, "printf 'OT-%s' READY") }
            val through = reached(inner)
            assertTrue(through, "OT-READY" in through)
            assertEquals("its connection is the tunnel's", tunnel, liveTunnelOf(inner.id)?.tunnelId)

            repository.updateServer(repository.getServerById(inner.id)!!.copy(tunnelId = null))
            val direct = reached(repository.getServerById(inner.id)!!)
            assertTrue("off the tunnel, at the address outside: $direct", "OT-READY" in direct)
        } finally {
            names.forEach { E2eLabHosts.remove(vm, it) }
            repository.deleteTunnel(tunnel)
            TunnelManager.stopAll()
        }
    }

    @Test fun hostsBehindATunnelAreReachedThroughItAndNeverDirectly() {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("omniterm_e2e_vpn") == "yes")
        val clientKey = E2eArgs.require("wg_client_key")
        val serverPub = E2eArgs.require("wg_server_pub")
        val user = E2eArgs.require("user")
        val pass = E2eArgs.require("pass")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val repository = AppRepository(AppDatabase.getDatabase(context))
        val vm = ViewModelProvider(composeRule.activity)[AppViewModel::class.java]
        composeRule.runOnUiThread { vm.isAppLocked = false }
        fun has(tag: String) = composeRule.showsNode(hasTestTag(tag))
        val stamp = System.currentTimeMillis().toString().takeLast(6)
        val tunnelName = "E2E WireGuard $stamp"
        val conf = wireGuardTestConf(clientKey, serverPub, endpoint = "10.0.2.2:51820", dns = "10.77.0.1")
        val added = mutableListOf<Int>()

        fun broadcast(serverId: Int, command: String) = composeRule.tunnelBroadcast(vm, serverId, command)

        fun addHost(name: String, host: String, port: Int, tunnelId: Int?, tunnelHost: String = ""): Int {
            var error: String? = "pending"
            composeRule.runOnUiThread {
                vm.addServer(
                    name = name, host = host, port = port, username = user, group = "E2E", authType = "password",
                    notes = "", keepAlive = 30, compression = false, proxy = "", password = pass,
                    tunnelId = tunnelId, tunnelHost = tunnelHost,
                ) { error = it }
            }
            composeRule.waitUntil(15_000) { error != "pending" }
            assertEquals(null, error)
            composeRule.waitUntil(15_000) { vm.servers.value.any { it.name == name } }
            return vm.servers.value.single { it.name == name }.id.also { added += it }
        }

        val screenshotsBlocked = composeRule.allowE2eScreenshots(vm)
        try {
            // Added on the screen: a broken configuration says why and cannot be saved.
            composeRule.runOnUiThread { vm.navigateTo(Screen.VpnTunnels) }
            composeRule.waitUntil(15_000) { has("vpn.add") }
            composeRule.onNodeWithTag("vpn.add").performClick()
            composeRule.waitUntil(10_000) { has("vpn.add.wireguard") }
            composeRule.onNodeWithTag("vpn.add.wireguard").performClick()
            composeRule.waitUntil(10_000) { has("vpn.config") }
            composeRule.onNodeWithTag("vpn.name").performTextInput(tunnelName)
            composeRule.onNodeWithTag("vpn.config").performTextInput("[Interface]\nPrivateKey = not-a-key\n")
            composeRule.waitUntil(10_000) { has("vpn.check") }
            composeRule.onNodeWithTag("vpn.check").assert(hasText("Line 2: PrivateKey is not a WireGuard key.", substring = true))
            composeRule.onNodeWithTag("vpn.save").assertIsNotEnabled()
            composeRule.onNodeWithTag("vpn.config").performTextReplacement(conf)
            composeRule.waitUntil(10_000) { !has("vpn.check") }
            composeRule.onNodeWithTag("vpn.save").performClick()
            composeRule.waitUntil(15_000) { vm.tunnels.value.any { it.name == tunnelName } }
            val tunnel: TunnelEntity = vm.tunnels.value.single { it.name == tunnelName }
            assertEquals("the screen never holds the private key", "", tunnel.config)
            val stored = runBlocking { repository.getTunnel(tunnel.id) }
            assertTrue("the configuration is kept", stored?.config?.contains(clientKey) == true)

            // A name only the tunnel's DNS knows, at an address only the tunnel reaches.
            val inside = addHost("E2E VPN inside $stamp", "internal-a.lab.vpn", 22, tunnel.id)
            val (insideStatus, insideOut) = broadcast(inside, "echo vpn-$stamp-inside")
            assertEquals(insideOut, BroadcastStatus.Success, insideStatus)
            assertTrue(insideOut, insideOut.contains("vpn-$stamp-inside"))
            composeRule.waitUntil(10_000) { TunnelManager.statuses.value[tunnel.id] != null }
            assertTrue("a handshake happened", TunnelManager.statuses.value.getValue(tunnel.id).lastHandshake > 0)
            composeRule.waitUntil(10_000) { has("vpn.status.${tunnel.id}") }
            composeRule.onNodeWithTag("vpn.status.${tunnel.id}").assert(hasText("Connected", substring = true))
            // Its badge names the tunnel while its connection goes through it, and its own Ping,
            // which would go directly, is refused.
            composeRule.assertTunnelBadge(vm, inside, tunnel.id, tunnelName, shot = "vpn-badge-through-tunnel")
            composeRule.assertBookmarkBadge(vm, inside, tunnelName, shot = "vpn-bookmark-badge")
            // Renamed in its editor while it runs (owner, 2026-12-01: "when an existing tunnel name
            // is updated the server on which it is configured still shows the old name"): the
            // host's badge names the new name, and the tunnel keeps running. Then its name again.
            val renamed = "E2E WG renamed $stamp"
            composeRule.runOnUiThread { vm.navigateTo(Screen.VpnTunnels) }
            composeRule.waitUntil(15_000) { has("vpn.edit.${tunnel.id}") }
            composeRule.onNodeWithTag("vpn.edit.${tunnel.id}").performClick()
            composeRule.waitUntil(10_000) { has("vpn.name") }
            composeRule.onNodeWithTag("vpn.name").performTextReplacement(renamed)
            composeRule.onNodeWithTag("vpn.save").performClick()
            composeRule.waitUntil(15_000) { vm.tunnels.value.any { it.id == tunnel.id && it.name == renamed } }
            assertTrue("the rename did not stop the tunnel", TunnelManager.statuses.value[tunnel.id] != null)
            composeRule.assertTunnelBadge(vm, inside, tunnel.id, renamed, shot = "vpn-badge-renamed")
            var named: String? = "pending"
            composeRule.runOnUiThread { vm.saveTunnel(tunnel.id, tunnelName, null) { named = it } }
            composeRule.waitUntil(15_000) { named != "pending" }
            assertEquals(null, named)
            composeRule.waitUntil(15_000) { liveTunnelOf(inside)?.tunnelName == tunnelName }
            composeRule.assertHostPing(vm, vm.servers.value.single { it.id == inside }, tunnelName, refused = true, shot = "vpn-ping-refused")

            // A host that answers directly...
            val direct = addHost("E2E VPN direct $stamp", "127.0.0.1", 2201, null)
            val (directStatus, directOut) = broadcast(direct, "echo vpn-$stamp-direct")
            assertEquals(directOut, BroadcastStatus.Success, directStatus)
            // ...once its tunnel is picked goes only through it, where nothing listens on 2201: the
            // pooled direct session from a moment ago is not reused, and it never falls back.
            val row: ServerEntity = vm.servers.value.single { it.id == direct }
            var saved: String? = "pending"
            composeRule.runOnUiThread { vm.updateServer(row.copy(tunnelId = tunnel.id, tunnelHost = "10.77.0.1")) { saved = it } }
            composeRule.waitUntil(15_000) { saved != "pending" }
            assertEquals(null, saved)
            composeRule.waitUntil(15_000) { vm.servers.value.single { it.id == direct }.tunnelId == tunnel.id }
            val (reroutedStatus, reroutedOut) = broadcast(direct, "echo vpn-$stamp-leaked")
            assertFalse("never reached directly: $reroutedOut", reroutedOut.contains("vpn-$stamp-leaked"))
            assertTrue(reroutedOut, reroutedStatus != BroadcastStatus.Success && reroutedOut.contains("refused", ignoreCase = true))

            // A tunnel that cannot connect fails closed too.
            var brokenSaved: String? = "pending"
            composeRule.runOnUiThread {
                vm.saveTunnel(null, "E2E broken $stamp", wireGuardTestConf(clientKey, serverPub, endpoint = "10.0.2.2:51829", dns = null)) { brokenSaved = it }
            }
            composeRule.waitUntil(15_000) { brokenSaved != "pending" }
            assertEquals(null, brokenSaved)
            composeRule.waitUntil(15_000) { vm.tunnels.value.any { it.name == "E2E broken $stamp" } }
            val broken = vm.tunnels.value.single { it.name == "E2E broken $stamp" }
            // Its address through the tunnel is inside the tunnel's AllowedIPs, so a dial waits on
            // the peer: 127.0.0.1 through it would be refused at once as outside them.
            val stranded = addHost("E2E VPN stranded $stamp", "127.0.0.1", 2201, broken.id, tunnelHost = "10.77.0.1")
            val (strandedStatus, strandedOut) = broadcast(stranded, "echo vpn-$stamp-stranded")
            assertFalse("never reached directly: $strandedOut", strandedOut.contains("vpn-$stamp-stranded"))
            assertTrue(strandedOut, strandedStatus != BroadcastStatus.Success)
            // Nothing answers at its peer's Endpoint: the host is offline because of its tunnel, in
            // the tunnel's name, rather than timing out like a host that is down.
            fun downReason(): String? { var reason: String? = null; composeRule.runOnUiThread { reason = vm.tunnelDownReasons[stranded] }; return reason }
            composeRule.runOnUiThread { vm.refreshServer(stranded) }
            composeRule.waitUntil(90_000) { downReason()?.contains("is not answering") == true }
            val silent = downReason().orEmpty()
            assertTrue(silent, silent.contains("Tunnel \"${broken.name}\" is not answering: its WireGuard peer has not replied since the tunnel started."))
            composeRule.assertTunnelDown(vm, stranded, shot = "vpn-silent-peer")

            // On a Wi-Fi its tunnel is not needed on, the stranded host is reached directly: the
            // tunnel cannot connect, so an answer can only have come the direct way. Android gives
            // the Wi-Fi's name with the location permission, which a user allows in the editor.
            val wifi = composeRule.currentWifiName()
            composeRule.onNodeWithTag("vpn.edit.${broken.id}").performScrollTo().performClick()
            composeRule.waitUntil(10_000) { has("vpn.wifi.current") }
            composeRule.onNodeWithTag("vpn.wifi.current").performScrollTo().performClick()
            composeRule.waitUntil(10_000) { has("vpn.wifi.item.$wifi") }
            composeRule.onNodeWithTag("vpn.save").performClick()
            composeRule.waitUntil(15_000) { vm.tunnels.value.single { it.id == broken.id }.directWifi == wifi }
            composeRule.waitUntil(10_000) { has("vpn.direct.${broken.id}") }
            composeRule.onNodeWithTag("vpn.direct.${broken.id}").assert(hasText("On “$wifi” now: its hosts connect directly."))
            // Saving the list checked the host again, directly: no longer down because of its tunnel.
            composeRule.waitUntil(60_000) { downReason() == null }
            // A Wi-Fi name already saved on one tunnel is offered in another tunnel's editor as a known
            // network. Picking it adds it, and manual typing still works; removing the chip leaves no change.
            composeRule.onNodeWithTag("vpn.edit.${tunnel.id}").performScrollTo().performClick()
            composeRule.waitUntil(10_000) { has("vpn.wifi.name") }
            composeRule.onNodeWithTag("vpn.wifi.known").performScrollTo().performClick()
            composeRule.waitUntil(10_000) { composeRule.showsNode(hasText(wifi)) }
            composeRule.onNode(hasText(wifi)).performClick()
            composeRule.waitUntil(10_000) { has("vpn.wifi.item.$wifi") }
            composeRule.onNodeWithTag("vpn.wifi.item.$wifi").performClick() // remove, so the edit has no changes
            composeRule.waitUntil(10_000) { !has("vpn.wifi.item.$wifi") }
            composeRule.onNodeWithTag("editor.cancel").performClick()
            composeRule.waitUntil(10_000) { !has("vpn.wifi.name") }
            // Leaving that Wi-Fi (Wi-Fi off: the phone goes on over mobile data, which no list
            // names) puts it behind the tunnel and checks it again there; rejoining checks it
            // directly again. No refresh asked for. A made-up Wi-Fi name does not last on a phone:
            // Android's next report of the real network puts the real name back within seconds.
            WifiOff().use {
                composeRule.waitUntil(60_000) { CurrentWifi.state.value.name == null }
                composeRule.waitUntil(90_000) { downReason()?.contains("is not answering") == true }
                composeRule.assertTunnelDown(vm, stranded, shot = "vpn-recheck-elsewhere")
            }
            composeRule.waitUntil(90_000) { CurrentWifi.state.value.name == wifi }
            composeRule.waitUntil(60_000) { downReason() == null }
            val (homeStatus, homeOut) = broadcast(stranded, "echo vpn-$stamp-home")
            assertEquals(homeOut, BroadcastStatus.Success, homeStatus)
            assertTrue(homeOut, homeOut.contains("vpn-$stamp-home"))
            // Direct there: no badge, and its own Ping runs.
            composeRule.assertNoTunnelBadge(vm, stranded, broken.name, shot = "vpn-home-wifi-no-badge")
            composeRule.assertHostPing(vm, vm.servers.value.single { it.id == stranded }, broken.name, refused = false, shot = "vpn-home-wifi-ping")

            // Off the list again, it is back behind its tunnel: the direct session from a moment
            // ago is not reused, and it fails instead of going direct.
            var cleared: String? = "pending"
            composeRule.runOnUiThread { vm.saveTunnel(broken.id, broken.name, null, emptyList()) { cleared = it } }
            composeRule.waitUntil(15_000) { cleared != "pending" }
            assertEquals(null, cleared)
            val (awayStatus, awayOut) = broadcast(stranded, "echo vpn-$stamp-away")
            assertFalse("never reached directly once the Wi-Fi is off the list: $awayOut", awayOut.contains("vpn-$stamp-away"))
            assertTrue(awayOut, awayStatus != BroadcastStatus.Success)
            composeRule.assertNoTunnelBadge(vm, stranded, broken.name)
            composeRule.assertHostPing(vm, vm.servers.value.single { it.id == stranded }, broken.name, refused = true, shot = "vpn-away-ping-refused")

            // A tunnel hosts still use cannot be deleted.
            var refusal: String? = "pending"
            composeRule.runOnUiThread { vm.deleteTunnel(tunnel.id) { refusal = it } }
            composeRule.waitUntil(15_000) { refusal != "pending" }
            assertNotNull(refusal)
            assertTrue(refusal!!, refusal!!.contains("E2E VPN inside $stamp"))
            assertTrue(vm.tunnels.value.any { it.id == tunnel.id })
        } finally {
            // What Android reports, after the location permission this suite gave.
            CurrentWifi.refresh()
            runCatching { composeRule.blockE2eScreenshots(vm, screenshotsBlocked) }
            composeRule.runOnUiThread {
                added.forEach { id -> vm.servers.value.find { it.id == id }?.let { vm.deleteServer(it) } }
            }
            composeRule.waitUntil(15_000) { vm.servers.value.none { it.id in added } }
            vm.tunnels.value.filter { it.name.endsWith(stamp) }.forEach { t ->
                var done: String? = "pending"
                composeRule.runOnUiThread { vm.deleteTunnel(t.id) { done = it } }
                composeRule.waitUntil(15_000) { done != "pending" }
            }
            TunnelManager.stopAll()
        }
    }
}
