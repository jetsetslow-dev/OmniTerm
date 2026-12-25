package com.jetsetslow.omniterm

import android.Manifest
import android.util.Log
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.AndroidComposeTestRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToKey
import androidx.test.ext.junit.rules.ActivityScenarioRule
import androidx.test.platform.app.InstrumentationRegistry
import com.jetsetslow.omniterm.data.NetworkShareEntity
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.data.tunnel.CurrentWifi
import com.jetsetslow.omniterm.data.tunnel.LiveRoute
import com.jetsetslow.omniterm.data.tunnel.LiveRoutes
import com.jetsetslow.omniterm.data.tunnel.TunnelManager
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.BroadcastStatus
import com.jetsetslow.omniterm.ui.HostCheck
import com.jetsetslow.omniterm.ui.Screen
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue

private typealias AppRule = AndroidComposeTestRule<ActivityScenarioRule<MainActivity>, MainActivity>

/** Shared real SSH proof for each tunnel kind, including accepting only the disposable host key. */
internal fun AppRule.tunnelBroadcast(
    vm: AppViewModel,
    serverId: Int,
    command: String,
): Pair<BroadcastStatus, String> {
    runOnUiThread { vm.runFleetBroadcast(command, listOf(serverId)) }
    waitUntil(120_000) {
        var finished = false
        runOnUiThread {
            acceptFixtureHostKey(vm)
            finished = !vm.isBroadcastExecuting && vm.broadcastResults.any { it.serverId == serverId && it.status != BroadcastStatus.Running }
        }
        finished
    }
    return runOnIdle { vm.broadcastResults.single { it.serverId == serverId }.let { it.status to it.output } }
}

/** Accepts the host key the app is asking about, if it is asking, and notes it in the log. On the UI thread. */
internal fun acceptFixtureHostKey(vm: AppViewModel) {
    if (vm.pendingHostKeyApproval == null) return
    Log.i("OmniTermE2e", "accepted a fixture's host key")
    vm.approveHostKey(true)
}

/** Saves a new tunnel of [kind] from its [config], as its editor does, and returns its id. */
internal fun AppRule.saveNewTunnel(vm: AppViewModel, name: String, config: String, kind: String): Int {
    var saved: String? = "pending"
    runOnUiThread { vm.saveTunnel(null, name, config, kind) { saved = it } }
    waitUntil(15_000) { saved != "pending" }
    assertEquals(null, saved)
    waitUntil(15_000) { vm.tunnels.value.any { it.name == name } }
    return vm.tunnels.value.single { it.name == name }.id
}

/** Adds Wi-Fi [wifi], the one the phone is on, to the home list as a user does: with its button on the VPN tunnels screen. */
internal fun AppRule.addCurrentWifiToHomeList(vm: AppViewModel, wifi: String) {
    fun shown(tag: String) = showsNode(hasTestTag(tag))
    waitUntil(10_000) { !shown("vpn.save") && shown("vpn.wifi.current") }
    homeWifiAdded += wifi
    onNodeWithTag("vpn.wifi.current").performScrollTo().performClick()
    waitUntil(10_000) { shown("vpn.wifi.item.$wifi") }
    waitUntil(15_000) { wifi in vm.homeWifi.value }
}

/** Puts Wi-Fi [name] on the one home list, or takes it off, as its card does. */
internal fun AppRule.setHomeWifi(vm: AppViewModel, name: String, listed: Boolean) {
    var saved: String? = "pending"
    if (listed) homeWifiAdded += name
    runOnUiThread { vm.setHomeWifi(name, listed) { saved = it } }
    waitUntil(15_000) { saved != "pending" }
    assertEquals(null, saved)
}

/** What the suites put on the home list, not what the device's user did. */
private val homeWifiAdded = mutableSetOf<String>()

/** Takes what a suite added off the home list, at its end: left there, no later suite's tunnel would be used. */
internal fun AppRule.leaveNoHomeWifi(vm: AppViewModel) {
    homeWifiAdded.toList().forEach { setHomeWifi(vm, it, listed = false) }
    homeWifiAdded.clear()
}

/** The tunnel host [serverId]'s connections go through now, the one its badge names; null for none. */
internal fun liveTunnelOf(serverId: Int): LiveRoute? =
    LiveRoutes.route(LiveRoutes.through.value, TunnelManager.statuses.value, TunnelManager.names.value, LiveRoutes.host(serverId))

private fun badgeOf(tunnelName: String) = hasContentDescription("Connected through tunnel $tunnelName")

/**
 * Host [serverId] was just reached through tunnel [tunnelName]: the host list shows its badge.
 * Saves the screen as [shot] when given.
 */
