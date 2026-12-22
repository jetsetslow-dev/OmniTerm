package com.jetsetslow.omniterm

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.KubeClusterEntity
import com.jetsetslow.omniterm.data.TelnetHostEntity
import com.jetsetslow.omniterm.data.TunnelEntity
import com.jetsetslow.omniterm.data.TunnelKinds
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.KubeClusterEditDialog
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
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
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

    /** A WireGuard tunnel and a Cloudflare Access one, by id. */
    private suspend fun tunnels(repo: AppRepository): Pair<Int, Int> =
        repo.insertTunnel(TunnelEntity(name = "home-wg", kind = TunnelKinds.WIREGUARD, config = "conf-home")) to
            repo.insertTunnel(TunnelEntity(name = "edge", kind = TunnelKinds.CLOUDFLARE_ACCESS, config = "{}"))

    private fun show(model: AppViewModel, content: @androidx.compose.runtime.Composable () -> Unit) {
        compose.setContent {
            MyApplicationTheme(darkTheme = false) {
                CompositionLocalProvider(LocalLifecycleOwner provides AnyThreadLifecycle) { content() }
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
}
