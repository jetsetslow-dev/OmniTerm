package com.jetsetslow.omniterm

import android.app.Application
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.TunnelEntity
import com.jetsetslow.omniterm.data.tunnel.CurrentWifi
import com.jetsetslow.omniterm.data.tunnel.RouteChanges
import com.jetsetslow.omniterm.data.tunnel.TunnelNetworks
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.BackupSelection
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

/**
 * Backups from versions where each tunnel had its own Wi-Fi list: the names join the phone's one
 * home list, for every tunnel. A restore without tunnels leaves that list as it is. The round trip of
 * today's list is in [VpnTunnelBackupRobolectricTest] and [ShareTunnelBackupRobolectricTest].
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@OptIn(ExperimentalCoroutinesApi::class)
class HomeWifiBackupRobolectricTest {
    @get:Rule val keyStore = TestAndroidKeyStore()

    @Test
    fun anOlderBackupsListsJoinTheHomeListAndEveryTunnelsHostsMoveAtOnce() = onAPhoneWithLab { repo, lab, moves, restore ->
        // On "Office", which only the backup's Home names: from here on Lab is not needed there either.
        CurrentWifi.set(CurrentWifi.State(onWifi = true, name = "Office"))
        restore(OLD_BACKUP, BackupSelection.NONE.copy(servers = true))
        assertEquals(listOf("Phone net", "Home", "Office", "Lab net"), TunnelNetworks.names(repo.homeWifi()))
        val home = repo.getAllTunnels().single { it.name == "Home" }.id
        val moved = RouteChanges.Moved(direct = setOf(lab, home))
        withTimeoutOrNull(10_000) { while (moved !in moves) delay(20) }
        assertEquals("the hosts leave both tunnels now", listOf(moved), moves.toList())
        assertEquals("no tunnel has a list of its own", setOf(""), repo.getAllTunnels().map { it.directWifi }.toSet())
    }

    @Test
    fun aRestoreWithoutTunnelsLeavesTheHomeListAsItIs() = onAPhoneWithLab { repo, _, _, restore ->
        // Shares alone bring only the tunnels they go through: none here. Nor do the settings carry a list.
        restore(OLD_BACKUP, BackupSelection.NONE.copy(networkShares = true, settings = true))
        assertEquals(listOf("Lab"), repo.getAllTunnels().map { it.name })
        assertEquals("the settings were restored", "true", repo.getSetting("show_swap"))
        assertEquals(listOf("Phone net"), TunnelNetworks.names(repo.homeWifi()))
    }

    private fun onAPhoneWithLab(
        test: suspend (AppRepository, lab: Int, moves: List<RouteChanges.Moved>, restore: suspend (String, BackupSelection) -> Unit) -> Unit,
    ) = runBlocking {
        val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        Dispatchers.setMain(main)
        val store = ViewModelStore()
        val db = AppDatabase.getDatabase(ApplicationProvider.getApplicationContext())
        val repo = AppRepository(db)
        val moves = CopyOnWriteArrayList<RouteChanges.Moved>()
        val watching = CoroutineScope(Dispatchers.Default)
        try {
            withContext(Dispatchers.IO) { db.clearAllTables() }
            CurrentWifi.set(CurrentWifi.State())
            val lab = repo.insertTunnel(TunnelEntity(name = "Lab", config = LAB))
            repo.saveHomeWifi("Phone net")
            val model = withContext(main) { AppViewModel(ApplicationProvider.getApplicationContext<Application>()) }
            store.put("backup", model)
            watching.launch { RouteChanges.moves.collect { moves += it } }
            test(repo, lab, moves) { backup, selection ->
                val restored = CompletableDeferred<Pair<Boolean, String>>()
                withContext(main) { model.restoreEncryptedBackup(backup, "", selection) { ok, message -> restored.complete(ok to message) } }
                val (ok, message) = withTimeout(20_000) { restored.await() }
                assertTrue(message, ok)
                waitWhileOnMain(main) { model.backupRestoreRunning }
            }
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

    private companion object {
        const val LAB = "[Interface] # lab"
        const val OLD_BACKUP = """{
            "format": "omniterm-backup", "schema": 1,
            "servers": [{"id": 7, "name": "nas", "host": "nas.invalid", "port": 22, "username": "fixture-user", "tunnelId": 4}],
            "networkShares": [{"id": 2, "name": "media", "protocol": "NFS", "address": "nas.invalid", "port": 2049, "sharePath": "/srv", "tunnelId": 0}],
            "settings": {"show_swap": "true", "home_wifi_networks": "Not for this phone"},
            "vpnTunnels": [
                {"id": 4, "name": "Home", "kind": "wireguard", "config": "[Interface] # home", "directWifi": ["Home", "Office"]},
                {"id": 5, "name": "Lab", "kind": "wireguard", "config": "$LAB", "directWifi": ["Lab net", "Home"]}
            ]
        }"""
    }
}
