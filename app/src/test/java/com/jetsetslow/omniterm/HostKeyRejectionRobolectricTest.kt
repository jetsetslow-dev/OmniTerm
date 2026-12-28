package com.jetsetslow.omniterm

import android.app.Application
import androidx.compose.runtime.snapshots.Snapshot
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.jcraft.jsch.HostKeyRepository
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.data.ssh.AuthPrompt
import com.jetsetslow.omniterm.data.ssh.InteractiveAuth
import com.jetsetslow.omniterm.data.ssh.InteractiveAuthRequest
import com.jetsetslow.omniterm.data.ssh.SshCredentials
import com.jetsetslow.omniterm.data.ssh.SshHostKeyTrust
import com.jetsetslow.omniterm.data.ssh.SshTransport
import com.jetsetslow.omniterm.data.ssh.TerminalSession
import com.jetsetslow.omniterm.data.ssh.askingForCaller
import com.jetsetslow.omniterm.data.ssh.askingHostKeysAsCaller
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.TerminalSessionManager
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import java.util.concurrent.Executors

/**
 * Rejecting a host's first key fails only what was waiting on it. From the terminal, the connect
 * fails with "Host key verification failed." and no "Host key changed" warning, since nothing
 * changed; connecting again asks again. From a background check, the terminal is left alone, and
 * later background checks stop asking about that key.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@OptIn(ExperimentalCoroutinesApi::class)
class HostKeyRejectionRobolectricTest {

    @Test
    fun rejectingAFirstKeyFromTheTerminalFailsItWithoutCallingTheKeyChanged() = withModel { model, transport, main ->
        repeat(2) { attempt ->
            withContext(main) { model.connectTerminal() }
            // The second connect asks again: the user starting it is asking to be asked.
            waitWhileOnMain(main, 10_000) { model.pendingHostKeyApproval == null }
            withContext(main) { model.approveHostKey(false) }
            waitWhileOnMain(main, 10_000) { model.isTerminalConnecting }
            withContext(main) {
                assertEquals("attempt $attempt", "Host key verification failed.", model.terminalConnectError)
                assertNull("a key the user turned down has not changed", model.hostKeyChangedServer)
            }
        }
        assertEquals(2, transport.checks)
    }

    @Test
    fun aKeyThatNoLongerMatchesOffersToRemoveIt() = withModel { model, transport, main ->
        transport.keyChanged = true
        withContext(main) { model.connectTerminal() }
        waitWhileOnMain(main, 10_000) { model.isTerminalConnecting || model.hostKeyChangedServer == null }
        withContext(main) {
            assertEquals("Host key verification failed.", model.terminalConnectError)
            assertEquals(model.selectedServerId, model.hostKeyChangedServer?.id)
        }
    }

    @Test
    fun rejectingABackgroundChecksKeyLeavesTheTerminalAlone() = withModel { model, _, main ->
        val first = async(Dispatchers.IO) { checkFixtureKey() }
        waitWhileOnMain(main, 10_000) { model.pendingHostKeyApproval == null }
        withContext(main) { model.approveHostKey(false) }
        assertEquals(HostKeyRepository.NOT_INCLUDED, first.await())
        withContext(main) {
            assertNull(model.terminalConnectError)
            assertEquals(false, model.isTerminalConnecting)
        }

        assertEquals("the same key fails closed without asking", HostKeyRepository.NOT_INCLUDED, checkFixtureKey())
        assertNull(withContext(main) { model.pendingHostKeyApproval })
    }

    @Test
    fun aCancelledConnectionsQuestionGivesWayToTheNextWhichALateTapDoesNotAnswer() = withModel { model, _, main ->
        val cancelled = async(Dispatchers.IO) { askingHostKeysAsCaller { checkFixtureKey() } }
        waitWhileOnMain(main, 10_000) { model.pendingHostKeyApproval == null }
        val withdrawn = withContext(main) { model.pendingHostKeyApproval }
        val next = async(Dispatchers.IO) { checkFixtureKey(OTHER_HOST) }

        cancelled.cancelAndJoin()
        waitWhileOnMain(main, 10_000) { model.pendingHostKeyApproval?.host != OTHER_HOST }
        // The dialog still had the first question when it was tapped.
        withContext(main) { model.approveHostKey(true, withdrawn) }
        assertEquals(OTHER_HOST, withContext(main) { model.pendingHostKeyApproval?.host })
        assertFalse("no key was trusted", SshHostKeyTrust.hasPinnedKey(HOST, 22) || SshHostKeyTrust.hasPinnedKey(OTHER_HOST, 22))

        withContext(main) { model.approveHostKey(false) }
        assertEquals(HostKeyRepository.NOT_INCLUDED, next.await())
    }

    @Test
    fun deletingAHostRefusesItsOpenQuestion() = withModel { model, _, main ->
        val check = async(Dispatchers.IO) { checkFixtureKey() }
        waitWhileOnMain(main, 10_000) { model.pendingHostKeyApproval == null }
        withContext(main) { model.deleteServer(model.servers.value.single { it.host == HOST }) }
        waitWhileOnMain(main, 10_000) { model.pendingHostKeyApproval != null }
        assertEquals(HostKeyRepository.NOT_INCLUDED, check.await())
        assertFalse(SshHostKeyTrust.hasPinnedKey(HOST, 22))
    }

    @Test
    fun closingTheAppRefusesShownAndWaitingQuestions() = withModel { model, _, main ->
        val checks = listOf(HOST, OTHER_HOST).map { host -> async(Dispatchers.IO) { checkFixtureKey(host) } }
        waitWhileOnMain(main, 10_000) { model.pendingHostKeyApproval == null }
        withContext(main) { closeModel() }
        assertEquals(List(2) { HostKeyRepository.NOT_INCLUDED }, withTimeout(10_000) { checks.awaitAll() })
        assertNull(withContext(main) { model.pendingHostKeyApproval })
        assertEquals("nobody is left to ask", HostKeyRepository.NOT_INCLUDED, checkFixtureKey())
    }

    @Test
    fun timeToCompareAKeyDoesNotCountTowardsTheHostTestsLimit() = withTestOfAllHosts(
        asks = { askingHostKeysAsCaller { if (checkFixtureKey() == HostKeyRepository.OK) null else "reject HostKey: $HOST" } },
    ) { model, main ->
        waitWhileOnMain(main, 10_000) { model.pendingHostKeyApproval == null }
        main.advance(100_000)
        withContext(main) {
            assertTrue("the test ended while its question was open", model.bulkTestRunning)
            assertEquals(HOST, model.pendingHostKeyApproval?.host)
            model.approveHostKey(false)
        }
        waitWhileOnMain(main, 10_000) { model.bulkTestRunning }
        withContext(main) {
            assertEquals(listOf("The host key was not confirmed."), model.bulkTestResults.map { it.error })
        }
    }

    @Test
    fun timeToAnswerASignInQuestionDoesNotCountTowardsTheHostTestsLimit() = withTestOfAllHosts(asks = ::askForACode) { model, main ->
        waitWhileOnMain(main, 10_000) { model.pendingInteractiveAuth == null }
        main.advance(100_000)
        withContext(main) {
            assertTrue("the test ended while its question was open", model.bulkTestRunning)
            model.answerInteractiveAuth(listOf("123456"))
        }
        waitWhileOnMain(main, 10_000) { model.bulkTestRunning }
        withContext(main) { assertEquals(listOf(null), model.bulkTestResults.map { it.error }) }
    }

    @Test
    fun aHostThatAsksNothingKeepsItsTwentySeconds() = withTestOfAllHosts(asks = null) { model, main ->
        main.advance(19_000)
        withContext(main) { assertTrue(model.bulkTestRunning) }
        main.advance(2_000)
        waitWhileOnMain(main, 10_000) { model.bulkTestRunning }
        withContext(main) { assertTrue(model.bulkTestResults.single().error.orEmpty().contains("timed out")) }
    }

    @Test
    fun dismissingTheHostTestsTakesTheirQuestionAway() {
        val questions = listOf<Pair<suspend (InteractiveAuth) -> String?, (AppViewModel) -> Any?>>(
            Pair({ askingHostKeysAsCaller { checkFixtureKey() }; null }, { it.pendingHostKeyApproval }),
            Pair(::askForACode, { it.pendingInteractiveAuth }),
        )
        questions.forEach { (asks, shown) ->
            withTestOfAllHosts(asks) { model, main ->
                waitWhileOnMain(main, 10_000) { shown(model) == null }
                withContext(main) { model.dismissBulkTestResults() }
                waitWhileOnMain(main, 10_000) { shown(model) != null }
                withContext(main) { assertTrue(model.bulkTestResults.isEmpty()) }
            }
        }
    }

    /** Dismissed in the very moment the question is put on screen, before its connection's thread goes on. */
    @Test
    fun aSignInQuestionDismissedAsItAppearsLeavesTheScreen() {
        withModel(HandClockMainDispatcher()) { model, transport, main ->
            transport.testAsks = ::askForACode
            val dismissed = CompletableDeferred<Unit>()
            val observer = Snapshot.registerGlobalWriteObserver {
                if (!dismissed.isCompleted && model.pendingInteractiveAuth != null) {
                    dismissed.complete(Unit)
                    model.dismissBulkTestResults()
                }
            }
            try {
                withContext(main) {
                    model.selectedServerIdsForBulk.add(checkNotNull(model.selectedServerId))
                    model.testSelectedHosts()
                }
                withTimeout(10_000) { dismissed.await() }
                waitWhileOnMain(main, 10_000) { model.pendingInteractiveAuth != null }
            } finally {
                observer.dispose()
            }
        }
    }

    /** "Test all hosts" for the fixture host, whose connection asks what [asks] does. */
    private fun withTestOfAllHosts(
        asks: (suspend (InteractiveAuth) -> String?)?,
        body: suspend (AppViewModel, HandClockMainDispatcher) -> Unit,
    ) {
        val main = HandClockMainDispatcher()
        withModel(main) { model, transport, _ ->
            transport.testAsks = asks
            withContext(main) {
                model.selectedServerIdsForBulk.add(checkNotNull(model.selectedServerId))
                model.testSelectedHosts()
            }
            body(model, main)
        }
    }

    /** Asks for a code as JSch does: blocking, outside the coroutine of the connection. */
    private suspend fun askForACode(auth: InteractiveAuth): String? {
        val question = InteractiveAuthRequest("fixture@$HOST", "", "", listOf(AuthPrompt("Verification code: ", echo = false)))
        val answers = @Suppress("BlockingMethodInNonBlockingContext") runBlocking { auth.answer(question) }
        return if (answers == null) "Sign-in cancelled." else null
    }

    /** Ends the ViewModel as closing the app does. */
    private var closeModel: () -> Unit = {}

    private fun withModel(
        main: CoroutineDispatcher = Executors.newSingleThreadExecutor().asCoroutineDispatcher(),
        body: suspend kotlinx.coroutines.CoroutineScope.(AppViewModel, KeyCheckingTransport, CoroutineDispatcher) -> Unit,
    ) = runBlocking<Unit> {
        Dispatchers.setMain(main)
        val store = ViewModelStore()
        closeModel = store::clear
        val transport = KeyCheckingTransport()
        var repository: AppRepository? = null
        var serverId: Int? = null
        try {
            TerminalSessionManager.clearAll()
            val application = ApplicationProvider.getApplicationContext<Application>()
            val repo = AppRepository(AppDatabase.getDatabase(application))
            repository = repo
            val id = repo.insertServer(ServerEntity(name = "Key fixture", host = HOST, username = "fixture")).toInt()
            serverId = id
            val model = withContext(main) { AppViewModel(application, transport) }
            store.put("test", model)
            waitWhileOnMain(main, 10_000) { model.servers.value.none { it.id == id } }
            withContext(main) { model.selectedServerId = id }
            body(model, transport, main)
        } finally {
            try {
                clearViewModelsAndAwaitTerminalJobs(store, main)
                repository?.let { repo -> serverId?.let { repo.getServerById(it)?.let { row -> repo.deleteServer(row) } } }
            } finally {
                SshHostKeyTrust.allowPromptAgain(HOST, 22)
                SshHostKeyTrust.allowPromptAgain(OTHER_HOST, 22)
                Dispatchers.resetMain()
                (main as AutoCloseable).close()
            }
        }
    }

    /**
     * Opens no shell: each attempt runs the real first-key check, as JSch would, and fails the way
     * JSch does. Every command waits for good, so background probes never ask about the key.
     */
    private class KeyCheckingTransport : SshTransport {
        @Volatile var keyChanged = false
        @Volatile var checks = 0
            private set

        override suspend fun exec(creds: SshCredentials, command: String, stdin: String?): String = awaitCancellation()

        override suspend fun execStream(
            creds: SshCredentials,
            command: String,
            stdin: String?,
            onChunk: suspend (String) -> Unit,
        ): String = awaitCancellation()

        /** What Test connection asks the user; the host never answers when it asks nothing. */
        @Volatile var testAsks: (suspend (InteractiveAuth) -> String?)? = null

        override suspend fun testConnection(creds: SshCredentials): String? = awaitCancellation()

        override suspend fun testConnection(creds: SshCredentials, interactiveAuth: InteractiveAuth?): String? {
            val ask = testAsks ?: awaitCancellation()
            // The real one ties its questions to the caller the same way.
            return withContext(Dispatchers.IO) { ask(checkNotNull(interactiveAuth).askingForCaller()) }
        }

        override suspend fun openShell(
            creds: SshCredentials,
            cols: Int,
            rows: Int,
            onPhaseChange: ((String) -> Unit)?,
        ): TerminalSession {
            if (keyChanged) throw IOException("HostKey has been changed: $HOST")
            checks++
            check(withContext(Dispatchers.IO) { checkFixtureKey() } == HostKeyRepository.NOT_INCLUDED)
            throw IOException("reject HostKey: $HOST")
        }
    }

    private companion object {
        const val HOST = "key-fixture.invalid"
        const val OTHER_HOST = "other-key-fixture.invalid"

        val ED25519_KEY: ByteArray = HostKeyFixture.ed25519()

        fun checkFixtureKey(host: String = HOST): Int = SshHostKeyTrust.repository().check(host, ED25519_KEY)
    }
}
