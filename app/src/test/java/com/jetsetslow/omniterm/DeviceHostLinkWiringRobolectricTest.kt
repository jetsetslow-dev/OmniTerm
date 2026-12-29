package com.jetsetslow.omniterm

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.ProxmoxServerEntity
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.data.SnmpDeviceEntity
import com.jetsetslow.omniterm.data.SnmpDevices
import com.jetsetslow.omniterm.data.TunnelEntity
import com.jetsetslow.omniterm.data.TunnelKinds
import com.jetsetslow.omniterm.text.ResourceTexts
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.ConfirmController
import com.jetsetslow.omniterm.ui.hostDeleteMessage
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * SNMP devices and Proxmox servers that use a saved host: saved without an address, reached where the
 * host is now and never where it cannot be, kept with that address when the host goes, and re-pointed
 * at the restored host by a backup.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DeviceHostLinkWiringRobolectricTest {
    @get:Rule val keyStore = TestAndroidKeyStore()

    private val application: Application get() = ApplicationProvider.getApplicationContext()

    @Test
    fun savingALinkedEntryKeepsNoAddressAndReadsFollowTheHost() = withAppModel { model, main, repo ->
        val host = repo.insertServer(lab()).toInt()
        assertNull(save(model, main, device(host)))
        assertNull(save(model, main, server(host)))
        val db = AppDatabase.getDatabase(application)
        val (rawDevice, rawServer) = withContext(Dispatchers.IO) { db.snmpDeviceDao().getAllSnmpDevices().single() to db.proxmoxServerDao().getAll().single() }
        assertEquals(listOf(host, "", null), listOf(rawDevice.hostId, rawDevice.host, rawDevice.tunnelId))
        assertEquals(listOf(host, "", null, ""), listOf(rawServer.hostId, rawServer.host, rawServer.tunnelId, rawServer.tunnelHost))

        edit(model, main, repo.getServerById(host)!!.copy(host = "moved.invalid"))
        val (movedDevice, movedServer) = entries(repo)
        assertEquals(listOf("moved.invalid", 1161, "fixture-community"), listOf(movedDevice.host, movedDevice.port, movedDevice.community))
        assertEquals("the trusted certificate stays", listOf("moved.invalid", 8443, "fixture-token", FINGERPRINT),
            listOf(movedServer.host, movedServer.port, movedServer.tokenSecret, movedServer.fingerprint))
        assertEquals("the lists follow too", listOf("moved.invalid", "moved.invalid"), listOf(repo.snmpDevicesFlow.first().single().host, repo.proxmoxServersFlow.first().single().host))
    }

    @Test
    fun aLinkedDeviceIsPolledWhereItsHostIsNow() = withAppModel { model, main, repo ->
        val host = repo.insertServer(lab().copy(host = "192.0.2.1")).toInt()
        DatagramSocket(0, InetAddress.getByName("127.0.0.1")).use { listener ->
            listener.soTimeout = 8_000
            val seen = device(host).copy(host = "192.0.2.1", port = listener.localPort)
            edit(model, main, repo.getServerById(host)!!.copy(host = "127.0.0.1"))
            model.snmpOutcome(seen)
            assertTrue("polled at the new address", runCatching { listener.receive(DatagramPacket(ByteArray(2048), 2048)) }.isSuccess)
        }
    }

    @Test
    fun aHostBehindAJumpHostIsRefusedAndNothingGoesDirect() = withAppModel { model, main, repo ->
        val jump = repo.insertServer(ServerEntity(name = "bastion", host = "bastion.invalid", username = "admin")).toInt()
        val host = repo.insertServer(lab().copy(host = "127.0.0.1", proxyType = "ssh", proxyHost = "bastion.invalid", jumpHostId = jump)).toInt()
        for (said in listOf(save(model, main, device(host)), save(model, main, server(host)))) assertTrue("$said", "lab" in said.orEmpty())
        assertTrue(repo.getAllSnmpDevices().isEmpty() && repo.getAllProxmoxServers().isEmpty())

        // Linked while the host was direct, which it no longer is.
        ServerSocket(0, 5, InetAddress.getByName("127.0.0.1")).use { direct ->
            val accepted = AtomicInteger()
            thread(isDaemon = true) { while (!direct.isClosed) runCatching { direct.accept().close(); accepted.incrementAndGet() } }
            val linked = server(host).copy(host = "127.0.0.1", port = direct.localPort)
            val error = runCatching { model.proxmoxApi(linked).overview() }.exceptionOrNull()
            assertTrue("$error", "lab" in error?.message.orEmpty())
            val outcome = model.snmpOutcome(device(host).copy(host = "127.0.0.1"))
            assertTrue("$outcome", "lab" in (outcome as SnmpDevices.Outcome.Failed).reason)
            assertEquals("nothing went direct", 0, accepted.get())
        }
    }

    @Test
    fun aHostOnCloudflareAccessIsRefusedForProxmox() = withAppModel { model, main, repo ->
        val access = repo.insertTunnel(TunnelEntity(name = "edge", kind = TunnelKinds.CLOUDFLARE_ACCESS, config = "fixture"))
        val host = repo.insertServer(lab().copy(tunnelId = access)).toInt()
        waitWhileOnMain(main) { model.tunnels.value.isEmpty() }
        val said = save(model, main, server(host))
        assertTrue("$said", "edge" in said.orEmpty())
        assertTrue(repo.getAllProxmoxServers().isEmpty())
        val error = runCatching { model.proxmoxApi(server(host).copy(host = "lab.invalid", tunnelId = access)) }.exceptionOrNull()
        assertTrue("$error", "edge" in error?.message.orEmpty())
    }

    @Test
    fun aServerWhoseHostMovedSinceItWasShownIsNotActedOnAndItsNewCertificateIsNotTrusted() = withAppModel { model, main, repo ->
        val host = repo.insertServer(lab()).toInt()
        assertNull(save(model, main, server(host)))
        val seen = repo.getAllProxmoxServers().single()
        edit(model, main, repo.getServerById(host)!!.copy(host = "moved.invalid"))
        val error = runCatching { model.proxmoxApi(seen) }.exceptionOrNull()
        assertTrue("$error", error != null)

        withContext(main) { model.trustProxmoxCertificate(seen, OTHER_FINGERPRINT) }
        waitWhileOnMain(main, 30_000) { model.proxmoxViews[seen.id]?.let { it.loading } ?: true }
        assertEquals(FINGERPRINT, repo.getAllProxmoxServers().single().fingerprint)

        val now = repo.getAllProxmoxServers().single()
        withContext(main) { model.trustProxmoxCertificate(now, OTHER_FINGERPRINT) }
        withTimeout(10_000) { while (repo.getAllProxmoxServers().single().fingerprint != OTHER_FINGERPRINT) delay(20) }
    }

    @Test
    fun deletingTheHostNamesTheEntriesAndLeavesThemItsLastAddressAndTunnel() = withAppModel { model, main, repo ->
        val tunnel = repo.insertTunnel(TunnelEntity(name = "home", config = "fixture"))
        val host = repo.insertServer(lab().copy(tunnelId = tunnel, tunnelHost = "100.64.0.9")).toInt()
        repo.insertSnmpDevice(device(host))
        repo.insertProxmoxServer(server(host))
        val confirm = ConfirmController().apply { texts = ResourceTexts(application.resources) }
        val message = hostDeleteMessage(confirm, "Lead.", model.hostDeletionCounts(setOf(host)))
        assertTrue(message, "switch" in message && "pve" in message)

        withContext(main) { model.deleteServer(repo.getServerById(host)!!) }
        withTimeout(10_000) { while (repo.getServerById(host) != null) delay(20) }
        val (device, server) = entries(repo)
        assertEquals(listOf(null, "lab.invalid", tunnel, "fixture-community"), listOf(device.hostId, device.host, device.tunnelId, device.community))
        assertEquals(listOf(null, "lab.invalid", tunnel, "100.64.0.9", "fixture-token", FINGERPRINT),
            listOf(server.hostId, server.host, server.tunnelId, server.tunnelHost, server.tokenSecret, server.fingerprint))
    }

    @Test
    fun aRestoreRepointsTheEntriesAtTheRestoredHost() = withAppModel { model, main, repo ->
        repo.insertServer(lab().copy(id = 90))
        repo.insertSnmpDevice(device(90))
        repo.insertProxmoxServer(server(90))
        val backup = exportBackup(model, main)
        withContext(Dispatchers.IO) { AppDatabase.getDatabase(application).clearAllTables() }
        // The host is already here under another id, and another host has the backup's id.
        val here = repo.insertServer(lab().copy(id = 7)).toInt()
        repo.insertServer(lab().copy(id = 90, name = "unrelated", host = "unrelated.invalid"))
        // Twice: the same entries, not a second pair.
        repeat(2) {
            restoreBackup(model, main, backup)
            val (device, server) = entries(repo)
            assertEquals(listOf(here, "lab.invalid", here, "lab.invalid"), listOf(device.hostId, device.host, server.hostId, server.host))
        }
    }

    @Test
    fun aRestoreWithoutTheHostKeepsTheAddressAndSaysSo() = withAppModel { model, main, repo ->
        repo.insertServer(lab().copy(id = 77, name = "unrelated", host = "unrelated.invalid"))
        val snmp = JSONObject().put("id", 4).put("name", "switch").put("host", "lab.invalid").put("port", 1161).put("version", 2).put("community", "fixture-community").put("hostId", 77)
        val proxmox = JSONObject().put("id", 5).put("name", "pve").put("host", "lab.invalid").put("port", 8443).put("tokenId", TOKEN_ID).put("tokenSecret", "fixture-token").put("hostId", 77)
        val said = restoreBackup(
            model, main,
            JSONObject().put("format", "omniterm-backup").put("schema", 1).put("snmpDevices", JSONArray().put(snmp)).put("proxmoxServers", JSONArray().put(proxmox)).toString(),
        )
        assertTrue(said, "switch" in said && "pve" in said)
        val (device, server) = entries(repo)
        assertEquals("the backup's id is not this phone's", listOf(null, "lab.invalid", null, "lab.invalid"), listOf(device.hostId, device.host, server.hostId, server.host))
    }

    private fun lab() = ServerEntity(name = "lab", host = "lab.invalid", port = 2222, username = "admin", authPassword = "fixture-host-secret")

    private fun device(host: Int) = SnmpDeviceEntity(name = "switch", host = "old.invalid", port = 1161, community = "fixture-community", hostId = host)

    private fun server(host: Int) = ProxmoxServerEntity(
        name = "pve", host = "old.invalid", port = 8443, tokenId = TOKEN_ID, tokenSecret = "fixture-token", fingerprint = FINGERPRINT, hostId = host,
    )

    private suspend fun entries(repo: AppRepository) = repo.getAllSnmpDevices().single() to repo.getAllProxmoxServers().single()

    private suspend fun edit(model: AppViewModel, main: CoroutineDispatcher, host: ServerEntity) {
        val edited = CompletableDeferred<String?>()
        withContext(main) { model.updateServer(host) { edited.complete(it) } }
        assertNull(withTimeout(10_000) { edited.await() })
    }

    /** What the app says of saving [entry]; null once it is saved. */
    private suspend fun save(model: AppViewModel, main: CoroutineDispatcher, entry: Any): String? {
        val result = CompletableDeferred<String?>()
        withContext(main) {
            if (entry is SnmpDeviceEntity) model.saveSnmpDevice(entry) { result.complete(it) }
            else model.saveProxmoxServer(entry as ProxmoxServerEntity) { result.complete(it.exceptionOrNull()?.let { e -> e.message ?: "$e" }) }
        }
        return withTimeout(10_000) { result.await() }
    }

    private companion object {
        const val TOKEN_ID = "monitor@pve!phone"
        val FINGERPRINT = List(32) { "AA" }.joinToString(":")
        val OTHER_FINGERPRINT = List(32) { "BB" }.joinToString(":")
    }
}
