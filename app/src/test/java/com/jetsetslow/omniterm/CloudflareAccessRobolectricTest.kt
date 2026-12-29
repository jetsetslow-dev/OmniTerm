package com.jetsetslow.omniterm

import android.app.Application
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.HostCredentials
import com.jetsetslow.omniterm.data.NetworkShareEntity
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.data.TunnelEntity
import com.jetsetslow.omniterm.data.TunnelKinds
import com.jetsetslow.omniterm.data.build
import com.jetsetslow.omniterm.data.tunnel.CloudflareAccessSettings
import com.jetsetslow.omniterm.data.tunnel.TunnelEngine
import com.jetsetslow.omniterm.data.tunnel.TunnelManager
import com.jetsetslow.omniterm.data.tunnel.TunnelNode
import com.jetsetslow.omniterm.data.tunnel.RunningTunnel
import com.jetsetslow.omniterm.ui.AppViewModel
import java.util.concurrent.Executors
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class CloudflareAccessRobolectricTest {
    @get:Rule val keys = TestAndroidKeyStore()

    @Test fun jsonKeepsBothTokenFieldsAndNormalizesTheHostnames() {
        val settings = CloudflareAccessSettings(listOf(" SSH.Example.com ", "", "nas.example.com", "ssh.example.com"), "fixture-id", "fixture-secret")
        val saved = CloudflareAccessSettings.parse(settings.toConfig())!!
        assertEquals(settings.copy(hostnames = listOf("ssh.example.com", "nas.example.com")), saved)
        assertNull(CloudflareAccessSettings.parse("invalid"))
        assertNull(CloudflareAccessSettings.parse("{}"))
        assertFalse("no token in a log or crash report", "fixture-secret" in "$saved" || "fixture-id" in "$saved")
        val stored = TunnelEntity(id = 1, name = "Edge", kind = TunnelKinds.CLOUDFLARE_ACCESS, config = saved.toConfig(), nodeState = "fixture-node")
        assertFalse("fixture-" in "$stored")
    }

    /** Settings saved before a tunnel could have several hostnames read, and save again, unchanged. */
    @Test fun oneHostnameIsStoredAsBefore() {
        val before = """{"hostname":"ssh.example.com","clientId":"fixture-id","clientSecret":"fixture-secret"}"""
        assertEquals(before, CloudflareAccessSettings.parse(before)!!.toConfig())
    }

    @Test fun aTokenPastedWithItsHeaderNamesIsKeptWithoutThem() {
        val pasted = CloudflareAccessSettings("ssh.example.com", "CF-Access-Client-Id: fixture-id", " cf-access-client-secret:fixture-secret\n")
        assertEquals(CloudflareAccessSettings("ssh.example.com", "fixture-id", "fixture-secret"), CloudflareAccessSettings.parse(pasted.toConfig()))
    }

    /** An Access tunnel "Edge" for ssh.example.com and nas.example.com, and the hosts a test puts on it. */
    private inner class Edge(private val repo: AppRepository, val id: Int) {
        suspend fun change(vararg hostnames: String, renames: Map<String, String> = emptyMap()): Map<String, List<String>> =
            repo.updateAccessTunnel(id, "Edge", settings(*hostnames), renames)

        suspend fun hostnames() = CloudflareAccessSettings.parse(repo.getTunnel(id)!!.config)!!.hostnames

        suspend fun add(name: String, through: String = "", jump: String? = null, jumpId: Int? = null, address: String = "$name.lan", tunnel: Int? = id): Int =
            repo.insertServer(
                ServerEntity(
                    name = name, host = address, username = "u", authType = "password", tunnelId = tunnel, tunnelHost = through,
                    proxyType = if (jump == null) "none" else "ssh", proxyHost = jump.orEmpty(), proxyPort = 22, jumpHostId = jumpId,
                ),
            ).toInt()

        suspend fun host(id: Int) = repo.getServerById(id)!!
        suspend fun credentials(id: Int) = HostCredentials.build(repo, host(id), posixShell = false)
    }

    private fun settings(vararg hostnames: String) = CloudflareAccessSettings(hostnames.toList(), "fixture-id", "fixture-secret")

    private fun onEdge(block: suspend Edge.() -> Unit) = runBlocking {
        val db = AppDatabase.getDatabase(ApplicationProvider.getApplicationContext())
        val repo = AppRepository(db)
        withContext(Dispatchers.IO) { db.clearAllTables() }
        try {
            val config = settings("ssh.example.com", "nas.example.com").toConfig()
            Edge(repo, repo.insertTunnel(TunnelEntity(name = "Edge", kind = TunnelKinds.CLOUDFLARE_ACCESS, config = config))).block()
        } finally {
            withContext(Dispatchers.IO) { db.clearAllTables() }
        }
    }

    private val none = emptyMap<String, List<String>>()

    /** A host's connection starts at its jump host, so a hostname only its own field names can go. */
    @Test fun aHostBehindAJumpHostDoesNotKeepAHostnameItDoesNotUse() = onEdge {
        add("typed", through = "nas.example.com", jump = "ssh.example.com")
        val bastion = add("bastion", through = "ssh.example.com")
        add("linked", through = "nas.example.com", jump = "bastion.lan", jumpId = bastion)
        assertEquals(none, change("ssh.example.com"))
        assertEquals(listOf("ssh.example.com"), hostnames())
    }

    @Test fun removingAHostnameAJumpHostIsReachedAtNamesTheHostsBehindIt() = onEdge {
        add("typed", jump = "SSH.example.com")
        val bastion = add("bastion", through = "ssh.example.com")
        add("linked", jump = "bastion.lan", jumpId = bastion)
        assertEquals(mapOf("ssh.example.com" to listOf("bastion", "linked", "typed")), change("nas.example.com"))
        assertEquals("nothing is saved", listOf("ssh.example.com", "nas.example.com"), hostnames())
    }

    @Test fun aRetypedHostnameIsFollowedInATypedJumpHost() = onEdge {
        val typed = add("typed", through = "nas.example.com", jump = "SSH.example.com")
        assertEquals(none, change("box.example.com", "nas.example.com", renames = mapOf("ssh.example.com" to "box.example.com")))
        assertEquals(listOf("box.example.com", "nas.example.com"), host(typed).run { listOf(proxyHost, tunnelHost) })
        assertEquals("box.example.com", credentials(typed).proxyHost)
    }

    /** The linked jump host's own row moves, and the hosts behind it follow without a change of their own. */
    @Test fun aRetypedHostnameIsFollowedThroughALinkedJumpHost() = onEdge {
        val bastion = add("bastion", through = "ssh.example.com")
        val linked = add("linked", jump = "bastion.lan", jumpId = bastion)
        val before = host(linked)
        assertEquals(none, change("box.example.com", "nas.example.com", renames = mapOf("ssh.example.com" to "box.example.com")))
        assertEquals(listOf("bastion.lan", "box.example.com"), host(bastion).run { listOf(host, tunnelHost) })
        assertEquals(before, host(linked))
        assertEquals(listOf("bastion.lan", "box.example.com"), credentials(linked).run { listOf(proxyHost, jumpTunnelHost) })
    }

    /** The jump host's own address is the hostname, and it is not on this tunnel: nothing here can follow. */
    @Test fun aRetypedHostnameNothingCanFollowIsRefusedNamingTheHosts() = onEdge {
        val outside = add("outside", address = "ssh.example.com", tunnel = null)
        add("behind", jump = "ssh.example.com", jumpId = outside)
        val typed = add("typed", jump = "ssh.example.com")
        assertEquals(mapOf("ssh.example.com" to listOf("behind")), change("box.example.com", renames = mapOf("ssh.example.com" to "box.example.com")))
        assertEquals("nothing is saved", listOf("ssh.example.com", "nas.example.com"), hostnames())
        assertEquals(listOf("ssh.example.com", "ssh.example.com"), listOf(host(typed).proxyHost, host(outside).host))
    }

    @Test fun saveEditAndTestKeepSecretsEncryptedAndOffTheEditor() = runBlocking {
        val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        Dispatchers.setMain(main)
        val store = ViewModelStore()
        val app = ApplicationProvider.getApplicationContext<Application>()
        val db = AppDatabase.getDatabase(app)
        val repo = AppRepository(db)
        val previous = TunnelManager.engine
        var checks = 0
        TunnelManager.engine = object : TunnelEngine {
            override fun check(kind: String, config: String): String? {
                assertEquals(TunnelKinds.CLOUDFLARE_ACCESS, kind)
                assertEquals("fixture-secret", CloudflareAccessSettings.parse(config)!!.clientSecret)
                checks++
                return null
            }
            override fun start(kind: String, config: String, resolve: (String) -> List<String>, node: TunnelNode): RunningTunnel = error("Saving must never contact Cloudflare")
        }
        try {
            withContext(Dispatchers.IO) { db.clearAllTables() }
            val vm = withContext(main) { AppViewModel(app) }.also { store.put("access", it) }
            val original = CloudflareAccessSettings("ssh.example.com", "fixture-id", "fixture-secret")
            suspend fun saving(id: Int?, settings: CloudflareAccessSettings, renames: Map<String, String> = emptyMap(), name: String = "Access"): String? {
                val result = CompletableDeferred<String?>()
                withContext(main) { vm.saveAccessTunnel(id, name, settings, renames) { result.complete(it) } }
                return withTimeout(10_000) { result.await() }
            }
            suspend fun save(id: Int?, settings: CloudflareAccessSettings, renames: Map<String, String> = emptyMap()) = assertNull(saving(id, settings, renames))
            save(null, original)
            val tunnel = repo.getAllTunnels().single()
            assertEquals(TunnelKinds.CLOUDFLARE_ACCESS, tunnel.kind)
            assertFalse(db.tunnelDao().get(tunnel.id)!!.config.contains("fixture-secret"))
            assertEquals("", repo.tunnelsFlow.first().single().config)
            val loaded = CompletableDeferred<CloudflareAccessSettings?>()
            withContext(main) { vm.loadAccessSettings(tunnel.id) { loaded.complete(it) } }
            val editor = withTimeout(10_000) { loaded.await() }!!
            assertEquals(original.forEditor(), editor)
            assertEquals(original, vm.accessSettings(tunnel.id, editor))
            save(tunnel.id, editor.copy(clientId = "new-id"))
            assertEquals(original.copy(clientId = "new-id"), CloudflareAccessSettings.parse(repo.getTunnel(tunnel.id)!!.config))
            assertEquals(2, checks)

            // A host that picked the hostname and a share that picked it stay on it when a second
            // is added; both follow when it is retyped; it cannot be removed under them. A host that
            // names none uses none: it is never moved onto one, and blocks nothing.
            val host = repo.insertServer(ServerEntity(name = "nas", host = "nas.lan", username = "u", authType = "password", tunnelId = tunnel.id, tunnelHost = "ssh.example.com")).toInt()
            repo.insertNetworkShare(NetworkShareEntity(name = "files", protocol = "SFTP", address = "files.lan", port = 22, sharePath = "/srv", tunnelId = tunnel.id, tunnelHost = "ssh.example.com"))
            val named = repo.insertServer(ServerEntity(name = "own", host = "ssh.example.com", username = "u", authType = "password", tunnelId = tunnel.id)).toInt()
            val unnamed = repo.insertServer(ServerEntity(name = "other", host = "other.lan", username = "u", authType = "password", tunnelId = tunnel.id)).toInt()
            suspend fun assertThrough(expected: String) {
                assertEquals(expected, repo.getServerById(host)!!.tunnelHost)
                assertEquals(expected, repo.getAllNetworkShares().single().tunnelHost)
                assertEquals("", repo.getServerById(unnamed)!!.tunnelHost)
            }
            val two = editor.copy(hostnames = listOf("ssh.example.com", "pi.example.com"))
            save(tunnel.id, two)
            assertThrough("ssh.example.com")
            assertEquals("", repo.getServerById(named)!!.tunnelHost)
            save(tunnel.id, two.copy(hostnames = listOf("box.example.com", "pi.example.com")), mapOf("ssh.example.com" to "box.example.com"))
            assertThrough("box.example.com")
            assertEquals("box.example.com", repo.getServerById(named)!!.tunnelHost)
            val refused = saving(tunnel.id, editor.copy(hostnames = listOf("pi.example.com")))!!
            assertTrue(refused, refused.startsWith("box.example.com is still used by nas, own, files."))
            assertThrough("box.example.com")
            assertEquals(listOf("box.example.com", "pi.example.com"), CloudflareAccessSettings.parse(repo.getTunnel(tunnel.id)!!.config)!!.hostnames)
            // Without a name, a new tunnel is called after its hostname.
            assertNull(saving(null, original.copy(hostnames = listOf("other.example.com")), name = ""))
            assertTrue(repo.getAllTunnels().any { it.name == "other.example.com" })
        } finally {
            clearViewModelsAndAwaitTerminalJobs(store, main)
            withContext(Dispatchers.IO) { db.clearAllTables() }
            TunnelManager.engine = previous
            Dispatchers.resetMain()
            main.close()
        }
    }
}
