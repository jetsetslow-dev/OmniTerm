package com.jetsetslow.omniterm

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.lifecycle.ViewModelProvider
import androidx.test.espresso.Espresso
import androidx.test.platform.app.InstrumentationRegistry
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.KubeClusterEntity
import com.jetsetslow.omniterm.data.KubeContextConfig
import com.jetsetslow.omniterm.data.ProxmoxServerEntity
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.data.SnmpDeviceEntity
import com.jetsetslow.omniterm.data.TelnetHostEntity
import com.jetsetslow.omniterm.data.TunnelKinds
import com.jetsetslow.omniterm.data.tunnel.TunnelManager
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.INFRA_SECTION_CONTAINERS
import com.jetsetslow.omniterm.ui.INFRA_SECTION_KUBERNETES
import com.jetsetslow.omniterm.ui.Screen
import java.net.UnknownHostException
import javax.net.ssl.SSLException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/**
 * A Kubernetes cluster and a saved Telnet host that go through a WireGuard tunnel, the repository's
 * `wireguard` fixture (`scripts/test-hosts.sh up`):
 * - [INSIDE] is a name only the tunnel's DNS knows, at an address only the tunnel reaches. The Telnet
 *   terminal shows what the server there says first and the cluster's request gets an answer from
 *   it; the same two set to Direct never find the name. What answers there is an SSH server, so the
 *   greeting is its version line and the cluster's TLS fails against it: enough to tell who was
 *   reached, not a test of a real cluster behind a tunnel;
 * - a new Telnet connection and an imported cluster use the tunnel picked in their form at once;
 * - every screen that shows or changes the tunnel opens, in the light and dark themes. Screenshots
 *   `kube-telnet-*` in the app's files folder.
 */
class E2eKubeTelnetTunnelTest {
    @get:Rule val composeRule = createAndroidComposeRule<MainActivity>()

    private lateinit var vm: AppViewModel
    private val repository by lazy { AppRepository(AppDatabase.getDatabase(InstrumentationRegistry.getInstrumentation().targetContext)) }
    private var tunnelId = 0

    /** From the database: the view model's list only fills while a screen shows it. */
    private fun savedConsole() = runBlocking { repository.getAllTelnetHosts().single { it.name == CONSOLE } }

    private fun shows(tag: String) = composeRule.showsNode(hasTestTag(tag))
    private fun awaitTag(tag: String) = composeRule.waitUntil(15_000) { shows(tag) }
    private fun awaitGone(tag: String) = composeRule.waitUntil(15_000) { !shows(tag) }

    @Before fun saveBothBehindOneTunnel() {
        assumeTrue(E2eArgs.on("omniterm_e2e_kube_telnet"))
        vm = ViewModelProvider(composeRule.activity)[AppViewModel::class.java]
        composeRule.runOnUiThread { vm.isAppLocked = false }
        runBlocking { removeSaved() }
        val config = wireGuardTestConf(E2eArgs.require("wg_client_key"), E2eArgs.require("wg_server_pub"), endpoint = "10.0.2.2:51820", dns = "10.77.0.1")
        tunnelId = composeRule.saveNewTunnel(vm, TUNNEL, config, TunnelKinds.WIREGUARD)
        runBlocking {
            repository.insertTelnetHost(TelnetHostEntity(name = CONSOLE, host = INSIDE, port = 22, tunnelId = tunnelId))
            repository.insertKubeCluster(KubeClusterEntity(name = CLUSTER, server = "https://$INSIDE:22", token = "e2e", tunnelId = tunnelId))
        }
        composeRule.waitUntil(15_000) { vm.kubeClusters.value.any { it.name == CLUSTER } }
    }

    @After fun removeEverything() {
        if (!::vm.isInitialized) return
        composeRule.runOnUiThread { vm.telnetSheetOpen = false; vm.closeAllSessions() }
        runBlocking { removeSaved() }
        TunnelManager.stopAll()
    }

    @Test fun aTelnetHostIsReachedThroughItsTunnelAndNotDirectly() {
        val id = savedConsole().id
        openTelnetSheet(id)
        composeRule.onNodeWithTag("telnet.saved.$id").performScrollTo().performClick()
        // An SSH server speaks first, so its version line is in the terminal without a key typed.
        awaitTheGreetingThroughTheTunnel()

        // Put back to Direct in its editor: the name does not exist outside the tunnel.
        openTelnetSheet(id)
        composeRule.onNodeWithTag("telnet.edit.$id").performScrollTo().performClick()
        awaitTag("telnet.edit.tunnel.none")
        composeRule.onNodeWithTag("telnet.edit.tunnel.none").performScrollTo().performClick()
        composeRule.onNodeWithTag("telnet.edit.save").performClick()
        awaitGone("telnet.edit.save")
        composeRule.waitUntil(15_000) { savedConsole().tunnelId == null }
        composeRule.onNodeWithTag("telnet.saved.$id").performScrollTo().performClick()
        composeRule.waitUntil(60_000) { composeRule.runOnIdle { vm.terminalConnectError != null } }
        val why = composeRule.runOnIdle { vm.terminalConnectError }
        assertTrue("$why", why!!.contains("Could not connect to $INSIDE:22"))
    }

