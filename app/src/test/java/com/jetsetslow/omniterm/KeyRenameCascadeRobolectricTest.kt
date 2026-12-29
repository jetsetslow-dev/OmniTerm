package com.jetsetslow.omniterm

import android.app.Application
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.CredentialProfileEntity
import com.jetsetslow.omniterm.data.HostCredentials
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.data.SshKeyEntity
import com.jetsetslow.omniterm.data.build
import com.jetsetslow.omniterm.data.ssh.SshCredentials
import com.jetsetslow.omniterm.data.ssh.SshTransport
import com.jetsetslow.omniterm.data.ssh.TerminalSession
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.TerminalSessionManager
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.Executors

/**
 * Renaming an SSH key must repoint every alias that names it — the host's own sign-in key, its
 * proxy/jump-host key, and key profiles — in the same transaction as the key row, so no host
 * is left naming a key that no longer exists (build() then fails its sign-in outright).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class KeyRenameCascadeRobolectricTest {

    @get:Rule val keyStore = TestAndroidKeyStore()

    @Test
    fun renameRepointsProxyKeyAliasProfileAndAuthKeyAndBuildSucceeds() = runBlocking {
        val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        Dispatchers.setMain(main)
        val store = ViewModelStore()
        try {
            TerminalSessionManager.clearAll()
            val application = ApplicationProvider.getApplicationContext<Application>()
            val repository = AppRepository(AppDatabase.getDatabase(application))
            withContext(Dispatchers.IO) { AppDatabase.getDatabase(application).clearAllTables() }

            repository.insertKey(
                SshKeyEntity(
                    alias = "fixturekey",
                    keyType = "ED25519",
                    privateKey = "fixture-private-key",
                    publicKey = "fixture-public-key",
                    fingerprint = "fixture-fingerprint",
                ),
            )
            val key = repository.getKeyByAlias("fixturekey")!!
            val profileId = repository.insertProfile(
                CredentialProfileEntity(
                    profileName = "Fixture profile",
                    username = "fixture-user",
                    authType = "key",
                    keyAlias = "fixturekey",
                ),
            ).toInt()
            val jumpHostId = repository.insertServer(
                ServerEntity(
                    name = "Jump target", host = "target.example", port = 2222, username = "fixture",
                    authPassword = "fixture-password",
                    proxyType = "ssh", proxyHost = "jump.example", proxyPort = 2203,
                    proxyUser = "fixture", proxyKeyAlias = "fixturekey",
                ),
            ).toInt()
            val directId = repository.insertServer(
                ServerEntity(
                    name = "Direct key host", host = "direct.example", port = 22, username = "fixture",
                    authType = "key", authKeyAlias = "fixturekey",
                ),
            ).toInt()

            val model = withContext(main) { AppViewModel(application, NoopTransport()) }
            store.put("test", model)
            val renamed = CompletableDeferred<Pair<Boolean, String>>()
            withContext(main) {
                model.updateSshKey(key, "renamedkey", newPrivate = "", newPublic = "") { ok, message ->
                    renamed.complete(ok to message)
                }
            }
            val (ok, message) = withTimeout(10_000) { renamed.await() }
            assertTrue("rename failed: $message", ok)

            assertNull(repository.getKeyByAlias("fixturekey"))
            assertNotNull(repository.getKeyByAlias("renamedkey"))
            assertEquals(
                "renamedkey",
                repository.getServerById(jumpHostId)?.proxyKeyAlias,
            )
            assertEquals(
                "renamedkey",
                repository.getServerById(directId)?.authKeyAlias,
            )
            assertEquals("renamedkey", repository.getCredentialProfileById(profileId)?.keyAlias)

            // The jump host's credentials build again, with the renamed key resolved.
            val jumpHost = repository.getServerById(jumpHostId)!!
            val built = HostCredentials.build(repository, jumpHost, posixShell = false)
            assertEquals("fixture-private-key", built.proxyKeyPem)
        } finally {
            try {
                clearViewModelsAndAwaitTerminalJobs(store, main)
            } finally {
                Dispatchers.resetMain()
                main.close()
            }
        }
    }

    private class NoopTransport : SshTransport {
        override suspend fun exec(creds: SshCredentials, command: String, stdin: String?): String = ""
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
        ): TerminalSession = object : TerminalSession {
            override val output = MutableSharedFlow<ByteArray>(replay = 1)
            override val closed = MutableStateFlow(false)
            override val exitStatus = MutableStateFlow<Int?>(null)
            override val remoteExited = MutableStateFlow(false)
            override suspend fun write(bytes: ByteArray) = Unit
            override suspend fun resize(cols: Int, rows: Int) = Unit
            override fun close() {
                closed.value = true
            }
        }
    }
}
