package com.jetsetslow.omniterm

import android.app.Application
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.data.TunnelEntity
import com.jetsetslow.omniterm.data.ssh.SshCredentials
import com.jetsetslow.omniterm.data.ssh.SshTransport
import com.jetsetslow.omniterm.data.ssh.TerminalSession
import com.jetsetslow.omniterm.data.tunnel.CurrentWifi
import com.jetsetslow.omniterm.data.tunnel.RouteChanges
import com.jetsetslow.omniterm.ui.AppViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

/**
 * When a host's route changes (the phone joins or leaves a home Wi-Fi, or
 * the home Wi-Fi list is changed), the host is checked again over its new route. It used to keep
 * what its old route said, such as "Offline (tunnel down)", until its next scheduled check (Unit
 * C1's device check). Each change is also announced on [RouteChanges.moves] for whatever else
 * follows a host's route.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@OptIn(ExperimentalCoroutinesApi::class)
class RouteChangeRecheckRobolectricTest {
    @get:Rule val keyStore = TestAndroidKeyStore()

    private val application: Application get() = ApplicationProvider.getApplicationContext()

    @Test
    fun aHostWhoseRouteChangesIsCheckedAgainOverItsNewRoute() = runBlocking {
        val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        Dispatchers.setMain(main)
        val store = ViewModelStore()
        val db = AppDatabase.getDatabase(application)
        val repository = AppRepository(db)
        val transport = RecordingTransport()
        val moves = CopyOnWriteArrayList<RouteChanges.Moved>()
        val watching = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            withContext(Dispatchers.IO) { db.clearAllTables() }
            CurrentWifi.set(CurrentWifi.State(onWifi = true, name = "Cafe"))
            val home = repository.insertTunnel(TunnelEntity(name = "Home", config = CONF))
            repository.saveHomeWifi("Home")
            // The list is every tunnel's: Lab's hosts move with Home's.
            val lab = repository.insertTunnel(TunnelEntity(name = "Lab", config = CONF))
            val nas = repository.insertServer(host("nas", home)).toInt()
            // No scheduled check during the test (the first runs as the app starts): only a re-check checks it again.
            repository.insertSetting("telemetry_interval", "300")
            val model = withContext(main) { AppViewModel(application, transport) }
            store.put("route", model)
            waitFor(main, "the host list") { model.servers.value.any { it.id == nas } }
            watching.launch { RouteChanges.moves.collect { moves += it } }
            assertTrue("the check as the app starts, through the tunnel", waitUntil(20_000) { transport.calls.any { it.tunnelId == home } })
            delay(500)
            // Its last check went through the tunnel, which was down.
            withContext(main) { model.tunnelDownReasons[nas] = "Tunnel \"Home\" could not start: no handshake." }
            transport.calls.clear()

            // Home: the tunnel is not needed there, so the host is checked again, directly, at once.
            CurrentWifi.set(CurrentWifi.State(onWifi = true, name = "Home"))
            assertTrue("checked again directly: ${transport.calls}", waitUntil(RECHECK_MS) { transport.calls.any { it.host == "nas.invalid" && it.tunnelId == null } })
            assertTrue("no longer shown as down because of its tunnel", waitUntil(RECHECK_MS) { withContext(main) { nas !in model.tunnelDownReasons } })
            assertTrue("announced: $moves", waitUntil { moves.contains(RouteChanges.Moved(direct = setOf(home, lab))) })

            // Still on Home, the list no longer names it: back behind the tunnel, and checked through it.
            transport.calls.clear()
            moves.clear()
            var saved: String? = "pending"
            withContext(main) { model.setHomeWifi("Home", listed = false) { saved = it } }
            assertTrue(waitUntil { saved != "pending" })
            assertEquals(null, saved)
            assertTrue("checked again through its tunnel: ${transport.calls}", waitUntil(RECHECK_MS) { transport.calls.any { it.tunnelId == home } })
            assertTrue("announced: $moves", waitUntil { moves.contains(RouteChanges.Moved(tunnelled = setOf(home, lab))) })

            // From one network the tunnel is needed on to another: nothing moves, nothing is checked.
            transport.calls.clear()
            moves.clear()
            CurrentWifi.set(CurrentWifi.State(onWifi = false))
            delay(1_500)
            assertFalse("not checked: ${transport.calls}", transport.calls.any { it.host == "nas.invalid" })
            assertTrue(moves.toString(), moves.isEmpty())
        } finally {
            try {
                watching.cancel()
                clearViewModelsAndAwaitTerminalJobs(store, main)
                CurrentWifi.set(CurrentWifi.State())
                withContext(Dispatchers.IO) { db.clearAllTables() }
            } finally {
                Dispatchers.resetMain()
                main.close()
            }
        }
    }

    /** Fails every command, and records the route each one was asked to take. */
    private class RecordingTransport : SshTransport {
        val calls = CopyOnWriteArrayList<SshCredentials>()

        override fun forgetCredentials(creds: SshCredentials) = Unit

        override suspend fun exec(creds: SshCredentials, command: String, stdin: String?): String {
            calls += creds
            return "SSH Error: Connection refused"
        }

        override suspend fun execStream(creds: SshCredentials, command: String, stdin: String?, onChunk: suspend (String) -> Unit): String =
            exec(creds, command, stdin)

        override suspend fun testConnection(creds: SshCredentials): String? = "Connection refused"

        override suspend fun openShell(creds: SshCredentials, cols: Int, rows: Int, onPhaseChange: ((String) -> Unit)?): TerminalSession =
            error("no terminal is opened here")
    }

    private suspend fun waitUntil(timeoutMs: Long = 10_000, check: suspend () -> Boolean): Boolean =
        withTimeoutOrNull(timeoutMs) {
            while (!check()) delay(25)
            true
        } ?: false

    private suspend fun waitFor(main: kotlinx.coroutines.CoroutineDispatcher, what: String, check: () -> Boolean) {
        assertTrue(what, waitUntil { withContext(main) { check() } })
    }

    private fun host(name: String, tunnelId: Int) = ServerEntity(
        name = name, host = "$name.invalid", port = 22, username = "admin", authType = "password",
        authPassword = "pw-$name", tunnelId = tunnelId, tunnelHost = "10.9.0.7",
    )

    private companion object {
        /** Well inside the 300 s schedule, and the 15 s default. */
        const val RECHECK_MS = 6_000L
        const val CONF = "[Interface]\nPrivateKey = a-private-key-for-the-test\n"
    }
}
