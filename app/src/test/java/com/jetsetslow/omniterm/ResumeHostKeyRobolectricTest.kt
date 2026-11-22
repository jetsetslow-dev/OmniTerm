package com.jetsetslow.omniterm

import android.app.Application
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.jcraft.jsch.HostKeyRepository
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.PersistentSessionEntity
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.data.ssh.HostKeyApprovalRequest
import com.jetsetslow.omniterm.data.ssh.SshHostKeyTrust
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.TerminalSessionManager
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.fail
import org.junit.Assume.assumeFalse
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.Executors

/**
 * Resuming a saved tmux session checks the host key as a new connection does (security fix,
 * 2026-11-22): a key turned down earlier is asked about again, with its fingerprint, and a key
 * that changed is replaced through the same trust prompt and then resumes that session. Resume
 * used to fail with "Host key verification failed" and no prompt, and "Remove & reconnect" opened
 * a new session on whichever host was selected.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@OptIn(ExperimentalCoroutinesApi::class)
class ResumeHostKeyRobolectricTest {

    // Pinned keys are stored encrypted.
    @get:Rule val keyStore = TestAndroidKeyStore()

    @Before
    fun skipOnAarch64() {
        assumeFalse(
            "Robolectric native runtime is not available on Linux aarch64 hosts.",
            System.getProperty("os.name").equals("Linux", ignoreCase = true) &&
                System.getProperty("os.arch").equals("aarch64", ignoreCase = true),
        )
    }

    @Test
    fun aKeyTurnedDownEarlierIsAskedAboutAgainOnResume() = withHosts { model, main, _, hostA, _ ->
        // A background check meets the key first, and the user turns it down.
        val check = async(Dispatchers.IO) { SshHostKeyTrust.repository().check(HOST_A, KEY) }
        val turnedDown = prompt(model, main, "the background check's prompt")
        withContext(main) { model.approveHostKey(false) }
        assertEquals(HostKeyRepository.NOT_INCLUDED, check.await())

        withContext(main) { model.resumePersistentSession(hostA, SESSION) }
        val asked = prompt(model, main, "resuming asks again")
        assertEquals(HOST_A to turnedDown.fingerprint, asked.host to asked.fingerprint)
        withContext(main) { model.approveHostKey(true) }
        assertEquals(hostA to SESSION, connected(model, main))
    }

    @Test
    fun aChangedKeyIsReplacedThroughTheTrustPromptAndResumesThatSession() = withHosts { model, main, transport, hostA, hostB ->
        withContext(main) { model.resumePersistentSession(hostA, SESSION) }
        val first = prompt(model, main, "the first key")
        withContext(main) { model.approveHostKey(true) }
        assertEquals(hostA to SESSION, connected(model, main))
        withContext(main) { model.leaveSessionResumable(model.currentSessionId!!) }
        waitWhileOnMain(main, 10_000) { model.activeSessions.isNotEmpty() || model.resumableSavedSessions.isEmpty() }

        // The host gets a new key; meanwhile another host is selected.
        transport.hostKey = NEW_KEY
        withContext(main) {
            model.selectedServerId = hostB
            model.resumePersistentSession(hostA, SESSION)
        }
        waitWhileOnMain(main, 10_000) { model.isTerminalConnecting || model.hostKeyChangedServer == null }
        val changed = withContext(main) { checkNotNull(model.hostKeyChangedServer) }
        assertEquals(hostA, changed.id)

        withContext(main) { model.removeTrustedKeyAndRetry(changed) }
        val asked = prompt(model, main, "Remove & reconnect asks about the new key")
        assertEquals("the resumed session's host, not the selected one", HOST_A, asked.host)
        assertNotEquals("the new key's fingerprint", first.fingerprint, asked.fingerprint)
        withContext(main) { model.approveHostKey(true) }
        assertEquals(hostA to SESSION, connected(model, main))
    }

    /** Waits for a host-key prompt, failing with what the terminal shows instead. */
    private suspend fun prompt(model: AppViewModel, main: CoroutineDispatcher, what: String): HostKeyApprovalRequest {
        if (!clearsOnMainWithin(main, 10_000) { model.pendingHostKeyApproval == null }) {
            fail("$what: no prompt; the terminal says \"${withContext(main) { model.terminalConnectError }}\"")
        }
        return withContext(main) { checkNotNull(model.pendingHostKeyApproval) }
    }

    /** Waits for the terminal to show a connected session; its host and tmux name. */
    private suspend fun connected(model: AppViewModel, main: CoroutineDispatcher): Pair<Int, String> {
        waitWhileOnMain(main, 10_000) {
            check(model.terminalConnectError == null) { "resume failed: ${model.terminalConnectError}" }
            model.isTerminalConnecting || model.currentSession?.isConnected != true
        }
        return withContext(main) { model.currentSession!!.let { it.serverId to it.tmuxName } }
    }

    private fun withHosts(
        body: suspend kotlinx.coroutines.CoroutineScope.(AppViewModel, CoroutineDispatcher, TmuxFixtureHost, Int, Int) -> Unit,
    ) = runBlocking<Unit> {
        val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        Dispatchers.setMain(main)
        val store = ViewModelStore()
        val application = ApplicationProvider.getApplicationContext<Application>()
        val db = AppDatabase.getDatabase(application)
        val repo = AppRepository(db)
        val transport = TmuxFixtureHost(hostKey = KEY)
        try {
            TerminalSessionManager.clearAll()
            withContext(Dispatchers.IO) { db.clearAllTables() }
            val a = repo.insertServer(ServerEntity(name = "Key A", host = HOST_A, username = "fixture", persistentSession = true)).toInt()
            val b = repo.insertServer(ServerEntity(name = "Key B", host = HOST_B, username = "fixture")).toInt()
            repo.upsertPersistentSession(PersistentSessionEntity(tmuxName = SESSION, serverId = a, serverName = "Key A"))
            val model = withContext(main) { AppViewModel(application, transport) }
            store.put("resume", model)
            waitWhileOnMain(main, 10_000) { model.servers.value.size < 2 || model.resumableSavedSessions.isEmpty() }
            withContext(main) { model.selectedServerId = a }
            body(model, main, transport, a, b)
        } finally {
            try {
                clearViewModelsAndAwaitTerminalJobs(store, main)
                withContext(Dispatchers.IO) { db.clearAllTables() }
            } finally {
                for (host in listOf(HOST_A, HOST_B)) {
                    SshHostKeyTrust.removeHost(host, 22)
                    SshHostKeyTrust.allowPromptAgain(host, 22)
                }
                Dispatchers.resetMain()
                main.close()
            }
        }
    }

    private companion object {
        const val HOST_A = "resume-key-a.invalid"
        const val HOST_B = "resume-key-b.invalid"
        const val SESSION = "omniterm-calm-otter"
        val KEY = HostKeyFixture.ed25519()
        val NEW_KEY = HostKeyFixture.ed25519(seed = 7)
    }
}