    @Test fun aClusterIsReachedThroughItsTunnelAndNotDirectly() {
        runBlocking {
            val cluster = repository.getAllKubeClusters().single { it.name == CLUSTER }
            val through = askCluster(cluster)
            assertTrue("through the tunnel: $through", through is SSLException)
            assertHandshake()

            repository.insertKubeCluster(cluster.copy(tunnelId = null))
            val direct = askCluster(cluster)
            assertTrue("directly: $direct", direct is UnknownHostException)
        }
    }

    @Test fun aNewTelnetConnectionUsesTheTunnelPickedInItsForm() {
        runBlocking { repository.deleteTelnetHost(repository.getAllTelnetHosts().single { it.name == CONSOLE }) }
        openTelnetSheet()
        fillNewTelnetForm()
        composeRule.onNodeWithTag("telnet.connect").performClick()
        awaitTheGreetingThroughTheTunnel()
        assertEquals(tunnelId, runBlocking { repository.getAllTelnetHosts().single { it.name == CONSOLE }.tunnelId })
    }

    @Test fun anImportedClusterUsesTheTunnelPickedInTheImport() {
        runBlocking { repository.deleteKubeCluster(repository.getAllKubeClusters().single { it.name == CLUSTER }.id) }
        val hostId = insertHost()
        openKubernetesTab(hostId, null)
        openImport(hostId)
        composeRule.onNodeWithTag("kube.import.save").performClick()
        // A saved cluster's failed request is shown with what was read, not as the tab's own error.
        composeRule.waitUntil(60_000) {
            composeRule.runOnIdle { vm.kubeCluster(hostId) != null && vm.kubeSnapshots[vm.kubeKey(hostId)]?.errors?.isNotEmpty() == true }
        }
        assertEquals(tunnelId, runBlocking { repository.getAllKubeClusters().single { it.name == CLUSTER }.tunnelId })
        // Nothing else in this test uses the tunnel, so its first request brought it up.
        assertHandshake()
    }

    @Test fun everyScreenWithTheirTunnelOpensInBothThemes() {
        val originalDark = vm.isDarkModeEnabled
        val screenshotsBlocked = composeRule.allowE2eScreenshots(vm)
        val telnetId = savedConsole().id
        val clusterId = vm.kubeClusters.value.single { it.name == CLUSTER }.id
        val hostId = insertHost()
        try {
            for (theme in listOf("light", "dark")) {
                composeRule.runOnUiThread { vm.saveDarkModeToggle(theme == "dark") }
                composeRule.waitUntil(5_000) { vm.isDarkModeEnabled == (theme == "dark") }
                telnetScreens(telnetId, theme)
                kubernetesScreens(hostId, clusterId, theme)
                deviceForms(theme)
                tunnelScreens(telnetId, clusterId, theme)
            }
        } finally {
            composeRule.runOnUiThread {
                vm.saveDarkModeToggle(originalDark)
                vm.infraSection = INFRA_SECTION_CONTAINERS
                vm.selectedServerId = null
                vm.navigateTo(Screen.Servers)
            }
            if (screenshotsBlocked) composeRule.blockE2eScreenshots(vm, true)
        }
    }

    private fun telnetScreens(id: Int, theme: String) {
        openTelnetSheet(id)
        composeRule.onNodeWithTag("telnet.saved.$id").performScrollTo().assertIsDisplayed()
        composeRule.saveScreen("kube-telnet-sheet-$theme")
        fillNewTelnetForm()
        composeRule.saveScreen("kube-telnet-telnet-new-$theme")
        composeRule.closeKeyboard(hasTestTag("telnet.host"))
        manageTunnelsKeepsTheForm("telnet.new", "telnet.host", INSIDE, "kube-telnet-telnet-manage-$theme")
        composeRule.onNodeWithTag("telnet.edit.$id").performScrollTo().performClick()
        editorShowsTheTunnel("telnet.edit", "kube-telnet-telnet-edit-$theme")
        composeRule.onNodeWithTag("telnet.saved.$id.delete").performScrollTo().performClick()
        val question = hasText("The device itself is not changed.", substring = true)
        composeRule.waitUntil(5_000) { composeRule.showsNode(question) }
        composeRule.saveScreen("kube-telnet-telnet-delete-$theme")
        Espresso.pressBack()
        composeRule.waitUntil(5_000) { !composeRule.showsNode(question) }
        composeRule.runOnUiThread { vm.telnetSheetOpen = false }
        awaitGone("telnet.host")
    }

