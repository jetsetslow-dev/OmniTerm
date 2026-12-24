package com.jetsetslow.omniterm

import android.app.Application
import android.os.Looper
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.ProxmoxServerEntity
import com.jetsetslow.omniterm.data.SelfSignedCertificate
import com.jetsetslow.omniterm.data.SnmpDeviceEntity
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.ProxmoxServerDialog
import com.jetsetslow.omniterm.ui.ProxmoxServerDraft
import com.jetsetslow.omniterm.ui.SnmpDeviceDialog
import com.jetsetslow.omniterm.ui.SnmpDeviceDraft
import com.jetsetslow.omniterm.ui.SnmpToolView
import com.jetsetslow.omniterm.ui.theme.MyApplicationTheme
import com.sun.net.httpserver.HttpsConfigurator
import com.sun.net.httpserver.HttpsServer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.util.concurrent.Executors
import kotlin.concurrent.thread
import kotlin.coroutines.CoroutineContext

/**
 * Deleting an SNMP device asks through the shared confirmation, which a rotation does not lose, and
 * the SNMP and Proxmox forms can test their draft without saving it. Before this, the SNMP question
 * was a dialog of its own that a rotation closed, and those two forms only validated their fields.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
@OptIn(ExperimentalCoroutinesApi::class)
class ConfirmConsistencyRobolectricTest {

    @get:Rule val compose = createComposeRule()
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
    fun deletingASnmpDeviceAsksFirstAndKeepsAskingAfterRotation() = withModel { repo, model, _ ->
        // No address: the screen's poll then refuses without opening a socket.
        val id = runBlocking { repo.insertSnmpDevice(SnmpDeviceEntity(name = "switch", host = "")).toInt() }
        val restoration = StateRestorationTester(compose)
        restoration.setContent {
            MyApplicationTheme {
                CompositionLocalProvider(LocalLifecycleOwner provides AnyThreadLifecycle) { SnmpToolView(model) }
            }
        }
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("snmp.actions.$id").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("snmp.actions.$id").performSemanticsAction(SemanticsActions.OnClick)
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("snmp.delete.$id").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("snmp.delete.$id").performSemanticsAction(SemanticsActions.OnClick)
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("confirm.ok").fetchSemanticsNodes().isNotEmpty() }
        assertTrue("the device is still saved after the first tap", snmpDevices(repo).isNotEmpty())
        // A rotation rebuilds the screen: the question is still there.
        restoration.emulateSavedInstanceStateRestore()
        compose.onNodeWithTag("confirm.ok").assertExists()
        compose.onNodeWithTag("confirm.ok").performClick()
        compose.waitUntil(10_000) { snmpDevices(repo).isEmpty() }
    }

    @Test
    fun snmpFormTestProbesWithoutSaving() = withModel { repo, model, _ ->
        DatagramSocket(0, InetAddress.getByName("127.0.0.1")).use { listener ->
            listener.soTimeout = 20_000
            compose.setContent {
                MyApplicationTheme {
                    CompositionLocalProvider(LocalLifecycleOwner provides AnyThreadLifecycle) {
                        SnmpDeviceDialog(
                            model,
                            SnmpDeviceDraft(SnmpDeviceEntity(name = "switch", host = "127.0.0.1", port = listener.localPort, community = "fixture-community")),
                            onDone = {},
                        )
                    }
                }
            }
            val sent = CompletableDeferred<Unit>()
            thread(isDaemon = true) {
                val packet = DatagramPacket(ByteArray(2048), 2048)
                runCatching { listener.receive(packet) }
                sent.complete(Unit)
            }
            compose.onNodeWithTag("snmp.test").performScrollTo().performClick()
            compose.waitUntil(20_000) { sent.isCompleted }
            compose.waitUntil(20_000) { compose.onAllNodesWithTag("snmp.test.result").fetchSemanticsNodes().isNotEmpty() }
            assertTrue("the form did not save the device", snmpDevices(repo).isEmpty())
        }
    }

    @Test
    fun proxmoxFormTestProbesWithoutSaving() = withModel { repo, model, _ ->
        ServerSocket(0, 5, InetAddress.getByName("127.0.0.1")).use { server ->
            server.soTimeout = 20_000
            showProxmoxForm(model, server.localPort)
            val reached = CompletableDeferred<Unit>()
            thread(isDaemon = true) {
                runCatching { server.accept().close() }
                reached.complete(Unit)
            }
            compose.onNodeWithTag("proxmox.test").performScrollTo().performClick()
            compose.waitUntil(20_000) { reached.isCompleted }
            compose.waitUntil(20_000) { compose.onAllNodesWithTag("proxmox.test.result").fetchSemanticsNodes().isNotEmpty() }
            assertTrue("the form did not save the server", proxmoxServers(repo).isEmpty())
        }
    }

    @Test
    fun proxmoxFormTestOfACertificateNotTrustedYetSaysWhereToTrustIt() =
        assertProxmoxCertificateResult(trusted = "", R.string.proxmox_test_untrusted)

    @Test
    fun proxmoxFormTestOfACertificateThatChangedSaysWhereToCheckIt() =
        assertProxmoxCertificateResult(trusted = List(32) { "00" }.joinToString(":"), R.string.proxmox_test_changed)

    /** Test against a server whose certificate is not the [trusted] one says [expected], and the form offers no Trust. */
    private fun assertProxmoxCertificateResult(trusted: String, expected: Int) = withModel { repo, model, _ ->
        val https = HttpsServer.create(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0)
        https.httpsConfigurator = HttpsConfigurator(SelfSignedCertificate().serverContext)
        https.start()
        try {
            showProxmoxForm(model, https.address.port, trusted)
            compose.onNodeWithTag("proxmox.test").performScrollTo().performClick()
            compose.waitUntil(20_000) { compose.onAllNodesWithTag("proxmox.test.result").fetchSemanticsNodes().isNotEmpty() }
            val application = ApplicationProvider.getApplicationContext<Application>()
            compose.onNodeWithTag("proxmox.test.result").assertTextEquals(application.getString(expected))
            compose.onNodeWithText(application.getString(R.string.proxmox_trust)).assertDoesNotExist()
            assertTrue("the form did not save the server", proxmoxServers(repo).isEmpty())
        } finally {
            https.stop(0)
        }
    }

    private fun showProxmoxForm(model: AppViewModel, port: Int, fingerprint: String = "") = compose.setContent {
        MyApplicationTheme {
            CompositionLocalProvider(LocalLifecycleOwner provides AnyThreadLifecycle) {
                ProxmoxServerDialog(
                    model,
                    ProxmoxServerDraft(ProxmoxServerEntity(
                        name = "lab", host = "127.0.0.1", port = port,
                        tokenId = "monitor@pve!phone", tokenSecret = "fixture-token-secret", fingerprint = fingerprint,
                    )),
                    onDone = {},
                )
            }
        }
    }

    private fun snmpDevices(repo: AppRepository) = runBlocking { repo.getAllSnmpDevices() }

    private fun proxmoxServers(repo: AppRepository) = runBlocking { repo.getAllProxmoxServers() }

    private fun withModel(block: (AppRepository, AppViewModel, CoroutineDispatcher) -> Unit) {
        val worker = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        val main = DialogSafeMain(worker)
        Dispatchers.setMain(main)
        val store = ViewModelStore()
        val application = ApplicationProvider.getApplicationContext<Application>()
        val db = AppDatabase.getDatabase(application)
        val repo = AppRepository(db)
        try {
            runBlocking { withContext(Dispatchers.IO) { db.clearAllTables() } }
            val model = runBlocking { withContext(main) { AppViewModel(application) } }
            store.put("test", model)
            block(repo, model, main)
        } finally {
            runBlocking {
                try {
                    clearViewModelsAndAwaitTerminalJobs(store, main)
                    withContext(Dispatchers.IO) { db.clearAllTables() }
                } finally {
                    Dispatchers.resetMain()
                    worker.close()
                }
            }
        }
    }
}

/**
 * The test's Main: ViewModel work runs on [worker], but work asked for while already on
 * Robolectric's main thread runs there. A Dialog owns a lifecycle of its own that insists its
 * observers are added and removed on the main thread, and `collectAsStateWithLifecycle` inside one
 * does that through `Dispatchers.Main`; handing it to [worker] (another thread) throws
 * "Method removeObserver must be called on the main thread".
 */
private class DialogSafeMain(private val worker: CoroutineDispatcher) : CoroutineDispatcher() {
    override fun isDispatchNeeded(context: CoroutineContext): Boolean =
        Looper.myLooper() != Looper.getMainLooper()

    override fun dispatch(context: CoroutineContext, block: Runnable) = worker.dispatch(context, block)
}
