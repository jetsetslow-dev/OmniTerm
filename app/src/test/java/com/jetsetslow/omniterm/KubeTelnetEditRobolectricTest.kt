package com.jetsetslow.omniterm

import android.app.Application
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.KubeClusterEntity
import com.jetsetslow.omniterm.data.KubeContextConfig
import com.jetsetslow.omniterm.data.KubeView
import com.jetsetslow.omniterm.data.ProxmoxServerEntity
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.data.SnmpDeviceEntity
import com.jetsetslow.omniterm.data.TelnetHostEntity
import com.jetsetslow.omniterm.data.TunnelEntity
import com.jetsetslow.omniterm.data.TunnelKinds
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.KubeClusterEditDialog
import com.jetsetslow.omniterm.ui.KubeImportDialog
import com.jetsetslow.omniterm.ui.ProxmoxServerDialog
import com.jetsetslow.omniterm.ui.ProxmoxServerDraft
import com.jetsetslow.omniterm.ui.SnmpDeviceDialog
import com.jetsetslow.omniterm.ui.SnmpDeviceDraft
import com.jetsetslow.omniterm.ui.TelnetConnectDialog
import com.jetsetslow.omniterm.ui.TelnetHostEditDialog
import com.jetsetslow.omniterm.ui.theme.MyApplicationTheme
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.util.concurrent.Executors