internal fun AppRule.assertTunnelBadge(vm: AppViewModel, serverId: Int, tunnelId: Int, tunnelName: String, shot: String? = null) {
    waitUntil(15_000) { liveTunnelOf(serverId) != null }
    assertEquals(LiveRoute(tunnelId, tunnelName), liveTunnelOf(serverId))
    onHostCard(vm, serverId) {
        waitUntil(15_000) { showsNode(badgeOf(tunnelName)) }
        shot?.let { saveScreen(it) }
    }
}

/**
 * Host [serverId] was just reached through tunnel [tunnelName]: a bookmark on it in Files'
 * Bookmarks shows the same badge. The bookmark is removed again. Saves the screen as [shot].
 */
internal fun AppRule.assertBookmarkBadge(vm: AppViewModel, serverId: Int, tunnelName: String, shot: String? = null) {
    val path = "/tmp"
    val back = runOnIdle { vm.currentScreen }
    runOnUiThread { vm.saveEndpointBookmark(serverId, null, path); vm.activeSftpTab = 0; vm.navigateTo(Screen.SFTP) }
    try {
        waitUntil(15_000) { var listed = false; runOnUiThread { listed = vm.allBookmarks.any { it.serverId == serverId } }; listed }
        waitUntil(15_000) { showsNode(badgeOf(tunnelName)) }
        shot?.let { saveScreen(it) }
    } finally {
        runOnUiThread {
            vm.allBookmarks.filter { it.serverId == serverId }.forEach(vm::removeEndpointBookmark)
            vm.navigateTo(back)
        }
    }
}

/**
 * Runs [block] on the host list searched down to host [serverId]'s card, then clears the search
 * and goes back to the screen the suite was on.
 */
private fun AppRule.onHostCard(vm: AppViewModel, serverId: Int, block: () -> Unit) {
    val name = vm.servers.value.single { it.id == serverId }.name
    val back = runOnIdle { vm.currentScreen }
    runOnUiThread { vm.serverSearchText = name; vm.navigateTo(Screen.Servers) }
    try {
        block()
    } finally {
        runOnUiThread { vm.serverSearchText = ""; vm.navigateTo(back) }
    }
}

/**
 * Host [serverId]'s tunnel cannot start: its card reads "Offline (tunnel down)" with the tunnel's
 * reason, and offers VPN tunnels. Saves the screen as [shot].
 */
internal fun AppRule.assertTunnelDown(vm: AppViewModel, serverId: Int, shot: String? = null) {
    waitUntil(60_000) { var down = false; runOnUiThread { down = serverId in vm.tunnelDownReasons }; down }
    onHostCard(vm, serverId) {
        waitUntil(15_000) { showsNode(hasTestTag("server.tunnelDown.$serverId")) }
        waitUntil(15_000) { showsNode(hasText("Offline (tunnel down)", substring = true)) }
        assertTrue(showsNode(hasText("Open VPN tunnels")))
        // Checking this host again — the poll's next interval, or a refresh — must keep saying
        // why its tunnel is down: the reason is the truth, the check is progress, not a different
        // state that hides it while it runs.
        // The refresh ends with its error. "Connecting" is not waited for: a tunnel that
        // could not start refuses at once, so the list can go from offline to offline without showing it.
        // A silent WireGuard peer costs one 15 s dial per check, and this check waits for the poll's
        // own check of the host first: 30 s is what it takes, not a limit for it.
        runOnUiThread { vm.dismissManualRefreshError(); vm.refreshServer(serverId) }
        waitUntil(60_000) {
            var known = false
            var ended = false
            runOnUiThread { known = serverId in vm.tunnelDownReasons; ended = vm.manualRefreshError != null }
            assertTrue("the reason went away during the check", known && showsNode(hasTestTag("server.tunnelDown.$serverId")))
            ended
        }
        waitUntil(10_000) { showsNode(hasText("Offline (tunnel down)", substring = true)) }
        shot?.let { saveScreen(it) }
    }
}

