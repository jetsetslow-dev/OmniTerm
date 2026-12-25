package com.jetsetslow.omniterm

import android.app.Application
import android.net.Uri
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.NetworkShareEntity
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.data.TunnelEntity
import com.jetsetslow.omniterm.data.tunnel.TunnelNetworks
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.BackupSelection
import com.jetsetslow.omniterm.ui.MISSING_TUNNEL_ID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executors

/**
 * Network shares keep their VPN tunnel across a backup, as hosts do: a backup of the shares alone
 * brings the tunnels they go through (and no other), restored on another phone each share points
 * at its tunnel there with its address through it, a share whose tunnel is missing never turns
 * into a direct one, and a share saved there directly is not taken for the backup's copy.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@OptIn(ExperimentalCoroutinesApi::class)
class ShareTunnelBackupRobolectricTest {
    @get:Rule val keyStore = TestAndroidKeyStore()

    @Test
    fun sharesKeepTheirTunnelsAcrossABackupOfTheSharesAlone() = runBlocking {
        val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        Dispatchers.setMain(main)
        val store = ViewModelStore()
        val application = ApplicationProvider.getApplicationContext<Application>()
        val db = AppDatabase.getDatabase(application)
        val repo = AppRepository(db)
        try {
            withContext(Dispatchers.IO) { db.clearAllTables() }
            val model = withContext(main) { AppViewModel(application) }
            store.put("backup", model)
            val home = repo.insertTunnel(TunnelEntity(name = "Home", config = HOME))
            repo.saveHomeWifi("Home WiFi")
            // Only a host goes through Lab, and hosts are not in this backup: Lab stays behind.
            val lab = repo.insertTunnel(TunnelEntity(name = "Lab", config = LAB))
            repo.insertServer(
                ServerEntity(name = "pi", host = "pi.lan", port = 22, username = "admin", authType = "password", authPassword = "pw-pi", tunnelId = lab),
            )
            repo.insertNetworkShare(share("media", tunnelId = home, tunnelHost = "10.77.0.9"))
            repo.insertNetworkShare(share("music", tunnelId = null, path = "music"))
            // Already pointing at a tunnel that is gone (one restored without its tunnel, say).
            repo.insertNetworkShare(share("stranded", tunnelId = 999))

            val uri = Uri.parse("content://backup-fixture/share-tunnels.json")
            val bytes = ByteArrayOutputStream()
            shadowOf(application.contentResolver).registerOutputStream(uri, bytes)
            val exported = CompletableDeferred<Pair<Boolean, String>>()
            withContext(main) { model.exportBackup(uri, PASSPHRASE, application, SHARES_ONLY) { ok, message -> exported.complete(ok to message) } }
            val (exportOk, exportMessage) = withTimeout(10_000) { exported.await() }
            assertTrue(exportMessage, exportOk)
            waitWhileOnMain(main) { model.backupExportRunning }
            val backup = bytes.toString(Charsets.UTF_8)
            assertTrue("shares and their tunnels' keys are encrypted", JSONObject(backup).has("data"))
            assertTrue("no configuration in the clear", HOME !in backup && LAB !in backup)

            // Another phone. It has the same "media" share saved directly: not the backup's copy through Home.
            withContext(Dispatchers.IO) { db.clearAllTables() }
            repo.insertNetworkShare(share("media here", tunnelId = null))
            val restored = CompletableDeferred<Pair<Boolean, String>>()
            withContext(main) { model.restoreEncryptedBackup(backup, PASSPHRASE, SHARES_ONLY) { ok, message -> restored.complete(ok to message) } }
            val (restoreOk, restoreMessage) = withTimeout(10_000) { restored.await() }
            assertTrue(restoreMessage, restoreOk)
            waitWhileOnMain(main) { model.backupRestoreRunning }

            val tunnels = repo.getAllTunnels()
            assertEquals("only the tunnel a share goes through comes with the shares", listOf("Home"), tunnels.map { it.name })
            val restoredHome = tunnels.single()
            assertEquals(HOME, restoredHome.config)
            assertEquals("the home Wi-Fi list comes with the tunnel", listOf("Home WiFi"), TunnelNetworks.names(repo.homeWifi()))
            val shares = repo.getAllNetworkShares().associateBy { it.name }
            assertEquals(setOf("media", "media here", "music", "stranded"), shares.keys)
            assertEquals(restoredHome.id, shares.getValue("media").tunnelId)
            assertEquals("10.77.0.9", shares.getValue("media").tunnelHost)
            assertNull("the direct copy stays as it was", shares.getValue("media here").tunnelId)
            assertNull("a direct share stays direct", shares.getValue("music").tunnelId)
            assertEquals("", shares.getValue("music").tunnelHost)
            assertEquals("a missing tunnel stays missing, never direct", MISSING_TUNNEL_ID, shares.getValue("stranded").tunnelId)

            // A tunnel a share goes through cannot be deleted.
            assertEquals(listOf("media"), repo.deleteTunnel(restoredHome.id).map { it.name })
            assertTrue(repo.getTunnel(restoredHome.id) != null)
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

    /** On one NAS: the same share is the same protocol, address, port, path and route. */
    private fun share(name: String, tunnelId: Int?, tunnelHost: String = "", path: String = "media") = NetworkShareEntity(
        name = name, protocol = "SMB", address = "nas.lan", port = 445, sharePath = path,
        tunnelId = tunnelId, tunnelHost = tunnelHost,
    )

    private companion object {
        const val PASSPHRASE = "share-tunnel-passphrase"
        const val HOME = "[Interface]\nPrivateKey = home-private-key-for-the-test\n"
        const val LAB = "[Interface]\nPrivateKey = lab-private-key-for-the-test\n"
        val SHARES_ONLY = BackupSelection.NONE.copy(networkShares = true)
    }
}