/**
 * A saved Telnet connection and a saved Kubernetes cluster can be edited from their cards: name,
 * address (and port) and the VPN tunnel they go through (OB-1, OB-12). The tunnel picker offers
 * no Cloudflare Access tunnel, which carries SSH only. Removing a saved Telnet connection asks first.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
@OptIn(ExperimentalCoroutinesApi::class)
class KubeTelnetEditRobolectricTest {
    @get:Rule val compose = createComposeRule()
    // Saved tunnels and cluster tokens are encrypted with the phone's key store.
    @get:Rule val keyStore = TestAndroidKeyStore()

    @Before
    fun skipOnAarch64() {
        assumeFalse(
            "Robolectric native runtime is not available on Linux aarch64 hosts.",
            System.getProperty("os.name").equals("Linux", ignoreCase = true) &&
                System.getProperty("os.arch").equals("aarch64", ignoreCase = true),
        )
    }

    @Test
    fun aTelnetConnectionIsEditedWithItsTunnel() = withModel { model, main, repo ->
        val (wg, access) = tunnels(repo)
        val other = repo.insertTelnetHost(TelnetHostEntity(name = "router", host = "router.lan", port = 23)).toInt()
        val id = repo.insertTelnetHost(TelnetHostEntity(name = "switch", host = "switch.lan", port = 23)).toInt()
        val start = repo.getAllTelnetHosts().single { it.id == id }
        waitWhileOnMain(main, 10_000) { model.tunnels.value.size < 2 }
        var done = false
        show(model) { TelnetHostEditDialog(model, start) { done = true } }

        node("telnet.edit.tunnel.$wg")
        assertEquals("Cloudflare Access carries SSH only, so it is not offered", 0, count("telnet.edit.tunnel.$access"))

        // A port out of range, and another saved connection's address, are refused before saving.
        compose.onNodeWithTag("telnet.edit.field.port").performTextReplacement("0")
        compose.onNodeWithTag("telnet.edit.save").performClick()
        node("telnet.edit.error")
        compose.onNodeWithTag("telnet.edit.field.host").performTextReplacement("router.lan")
        compose.onNodeWithTag("telnet.edit.field.port").performTextReplacement("23")
        compose.onNodeWithTag("telnet.edit.save").performClick()
        compose.waitUntil(10_000) { count("telnet.edit.error") == 1 }
        assertEquals(TelnetHostEntity(id = id, name = "switch", host = "switch.lan", port = 23), repo.getAllTelnetHosts().single { it.id == id })

        compose.onNodeWithTag("telnet.edit.field.name").performTextReplacement("core-switch")
        compose.onNodeWithTag("telnet.edit.field.host").performTextReplacement("core.lan")
        compose.onNodeWithTag("telnet.edit.field.port").performTextReplacement("2323")
        compose.onNodeWithTag("telnet.edit.tunnel.$wg").performClick()
        compose.onNodeWithTag("telnet.edit.save").performClick()
        compose.waitUntil(10_000) { done }

        assertEquals(
            listOf(
                TelnetHostEntity(id = other, name = "router", host = "router.lan", port = 23),
                TelnetHostEntity(id = id, name = "core-switch", host = "core.lan", port = 2323, tunnelId = wg),
            ),
            repo.getAllTelnetHosts().sortedBy { it.id },
        )
    }

    @Test
    fun aSavedClusterIsEditedInPlaceWithItsTunnel() = withModel { model, main, repo ->
        val (wg, access) = tunnels(repo)
        val id = repo.insertKubeCluster(KubeClusterEntity(name = "lab", server = "https://k8s.lan:6443", token = "t", namespace = "shop")).toInt()
        val start = repo.getAllKubeClusters().single()
        waitWhileOnMain(main, 10_000) { model.tunnels.value.size < 2 || model.kubeClusters.value.isEmpty() }
        var done = false
        show(model) { KubeClusterEditDialog(model, start) { done = true } }

        node("kube.edit.tunnel.$wg")
        assertEquals("Cloudflare Access carries SSH only, so it is not offered", 0, count("kube.edit.tunnel.$access"))

        compose.onNodeWithTag("kube.edit.field.server").performTextReplacement("http://k8s.lan:6443")
        compose.onNodeWithTag("kube.edit.save").performClick()
        node("kube.edit.error")

        compose.onNodeWithTag("kube.edit.field.name").performTextReplacement("lab-2")
        compose.onNodeWithTag("kube.edit.field.server").performTextReplacement("https://10.9.0.4:6443")
        compose.onNodeWithTag("kube.edit.tunnel.$wg").performClick()
        compose.onNodeWithTag("kube.edit.save").performClick()
        compose.waitUntil(10_000) { done }

        // The same row: its credentials and namespace kept, its address and route changed.
        assertEquals(
            KubeClusterEntity(id = id, name = "lab-2", server = "https://10.9.0.4:6443", token = "t", namespace = "shop", tunnelId = wg),
            repo.getAllKubeClusters().single(),
        )
    }

    @Test
    fun removingASavedTelnetConnectionAsksFirst() = withModel { model, main, repo ->
        val id = repo.insertTelnetHost(TelnetHostEntity(name = "switch", host = "switch.lan", port = 23)).toInt()
        show(model) { TelnetConnectDialog(model) }

        node("telnet.saved.$id.delete").performClick()
        node("confirm.cancel").performClick()
        compose.waitUntil(10_000) { count("confirm.cancel") == 0 }
        assertEquals("cancelled, it stays", listOf(id), repo.getAllTelnetHosts().map { it.id })

        compose.onNodeWithTag("telnet.saved.$id.delete").performClick()
        node("confirm.ok").performClick()
        compose.waitUntil(10_000) { runBlocking { repo.getAllTelnetHosts().isEmpty() } }

        // Edit opens from the same row, over the sheet.
        val again = repo.insertTelnetHost(TelnetHostEntity(name = "router", host = "router.lan", port = 23)).toInt()
        node("telnet.edit.$again").performClick()
        node("telnet.edit.field.name")
        assertTrue(count("telnet.edit.save") == 1)
    }

    /** One that points at a tunnel no longer there can be put back to Direct, with no tunnel left to pick. */
    @Test
    fun aMissingTunnelCanBeChangedToDirect() = withModel { model, _, repo ->
        val id = repo.insertTelnetHost(TelnetHostEntity(name = "switch", host = "switch.lan", port = 23, tunnelId = GONE)).toInt()
        val start = repo.getAllTelnetHosts().single()
        var done = false
        show(model) { TelnetHostEditDialog(model, start) { done = true } }

        node("telnet.edit.tunnel.none").performClick()
        compose.onNodeWithTag("telnet.edit.save").performClick()
        compose.waitUntil(10_000) { done }
        assertEquals(TelnetHostEntity(id = id, name = "switch", host = "switch.lan", port = 23), repo.getAllTelnetHosts().single())
    }

    /**
     * A tunnel just picked for a cluster counts at once: the screen may still hold the row as it was,
     * without a tunnel, and a load with that one must not go direct.
     */
    @Test
    fun aClusterIsAskedThroughItsStoredTunnelNotTheScreensOlderRow() = withModel { model, main, repo ->
        ServerSocket(0, 5, InetAddress.getLoopbackAddress()).use { direct ->
            val stored = KubeClusterEntity(name = "lab", server = "https://127.0.0.1:${direct.localPort}", token = "t", tunnelId = GONE)
            val shown = stored.copy(id = repo.insertKubeCluster(stored).toInt(), tunnelId = null)
            val api = withContext(main) { model.kubeApi(shown) }
            assertThrows(Exception::class.java) { runBlocking { api.namespaces() } }
            assertNobodyCalled(direct)
        }
    }

    /**
     * Retry after the saved connection was removed still goes through the tunnel it was opened
     * through; while one is saved, its own tunnel (or none) decides.
     */
    @Test
    fun aTelnetRetryAfterTheSavedOneIsRemovedNeverGoesDirect() = withModel { model, main, repo ->
        ServerSocket(0, 5, InetAddress.getLoopbackAddress()).use { direct ->
            val port = direct.localPort
            repo.insertTelnetHost(TelnetHostEntity(name = "switch", host = "127.0.0.1", port = port, tunnelId = GONE))
            suspend fun failsWithoutGoingDirect(connect: () -> Unit) = failsWithoutReaching(direct, model, main, connect)

            failsWithoutGoingDirect { model.connectTelnet("switch", "127.0.0.1", port, save = false) {} }
            repo.deleteTelnetHost(repo.getAllTelnetHosts().single())
            failsWithoutGoingDirect { model.retryTerminalConnectError() }
            failsWithoutGoingDirect { model.connectTelnet("switch", "127.0.0.1", port, save = false, openedThrough = GONE) {} }

            assertEquals(GONE, model.telnetTunnel("127.0.0.1", port, openedThrough = GONE))
            repo.insertTelnetHost(TelnetHostEntity(name = "switch", host = "127.0.0.1", port = port))
            assertNull("saved as Direct now", model.telnetTunnel("127.0.0.1", port, openedThrough = GONE))
        }
    }

    /**
     * The first dial of a new connection already goes through the tunnel picked in its form. The
     * tunnel is gone by then, so the dial has to fail; ignoring the choice would reach [ServerSocket].
     */
    @Test
    fun aNewTelnetConnectionsFirstDialUsesTheTunnelPickedInItsForm() = withModel { model, main, repo ->
        ServerSocket(0, 5, InetAddress.getLoopbackAddress()).use { direct ->
            val port = direct.localPort
            val (wg, access) = tunnels(repo)
            show(model) { TelnetConnectDialog(model) }
            node("telnet.new.tunnel.$wg").performScrollTo().performClick()
            assertEquals("Cloudflare Access carries SSH only, so it is not offered", 0, count("telnet.new.tunnel.$access"))
            compose.onNodeWithTag("telnet.host").performTextReplacement("127.0.0.1")
            compose.onNodeWithTag("telnet.port").performTextReplacement("$port")
            repo.deleteTunnel(wg)
            compose.onNodeWithTag("telnet.connect").performClick()
            waitWhileOnMain(main, 10_000) { model.terminalConnectionFailure == null }
            assertNobodyCalled(direct)
            assertEquals("saved with it", listOf(wg), repo.getAllTelnetHosts().map { it.tunnelId })
        }
    }

    /** The picked tunnel also wins over an address saved as Direct, which takes it only when saving. */
    @Test
    fun aPickedTunnelWinsOverAnAddressSavedAsDirect() = withModel { model, main, repo ->
        ServerSocket(0, 5, InetAddress.getLoopbackAddress()).use { direct ->
            val port = direct.localPort
            val saved = TelnetHostEntity(name = "switch", host = "127.0.0.1", port = port)
            val id = repo.insertTelnetHost(saved).toInt()
            suspend fun failsWithoutGoingDirect(connect: () -> Unit) = failsWithoutReaching(direct, model, main, connect)

            failsWithoutGoingDirect { model.connectTelnet("", "127.0.0.1", port, save = false, picked = GONE) {} }
            failsWithoutGoingDirect { model.retryTerminalConnectError() }
            assertEquals("not saving changes nothing", listOf(saved.copy(id = id)), repo.getAllTelnetHosts())
            failsWithoutGoingDirect { model.connectTelnet("", "127.0.0.1", port, save = true, picked = GONE) {} }
            assertEquals(listOf(saved.copy(id = id, tunnelId = GONE)), repo.getAllTelnetHosts())
        }
    }

    /** An import contacts no cluster until it is saved, and then only through the tunnel picked in it. */
    @Test
    fun anImportedClustersFirstRequestUsesTheTunnelPickedInTheImport() = withModel { model, main, repo ->
        ServerSocket(0, 5, InetAddress.getLoopbackAddress()).use { direct ->
            val (wg, access) = tunnels(repo)
            val host = repo.insertServer(ServerEntity(name = "host", host = "host.invalid", port = 22, username = "u", authType = "password")).toInt()
            waitWhileOnMain(main, 10_000) { model.servers.value.none { it.id == host } }
            val context = KubeContextConfig(
                "lab", "https://127.0.0.1:${direct.localPort}", caPem = null, clientCertPem = null, clientKeyPem = null, token = "t", namespace = null, unsupported = null,
            )
            show(model) { KubeImportDialog(model, listOf(context), onDismiss = {}) { picked, tunnelId -> model.saveKubeClusters(host, picked, tunnelId) } }
            node("kube.import.tunnel.$wg").performScrollTo().performClick()
            assertEquals("Cloudflare Access carries SSH only, so it is not offered", 0, count("kube.import.tunnel.$access"))
            assertNobodyCalled(direct)

            repo.deleteTunnel(wg)
            compose.onNodeWithTag("kube.import.save").performClick()
            // A list that fails is kept with the tab's other lists; kubeErrors is for a host without kubectl.
            waitWhileOnMain(main, 15_000) { model.kubeSnapshots.none { (key, shown) -> key.startsWith("cluster:") && KubeView.Pods in shown.errors } }
            assertNobodyCalled(direct)
            assertEquals("saved with it", listOf(wg), repo.getAllKubeClusters().map { it.tunnelId })
        }
    }

    /** Every form that offers a tunnel opens the tunnels beside it, and still holds what was typed. */
    @Test
    fun everyFormWithATunnelChoiceOpensTheTunnelsAndKeepsWhatWasTyped() = withModel { model, main, repo ->
        val (wg, _) = tunnels(repo)
        waitWhileOnMain(main, 10_000) { model.tunnels.value.size < 2 }
        val context = KubeContextConfig("lab", "https://k8s.lan:6443", caPem = null, clientCertPem = null, clientKeyPem = null, token = "t", namespace = null, unsupported = null)
        val snmp = SnmpDeviceDraft(SnmpDeviceEntity(name = "", host = "192.0.2.10"))
        val proxmox = ProxmoxServerDraft(ProxmoxServerEntity(name = "", host = "192.0.2.11"))
        // Each form's tag prefix, a field of it and the form itself.
        val forms = listOf<Triple<String, String, @Composable () -> Unit>>(
            Triple("telnet.new", "telnet.host") { TelnetConnectDialog(model) },
            Triple("telnet.edit", "telnet.edit.field.name") { TelnetHostEditDialog(model, TelnetHostEntity(id = 1, name = "switch", host = "switch.lan")) {} },
            Triple("kube.edit", "kube.edit.field.name") { KubeClusterEditDialog(model, KubeClusterEntity(id = 1, name = "lab", server = "https://k8s.lan:6443")) {} },
            Triple("kube.import", "kube.import.address.lab") { KubeImportDialog(model, listOf(context), onDismiss = {}) { _, _ -> } },
            Triple("snmp", "snmp.field.name") { SnmpDeviceDialog(model, snmp) {} },
            Triple("proxmox", "proxmox.field.name") { ProxmoxServerDialog(model, proxmox) {} },
        )
        var form by mutableStateOf(forms.first())
        show(model) { key(form.first) { form.third() } }
        forms.forEach { next ->
            val (prefix, field) = next
            compose.runOnUiThread { form = next }
            node(field).performScrollTo().performTextReplacement("typed-$prefix")
            node("$prefix.tunnel.$wg")
            node("$prefix.tunnel.manage").performScrollTo().performClick()
            compose.waitForIdle()
            assertTrue("$prefix opens the tunnels", readOnMain(main) { model.tunnelsPopupOpen })
            withContext(main) { model.tunnelsPopupOpen = false }
            node(field).assertTextContains("typed-$prefix")
        }
    }

    /** With no tunnel that can carry them, neither form shows a picker. */
    @Test
    fun theFormsShowNoPickerWithoutAUsableTunnel() = withModel { model, main, repo ->
        repo.insertTunnel(TunnelEntity(name = "edge", kind = TunnelKinds.CLOUDFLARE_ACCESS, config = "{}"))
        waitWhileOnMain(main, 10_000) { model.tunnels.value.isEmpty() }
        val context = KubeContextConfig("lab", "https://k8s.lan:6443", caPem = null, clientCertPem = null, clientKeyPem = null, token = "t", namespace = null, unsupported = null)
        show(model) {
            TelnetConnectDialog(model)
            KubeImportDialog(model, listOf(context), onDismiss = {}) { _, _ -> }
        }
        node("telnet.host")
        node("kube.import.save")
        assertEquals(0, count("telnet.new.tunnel.none") + count("kube.import.tunnel.none"))
    }

    /** The Telnet connection [connect] starts fails, and nothing connects to [direct]. */
    private suspend fun failsWithoutReaching(direct: ServerSocket, model: AppViewModel, main: CoroutineDispatcher, connect: () -> Unit) {
        withContext(main) { connect() }
        waitWhileOnMain(main, 10_000) { model.isTerminalConnecting }
        assertNobodyCalled(direct)
        assertNotNull(withContext(main) { model.terminalConnectionFailure })
    }

    /** No connection waits at [direct], which never accepts one itself. */
    private fun assertNobodyCalled(direct: ServerSocket) {
        direct.soTimeout = 300
        assertThrows("something connected directly", SocketTimeoutException::class.java) { direct.accept().close() }
    }

    /** A WireGuard tunnel and a Cloudflare Access one, by id. */
    private suspend fun tunnels(repo: AppRepository): Pair<Int, Int> =
        repo.insertTunnel(TunnelEntity(name = "home-wg", kind = TunnelKinds.WIREGUARD, config = "conf-home")) to
            repo.insertTunnel(TunnelEntity(name = "edge", kind = TunnelKinds.CLOUDFLARE_ACCESS, config = "{}"))

    private fun show(model: AppViewModel, content: @Composable () -> Unit) {
        compose.setContent {
            MyApplicationTheme(darkTheme = false) {
                OnAnyThreadLifecycle(content)
            }
        }
    }

    private fun count(tag: String) = compose.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().size

    /** The node tagged [tag], once it shows. */
    private fun node(tag: String) = run {
        compose.waitUntil(10_000) { count(tag) > 0 }
        compose.onNodeWithTag(tag)
    }

    private fun withModel(block: suspend (AppViewModel, CoroutineDispatcher, AppRepository) -> Unit) = runBlocking {
        val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        Dispatchers.setMain(main)
        val store = ViewModelStore()
        val application = ApplicationProvider.getApplicationContext<Application>()
        val db = AppDatabase.getDatabase(application)
        try {
            withContext(Dispatchers.IO) { db.clearAllTables() }
            val model = withContext(main) { AppViewModel(application) }
            store.put("edit", model)
            block(model, main, AppRepository(db))
        } finally {
            try {
                clearViewModelsAndAwaitTerminalJobs(store, main)
                withContext(Dispatchers.IO) { db.clearAllTables() }
            } finally {
                Dispatchers.resetMain()
                main.close()
            }
        }
    }

    private companion object {
        /** The id of a tunnel that does not exist. */
        const val GONE = 999
    }
}
