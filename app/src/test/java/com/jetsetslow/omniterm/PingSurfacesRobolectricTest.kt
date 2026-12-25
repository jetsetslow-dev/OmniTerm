package com.jetsetslow.omniterm

import android.app.Application
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.data.TunnelEntity
import com.jetsetslow.omniterm.data.tunnel.HostRoute
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.HostCheck
import com.jetsetslow.omniterm.ui.PingEnd
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.Executors

/**
 * The app's ping surfaces (owner, 2026-11-23, item 2): Tools' Ping tab and a host's Ping pop-up
 * each keep their own count, and neither pings a host reached only through its VPN tunnel
 * directly; on the Wi-Fi the tunnel is not needed on, the host is direct and is pinged.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@OptIn(ExperimentalCoroutinesApi::class)
class PingSurfacesRobolectricTest {
    @get:Rule val keyStore = TestAndroidKeyStore()

    private val application: Application get() = ApplicationProvider.getApplicationContext()

    @Test
    fun aTunnelHostIsNotPingedDirectlyExceptOnTheHomeWifiOrWhenAlsoSavedDirect() = withModel { repository, model, engine, main, _ ->
        val home = repository.insertTunnel(TunnelEntity(name = "home-wg", config = CONF))
        repository.saveHomeWifi("Home")
        repository.insertServer(ServerEntity(name = "nas", host = "nas.lan", port = 22, username = "admin", tunnelId = home, tunnelHost = "10.9.0.7"))
        val nas = repository.getAllServers().single()
        HostRoute.wifiName = { "Cafe" }

        withContext(main) { model.startPing("nas.lan", 3) }
        waitWhileOnMain(main, 5_000) { model.toolPing.running || model.toolPing.end == null }
        val refused = "Ping through home-wg isn't available yet. This host is reached only through that VPN tunnel here, and a ping from the phone would go to it directly."
        assertEquals(listOf(refused), model.pingLines)

        withContext(main) { model.runHostCheck(nas, HostCheck.Ping, 2) }
        waitWhileOnMain(main, 5_000) { model.hostPing.end == null }
        assertEquals("the host's own Ping refuses too", listOf(refused), model.hostCheckLines)

        withContext(main) { model.startTraceroute("nas.lan") }
        waitWhileOnMain(main, 5_000) { model.tracerouteLines.isEmpty() || model.tracerouteRunning }
        assertEquals(
            listOf("Traceroute through home-wg isn't available yet. This host is reached only through that VPN tunnel here, and a trace from the phone would go to it directly."),
            model.tracerouteLines,
        )
        assertTrue("nothing was pinged: ${engine.asked}", engine.asked.isEmpty())

        // The same machine also saved without a tunnel is one the user reaches directly: the Ping
        // tab pings the address, and nas's own Ping still refuses.
        repository.insertServer(ServerEntity(name = "nas direct", host = "nas.lan", port = 22, username = "admin"))
        withContext(main) { model.startPing("nas.lan", 3) }
        waitWhileOnMain(main, 5_000) { model.toolPing.end != PingEnd.Done }
        assertEquals(listOf("nas.lan" to 3), engine.asked.toList())
        withContext(main) { model.runHostCheck(nas, HostCheck.Ping, 2) }
        waitWhileOnMain(main, 5_000) { model.hostPing.running || model.hostPing.end == null }
        assertEquals(listOf(refused), model.hostCheckLines)

        // At home the tunnel is not needed: nas is direct, and pinged.
        HostRoute.wifiName = { "Home" }
        withContext(main) { model.runHostCheck(nas, HostCheck.Ping, 2) }
        waitWhileOnMain(main, 5_000) { model.hostPing.end != PingEnd.Done }
        assertEquals(listOf("nas.lan" to 3, "nas.lan" to 2), engine.asked.toList())
    }

    /** Each surface remembers its own last count, and a new start of the app reads it back. */
    @Test
    fun eachSurfaceRemembersItsOwnCount() = withModel { repository, model, engine, main, store ->
        repository.insertServer(ServerEntity(name = "router", host = "192.0.2.1", port = 22, username = "admin"))
        val router = repository.getAllServers().single()
        assertEquals("today's default", "4", model.toolPingCount)

        withContext(main) { model.toolPingCount = "7"; model.startPing("192.0.2.1", 7) }
        waitWhileOnMain(main, 5_000) { model.toolPing.end != PingEnd.Done }
        withContext(main) { model.hostPingCount = "2"; model.runHostCheck(router, HostCheck.Ping) }
        waitWhileOnMain(main, 5_000) { model.hostPing.end != PingEnd.Done }
        assertEquals(listOf("192.0.2.1" to 7, "192.0.2.1" to 2), engine.asked.toList())
        withTimeout(5_000) { while (repository.getSetting("ping_count_host") != "2") delay(20) }

        val again = withContext(main) { AppViewModel(application, QuietHosts()) }
        store.put("again", again)
        waitWhileOnMain(main, 5_000) { again.toolPingCount != "7" || again.hostPingCount != "2" }
        assertEquals("7", again.toolPingCount)
        assertEquals("2", again.hostPingCount)
    }

    private fun withModel(block: suspend (AppRepository, AppViewModel, FakePingEngine, CoroutineDispatcher, ViewModelStore) -> Unit) = runBlocking {
        val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        Dispatchers.setMain(main)
        val store = ViewModelStore()
        val db = AppDatabase.getDatabase(application)
        val phones = HostRoute.wifiName
        try {
            withContext(Dispatchers.IO) { db.clearAllTables() }
            val repository = AppRepository(db)
            val model = withContext(main) { AppViewModel(application, QuietHosts()) }
            store.put("ping", model)
            val engine = FakePingEngine()
            model.pingEngine = engine
            block(repository, model, engine, main, store)
        } finally {
            try {
                clearViewModelsAndAwaitTerminalJobs(store, main)
                HostRoute.wifiName = phones
                withContext(Dispatchers.IO) { db.clearAllTables() }
            } finally {
                Dispatchers.resetMain()
                main.close()
            }
        }
    }

    private companion object {
        const val CONF = "[Interface]\nPrivateKey = a-private-key-for-the-test\n"
    }
}
