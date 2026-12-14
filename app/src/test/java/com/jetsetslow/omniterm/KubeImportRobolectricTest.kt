package com.jetsetslow.omniterm

import android.app.Application
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.KubeContextConfig
import com.jetsetslow.omniterm.data.KubeView
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.data.ssh.SshCredentials
import com.jetsetslow.omniterm.data.ssh.SshTransport
import com.jetsetslow.omniterm.data.ssh.TerminalSession
import com.jetsetslow.omniterm.ui.AppViewModel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Collections
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * Importing a kubeconfig, and switching namespace on its tab, at the ViewModel level: the tab's
 * source is the saved cluster from the moment the row lists (never silently the host's kubectl),
 * its scope starts in the context's namespace, and a namespace switch during a Nodes load still
 * fetches Nodes.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class KubeImportRobolectricTest {

    // Saving a cluster encrypts its token at rest (SecretStore), which needs a keystore.
    @get:Rule val keystore = TestAndroidKeyStore()

    /** Answers kubectl's setup and lists canned; the first "get nodes" can be held at [nodesGate]. */
    private class KubeHostTransport(private val nodesGate: CompletableDeferred<Unit>? = null) : SshTransport {
        val commands: MutableList<String> = Collections.synchronizedList(mutableListOf())
        val nodesCalls = AtomicInteger(0)

        override suspend fun exec(creds: SshCredentials, command: String, stdin: String?): String {
            commands += command
            return when {
                "@@kubectl" in command -> "@@kubectl kubectl\n@@kubeconfig /home/test/.kube/config\n" +
                    "ctx1\n@@current\nctx1\n@@namespace\ndefault\n"
                "get namespaces" in command -> "default\nshop\n"
                "get pods" in command -> listOf(
                    "shop", "p1", "Running", "", "", "n1", "10.0.0.2", "", "2026-11-01T10:00:00Z",
                    "app", "true", "0", "", "", "",
                ).joinToString("\t") + "\n"
                "get nodes" in command -> {
                    if (nodesGate != null && nodesCalls.incrementAndGet() == 1) nodesGate.await()
                    listOf(
                        "n1", "True", "", "v1.31.0", "192.168.1.10", "Debian", "4", "8Gi",
                        "2026-11-01T10:00:00Z", "{}",
                    ).joinToString("\t") + "\n"
                }
                else -> ""
            }
        }

        override suspend fun execStream(
            creds: SshCredentials,
            command: String,
            stdin: String?,
            onChunk: suspend (String) -> Unit,
        ): String = ""

        override suspend fun testConnection(creds: SshCredentials): String? = null

        override suspend fun openShell(
            creds: SshCredentials,
            cols: Int,
            rows: Int,
            onPhaseChange: ((String) -> Unit)?,
        ): TerminalSession = error("No shell is opened in these tests")
    }

    /** A ViewModel over a cleared database with one host saved, built and torn down as the other tests do. */
    private fun runModelTest(
        transport: SshTransport,
        block: suspend (AppViewModel, Int, AppRepository, kotlinx.coroutines.CoroutineDispatcher) -> Unit,
    ) = runBlocking {
        val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        Dispatchers.setMain(main)
        val store = ViewModelStore()
        try {
            val application = ApplicationProvider.getApplicationContext<Application>()
            val db = AppDatabase.getDatabase(application)
            withContext(Dispatchers.IO) { db.clearAllTables() }
            val repository = AppRepository(db)
            repository.insertServer(
                ServerEntity(name = "kube-host", host = "127.0.0.1", port = 1, username = "tester"),
            )
            val serverId = repository.getAllServers().single().id
            val model = withContext(main) { AppViewModel(application, transport) }
            store.put("test", model)
            waitWhileOnMain(main, 10_000) { model.servers.value.none { it.id == serverId } }
            withContext(main) { block(model, serverId, repository, main) }
        } finally {
            try {
                clearViewModelsAndAwaitTerminalJobs(store, main)
            } finally {
                Dispatchers.resetMain()
                main.close()
            }
        }
    }

    private fun context(server: String, namespace: String? = "shop") = KubeContextConfig(
        name = "lab", server = server, caPem = null, clientCertPem = null, clientKeyPem = null,
        token = "t", namespace = namespace, unsupported = null,
    )

    /**
     * A new parse error replaces the contexts still held for that host: keeping them stacked
     * the import dialog over the error dialog, offering to save the previous file's contexts.
     * Clearing the error alone (dismissing its dialog) keeps contexts awaiting their dialog.
     */
    @Test
    fun aNewKubeImportErrorClearsTheHeldContexts() {
        runModelTest(QuietHosts()) { model, serverId, _, main ->
            withContext(main) {
                model.setKubeImportContexts(serverId, listOf(context("https://127.0.0.1:1")))
                model.setKubeImportError(serverId, "not a kubeconfig")
            }
            assertEquals(null, model.kubeImportContexts(serverId))
            assertEquals("not a kubeconfig", model.kubeImportError(serverId))
            withContext(main) {
                model.setKubeImportContexts(serverId, listOf(context("https://127.0.0.1:1")))
                model.setKubeImportError(serverId, null)
            }
            assertEquals(1, model.kubeImportContexts(serverId)?.size)
            assertEquals(null, model.kubeImportError(serverId))
        }
    }

    @Test
    fun savingImportedClustersShowsTheFirstAndSeedsItsNamespace() {
        runModelTest(QuietHosts()) { model, serverId, repository, main ->
            model.saveKubeClusters(serverId, listOf(context("https://127.0.0.1:1")))

            // The source is set only once the saved row lists; it then stays the direct cluster.
            waitWhileOnMain(main, 10_000) { model.kubeSources[serverId] == null }
            assertEquals("lab", model.kubeCluster(serverId)?.name)
            assertEquals("shop", model.kubeScope(serverId).namespace)
            assertEquals("shop", repository.getAllKubeClusters().single().namespace)
        }
    }

    @Test
    fun savingAnUnusableAddressIsRefusedWholeAndSaidPlainly() {
        runModelTest(QuietHosts()) { model, serverId, repository, _ ->
            model.saveKubeClusters(serverId, listOf(context("https://exa mple.com:6443")))

            assertEquals("Import kubeconfig", model.actionStreamTitle)
            assertTrue(model.actionStreamOutput.contains("not a usable https:// cluster address"))
            assertTrue(repository.getAllKubeClusters().isEmpty())
            assertEquals(null, model.kubeSources[serverId])
        }
    }

    @Test
    fun namespaceSwitchDuringAnUnloadedNodesViewFetchesNodes() {
        val gate = CompletableDeferred<Unit>()
        val transport = KubeHostTransport(gate)
        runModelTest(transport) { model, serverId, _, main ->
            val srv = model.servers.value.first { it.id == serverId }
            model.loadKubernetes(srv)
            waitWhileOnMain(main, 10_000) {
                model.kubeSnapshots[model.kubeKey(serverId)]?.loadedViews?.contains(KubeView.Pods) != true
            }

            // Opening Nodes starts a fetch the gate holds; switching namespace supersedes it.
            model.setKubeView(serverId, KubeView.Nodes)
            waitWhileOnMain(main, 10_000) { transport.nodesCalls.get() == 0 }
            model.setKubeNamespace(serverId, "shop")

            // Nothing fetched Nodes when the switch landed, so the switch asks for it itself
            // rather than leaving the Nodes spinner up over an empty loadedViews.
            waitWhileOnMain(main, 10_000) {
                model.kubeSnapshots[model.kubeKey(serverId)]?.loadedViews?.contains(KubeView.Nodes) != true
            }
            gate.complete(Unit)
            val snapshot = model.kubeSnapshots[model.kubeKey(serverId)]!!
            assertTrue(KubeView.Nodes in snapshot.loadedViews)
            assertEquals(null, snapshot.errors[KubeView.Nodes])
            assertEquals(1, snapshot.nodes.size)
        }
    }
}
