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
import androidx.lifecycle.ViewModelProvider
import androidx.test.espresso.Espresso
import androidx.test.platform.app.InstrumentationRegistry
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.KubeClusterEntity
import com.jetsetslow.omniterm.data.ServerEntity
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
 * - every screen that shows or changes the tunnel opens, in the light and dark themes. Screenshots
 *   `kube-telnet-*` in the app's files folder.
 */
class E2eKubeTelnetTunnelTest {
    @get:Rule val composeRule = createAndroidComposeRule<MainActivity>()

    private lateinit var vm: AppViewModel
    private val repository by lazy { AppRepository(AppDatabase.getDatabase(InstrumentationRegistry.getInstrumentation().targetContext)) }
    private var tunnelId = 0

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
        composeRule.waitUntil(15_000) { vm.telnetHosts.value.any { it.name == CONSOLE } && vm.kubeClusters.value.any { it.name == CLUSTER } }
    }

    @After fun removeEverything() {
        if (!::vm.isInitialized) return
        composeRule.runOnUiThread { vm.telnetSheetOpen = false; vm.closeAllSessions() }
        runBlocking { removeSaved() }
        TunnelManager.stopAll()
    }

    @Test fun aTelnetHostIsReachedThroughItsTunnelAndNotDirectly() {
        val id = vm.telnetHosts.value.single { it.name == CONSOLE }.id
        openTelnetSheet()
        composeRule.onNodeWithTag("telnet.saved.$id").performScrollTo().performClick()
        // An SSH server speaks first, so its version line is in the terminal without a key typed.
        composeRule.waitUntil(60_000) {
            composeRule.runOnIdle { "SSH-2.0" in vm.terminalBufferTextFor(vm.currentSession, full = false) || vm.terminalConnectError != null }
        }
        assertEquals(null, composeRule.runOnIdle { vm.terminalConnectError })
        assertTrue("the tunnel had no handshake", (TunnelManager.statuses.value[tunnelId]?.lastHandshake ?: 0) > 0)
        composeRule.runOnUiThread { vm.closeAllSessions() }

        // Put back to Direct in its editor: the name does not exist outside the tunnel.
        openTelnetSheet()
        composeRule.onNodeWithTag("telnet.edit.$id").performScrollTo().performClick()
        awaitTag("telnet.edit.tunnel.none")
        composeRule.onNodeWithTag("telnet.edit.tunnel.none").performScrollTo().performClick()
        composeRule.onNodeWithTag("telnet.edit.save").performClick()
        awaitGone("telnet.edit.save")
        composeRule.waitUntil(15_000) { vm.telnetHosts.value.single { it.id == id }.tunnelId == null }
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
            assertTrue("the tunnel had no handshake", (TunnelManager.statuses.value[tunnelId]?.lastHandshake ?: 0) > 0)

            repository.insertKubeCluster(cluster.copy(tunnelId = null))
            val direct = askCluster(cluster)
            assertTrue("directly: $direct", direct is UnknownHostException)
        }
    }

    @Test fun everyScreenWithTheirTunnelOpensInBothThemes() {
        val originalDark = vm.isDarkModeEnabled
        val screenshotsBlocked = composeRule.allowE2eScreenshots(vm)
        val telnetId = vm.telnetHosts.value.single { it.name == CONSOLE }.id
        val clusterId = vm.kubeClusters.value.single { it.name == CLUSTER }.id
        val hostId = runBlocking {
            repository.insertServer(ServerEntity(name = HOST, host = "kube-telnet.invalid", port = 22, username = "e2e", authType = "password", autoRefresh = false)).toInt()
        }
        composeRule.waitUntil(15_000) { vm.servers.value.any { it.id == hostId } }
        try {
            for (theme in listOf("light", "dark")) {
                composeRule.runOnUiThread { vm.saveDarkModeToggle(theme == "dark") }
                composeRule.waitUntil(5_000) { vm.isDarkModeEnabled == (theme == "dark") }
                telnetScreens(telnetId, theme)
                kubernetesScreens(hostId, clusterId, theme)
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
        openTelnetSheet()
        composeRule.onNodeWithTag("telnet.saved.$id").performScrollTo().assertIsDisplayed()
        composeRule.saveScreen("kube-telnet-sheet-$theme")
        composeRule.onNodeWithTag("telnet.edit.$id").performClick()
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
        composeRule.runOnUiThread {
            vm.selectedServerId = hostId
            vm.infraSection = INFRA_SECTION_KUBERNETES
            vm.setKubeSource(hostId, clusterId)
            vm.navigateTo(Screen.Infra)
        }
        awaitTag("kube.source")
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

    /** The open editor tagged [prefix] has the tunnel chosen; Back closes it, as nothing was changed. */
    private fun editorShowsTheTunnel(prefix: String, picture: String?) {
        awaitTag("$prefix.tunnel.$tunnelId")
        composeRule.onNodeWithTag("$prefix.tunnel.$tunnelId").performScrollTo().assertIsSelected()
        picture?.let { composeRule.saveScreen(it) }
        Espresso.pressBack()
        awaitGone("$prefix.save")
    }

    private fun openTelnetSheet() {
        composeRule.runOnUiThread { vm.navigateTo(Screen.Shell); vm.telnetSheetOpen = true }
        awaitTag("telnet.host")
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
