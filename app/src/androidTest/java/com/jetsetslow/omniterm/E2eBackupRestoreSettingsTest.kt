package com.jetsetslow.omniterm

import android.net.Uri
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnySibling
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToKey
import androidx.lifecycle.ViewModelProvider
import androidx.test.espresso.Espresso
import androidx.test.platform.app.InstrumentationRegistry
import com.jetsetslow.omniterm.data.AlertRuleEntity
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.EndpointChecks
import com.jetsetslow.omniterm.data.NetworkShareEntity
import com.jetsetslow.omniterm.data.PersistentSessionEntity
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.data.TunnelEntity
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.BackupSelection
import com.jetsetslow.omniterm.ui.HostSort
import com.jetsetslow.omniterm.ui.SortDirection
import com.jetsetslow.omniterm.ui.TermSessionScope
import com.jetsetslow.omniterm.ui.KEEP_ALIVE_PROMPT_SETTING
import com.jetsetslow.omniterm.ui.NetworkTab
import com.jetsetslow.omniterm.ui.Screen
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import java.io.File

/**
 * The fix round's settings come back from a backup after a clean install (owner, 2026-11-30:
 * "don't forget backup and restore to save these config [for] the hosts"): a host's tmux control
 * mode and Auto refresh, its tmux session's control mode, the Ping tab's and the host Ping's
 * counts, a Ping rule's count, Host Scan's pings, SNMP and ports, the host sort, the answer to
 * "Keep sessions active in background?", and a share's VPN tunnel and tunnel address. Each is
 * shown on its screen before the backup and after the restore. Two runs, with a clean install
 * between them, as `scripts/backup-restore-settings.sh` does (the backup-restore-settings suite). By
 * hand:
 * 1. `./scripts/test-hosts.sh suite E2eBackupRestoreSettingsTest#makeABackupWithTheSettingsChanged omniterm_e2e_backup_settings=make`;
 * 2. copy `files/e2e-settings-backup` off the phone (`run-as`), `adb uninstall` the app, install it
 *    again and copy the file back;
 * 3. `./scripts/test-hosts.sh suite E2eBackupRestoreSettingsTest#restoreItOnACleanInstallAndSeeEachSettingBack omniterm_e2e_backup_settings=check`.
 * Screenshots `backup-made-*` and `backup-restored-*` land in the app's files folder.
 */
class E2eBackupRestoreSettingsTest {
    /** Before the app opens, since Term reads the saved tmux sessions only as the app starts. */
    @get:Rule(order = 0) val seeded = object : ExternalResource() {
        override fun before() {
            if (InstrumentationRegistry.getArguments().getString(ARG) == "make") runBlocking { seed() }
        }
    }

    @get:Rule(order = 1) val composeRule = createAndroidComposeRule<MainActivity>()

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val backupFile get() = File(context.filesDir, BACKUP_FILE)

    private suspend fun seed() {
        val repo = AppRepository(AppDatabase.getDatabase(context))
        // Idempotent setup: a re-run after a failed first attempt must not double its fixtures.
        // Shares go before tunnels: a tunnel a share still uses cannot be deleted.
        repo.getAllNetworkShares().filter { it.name == SHARE }.forEach { repo.deleteNetworkShare(it) }
        repo.getAllServers().filter { it.name == HOST }.forEach { repo.deleteServer(it) }
        repo.getAllRules().filter { it.notes == RULE }.forEach { repo.deleteRule(it) }
        repo.getAllTunnels().filter { it.name == TUNNEL }.forEach { repo.deleteTunnel(it.id) }
        val tunnel = repo.insertTunnel(TunnelEntity(name = TUNNEL, config = "[Interface]\n"))
        val host = repo.insertServer(
            ServerEntity(
                name = HOST, host = "192.0.2.30", port = 22, username = "e2e", authType = "password",
                persistentSession = true, tmuxControlMode = true, autoRefresh = false,
            ),
        ).toInt()
        repo.upsertPersistentSession(PersistentSessionEntity(tmuxName = SESSION, serverId = host, serverName = HOST, controlMode = true))
        repo.insertNetworkShare(
            NetworkShareEntity(name = SHARE, protocol = "SMB", address = "192.0.2.20", sharePath = "media", tunnelId = tunnel, tunnelHost = TUNNEL_HOST),
        )
        repo.insertRule(
            AlertRuleEntity(serverId = host, metricName = EndpointChecks.PING, thresholdValue = 200f, severity = "WARNING", target = "192.0.2.30", notes = RULE, pingCount = 5),
        )
    }