    private fun kubernetesScreens(hostId: Int, clusterId: Int, theme: String) {
        openKubernetesTab(hostId, clusterId)
        openImport(hostId)
        composeRule.saveScreen("kube-telnet-kube-import-$theme")
        manageTunnelsKeepsTheForm("kube.import", "kube.import.address.$CLUSTER", INSIDE, null)
        composeRule.runOnUiThread { vm.clearKubeImport(hostId) }
        awaitGone("kube.import.save")
        composeRule.onNodeWithTag("kube.source").performClick()
        awaitTag("kube.source.edit")
        composeRule.saveScreen("kube-telnet-kube-source-$theme")
        composeRule.onNodeWithTag("kube.source.edit").performClick()
        editorShowsTheTunnel("kube.edit", "kube-telnet-kube-edit-$theme")
    }

    private fun tunnelScreens(telnetId: Int, clusterId: Int, theme: String) {
        composeRule.runOnUiThread { vm.navigateTo(Screen.VpnTunnels) }
        awaitTag("vpn.users.$tunnelId")
        composeRule.onNodeWithTag("vpn.users.$tunnelId").performScrollTo()
            .assertTextContains(CLUSTER, substring = true).assertTextContains(CONSOLE, substring = true)
        composeRule.saveScreen("kube-telnet-tunnel-card-$theme")
        if (shows("vpn.stop.$tunnelId")) {
            composeRule.onNodeWithTag("vpn.stop.$tunnelId").performScrollTo().performClick()
            awaitGone("vpn.stop.$tunnelId")
        }
        composeRule.onNodeWithTag("vpn.delete.$tunnelId").performScrollTo().performClick()
        // Refused, and each one opens in its own editor from the list.
        awaitTag("usage.refused")
        composeRule.saveScreen("kube-telnet-tunnel-refused-$theme")
        composeRule.onNodeWithTag("usage.user.kube_cluster.$clusterId").performScrollTo().performClick()
        editorShowsTheTunnel("kube.edit", null)
        composeRule.onNodeWithTag("usage.user.telnet_host.$telnetId").performScrollTo().performClick()
        editorShowsTheTunnel("telnet.edit", null)
        composeRule.onNodeWithTag("usage.close").performClick()
        awaitGone("usage.close")
    }

    /** The SNMP and Proxmox forms offer the tunnels too, each with something typed and nothing saved. */
    private fun deviceForms(theme: String) {
        composeRule.runOnUiThread { vm.navigateTo(Screen.Snmp); vm.openSnmpDeviceEditor(SnmpDeviceEntity(name = "", host = "")) }
        typedThenManaged("snmp", theme)
        composeRule.runOnUiThread { vm.snmpDeviceDrafts.current?.let(vm::closeSnmpDeviceEditor) }
        awaitGone("snmp.save")
        composeRule.runOnUiThread { vm.navigateTo(Screen.Proxmox); vm.openProxmoxServerEditor(ProxmoxServerEntity(name = "", host = "")) }
        typedThenManaged("proxmox", theme)
        composeRule.runOnUiThread { vm.proxmoxServerDrafts.current?.let(vm::closeProxmoxServerEditor) }
        awaitGone("proxmox.save")
    }

    private fun typedThenManaged(prefix: String, theme: String) {
        val field = "$prefix.field.name"
        awaitTag(field)
        composeRule.onNodeWithTag(field).performScrollTo().performTextReplacement("typed")
        composeRule.closeKeyboard(hasTestTag(field))
        composeRule.onNodeWithTag("$prefix.tunnel.manage").performScrollTo()
        composeRule.saveScreen("kube-telnet-$prefix-form-$theme")
        manageTunnelsKeepsTheForm(prefix, field, "typed", null)
    }

    /** Manage tunnels in the form tagged [prefix] opens them over it; Back returns to it, [typed] still in [field]. */
    private fun manageTunnelsKeepsTheForm(prefix: String, field: String, typed: String, picture: String?) {
        composeRule.onNodeWithTag("$prefix.tunnel.manage").performScrollTo().performClick()
        awaitTag("vpn.popup")
        composeRule.awaitWindowFocus(hasTestTag("vpn.popup"))
        picture?.let { composeRule.saveScreen(it) }
        Espresso.pressBack()
        awaitGone("vpn.popup")
        composeRule.onNodeWithTag(field).performScrollTo().assertTextContains(typed, substring = true)
    }