/** Host [serverId] went direct, or nothing carries it: no route, and no badge naming [tunnelName]. */
internal fun AppRule.assertNoTunnelBadge(vm: AppViewModel, serverId: Int, tunnelName: String, shot: String? = null) {
    assertNull(liveTunnelOf(serverId))
    onHostCard(vm, serverId) {
        waitForIdle()
        assertFalse("no badge for $tunnelName", onAllNodes(badgeOf(tunnelName), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty())
        shot?.let { saveScreen(it) }
    }
}

/**
 * A host's own Ping, from its card's menu: refused while [host] is reached only through tunnel
 * [tunnelName] here, or run (and answered) when [refused] is false. Saves the pop-up as [shot].
 */
internal fun AppRule.assertHostPing(vm: AppViewModel, host: ServerEntity, tunnelName: String, refused: Boolean, shot: String? = null) {
    val back = runOnIdle { vm.currentScreen }
    runOnUiThread { vm.serverSearchText = host.name; vm.navigateTo(Screen.Servers); vm.runHostCheck(host, HostCheck.Ping, 1) }
    waitUntil(20_000) {
        var done = false
        runOnUiThread { done = vm.hostPing.end != null && !vm.hostPing.running && vm.hostCheckLines.isNotEmpty() }
        done
    }
    val lines = runOnIdle { vm.hostCheckLines }
    if (refused) {
        assertEquals(
            listOf("Ping through $tunnelName isn't available yet. This host is reached only through that VPN tunnel here, and a ping from the phone would go to it directly."),
            lines,
        )
    } else {
        assertFalse("pinged, not refused: $lines", lines.any { "isn't available yet" in it })
    }
    shot?.let { saveScreen(it) }
    runOnUiThread { vm.closeHostCheck(); vm.serverSearchText = ""; vm.navigateTo(back) }
}

// ---- Network shares: the same badge and "tunnel down" state as hosts, on Files' Shares tab ----

/** The tunnel network share [shareId]'s connections ([use], or any of them) go through now; null for none. */
internal fun liveTunnelOfShare(shareId: Int, use: String? = null): LiveRoute? =
    LiveRoutes.route(LiveRoutes.through.value, TunnelManager.statuses.value, TunnelManager.names.value, LiveRoutes.share(shareId), use)

private fun shareCard(shareId: Int) = hasAnyAncestor(hasTestTag("share.card.$shareId"))

/**
 * Runs [block] on Files' Shares tab, with no share open, scrolled to share [shareId]'s card; then
 * goes back to the screen the suite was on.
 */
private fun AppRule.onShareCard(vm: AppViewModel, shareId: Int, block: () -> Unit) {
    val back = runOnIdle { vm.currentScreen }
    runOnUiThread { vm.closeShareBrowser(); vm.activeSftpTab = 2; vm.navigateTo(Screen.SFTP) }
    try {
        waitUntil(15_000) { showsNode(hasTestTag("shares.list")) }
        onNodeWithTag("shares.list", useUnmergedTree = true).performScrollToKey(shareId)
        waitUntil(15_000) { showsNode(hasTestTag("share.card.$shareId")) }
        block()
    } finally {
        runOnUiThread { vm.navigateTo(back) }
    }
}

/** Share [shareId] was just checked through tunnel [tunnelName]: its card shows the badge. Saves the screen as [shot]. */
internal fun AppRule.assertShareTunnelBadge(vm: AppViewModel, shareId: Int, tunnelId: Int, tunnelName: String, shot: String? = null) {
    waitUntil(15_000) { liveTunnelOfShare(shareId) != null }
    assertEquals(LiveRoute(tunnelId, tunnelName), liveTunnelOfShare(shareId))
    onShareCard(vm, shareId) {
        waitUntil(15_000) { showsNode(badgeOf(tunnelName) and shareCard(shareId)) }
        shot?.let { saveScreen(it) }
    }
}

/**
 * Share [shareId]'s tunnel carries nothing: its card reads "Offline (tunnel down)" with the
 * tunnel's reason, and offers VPN tunnels, as a host's does. Saves the screen as [shot].
 */
internal fun AppRule.assertShareTunnelDown(vm: AppViewModel, shareId: Int, shot: String? = null) {
    waitUntil(90_000) { var down = false; runOnUiThread { down = shareId in vm.shareTunnelDownReasons }; down }
    onShareCard(vm, shareId) {
        waitUntil(15_000) { showsNode(hasTestTag("share.tunnelDown.$shareId")) }
        waitUntil(15_000) { showsNode(hasTestTag("share.status.$shareId") and hasText("Offline (tunnel down)")) }
        assertTrue(showsNode(hasText("Open VPN tunnels") and shareCard(shareId)))
        shot?.let { saveScreen(it) }
    }
}

/** Share [shareId] went direct, or nothing carries it: no route, and no badge naming [tunnelName] on its card. */
internal fun AppRule.assertNoShareTunnelBadge(vm: AppViewModel, shareId: Int, tunnelName: String, shot: String? = null) {
    assertNull(liveTunnelOfShare(shareId))
    onShareCard(vm, shareId) {
        waitForIdle()
        assertFalse("no badge for $tunnelName", onAllNodes(badgeOf(tunnelName) and shareCard(shareId), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty())
        shot?.let { saveScreen(it) }
    }
}

/** Tests [share] as its card's Test button does: the message it shows. */
internal fun AppRule.testShare(vm: AppViewModel, share: NetworkShareEntity, timeoutMs: Long = 60_000): String {
    runOnUiThread { vm.dismissNetworkShareMessage(); vm.testNetworkShare(share) }
    var message: String? = null
    // An SFTP share whose host key is not known yet waits for the user's answer.
    waitUntil(timeoutMs) { runOnUiThread { acceptFixtureHostKey(vm); message = vm.networkShareMessage }; message != null }
    return message!!
}

/**
 * Opens [share] in Files and waits for its listing, approving an SFTP share's disposable host key:
 * the listing's names, or the browser's error. With [tunnelName], the open share's header shows the
 * badge for it, as its connection goes through that tunnel. Saves the screen as [shot]. The browser
 * is closed again.
 */
internal fun AppRule.browseShare(vm: AppViewModel, share: NetworkShareEntity, tunnelId: Int?, tunnelName: String?, shot: String? = null): Result<List<String>> {
    val back = runOnIdle { vm.currentScreen }
    runOnUiThread { vm.openShareBrowser(share); vm.activeSftpTab = 2; vm.navigateTo(Screen.SFTP) }
    try {
        waitUntil(90_000) {
            var done = false
            runOnUiThread {
                acceptFixtureHostKey(vm)
                // The path is set once a listing arrives, even an empty one.
                done = vm.browsingShare?.id == share.id && !vm.shareLoading && (vm.sharePath.isNotEmpty() || vm.shareError != null)
            }
            done
        }
        val (entries, error) = runOnIdle { vm.shareEntries.map { it.name } to vm.shareError }
        if (error != null) return Result.failure(AssertionError(error))
        if (tunnelId != null && tunnelName != null) {
            assertEquals(LiveRoute(tunnelId, tunnelName), liveTunnelOfShare(share.id, LiveRoutes.BROWSER))
            waitUntil(15_000) { showsNode(badgeOf(tunnelName)) }
        } else {
            assertNull(liveTunnelOfShare(share.id, LiveRoutes.BROWSER))
        }
        shot?.let { saveScreen(it) }
        return Result.success(entries)
    } finally {
        runOnUiThread { vm.closeShareBrowser(); vm.navigateTo(back) }
    }
}


// ---- Shared set-up for the tunnel suites ----

/**
 * The Wi-Fi the phone is on, by name. Android gives it with the location permission, which a user
 * allows on the VPN tunnels screen; this grants it and turns location on, as that does.
 */
internal fun AppRule.currentWifiName(): String {
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    val context = instrumentation.targetContext
    listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION).forEach {
        instrumentation.uiAutomation.grantRuntimePermission(context.packageName, it)
    }
    instrumentation.uiAutomation.executeShellCommand("cmd location set-location-enabled true").close()
    // A cold-booted emulator can sit on saved-but-unjoined Wi-Fi (enabled, not connected):
    // join AndroidWifi here on an emulator only (device-sweep's prepare() does the same;
    // U7-7: on a physical phone joining an open network nobody chose must not happen, so
    // fail at once with the reason instead of burning the full 30 s wait below).
    var wifiStatus = DeviceShell.run("cmd wifi status")
    if (!wifiStatus.contains("Wifi is connected")) {
        val emulator = DeviceShell.run("getprop ro.kernel.qemu").trim() == "1" ||
            DeviceShell.run("getprop ro.boot.qemu").trim() == "1"
        if (emulator) {
            DeviceShell.run("cmd wifi connect-network AndroidWifi open")
            val deadline = System.currentTimeMillis() + 10_000
            while (System.currentTimeMillis() < deadline) {
                Thread.sleep(500)
                wifiStatus = DeviceShell.run("cmd wifi status")
                if (wifiStatus.contains("Wifi is connected")) break
            }
        }
        check(wifiStatus.contains("Wifi is connected")) {
            "Wi-Fi is not connected (${wifiStatus.lineSequence().firstOrNull().orEmpty()}); " +
                "tunnel suites need a joined network — connect Wi-Fi manually (on an emulator " +
                "AndroidWifi is joined automatically)."
        }
    }
    CurrentWifi.refresh()
    waitUntil(30_000) { CurrentWifi.state.value.name != null }
    return CurrentWifi.state.value.name!!
}

/** A WireGuard configuration for the repository's `wireguard` fixture, the phone at 10.77.0.2 inside it. */
internal fun wireGuardTestConf(clientKey: String, serverPub: String, endpoint: String, dns: String?) = buildString {
    append("[Interface]\nPrivateKey = $clientKey\nAddress = 10.77.0.2/32\n")
    if (dns != null) append("DNS = $dns\n")
    append("\n[Peer]\nPublicKey = $serverPub\nEndpoint = $endpoint\nAllowedIPs = 10.77.0.0/24\nPersistentKeepalive = 15\n")
}