    @Test fun makeABackupWithTheSettingsChanged() = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString(ARG) == "make")
        val vm = ViewModelProvider(composeRule.activity)[AppViewModel::class.java]
        val repo = AppRepository(AppDatabase.getDatabase(context))
        composeRule.runOnUiThread { vm.isAppLocked = false }
        val host = repo.getAllServers().single { it.name == HOST }.id
        // The counts and Host Scan's choices as each screen keeps them.
        SAVED.forEach { (key, value) -> repo.insertSetting(key, value) }
        composeRule.runOnUiThread {
            vm.toolPingCount = "0"
            vm.hostPingCount = "9"
            vm.hostScanPings = "3"
            vm.hostScanSnmp = false
            vm.hostScanSnmpPort = "1161"
            vm.hostScanSshPort = "2222"
            vm.hostScanProxmoxPort = "8007"
            vm.updateHostSort(HostSort.Memory, SortDirection.Reversed)
            vm.updateTermSessionScope(TermSessionScope.ThisHost)
            vm.answerKeepAlivePrompt(grant = false)
        }
        composeRule.waitUntil(15_000) { vm.servers.value.any { it.id == host } }
        val blocked = composeRule.allowE2eScreenshots(vm)
        try {
            shown(vm, repo, "backup-made")
            backupFile.delete()
            val done = CompletableDeferred<Pair<Boolean, String>>()
            composeRule.runOnUiThread {
                // Stands in for the authenticated UI: while App Lock is on an export asks first.
                vm.exportBackup(Uri.fromFile(backupFile), PASSPHRASE, context, BackupSelection(), sensitiveActionAuthenticated = true) { ok, message -> done.complete(ok to message) }
            }
            val (ok, message) = withTimeout(60_000) { done.await() }
            assertTrue(message, ok)
            assertTrue("the backup was written", backupFile.length() > 0)
        } finally {
            runCatching { composeRule.blockE2eScreenshots(vm, blocked) }
        }
    }

    @Test fun restoreItOnACleanInstallAndSeeEachSettingBack() = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString(ARG) == "check")
        val vm = ViewModelProvider(composeRule.activity)[AppViewModel::class.java]
        val repo = AppRepository(AppDatabase.getDatabase(context))
        composeRule.runOnUiThread { vm.isAppLocked = false }
        assertTrue("a clean install has no hosts", repo.getAllServers().isEmpty())
        SAVED.keys.forEach { assertEquals("a clean install has not saved $it", null, repo.getSetting(it)) }
        assertEquals("nor answered the keep-alive question", null, repo.getSetting(KEEP_ALIVE_PROMPT_SETTING))
        assertTrue("the backup from the first run is here: ${backupFile.path}", backupFile.length() > 0)
        val blocked = composeRule.allowE2eScreenshots(vm)
        try {
            val done = CompletableDeferred<Pair<Boolean, String>>()
            composeRule.runOnUiThread {
                vm.restoreEncryptedBackup(backupFile.readText(), PASSPHRASE, BackupSelection()) { ok, message -> done.complete(ok to message) }
            }
            val (ok, message) = withTimeout(60_000) { done.await() }
            assertTrue(message, ok)
            SAVED.forEach { (key, value) -> assertEquals("$key comes back", value, repo.getSetting(key)) }
            assertEquals("not_now", repo.getSetting(KEEP_ALIVE_PROMPT_SETTING))
            composeRule.waitUntil(15_000) { vm.keepAlivePromptAnswered }
            shown(vm, repo, "backup-restored")
        } finally {
            runCatching { composeRule.blockE2eScreenshots(vm, blocked) }
        }
    }

    private suspend fun shown(vm: AppViewModel, repo: AppRepository, prefix: String) =
        try {
            showEachSetting(vm, repo, prefix)
        } catch (e: Throwable) {
            saveE2eScreen("$prefix-failure")
            throw e
        }

    /** Every changed setting, read from the database and shown on its screen; saved as `<prefix>-*`. */
    private suspend fun showEachSetting(vm: AppViewModel, repo: AppRepository, prefix: String) {
        fun shows(tag: String) = composeRule.showsNode(hasTestTag(tag))
        val host = repo.getAllServers().single { it.name == HOST }
        assertEquals("tmux control mode and Auto refresh", listOf(true, false), listOf(host.tmuxControlMode, host.autoRefresh))
        assertEquals("its tmux session's control mode", listOf(true), repo.getPersistentSessions().filter { it.serverId == host.id }.map { it.controlMode })
        val tunnel = repo.getAllTunnels().single { it.name == TUNNEL }
        val share = repo.getAllNetworkShares().single { it.name == SHARE }
        assertEquals("the share's tunnel", tunnel.id to TUNNEL_HOST, share.tunnelId to share.tunnelHost)
        val rule = repo.getAllRules().single { it.notes == RULE }
        assertEquals("the Ping rule's count, on its host", 5 to host.id, rule.pingCount to rule.serverId)
        composeRule.waitUntil(15_000) {
            vm.hostSort == HostSort.Memory && vm.hostSortDirection == SortDirection.Reversed &&
                vm.termSessionScope == TermSessionScope.ThisHost && vm.toolPingCount == "0" && vm.hostScanPings == "3"
        }
        assertEquals("9", composeRule.runOnIdle { vm.hostPingCount })

        // Hosts: the sort, and the host's Auto refresh off.
        composeRule.runOnUiThread { vm.serverSearchText = "E2E Backup"; vm.navigateTo(Screen.Servers) }
        composeRule.waitUntil(15_000) { shows("server.autoRefresh.${host.id}") }
        composeRule.onNodeWithTag("server.autoRefresh.${host.id}", useUnmergedTree = true).assertContentDescriptionEquals("Auto refresh off")
        composeRule.saveScreen("$prefix-1a-host-auto-refresh-off")
        composeRule.onNodeWithContentDescription("Sort hosts").performClick()
        // The reworked sort menu lists each field once, marked with its direction arrow:
        // Memory reversed runs up (lowest first), tagged hosts.sort.memory.up.
        composeRule.waitUntil(5_000) { composeRule.showsNode(hasText("Memory use")) }
        composeRule.saveScreen("$prefix-1b-hosts-sort-memory-lowest-first")
        // Dismiss without picking: picking the entry would flip the direction the backup
        // must carry (reversed), which is the very setting under test.
        Espresso.pressBack()

        // The host's connect card: control mode ticked for this host. The Term tab offers only a host
        // found online, and nothing checks this one (Auto refresh off, an address that never answers):
        // it is marked online here, a reading a backup does not carry, so its card shows.
        repo.updateConnectionState(host.id, "online", 100, 0)
        composeRule.waitUntil(15_000) { vm.servers.value.any { it.id == host.id && it.status == "online" } }
        composeRule.runOnUiThread { vm.selectedServerId = host.id; vm.navigateTo(Screen.Shell) }
        // The restored choice is the host's own (its editor's switch); the new-session picker's menu
        // offers the other mode, so a host restored with control mode on offers "normal".
        composeRule.onNodeWithText("New session…").performClick()
        composeRule.waitUntil(15_000) {
            composeRule.showsNode(hasTestTag("term.newSession.hostActions.${host.id}"))
        }
        assertEquals(
            "control mode is on for this host",
            true,
            vm.tmuxControlModeFor(checkNotNull(repo.getServerById(host.id))),
        )
        composeRule.onNodeWithTag("term.newSession.hostActions.${host.id}").performScrollTo().performClick()
        composeRule.waitUntil(5_000) { composeRule.showsNode(hasText("New session in normal mode")) }
        composeRule.saveScreen("$prefix-2-host-tmux-control-mode")
        // The open menu is its own window, so Espresso has no focused root to press back on.
        DeviceShell.run("input keyevent 4")
        composeRule.waitUntil(5_000) { !composeRule.showsNode(hasText("New session in normal mode")) }
        composeRule.onNodeWithText("Cancel").performClick()

        // Tools: the Ping tab's count, and Host Scan's choices.
        composeRule.runOnUiThread { vm.activeNetworkTab = NetworkTab.PING; vm.navigateTo(Screen.Network) }
        composeRule.waitUntil(15_000) { shows("ping.count") }
        composeRule.onNodeWithTag("ping.count").assert(hasText("0"))
        composeRule.saveScreen("$prefix-3-ping-count-until-stopped")
        composeRule.runOnUiThread { vm.activeNetworkTab = NetworkTab.HOST_SCAN }
        composeRule.waitUntil(15_000) { shows("hostScan.pings") }
        composeRule.onNodeWithTag("hostScan.pings").assert(hasText("3"))
        composeRule.onNodeWithTag("hostScan.advanced").performClick()
        composeRule.waitUntil(5_000) { shows("hostScan.snmp") }
        composeRule.onNodeWithTag("hostScan.snmp").assertIsOff()
        mapOf("snmp" to "1161", "ssh" to "2222", "proxmox" to "8007").forEach { (port, value) ->
            composeRule.onNodeWithTag("hostScan.port.$port").performScrollTo().assert(hasText(value))
        }
        composeRule.saveScreen("$prefix-4-host-scan-pings-snmp-ports")

        // Alerts: the Ping rule's count.
        composeRule.runOnUiThread { vm.activeAlertsTab = 1; vm.navigateTo(Screen.Alerts) }
        // The button holds its icon's name, beside the rule's switch, in the merged tree.
        val edit = hasContentDescription("Edit rule") and hasAnySibling(hasTestTag("alertRule.enabled.${rule.id}"))
        composeRule.waitUntil(15_000) { composeRule.onAllNodes(edit).fetchSemanticsNodes().isNotEmpty() }
        composeRule.onNode(edit).performScrollTo().performClick()
        composeRule.waitUntil(10_000) { shows("alertRule.pingCount") }
        composeRule.onNodeWithTag("alertRule.pingCount").performScrollTo().assert(hasText("5"))
        composeRule.saveScreen("$prefix-5-ping-rule-count")
        composeRule.onNodeWithText("Cancel").performClick()

        // Files → Shares: the share's tunnel and tunnel address in its editor.
        composeRule.runOnUiThread { vm.closeShareBrowser(); vm.activeSftpTab = 2; vm.navigateTo(Screen.SFTP) }
        composeRule.waitUntil(15_000) { shows("shares.list") }
        composeRule.onNodeWithTag("shares.list", useUnmergedTree = true).performScrollToKey(share.id)
        composeRule.waitUntil(15_000) { shows("share.more.${share.id}") }
        composeRule.onNodeWithTag("share.more.${share.id}").performClick()
        composeRule.waitUntil(15_000) { shows("share.edit.${share.id}") }
        composeRule.onNodeWithTag("share.edit.${share.id}").performClick()
        composeRule.waitUntil(10_000) { shows("share.tunnel.${tunnel.id}") }
        composeRule.onNodeWithTag("share.tunnel.${tunnel.id}").performScrollTo().assertIsSelected()
        composeRule.onNodeWithTag("share.tunnelHost").performScrollTo().assert(hasText(TUNNEL_HOST))
        composeRule.saveScreen("$prefix-6-share-tunnel")
        composeRule.onNodeWithText("Cancel").performClick()
        composeRule.runOnUiThread { vm.serverSearchText = ""; vm.navigateTo(Screen.Servers) }
    }

    private companion object {
        const val ARG = "omniterm_e2e_backup_settings"
        const val BACKUP_FILE = "e2e-settings-backup"
        /** A fixture passphrase for a backup of fixture data; not a secret. */
        const val PASSPHRASE = "e2e-settings-backup-fixture"
        const val HOST = "E2E Backup NAS"
        const val SESSION = "omniterm-e2e-backup"
        const val TUNNEL = "E2E Backup WG"
        const val TUNNEL_HOST = "10.77.0.20"
        const val SHARE = "E2E Backup media"
        const val RULE = "E2E Backup ping rule"
        val SAVED = mapOf(
            "ping_count_tools" to "0", "ping_count_host" to "9", "host_scan_pings" to "3", "host_scan_snmp" to "false",
            "host_scan_ports" to "1161,2222,8007", "host_sort" to "memory", "host_sort_direction" to "reversed",
            "term_session_scope" to "host",
        )
    }
}
