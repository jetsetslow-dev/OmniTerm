package com.jetsetslow.omniterm

import android.app.Application
import android.os.Looper
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.RemoteCommands
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.data.SftpFile
import com.jetsetslow.omniterm.data.ssh.JschSftp
import com.jetsetslow.omniterm.data.ssh.SshCredentials
import com.jetsetslow.omniterm.data.ssh.SshTransport
import com.jetsetslow.omniterm.data.ssh.TerminalSession
import com.jetsetslow.omniterm.ui.AppViewModel
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockkConstructor
import io.mockk.mockkObject
import io.mockk.unmockkConstructor
import io.mockk.unmockkObject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * A Monitor load that ends before its first suspension must still clear its loading flag. On a
 * device the tap runs on the main thread, outside any coroutine, and safeScope is Main.immediate,
 * so the launched load runs inline until it first suspends: one that finishes there reaches its
 * finally before the job variable is stored. These tests keep Robolectric's real main thread and
 * call the loads on it, exactly as a tap does; a launch made inside another immediate coroutine
 * would be queued instead and could not see the bug.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MonitorLoadingFlagRobolectricTest {

    @Test
    fun windowsCronClearsItsLoadingFlag() {
        val store = ViewModelStore()
        try {
            val model = startedModel(store, FixtureTransport("Windows\r\n"), monitorHost("Windows fixture", "windows.invalid"))
            // Prime the OS cache with a load whose host answers off-thread, so it really suspends
            // and finishes cleanly here. The cron tap below then needs no probe: it ends inline.
            model.loadServices()
            idleMainUntil("the priming services load to finish") { !model.servicesLoading }

            model.loadCron()

            assertFalse("Windows cron ended, so its spinner must stop", model.cronLoading)
            assertTrue(model.cronStatus, model.cronStatus.contains("Windows has no cron"))
            assertFalse("the Cron tab must not offer Add on Windows", model.cronReadable)
        } finally {
            teardown(store)
        }
    }

    @Test
    fun processesOnAnIncompleteProxyClearsItsLoadingFlag() {
        val store = ViewModelStore()
        try {
            val model = startedModel(store, FixtureTransport("Linux\r\n"), incompleteProxyHost())

            model.loadProcesses()

            assertFalse("processesLoading stays on after the proxy refusal", model.processesLoading)
            assertTrue(model.processesError.orEmpty(), model.processesError.orEmpty().contains("Proxy is incomplete"))
        } finally {
            teardown(store)
        }
    }

    @Test
    fun servicesOnAnIncompleteProxyClearsItsLoadingFlag() {
        val store = ViewModelStore()
        try {
            val model = startedModel(store, FixtureTransport("Linux\r\n"), incompleteProxyHost())

            model.loadServices()

            assertFalse("servicesLoading stays on after the proxy refusal", model.servicesLoading)
            assertTrue(model.servicesError.orEmpty(), model.servicesError.orEmpty().contains("Proxy is incomplete"))
        } finally {
            teardown(store)
        }
    }

    @Test
    fun logsOnAnIncompleteProxyClearsItsLoadingFlag() {
        val store = ViewModelStore()
        try {
            val model = startedModel(store, FixtureTransport("Linux\r\n"), incompleteProxyHost())

            model.loadLogs("ALL")

            assertFalse("logsLoading stays on after the proxy refusal", model.logsLoading)
            assertTrue(model.logsError.orEmpty(), model.logsError.orEmpty().contains("Proxy is incomplete"))
        } finally {
            teardown(store)
        }
    }

    @Test
    fun cronOnAnIncompleteProxyClearsItsLoadingFlag() {
        val store = ViewModelStore()
        try {
            val model = startedModel(store, FixtureTransport("Linux\r\n"), incompleteProxyHost())

            model.loadCron()

            assertFalse("cronLoading stays on after the proxy refusal", model.cronLoading)
            assertTrue(model.cronStatus, model.cronStatus.contains("Proxy is incomplete"))
        } finally {
            teardown(store)
        }
    }

    /**
     * A second load started while the first still runs cancels the first; the cancelled load must
     * not switch off the second one's flag when it unwinds, and the second load's own result is
     * the one shown.
     */
    @Test
    fun aSecondLoadWhileTheFirstRunsKeepsItsFlagUntilItFinishes() {
        val store = ViewModelStore()
        val transport = GatedTransport()
        try {
            val model = startedModel(store, transport, monitorHost("Linux fixture", "linux.invalid"))

            model.loadProcesses()
            idleMainUntil("the first load to reach the host") { transport.entered.get() >= 1 }
            assertTrue("the first load is running", model.processesLoading)

            model.loadProcesses()
            idleMainUntil("the second load to reach the host") { transport.entered.get() >= 2 }
            assertTrue("the second load is running", model.processesLoading)

            transport.gates[0].countDown()
            idleMainUntil("the cancelled first load's answer to return") { transport.returned.get() >= 1 }
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(50)
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue("the cancelled first load must not clear the second load's flag", model.processesLoading)

            transport.gates[1].countDown()
            idleMainUntil("the second load to finish") { !model.processesLoading }
            assertTrue(model.processesError.orEmpty(), model.processesError.orEmpty().contains("fixture down"))
        } finally {
            transport.gates.forEach { it.countDown() }
            teardown(store)
        }
    }

    /**
     * A second SFTP load replacing a running one and ending before its try (no host selected)
     * must still clear sftpLoading: the cancelled first load leaves the flag to the job that
     * replaced it, and that job never reaches its own finally.
     */
    @Test
    fun sftpLoadReplacedByOneWithNoHostClearsItsLoadingFlag() {
        val store = ViewModelStore()
        val gate = CountDownLatch(1)
        val entered = AtomicInteger(0)
        mockkConstructor(JschSftp::class)
        try {
            val model = startedModel(store, FixtureTransport("Linux\r\n"), monitorHost("Linux fixture", "linux.invalid"))
            coEvery { anyConstructed<JschSftp>().list(any()) } coAnswers {
                withContext(Dispatchers.IO) {
                    entered.incrementAndGet()
                    gate.await(15, TimeUnit.SECONDS)
                }
                emptyList<SftpFile>()
            }

            val first = model.loadSftp("/old")
            idleMainUntil("the first SFTP load to reach the host") { entered.get() >= 1 }
            assertTrue("the first load is running", model.sftpLoading)

            model.selectedServerId = 999_999
            val second = model.loadSftp("/new")
            idleMainUntil("the second load to end") { second.isCompleted }

            gate.countDown()
            idleMainUntil("the cancelled first load to finish") { first.isCompleted }
            assertFalse("sftpLoading stays on after the load that replaced it ended", model.sftpLoading)
        } finally {
            gate.countDown()
            unmockkConstructor(JschSftp::class)
            teardown(store)
        }
    }

    /**
     * Building the SFTP client for the replacement load throws (an incomplete proxy): the
     * error must reach the user as sftpError in the same words as other load errors, and
     * sftpLoading must clear.
     */
    @Test
    fun sftpLoadWhoseClientBuildThrowsReportsTheErrorAndClearsItsFlag() {
        val store = ViewModelStore()
        val gate = CountDownLatch(1)
        val entered = AtomicInteger(0)
        mockkConstructor(JschSftp::class)
        try {
            val application = ApplicationProvider.getApplicationContext<Application>()
            val repository = AppRepository(AppDatabase.getDatabase(application))
            val model = startedModel(store, FixtureTransport("Linux\r\n"), monitorHost("Linux fixture", "linux.invalid"))
            val proxyId = runBlocking { repository.insertServer(incompleteProxyHost()).toInt() }
            idleMainUntil("the proxy host to load") { model.servers.value.any { it.id == proxyId } }
            coEvery { anyConstructed<JschSftp>().list(any()) } coAnswers {
                withContext(Dispatchers.IO) {
                    entered.incrementAndGet()
                    gate.await(15, TimeUnit.SECONDS)
                }
                emptyList<SftpFile>()
            }

            val first = model.loadSftp("/old")
            idleMainUntil("the first SFTP load to reach the host") { entered.get() >= 1 }
            assertTrue("the first load is running", model.sftpLoading)

            model.selectedServerId = proxyId
            val second = model.loadSftp("/new")
            idleMainUntil("the second load to end") { second.isCompleted }

            gate.countDown()
            idleMainUntil("the cancelled first load to finish") { first.isCompleted }
            assertFalse("sftpLoading stays on after the load that replaced it ended", model.sftpLoading)
            assertTrue(model.sftpError.orEmpty(), model.sftpError.orEmpty().contains("Proxy is incomplete"))
        } finally {
            gate.countDown()
            unmockkConstructor(JschSftp::class)
            teardown(store)
        }
    }

    /**
     * A second recursive search replacing a running one and ending at the Unix-shell check
     * (a Windows host) must still clear sftpSearchRunning.
     */
    @Test
    fun sftpSearchReplacedByOneOnAWindowsHostClearsItsRunningFlag() {
        val store = ViewModelStore()
        val transport = SearchGateTransport()
        try {
            val application = ApplicationProvider.getApplicationContext<Application>()
            val repository = AppRepository(AppDatabase.getDatabase(application))
            val model = startedModel(store, transport, monitorHost("Linux fixture", "linux.invalid"))
            val windowsId = runBlocking {
                repository.insertServer(monitorHost("Windows fixture", "windows.invalid")).toInt()
            }
            idleMainUntil("the Windows host to load") { model.servers.value.any { it.id == windowsId } }
            // Prime the OS cache for the Windows host, so the second search ends at the
            // Unix-shell check without probing again.
            model.selectedServerId = windowsId
            model.loadServices()
            idleMainUntil("the priming services load to finish") { !model.servicesLoading }

            model.selectedServerId = model.servers.value.first { it.host == "linux.invalid" }.id
            model.sftpSearchQuery = "needle"
            model.runSftpSearch()
            idleMainUntil("the first search to reach the host") { transport.entered.get() >= 1 }
            assertTrue("the first search is running", model.sftpSearchRunning)

            model.selectedServerId = windowsId
            model.runSftpSearch()
            idleMainUntil("the Windows refusal to be reported") { model.sftpError.orEmpty().contains("needs a Linux") }

            transport.gate.countDown()
            idleMainUntil("the cancelled first search to return") { transport.returned.get() >= 1 }
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(50)
            shadowOf(Looper.getMainLooper()).idle()
            assertFalse("sftpSearchRunning stays on after the search that replaced it ended", model.sftpSearchRunning)
        } finally {
            transport.gate.countDown()
            teardown(store)
        }
    }

    /** Builds the model on this (main) thread, as MainActivity does, and selects [host]. */
    /**
     * Stop, tapped before the scan's own thread has started it: Dispatchers.IO is kept full here,
     * so the scan is certainly cancelled before its first step there. The flag must still clear,
     * or no later scan would start.
     */
    @Test
    fun shareScanStoppedBeforeItStartsClearsItsRunningFlag() {
        val store = ViewModelStore()
        val gate = CountDownLatch(1)
        val held = AtomicInteger(0)
        val holders = CoroutineScope(Dispatchers.IO)
        try {
            val model = startedModel(store, FixtureTransport("Linux\r\n"), monitorHost("Linux fixture", "linux.invalid"))
            val limit = maxOf(64, Runtime.getRuntime().availableProcessors())
            repeat(limit) {
                holders.launch {
                    held.incrementAndGet()
                    gate.await(30, TimeUnit.SECONDS)
                }
            }
            idleMainUntil("every IO thread to be held") { held.get() == limit }

            model.scanNetworkShares("192.0.2.1/32")
            assertTrue("the scan is running", model.networkShareScanRunning)
            model.cancelNetworkShareScan()

            gate.countDown()
            idleMainUntil("the stopped scan to clear its running flag") { !model.networkShareScanRunning }
        } finally {
            gate.countDown()
            holders.cancel()
            teardown(store)
        }
    }

    /** The scan's notification cannot be shown: that ends the scan, and must not leave it "running". */
    @Test
    fun shareScanWhoseNotificationThrowsClearsItsRunningFlag() {
        val store = ViewModelStore()
        mockkObject(LongOperationNotifications)
        try {
            val model = startedModel(store, FixtureTransport("Linux\r\n"), monitorHost("Linux fixture", "linux.invalid"))
            // A CancellationException: any other would end the test's process through CrashGuard.
            every { LongOperationNotifications.start(any(), any(), any(), any(), any()) } throws CancellationException("fixture")

            model.scanNetworkShares("192.0.2.1/32")

            idleMainUntil("the failed scan to clear its running flag") { !model.networkShareScanRunning }
        } finally {
            unmockkObject(LongOperationNotifications)
            teardown(store)
        }
    }

    private fun startedModel(store: ViewModelStore, transport: SshTransport, host: ServerEntity): AppViewModel {
        val application = ApplicationProvider.getApplicationContext<Application>()
        val repository = AppRepository(AppDatabase.getDatabase(application))
        val id = runBlocking { repository.insertServer(host).toInt() }
        val model = AppViewModel(application, transport)
        store.put("loading-flag", model)
        idleMainUntil("the inserted host to load") { model.servers.value.any { it.id == id } }
        model.selectedServerId = id
        return model
    }

    private fun teardown(store: ViewModelStore) {
        store.clear()
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun monitorHost(name: String, address: String) =
        ServerEntity(name = name, host = address, username = "fixture")

    /** A host saved before incomplete proxies were refused: the credential build names it at once. */
    private fun incompleteProxyHost() = ServerEntity(
        name = "Proxy fixture", host = "proxy.invalid", username = "fixture",
        proxyType = "ssh", proxyHost = "", proxyPort = 22,
    )

    /** Answers [osReply] to the OS probe and nothing else, always off the calling thread. */
    private class FixtureTransport(private val osReply: String) : SshTransport {
        override suspend fun exec(creds: SshCredentials, command: String, stdin: String?): String =
            withContext(Dispatchers.IO) {
                when (command) {
                    RemoteCommands.OS_PROBE -> osReply
                    RemoteCommands.SERVICES_WINDOWS ->
                        "${RemoteCommands.SERVICE_TABLE_MARKER}\r\nSpooler\tRunning\tAutomatic\tPrint Spooler\r\n"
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
        ): TerminalSession = IdleShell()
    }

    /** Holds each Processes answer at a gate the test opens, in call order. */
    private class GatedTransport : SshTransport {
        val entered = AtomicInteger(0)
        val returned = AtomicInteger(0)
        val gates = listOf(CountDownLatch(1), CountDownLatch(1))

        override suspend fun exec(creds: SshCredentials, command: String, stdin: String?): String {
            if (command == RemoteCommands.OS_PROBE) return withContext(Dispatchers.IO) { "Linux\r\n" }
            if (command != RemoteCommands.PROCESSES) return withContext(Dispatchers.IO) { "" }
            // Counted inside the block: a load cancelled before it starts there never returns.
            withContext(Dispatchers.IO) {
                gates.getOrNull(entered.getAndIncrement())?.await(15, TimeUnit.SECONDS)
                returned.incrementAndGet()
            }
            return "SSH Error: fixture down"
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
        ): TerminalSession = IdleShell()
    }

    /** Answers the OS probe per host; holds the recursive-search exec at a gate. */
    private class SearchGateTransport : SshTransport {
        val gate = CountDownLatch(1)
        val entered = AtomicInteger(0)
        val returned = AtomicInteger(0)

        override suspend fun exec(creds: SshCredentials, command: String, stdin: String?): String {
            if (command == RemoteCommands.OS_PROBE) {
                return withContext(Dispatchers.IO) { if (creds.host == "windows.invalid") "Windows\r\n" else "Linux\r\n" }
            }
            if (command.contains("find")) {
                // Counted inside the block: a search cancelled before it starts there never returns.
                withContext(Dispatchers.IO) {
                    entered.incrementAndGet()
                    gate.await(15, TimeUnit.SECONDS)
                    returned.incrementAndGet()
                }
            }
            return ""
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
        ): TerminalSession = IdleShell()
    }
}