    /** The open editor tagged [prefix] has the tunnel chosen; Back closes it, as nothing was changed. */
    private fun editorShowsTheTunnel(prefix: String, picture: String?) {
        awaitTag("$prefix.tunnel.$tunnelId")
        composeRule.onNodeWithTag("$prefix.tunnel.$tunnelId").performScrollTo().assertIsSelected()
        picture?.let { composeRule.saveScreen(it) }
        // With the keyboard open, Back would close only that.
        composeRule.awaitWindowFocus(hasTestTag("$prefix.save"))
        composeRule.closeKeyboard(hasTestTag("$prefix.save"))
        Espresso.pressBack()
        awaitGone("$prefix.save")
    }

    /** The new connection's form, filled in for [INSIDE] through the tunnel; nothing is dialled yet. */
    private fun fillNewTelnetForm() {
        composeRule.onNodeWithTag("telnet.host").performScrollTo().performTextReplacement(INSIDE)
        composeRule.onNodeWithTag("telnet.port").performScrollTo().performTextReplacement("22")
        composeRule.onNodeWithTag("telnet.name").performScrollTo().performTextReplacement(CONSOLE)
        composeRule.onNodeWithTag("telnet.new.tunnel.$tunnelId").performScrollTo().performClick()
        composeRule.onNodeWithTag("telnet.new.tunnel.$tunnelId").assertIsSelected()
    }

    /** The import of a kubeconfig with [CLUSTER] in it, the tunnel picked and nothing saved yet. */
    private fun openImport(hostId: Int) {
        val context = KubeContextConfig(CLUSTER, "https://$INSIDE:22", caPem = null, clientCertPem = null, clientKeyPem = null, token = "e2e", namespace = null, unsupported = null)
        composeRule.runOnUiThread { vm.setKubeImportContexts(hostId, listOf(context)) }
        awaitTag("kube.import.tunnel.$tunnelId")
        composeRule.onNodeWithTag("kube.import.tunnel.$tunnelId").performScrollTo().performClick()
        composeRule.onNodeWithTag("kube.import.tunnel.$tunnelId").assertIsSelected()
    }

    private fun insertHost(): Int {
        val id = runBlocking {
            repository.insertServer(ServerEntity(name = HOST, host = "kube-telnet.invalid", port = 22, username = "e2e", authType = "password", autoRefresh = false)).toInt()
        }
        composeRule.waitUntil(15_000) { vm.servers.value.any { it.id == id } }
        return id
    }

    private fun openKubernetesTab(hostId: Int, clusterId: Int?) {
        composeRule.runOnUiThread {
            vm.selectedServerId = hostId
            vm.infraSection = INFRA_SECTION_KUBERNETES
            vm.setKubeSource(hostId, clusterId)
            vm.navigateTo(Screen.Infra)
        }
        awaitTag("kube.source")
    }

    private fun awaitTheGreetingThroughTheTunnel() {
        composeRule.waitUntil(60_000) {
            composeRule.runOnIdle { "SSH-2.0" in vm.terminalBufferTextFor(vm.currentSession, full = false) || vm.terminalConnectError != null }
        }
        assertEquals(null, composeRule.runOnIdle { vm.terminalConnectError })
        assertHandshake()
        composeRule.runOnUiThread { vm.closeAllSessions() }
    }

    private fun assertHandshake() =
        assertTrue("the tunnel had no handshake", (TunnelManager.statuses.value[tunnelId]?.lastHandshake ?: 0) > 0)

    /** The form shows at once, the saved hosts when they have been read: with [saved], waits for that one's row. */
    private fun openTelnetSheet(saved: Int? = null) {
        composeRule.runOnUiThread { vm.navigateTo(Screen.Shell); vm.telnetSheetOpen = true }
        awaitTag(if (saved == null) "telnet.host" else "telnet.saved.$saved")
    }

    /** What a request to [cluster], as the Kubernetes tab makes it, fails with. */
    private suspend fun askCluster(cluster: KubeClusterEntity): Throwable? =
        runCatching { withContext(Dispatchers.Main) { vm.kubeApi(cluster).namespaces() } }.exceptionOrNull()

    private suspend fun removeSaved() {
        repository.getAllTelnetHosts().filter { it.name == CONSOLE }.forEach { repository.deleteTelnetHost(it) }
        repository.getAllKubeClusters().filter { it.name == CLUSTER }.forEach { repository.deleteKubeCluster(it.id) }
        repository.getAllServers().filter { it.name == HOST }.forEach { repository.deleteServerAndDependents(it.id) }
        repository.getAllTunnels().filter { it.name == TUNNEL }.forEach { repository.deleteTunnel(it.id) }
    }

    private companion object {
        const val INSIDE = "internal-a.lab.vpn"
        const val TUNNEL = "E2E kube telnet"
        const val CONSOLE = "E2E console"
        const val CLUSTER = "E2E cluster"
        const val HOST = "E2E kube telnet host"
    }
}
