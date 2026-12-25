package com.jetsetslow.omniterm

import android.app.Application
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.EndpointChecks
import com.jetsetslow.omniterm.data.HostChecks
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.data.TunnelEntity
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.FleetTargetMode
import com.jetsetslow.omniterm.ui.FleetTargets
import com.jetsetslow.omniterm.ui.MonitorTab
import com.jetsetslow.omniterm.ui.Screen
import com.jetsetslow.omniterm.ui.TerminalSessionManager
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExecutorCoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.Executors

/**
 * A host whose auto refresh is off is left alone: polling, a pull to refresh, its alert checks and
 * its dropped terminals do not reach it, so a host known to be off shows no errors. What the user
 * asks for still does: refreshing that host, connecting, Reconnect, and picking it by name in Fleet.
 * Each test has a host with auto refresh on beside it, which is reached, so "not reached" is not
 * just nothing working.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@OptIn(ExperimentalCoroutinesApi::class)
class AutoRefreshRobolectricTest {
    @get:Rule val keyStore = TestAndroidKeyStore()

    @Test
    fun aHostWithAutoRefreshOffIsNotCheckedByItselfButIsWhenTheUserAsks() {
        val loopback = InetAddress.getByName("127.0.0.1")
        // The checked host answers on its port; nothing listens on the paused one's, or on the
        // port the TCP rule checks, so a check of either fails and would open an incident.
        val listener = ServerSocket(0, 50, loopback)
        val acceptor = Thread { while (!listener.isClosed) runCatching { listener.accept().close() } }.apply { isDaemon = true; start() }
        val closedPort = ServerSocket(0, 1, loopback).use { it.localPort }
        val pausedPort = ServerSocket(0, 1, loopback).use { it.localPort }
        try {
            withModel(RecordingShellTransport { _, _ -> "SSH Error: connection refused" }) { model, main, repo, transport ->
                val live = repo.insertServer(ServerEntity(name = "live", host = "127.0.0.1", port = listener.localPort, username = "fixture", groupName = "lab")).toInt()
                val paused = repo.insertServer(
                    ServerEntity(name = "paused", host = "127.0.0.1", port = pausedPort, username = "fixture", groupName = "lab", autoRefresh = false),
                ).toInt()
                fun reached(port: Int) = transport.contacted.count { it.port == port }
                waitWhileOnMain(main, 10_000) { model.servers.value.size < 2 }
                withContext(main) {
                    model.addAlertRule(0, EndpointChecks.TCP_PORT, "/", 1000f, "CRITICAL", "0m", target = closedPort.toString())
                    model.addAlertRule(0, HostChecks.HOST_OFFLINE, "/", 0f, "CRITICAL", "0m")
                }
                withTimeout(10_000) { while (repo.getAllRules().size < 2) delay(20) }
                val rules = repo.getAllRules().associate { it.metricName to it.id }

                // The checked host is checked, and its failing port opens its incident.
                withTimeout(20_000) {
                    while (repo.getActiveAlerts().none { it.serverId == live && it.metricName == EndpointChecks.TCP_PORT }) delay(100)
                }
                waitWhileOnMain(main, 15_000) { !model.endpointCheckResults.containsKey(rules.getValue(EndpointChecks.TCP_PORT) to paused) }
                val endpoint = withContext(main) { model.endpointCheckResults.getValue(rules.getValue(EndpointChecks.TCP_PORT) to paused) }
                assertEquals("its port rule says it was skipped", "skipped: auto refresh off", endpoint.summary)
                assertNull("and has no reading to judge", endpoint.value)
                // The Host offline result is written by a separate check loop from the endpoint
                // results above, so it lands later under load (main's CodeQL run on 08626ad read
                // it still absent). Wait for it on main instead of assuming they arrive together.
                waitWhileOnMain(main, 15_000) { !model.hostCheckResults.containsKey(rules.getValue(HostChecks.HOST_OFFLINE) to paused) }
                val offlineCheck = withContext(main) { model.hostCheckResults.getValue(rules.getValue(HostChecks.HOST_OFFLINE) to paused) }
                assertEquals("its Host offline rule too", "skipped: auto refresh off", offlineCheck.summary)

                // A pull to refresh checks the others again, and leaves it as it was.
                val before = reached(listener.localPort)
                withContext(main) { model.refreshAllServers() }
                withTimeout(20_000) { while (reached(listener.localPort) == before) delay(50) }
                waitWhileOnMain(main, 40_000) { model.isRefreshing }
                assertEquals("the paused host was never reached", 0, reached(pausedPort))
                assertEquals("nor shown as being checked", "offline", repo.getServerById(paused)?.status)
                assertFalse("nor found offline", withContext(main) { model.probedServerIds.containsKey(paused) })
                assertTrue("and has no incident", repo.getActiveAlerts().none { it.serverId == paused })

                // Fleet: All online and a group leave it out; picked by name, it runs.
                withContext(main) {
                    val hosts = repo.getAllServers().map { it.copy(status = "online") }
                    assertEquals(listOf("live"), model.allOnlineHosts(hosts).map { it.name })
                    assertEquals(listOf("live"), model.fleetRunHosts(FleetTargets(FleetTargetMode.Groups, groups = setOf("lab")), hosts).map { it.name })
                    val byName = FleetTargets(FleetTargetMode.Servers, serverIds = setOf(paused))
                    assertEquals("even while it shows offline", listOf("paused"), model.fleetRunHosts(byName, repo.getAllServers()).map { it.name })
                }

                // Refreshing it reaches it, and what that finds raises no alert.
                withContext(main) { model.refreshServer(paused) }
                withTimeout(20_000) { while (reached(pausedPort) == 0) delay(50) }
                waitWhileOnMain(main, 20_000) { !model.probedServerIds.containsKey(paused) }
                assertEquals("offline", repo.getServerById(paused)?.status)
                delay(2_000)
                assertTrue("no incident from a check the user asked for", repo.getActiveAlerts().none { it.serverId == paused })
            }
        } finally {
            listener.close()
            acceptor.join(1_000)
        }
    }

    @Test
    fun aDroppedTerminalWaitsForReconnectAfterAShutdownFromHereButNotAfterAReboot() {
        val powerCommands = Channel<String>(Channel.UNLIMITED)
        withModel(
            // The host goes down before it answers, as after a real poweroff.
            RecordingShellTransport { _, command ->
                if ("poweroff" in command || "reboot" in command) {
                    powerCommands.trySend(command)
                    "SSH Error: connection lost before the command finished"
                } else {
                    ""
                }
            },
        ) { model, main, repo, transport ->
            val id = repo.insertServer(ServerEntity(name = "nas", host = "nas.invalid", username = "fixture")).toInt()
            waitWhileOnMain(main, 10_000) { model.servers.value.none { it.id == id } }
            val row = repo.getServerById(id)!!
            withContext(main) {
                model.selectedServerId = id
                model.connectTerminal()
            }
            val (_, first) = withTimeout(10_000) { transport.shells.receive() }
            withTimeout(10_000) { first.reading.await() }
            val session = withContext(main) { model.activeSessions.single { it.serverId == id } }

            suspend fun confirmAndDrop(shell: RecordedShell, word: String, power: () -> Unit) {
                withContext(main) { power() }
                waitWhileOnMain(main, 10_000) { model.pendingSudoAction == null }
                withContext(main) { model.confirmPendingSudoAction() }
                // The command itself first: until it is sent, the panel shows the action before this one.
                withTimeout(10_000) { while (word !in powerCommands.receive()) Unit }
                waitWhileOnMain(main, 10_000) { model.actionStreamRunning || model.actionStreamOutput.isBlank() }
                shell.drop()
            }

            confirmAndDrop(first, "reboot") { model.rebootSelectedServer(row) }
            val (_, second) = withTimeout(15_000) { transport.shells.receive() }
            withTimeout(10_000) { second.reading.await() }

            confirmAndDrop(second, "poweroff") { model.shutDownSelectedServer(row) }
            assertNull("no new connection by itself", withTimeoutOrNull(4_000) { transport.shells.receive() })
            assertEquals(
                "Connection lost: this host was shut down from OmniTerm. Tap Reconnect once it is back on.",
                withContext(main) { session.disconnectError },
            )
        }
    }

    @Test
    fun aDroppedTerminalOnAHostWithAutoRefreshOffWaitsForReconnect() = withModel(RecordingShellTransport()) { model, main, repo, transport ->
        val tunnel = repo.insertTunnel(TunnelEntity(name = "Home", config = "[Interface]\n"))
        val id = repo.insertServer(ServerEntity(name = "nas", host = "nas.invalid", username = "fixture", autoRefresh = false)).toInt()
        waitWhileOnMain(main, 10_000) { model.servers.value.none { it.id == id } }

        // Connecting by hand works.
        withContext(main) {
            model.selectedServerId = id
            model.connectTerminal()
        }
        val (_, first) = withTimeout(10_000) { transport.shells.receive() }
        withTimeout(10_000) { first.reading.await() }
        val session = withContext(main) { model.activeSessions.single { it.serverId == id } }

        // The connection drops: no reconnect by itself.
        first.drop()
        assertNull("no new connection by itself", withTimeoutOrNull(4_000) { transport.shells.receive() })
        assertEquals(
            "Connection lost. Auto refresh is off for this host, so it does not reconnect by itself: tap Reconnect.",
            withContext(main) { session.disconnectError },
        )

        // Reconnect does.
        withContext(main) { model.retrySession(session.id) }
        val (_, second) = withTimeout(15_000) { transport.shells.receive() }
        withTimeout(10_000) { second.reading.await() }

        // Moved to a tunnel, its terminal leaves the old route and waits for the user as well.
        val row = repo.getServerById(id)!!
        val saved = CompletableDeferred<String?>()
        withContext(main) { model.updateServer(row.copy(tunnelId = tunnel, tunnelHost = "10.9.0.7")) { saved.complete(it) } }
        assertNull(withTimeout(10_000) { saved.await() })
        withTimeout(10_000) { while (!second.closed.value) delay(20) }
        assertNull("no new connection through the tunnel by itself", withTimeoutOrNull(4_000) { transport.shells.receive() })
    }


    @Test
    fun pullRefreshSpinnerFollowsLoaderInsteadOfFixedLag() {
        withModel(RecordingShellTransport { _, _ -> "" }) { model, main, repo, _ ->
            repo.insertServer(ServerEntity(name = "live", host = "127.0.0.1", port = 22, username = "fixture", groupName = "lab"))
            waitWhileOnMain(main, 10_000) { model.servers.value.isEmpty() }
            waitWhileOnMain(main, 10_000) { model.selectedServer == null }
            withContext(main) {
                model.navigateTo(Screen.Monitor)
                model.activeMonitorTab = MonitorTab.Processes.ordinal
            }
            val startedAt = System.nanoTime()
            withContext(main) { model.refreshCurrentScreen() }
            waitWhileOnMain(main, 10_000) { model.isRefreshing }
            val elapsedMs = (System.nanoTime() - startedAt) / 1_000_000
            assertTrue(
                "spinner should follow the finished load, not the old fixed 1200ms lag (took ${elapsedMs}ms)",
                elapsedMs < 1000,
            )
            assertFalse(model.processesLoading)
        }
    }

    private fun withModel(
        transport: RecordingShellTransport,
        block: suspend (AppViewModel, ExecutorCoroutineDispatcher, AppRepository, RecordingShellTransport) -> Unit,
    ) = runBlocking<Unit> {
        // Real time: AppViewModel deliberately does database work on Dispatchers.IO.
        val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        Dispatchers.setMain(main)
        val store = ViewModelStore()
        val application = ApplicationProvider.getApplicationContext<Application>()
        val db = AppDatabase.getDatabase(application)
        try {
            TerminalSessionManager.clearAll()
            withContext(Dispatchers.IO) { db.clearAllTables() }
            val repo = AppRepository(db)
            val model = withContext(main) { AppViewModel(application, transport) }
            store.put("test", model)
            block(model, main, repo, transport)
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
