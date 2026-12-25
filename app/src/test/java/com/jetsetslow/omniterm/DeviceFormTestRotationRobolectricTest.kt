package com.jetsetslow.omniterm

import android.app.Application
import android.os.Looper
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.ProxmoxServerEntity
import com.jetsetslow.omniterm.data.SelfSignedCertificate
import com.jetsetslow.omniterm.data.SnmpDeviceEntity
import com.jetsetslow.omniterm.data.TunnelEntity
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.ProxmoxServerDialog
import com.jetsetslow.omniterm.ui.SnmpDeviceDialog
import com.jetsetslow.omniterm.ui.theme.MyApplicationTheme
import com.sun.net.httpserver.HttpsConfigurator
import com.sun.net.httpserver.HttpsServer
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeFalse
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
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import kotlin.coroutines.CoroutineContext

/**
 * The SNMP and Proxmox forms' Test result and busy button across a rotation: the forms' fields live
 * in ViewModel-held drafts, so the result of a finished Test and a Test still running when the phone
 * rotates belong with the draft too. A rotation here is a save of the instance state, a disposal and
 * a restore (StateRestorationTester), with the ViewModel kept as the activity's is.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
@OptIn(ExperimentalCoroutinesApi::class)
class DeviceFormTestRotationRobolectricTest {
    @get:Rule val compose = createComposeRule()
    @get:Rule val keyStore = TestAndroidKeyStore()

    @Test
    fun snmpFinishedResultSurvivesRotation() = withModel { repo, model, restoration ->
        val device = snmpTunnelDevice(repo)
        model.openSnmpDeviceEditor(device)
        showSnmp(model, restoration)
        compose.onNodeWithTag("snmp.test").performScrollTo().performClick()
        compose.waitUntil(10_000) { results("snmp") == 1 }
        compose.onNodeWithTag("snmp.test.result").assertTextContains("VPN tunnel", substring = true)

        restoration.emulateSavedInstanceStateRestore()

        compose.onNodeWithTag("snmp.test.result").assertTextContains("VPN tunnel", substring = true)
        compose.onNodeWithTag("snmp.test").assertIsEnabled()
    }

    @Test
    fun snmpRunningTestSurvivesRotationAndDeliversItsResult() = withModel { _, model, restoration ->
        DatagramSocket(0, InetAddress.getByName("127.0.0.1")).use { listener ->
            listener.soTimeout = 500
            val heard = CountDownLatch(1)
            val receiving = thread(isDaemon = true) {
                val packet = DatagramPacket(ByteArray(1500), 1500)
                while (!listener.isClosed) {
                    runCatching { listener.receive(packet) }.onSuccess { heard.countDown() }
                }
            }
            try {
                model.openSnmpDeviceEditor(
                    SnmpDeviceEntity(name = "switch", host = "127.0.0.1", port = listener.localPort, community = "fixture-community"),
                )
                showSnmp(model, restoration)
                compose.onNodeWithTag("snmp.test").performScrollTo().performClick()
                heard.await(10, TimeUnit.SECONDS)
                compose.onNodeWithTag("snmp.test").assertIsNotEnabled()

                restoration.emulateSavedInstanceStateRestore()

                compose.onNodeWithTag("snmp.test").assertIsNotEnabled()
                listener.close()
                compose.waitUntil(20_000) { results("snmp") == 1 }
                compose.onNodeWithTag("snmp.test").assertIsEnabled()
            } finally {
                listener.close()
                receiving.join(5_000)
            }
        }
    }

    @Test
    fun snmpChangingTheAddressDropsTheFinishedResult() = withModel { repo, model, restoration ->
        model.openSnmpDeviceEditor(snmpTunnelDevice(repo))
        showSnmp(model, restoration)
        compose.onNodeWithTag("snmp.test").performScrollTo().performClick()
        compose.waitUntil(10_000) { results("snmp") == 1 }

        changeAddress("snmp.field.host", "192.0.2.11")

        assertEquals("the result of the old address is gone", 0, results("snmp"))
    }

    @Test
    fun snmpResultArrivingForOlderValuesIsDropped() = withModel { _, model, restoration ->
        DatagramSocket(0, InetAddress.getByName("127.0.0.1")).use { listener ->
            listener.soTimeout = 500
            val heard = CountDownLatch(1)
            thread(isDaemon = true) {
                val packet = DatagramPacket(ByteArray(1500), 1500)
                while (!listener.isClosed) {
                    runCatching { listener.receive(packet) }.onSuccess { heard.countDown() }
                }
            }
            try {
                model.openSnmpDeviceEditor(
                    SnmpDeviceEntity(name = "switch", host = "127.0.0.1", port = listener.localPort, community = "fixture-community"),
                )
                showSnmp(model, restoration)
                compose.onNodeWithTag("snmp.test").performScrollTo().performClick()
                heard.await(10, TimeUnit.SECONDS)

                changeAddress("snmp.field.host", "127.0.0.2")
                listener.close()

                awaitEnabled("snmp.test")
                assertEquals("a result for the earlier address is not shown", 0, results("snmp"))
            } finally {
                listener.close()
            }
        }
    }

    @Test
    fun snmpClosingTheFormForgetsTheFinishedResult() = withModel { repo, model, restoration ->
        val device = snmpTunnelDevice(repo)
        model.openSnmpDeviceEditor(device)
        showSnmp(model, restoration)
        compose.onNodeWithTag("snmp.test").performScrollTo().performClick()
        compose.waitUntil(10_000) { results("snmp") == 1 }

        compose.onNodeWithTag("editor.cancel").performClick()
        compose.waitUntil(10_000) { results("snmp") == 0 && compose.onAllNodes(hasTestTag("snmp.test")).fetchSemanticsNodes().isEmpty() }

        compose.runOnUiThread { model.openSnmpDeviceEditor(device) }
        compose.waitUntil(10_000) { compose.onAllNodes(hasTestTag("snmp.test")).fetchSemanticsNodes().isNotEmpty() }
        assertEquals("a form opened later shows no old result", 0, results("snmp"))
    }

    @Test
    fun proxmoxFinishedResultSurvivesRotation() = withModel { _, model, restoration ->
        withHttpsServer { port ->
            model.openProxmoxServerEditor(proxmoxDevice(port))
            showProxmox(model, restoration)
            compose.onNodeWithTag("proxmox.test").performScrollTo().performClick()
            compose.waitUntil(20_000) { results("proxmox") == 1 }
            val application = ApplicationProvider.getApplicationContext<Application>()
            compose.onNodeWithTag("proxmox.test.result").assertTextContains(application.getString(R.string.proxmox_test_untrusted), substring = true)

            restoration.emulateSavedInstanceStateRestore()

            compose.onNodeWithTag("proxmox.test.result").assertTextContains(application.getString(R.string.proxmox_test_untrusted), substring = true)
            compose.onNodeWithTag("proxmox.test").assertIsEnabled()
        }
    }

    @Test
    fun proxmoxRunningTestSurvivesRotationAndDeliversItsResult() = withModel { _, model, restoration ->
        withHeldConnection { port, release ->
            model.openProxmoxServerEditor(proxmoxDevice(port))
            showProxmox(model, restoration)
            compose.onNodeWithTag("proxmox.test").performScrollTo().performClick()
            compose.onNodeWithTag("proxmox.test").assertIsNotEnabled()

            restoration.emulateSavedInstanceStateRestore()

            compose.onNodeWithTag("proxmox.test").assertIsNotEnabled()
            release.countDown()
            compose.waitUntil(20_000) { results("proxmox") == 1 }
            compose.onNodeWithTag("proxmox.test").assertIsEnabled()
        }
    }

    @Test
    fun proxmoxChangingTheAddressDropsTheFinishedResult() = withModel { _, model, restoration ->
        withHttpsServer { port ->
            model.openProxmoxServerEditor(proxmoxDevice(port))
            showProxmox(model, restoration)
            compose.onNodeWithTag("proxmox.test").performScrollTo().performClick()
            compose.waitUntil(20_000) { results("proxmox") == 1 }

            changeAddress("proxmox.field.host", "127.0.0.2")

            assertEquals("the result of the old address is gone", 0, results("proxmox"))
        }
    }

    @Test
    fun proxmoxResultArrivingForOlderValuesIsDropped() = withModel { _, model, restoration ->
        withHeldConnection { port, release ->
            model.openProxmoxServerEditor(proxmoxDevice(port))
            showProxmox(model, restoration)
            compose.onNodeWithTag("proxmox.test").performScrollTo().performClick()
            compose.onNodeWithTag("proxmox.test").assertIsNotEnabled()

            changeAddress("proxmox.field.host", "127.0.0.2")
            release.countDown()

            awaitEnabled("proxmox.test")
            assertEquals("a result for the earlier address is not shown", 0, results("proxmox"))
        }
    }

    @Test
    fun proxmoxClosingTheFormForgetsTheFinishedResult() = withModel { _, model, restoration ->
        withHttpsServer { port ->
            val server = proxmoxDevice(port)
            model.openProxmoxServerEditor(server)
            showProxmox(model, restoration)
            compose.onNodeWithTag("proxmox.test").performScrollTo().performClick()
            compose.waitUntil(20_000) { results("proxmox") == 1 }

            compose.onNodeWithTag("editor.cancel").performClick()
            compose.waitUntil(10_000) {
                results("proxmox") == 0 && compose.onAllNodes(hasTestTag("proxmox.test")).fetchSemanticsNodes().isEmpty()
            }

            compose.runOnUiThread { model.openProxmoxServerEditor(server) }
            compose.waitUntil(10_000) { compose.onAllNodes(hasTestTag("proxmox.test")).fetchSemanticsNodes().isNotEmpty() }
            assertEquals("a form opened later shows no old result", 0, results("proxmox"))
        }
    }

    private fun results(tagPrefix: String) =
        compose.onAllNodes(hasTestTag("$tagPrefix.test.result")).fetchSemanticsNodes().size

    private fun awaitEnabled(tag: String) {
        compose.waitUntil(20_000) {
            runCatching { compose.onNodeWithTag(tag).assertIsEnabled() }.isSuccess
        }
    }

    private fun changeAddress(tag: String, address: String) {
        compose.onNodeWithTag(tag).performScrollTo().performTextClearance()
        compose.onNodeWithTag(tag).performTextInput(address)
        compose.waitForIdle()
    }

    private fun snmpTunnelDevice(repo: AppRepository): SnmpDeviceEntity {
        val tunnel = runBlocking { repo.insertTunnel(TunnelEntity(name = "office-wg", config = "")) }
        return SnmpDeviceEntity(name = "switch", host = "192.0.2.10", community = "fixture-community", tunnelId = tunnel)
    }

    private fun proxmoxDevice(port: Int) = ProxmoxServerEntity(
        name = "lab", host = "127.0.0.1", port = port,
        tokenId = "monitor@pve!phone", tokenSecret = "fixture-token-secret",
    )

    private fun showSnmp(model: AppViewModel, restoration: StateRestorationTester) {
        restoration.setContent {
            MyApplicationTheme {
                CompositionLocalProvider(LocalLifecycleOwner provides AnyThreadLifecycle) {
                    model.snmpDeviceDrafts.current?.let { draft ->
                        SnmpDeviceDialog(model, draft) { model.closeSnmpDeviceEditor(draft) }
                    }
                }
            }
        }
    }

    private fun showProxmox(model: AppViewModel, restoration: StateRestorationTester) {
        restoration.setContent {
            MyApplicationTheme {
                CompositionLocalProvider(LocalLifecycleOwner provides AnyThreadLifecycle) {
                    model.proxmoxServerDrafts.current?.let { draft ->
                        ProxmoxServerDialog(model, draft) { model.closeProxmoxServerEditor(draft) }
                    }
                }
            }
        }
    }

    /** A TLS server nothing trusts yet: a Test answers at once with where to trust its certificate. */
    private fun withHttpsServer(body: (Int) -> Unit) {
        val https = HttpsServer.create(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0)
        https.httpsConfigurator = HttpsConfigurator(SelfSignedCertificate().serverContext)
        https.start()
        try {
            body(https.address.port)
        } finally {
            https.stop(0)
        }
    }

    /** A TCP peer that accepts the Test's connection and says nothing until [release] lets it go. */
    private fun withHeldConnection(body: (Int, CountDownLatch) -> Unit) {
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { server ->
            val accepted = AtomicReference<Socket?>(null)
            val release = CountDownLatch(1)
            val thread = thread(isDaemon = true) {
                runCatching { server.accept() }.onSuccess { socket ->
                    accepted.set(socket)
                    release.await(30, TimeUnit.SECONDS)
                    runCatching { socket.close() }
                }
            }
            try {
                body(server.localPort, release)
            } finally {
                release.countDown()
                runCatching { accepted.get()?.close() }
                thread.join(5_000)
            }
        }
    }

    private fun withModel(body: (AppRepository, AppViewModel, StateRestorationTester) -> Unit) {
        assumeFalse(
            "Robolectric native runtime is not available on Linux aarch64 hosts.",
            System.getProperty("os.name").equals("Linux", ignoreCase = true) &&
                System.getProperty("os.arch").equals("aarch64", ignoreCase = true),
        )
        val worker = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        val main = DeviceFormMain(worker)
        Dispatchers.setMain(main)
        val store = ViewModelStore()
        val application = ApplicationProvider.getApplicationContext<Application>()
        val db = AppDatabase.getDatabase(application)
        val repo = AppRepository(db)
        try {
            runBlocking { withContext(Dispatchers.IO) { db.clearAllTables() } }
            val model = runBlocking { withContext(main) { AppViewModel(application) } }
            store.put("device-form-test", model)
            body(repo, model, StateRestorationTester(compose))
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

/** The test's Main, as in [ConfirmConsistencyRobolectricTest]: ViewModel work runs on [worker], but work asked for while already on Robolectric's main thread runs there, as a Dialog's lifecycle requires. */
private class DeviceFormMain(private val worker: CoroutineDispatcher) : CoroutineDispatcher() {
    override fun isDispatchNeeded(context: CoroutineContext): Boolean =
        Looper.myLooper() != Looper.getMainLooper()

    override fun dispatch(context: CoroutineContext, block: Runnable) = worker.dispatch(context, block)
}
