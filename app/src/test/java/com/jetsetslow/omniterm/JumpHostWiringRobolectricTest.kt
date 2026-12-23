package com.jetsetslow.omniterm

import android.app.Application
import android.net.Uri
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.ResourceUser
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.data.SshKeyEntity
import com.jetsetslow.omniterm.data.ssh.SshCredentials
import com.jetsetslow.omniterm.data.ssh.SshTransport
import com.jetsetslow.omniterm.data.ssh.TerminalSession
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.BackupSelection
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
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
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

/**
 * A host's jump host link where the app writes or follows it: saving a host, backup and restore
 * (the link is re-pointed at the restored jump host, or left as its copied address when that is not
 * in the backup), and dropping pooled sessions that signed in to the jump host with a removed key.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@OptIn(ExperimentalCoroutinesApi::class)
class JumpHostWiringRobolectricTest {
    @get:Rule val keyStore = TestAndroidKeyStore()

    private val application: Application get() = ApplicationProvider.getApplicationContext()

    @Test
    fun aSavedLinkKeepsNoJumpPasswordOrKeyOfItsOwn() = withModel { model, main, repo, _ ->
        val jump = repo.insertServer(bastion()).toInt()
        assertNull(add(model, main, "inner", jump))
        val inner = repo.getAllServers().single { it.name == "inner" }
        assertEquals(jump, inner.jumpHostId)
        assertEquals("", inner.proxyPassword)
        assertNull(inner.proxyKeyAlias)

        val refused = add(model, main, "orphan", jump + 100).orEmpty()
        assertTrue(refused, refused.contains("no longer exists"))
        assertTrue(repo.getAllServers().none { it.name == "orphan" })

        val loop = CompletableDeferred<String?>()
        val looping = repo.getServerById(jump)!!.copy(proxyType = "ssh", jumpHostId = inner.id)
        withContext(main) { model.updateServer(looping) { loop.complete(it) } }
        val message = withTimeout(10_000) { loop.await() }.orEmpty()
        assertTrue(message, message.contains("loop"))
        assertNull(repo.getServerById(jump)!!.jumpHostId)
    }

    @Test
    fun aRestoreRepointsTheLinkAtTheRestoredJumpHost() = withModel { model, main, repo, _ ->
        // Ids that a restore into empty tables cannot give back; the dependent comes first.
        repo.insertServer(linked("inner", 41, 90))
        repo.insertServer(bastion().copy(id = 90))
        val uri = Uri.parse("content://backup-fixture/jump.json")
        val bytes = ByteArrayOutputStream()
        shadowOf(application.contentResolver).registerOutputStream(uri, bytes)
        val exported = CompletableDeferred<Pair<Boolean, String>>()
        withContext(main) { model.exportBackup(uri, PASSPHRASE, application, BackupSelection()) { ok, text -> exported.complete(ok to text) } }
        val (ok, text) = withTimeout(10_000) { exported.await() }
        assertTrue(text, ok)
        waitWhileOnMain(main) { model.backupExportRunning }

        withContext(Dispatchers.IO) { AppDatabase.getDatabase(application).clearAllTables() }
        // The jump host is already here under another id: the link must follow it, not the old id.
        val here = repo.insertServer(bastion().copy(id = 7)).toInt()
        restore(model, main, bytes.toString(Charsets.UTF_8))
        val inner = repo.getAllServers().single { it.name == "inner" }
        assertEquals(here, inner.jumpHostId)
        assertEquals("", inner.proxyPassword)
    }

    @Test
    fun aBackupFromBeforeLinksRestoresItsTypedJumpAsItWas() = withModel { model, main, repo, _ ->
        // Its bastion is in the backup too: the typed jump, password included, is kept, not linked.
        fun host(id: Int, name: String, address: String, port: Int) = JSONObject()
            .put("id", id).put("name", name).put("host", address).put("port", port).put("username", "jump-user").put("authType", "password")
        val inner = host(41, "inner", "inner.invalid", 2222)
            .put("proxyType", "ssh").put("proxyHost", "bastion.invalid").put("proxyPort", 2203)
            .put("proxyUser", "jump-user").put("proxyPassword", "typed-secret").put("proxyKeyAlias", "")
        val servers = JSONArray().put(inner).put(host(42, "bastion", "bastion.invalid", 2203))
        restore(model, main, JSONObject().put("format", "omniterm-backup").put("schema", 1).put("servers", servers).toString())
        assertEquals(2, repo.getAllServers().size)
        val restored = repo.getAllServers().single { it.name == "inner" }
        assertNull(restored.jumpHostId)
        assertEquals(
            listOf("ssh", "bastion.invalid", 2203, "jump-user", "typed-secret"),
            listOf(restored.proxyType, restored.proxyHost, restored.proxyPort, restored.proxyUser, restored.proxyPassword),
        )
    }

    @Test
    fun anEditThatClosesALoopIsRefusedAndNothingIsSaved() = withModel { model, main, repo, _ ->
        val outer = repo.insertServer(bastion()).toInt()
        val inner = repo.insertServer(linked("inner", 0, outer)).toInt()
        val answer = CompletableDeferred<String?>()
        withContext(main) {
            model.updateServer(repo.getServerById(outer)!!.copy(proxyType = "ssh", jumpHostId = inner)) { answer.complete(it) }
        }
        val refusal = withTimeout(10_000) { answer.await() }.orEmpty()
        assertTrue(refusal, "loop" in refusal)
        assertNull(repo.getServerById(outer)!!.jumpHostId)
    }

    @Test
    fun aRestoreWithoutTheJumpHostKeepsItsAddressAsAManualJump() = withModel { model, main, repo, _ ->
        // Another host here has the id the backup used for the absent jump host.
        repo.insertServer(ServerEntity(id = 77, name = "unrelated", host = "unrelated.invalid", port = 22, username = "u", authType = "password"))
        val server = JSONObject()
            .put("id", 41).put("name", "inner").put("host", "inner.invalid").put("port", 2222).put("username", "inner-user")
            .put("authType", "password").put("proxyType", "ssh").put("proxyHost", "bastion.invalid").put("proxyPort", 2203)
            .put("proxyUser", "jump-user").put("jumpHostId", 77)
        restore(model, main, JSONObject().put("format", "omniterm-backup").put("schema", 1).put("servers", JSONArray().put(server)).toString())
        val inner = repo.getAllServers().single { it.name == "inner" }
        assertNull("the backup's id is not this phone's", inner.jumpHostId)
        assertEquals(listOf("ssh", "bastion.invalid", 2203, "jump-user"), listOf(inner.proxyType, inner.proxyHost, inner.proxyPort, inner.proxyUser))
    }

    @Test
    fun sessionsThroughAJumpHostAreDroppedWhenItsKeyGoesOrItIsEdited() = withModel { model, main, repo, transport ->
        repo.insertKey(SshKeyEntity(alias = "jump-key", keyType = "ED25519", privateKey = "fixture-pem", publicKey = "fixture-pub", fingerprint = "fixture"))
        val jump = repo.insertServer(bastion().copy(authType = "key", authKeyAlias = "jump-key", authPassword = null)).toInt()
        repo.insertServer(linked("inner", 0, jump))

        val renamed = CompletableDeferred<String?>()
        withContext(main) { model.updateServer(repo.getServerById(jump)!!.copy(name = "Renamed")) { renamed.complete(it) } }
        assertNull(withTimeout(10_000) { renamed.await() })
        assertTrue("a rename drops no session through it", transport.forgotten.none { it.host == "inner.invalid" })

        val moved = CompletableDeferred<String?>()
        withContext(main) { model.updateServer(repo.getServerById(jump)!!.copy(port = 2204)) { moved.complete(it) } }
        assertNull(withTimeout(10_000) { moved.await() })
        assertTrue("the old route is dropped", transport.forgotten.any { it.host == "inner.invalid" && it.proxyPort == 2203 })

        transport.forgotten.clear()
        val key = repo.getKeyByAlias("jump-key")!!
        suspend fun usersThatKeepTheKey(): List<String> {
            val answer = CompletableDeferred<List<ResourceUser>>()
            withContext(main) { model.deleteKey(key) { answer.complete(it) } }
            return withTimeout(10_000) { answer.await() }.map { it.name }
        }
        assertEquals("a key the jump host signs in with stays", listOf("Renamed"), usersThatKeepTheKey())
        assertTrue("a refused delete drops no session", transport.forgotten.isEmpty())

        val rekeyed = CompletableDeferred<String?>()
        val withPassword = repo.getServerById(jump)!!.copy(authType = "password", authKeyAlias = null, authPassword = "fixture-bastion-secret")
        withContext(main) { model.updateServer(withPassword) { rekeyed.complete(it) } }
        assertNull(withTimeout(10_000) { rekeyed.await() })
        assertTrue("one signed in with the old key is dropped", transport.forgotten.any { it.host == "inner.invalid" && it.proxyKeyPem == "fixture-pem" })
        assertEquals("nothing uses the key now", emptyList<String>(), usersThatKeepTheKey())
        assertNull(repo.getKeyByAlias("jump-key"))
    }

    private fun bastion() = ServerEntity(
        name = "bastion", host = "bastion.invalid", port = 2203, username = "jump-user", authType = "password", authPassword = "fixture-bastion-secret",
    )

    private fun linked(name: String, id: Int, jump: Int) = ServerEntity(
        id = id, name = name, host = "inner.invalid", port = 2222, username = "inner-user", authType = "password", authPassword = "fixture-inner-secret",
        proxyType = "ssh", proxyHost = "bastion.invalid", proxyPort = 2203, proxyUser = "jump-user", jumpHostId = jump,
    )

    private suspend fun add(model: AppViewModel, main: CoroutineDispatcher, name: String, jump: Int): String? {
        val result = CompletableDeferred<String?>()
        withContext(main) {
            model.addServer(
                name, "$name.invalid", 2222, "inner-user", null, "password", "", 30, false, "", password = "fixture-inner-secret",
                proxyType = "ssh", proxyHost = "bastion.invalid", proxyPort = 2203, proxyUser = "jump-user",
                proxyPassword = "typed-before-linking", proxyKeyAlias = "not-a-key", jumpHostId = jump,
            ) { result.complete(it) }
        }
        return withTimeout(10_000) { result.await() }
    }

    private suspend fun restore(model: AppViewModel, main: CoroutineDispatcher, backup: String) {
        val restored = CompletableDeferred<Pair<Boolean, String>>()
        withContext(main) { model.restoreEncryptedBackup(backup, PASSPHRASE, BackupSelection()) { ok, text -> restored.complete(ok to text) } }
        val (ok, text) = withTimeout(10_000) { restored.await() }
        assertTrue(text, ok)
        waitWhileOnMain(main) { model.backupRestoreRunning }
    }

    private fun withModel(block: suspend (AppViewModel, CoroutineDispatcher, AppRepository, ForgettingTransport) -> Unit) = runBlocking {
        val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        Dispatchers.setMain(main)
        val store = ViewModelStore()
        val db = AppDatabase.getDatabase(application)
        val transport = ForgettingTransport()
        try {
            withContext(Dispatchers.IO) { db.clearAllTables() }
            val model = withContext(main) { AppViewModel(application, transport) }
            store.put("jump-wiring", model)
            block(model, main, AppRepository(db), transport)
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

    /** Fails every connection, and records the credentials whose pooled sessions it was told to drop. */
    private class ForgettingTransport : SshTransport {
        val forgotten = CopyOnWriteArrayList<SshCredentials>()

        override fun forgetCredentials(creds: SshCredentials) { forgotten += creds }
        override suspend fun exec(creds: SshCredentials, command: String, stdin: String?): String = "SSH Error: Connection refused"
        override suspend fun execStream(creds: SshCredentials, command: String, stdin: String?, onChunk: suspend (String) -> Unit): String =
            exec(creds, command, stdin)
        override suspend fun testConnection(creds: SshCredentials): String? = "Connection refused"
        override suspend fun openShell(creds: SshCredentials, cols: Int, rows: Int, onPhaseChange: ((String) -> Unit)?): TerminalSession =
            error("no terminal is opened here")
    }

    private companion object {
        const val PASSPHRASE = "jump-link-backup-passphrase"
    }
}
