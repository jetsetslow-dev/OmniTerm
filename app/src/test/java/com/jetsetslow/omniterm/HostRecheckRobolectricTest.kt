package com.jetsetslow.omniterm

import android.app.Application
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.RemoteCommands
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.data.ssh.SshCredentials
import com.jetsetslow.omniterm.data.ssh.SshTransport
import com.jetsetslow.omniterm.data.ssh.TerminalSession
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.TerminalSessionManager
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExecutorCoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

/**
 * A manual refresh shows hosts as being checked, but a host that was online stays pickable on the
 * tabs that only offer online hosts. Dropping it moved Monitor and Terminal to another host and
 * cleared Fleet's targets on every pull.
 *
 * A check that waited for another check of the same host starts from what that one found, not from
 * the copy of the host it was launched with.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class HostRecheckRobolectricTest {

    @Test
    fun anOnlineHostStaysPickableWhileARefreshRechecksIt() = withHosts(fixture("Watched"), fixture("Down")) {
        val (watched, down) = ids
        // The startup probes hold each host's probe lock until they are answered, so the
        // refreshes below stay in their checking phase for as long as the test needs.
        awaitTrue { transport.calls.size >= 2 }
        repository.updateReachability(watched, "online", 5)
        repository.updateReachability(down, "offline", 0)

        withContext(main) {
            model.refreshServer(watched)
            model.refreshServer(down)
        }
        awaitTrue { listOf(watched, down).all { row(it).status == "connecting" } }
        assertTrue("A host that was online stays pickable", model.isPickableHost(row(watched)))
        assertFalse("An offline host being retried is not", model.isPickableHost(row(down)))

        transport.answerAll(UNREACHABLE)
        awaitTrue { row(watched).status == "offline" }
        // Once its answer is in, a later check is not mistaken for a re-check of an online host.
        awaitTrue { !model.isPickableHost(row(watched).copy(status = "connecting")) }
    }

    /** Two refreshes of one host: the first ending must not drop the second's claim on it. */
    @Test
    fun twoRefreshesOfOneHostHoldTheMarkIndependently() = withHosts(fixture("Watched")) {
        drainStartupProbe()
        val id = ids[0]
        val aCalls = transport.calls.size
        repository.updateReachability(id, "online", 5)
        val aJob = withContext(main) { model.refreshServer(id) }
        awaitTrue { row(id).status == "connecting" }
        awaitTrue { transport.calls.size > aCalls }
        val stampA = withContext(main) { model.lastTelemetryStartMs }
        awaitTrue { System.currentTimeMillis() > stampA }
        val bJob = withContext(main) { model.refreshServer(id) }
        awaitTrue { withContext(main) { model.lastTelemetryStartMs } > stampA }
        transport.calls[aCalls].answer.complete(UNREACHABLE)
        awaitTrue { transport.calls.size > aCalls + 1 }
        aJob.join()
        assertEquals("connecting", row(id).status)
        assertTrue("B still checking keeps the host pickable after A ended", model.isPickableHost(row(id)))
        transport.calls[aCalls + 1].answer.complete(UNREACHABLE)
        bJob.join()
        assertFalse("The mark is gone once B ended", model.isPickableHost(row(id).copy(status = "connecting")))
    }

    /** Cancelling one pull must not drop the mark of a pull still checking the host. */
    @Test
    fun cancellingOnePullLeavesTheOtherPullsMarkAlone() = withHosts(fixture("Watched")) {
        drainStartupProbe()
        val id = ids[0]
        val aCalls = transport.calls.size
        repository.updateReachability(id, "online", 5)
        val aJob = withContext(main) { model.refreshAllServers() }
        awaitTrue { row(id).status == "connecting" }
        awaitTrue { transport.calls.size > aCalls }
        val stampA = withContext(main) { model.lastTelemetryStartMs }
        awaitTrue { System.currentTimeMillis() > stampA }
        val bJob = withContext(main) { model.refreshAllServers() }
        awaitTrue { withContext(main) { model.lastTelemetryStartMs } > stampA }
        bJob.cancel()
        bJob.join()
        assertEquals("connecting", row(id).status)
        assertTrue("A still checking keeps the host pickable after B was cancelled", model.isPickableHost(row(id)))
        transport.calls[aCalls].answer.complete(UNREACHABLE)
        aJob.join()
        assertFalse("The mark is gone once A ended", model.isPickableHost(row(id).copy(status = "connecting")))
    }

    /** One refresh alone holds the mark while it checks and releases it at its end, as before. */
    @Test
    fun oneRefreshAloneReleasesItsMarkAtItsEnd() = withHosts(fixture("Watched")) {
        drainStartupProbe()
        val id = ids[0]
        val calls = transport.calls.size
        repository.updateReachability(id, "online", 5)
        val job = withContext(main) { model.refreshServer(id) }
        awaitTrue { row(id).status == "connecting" }
        awaitTrue { transport.calls.size > calls }
        assertTrue("The host being checked stays pickable", model.isPickableHost(row(id)))
        transport.calls[calls].answer.complete(UNREACHABLE)
        job.join()
        assertFalse("The mark is gone at the refresh's end", model.isPickableHost(row(id).copy(status = "connecting")))
    }

    /** It wrote "connecting" over a host just found online, which took it off Monitor's list. */
    @Test
    fun aCheckLaunchedWhileTheHostWasOfflineLeavesItOnline() = withHosts(fixture("Watched", autoRefresh = false)) {
        launchACheckAndFindTheHostOnlineBeforeItRuns()
        assertEquals("online", row(ids[0]).status)
    }

    @Test
    fun cancellingThatCheckLeavesTheHostOnlineWithItsLatestLatency() = withHosts(fixture("Watched", autoRefresh = false)) {
        launchACheckAndFindTheHostOnlineBeforeItRuns()
        cancelAutomaticChecks()
        awaitTheProbeLock()
        assertEquals("online", row(ids[0]).status)
        assertTrue("the latency measured last is gone", row(ids[0]).lastLatency > 0)
    }

    /** With the app in the background a pull launches its checks itself, with the hosts as they were before it. */
    @Test
    fun aRefreshCancelledInTheBackgroundLeavesAnOnlineHostOnline() = withHosts(fixture("Watched")) {
        findOnline()
        cancelAutomaticChecks()
        val before = row(ids[0])
        withContext(main) { model.refreshAllServers() }
        awaitTrue { transport.calls.size == 3 }
        assertEquals("connecting", row(ids[0]).status)
        cancelAutomaticChecks()
        awaitTheProbeLock()
        assertEquals("online" to before.lastLatency, row(ids[0]).run { status to lastLatency })
    }

    /** With the app open the poll loop launches them, with hosts that already say "connecting". */
    @Test
    fun aRefreshCancelledInThePollLoopLeavesAnOnlineHostOnline() = withHosts(fixture("Watched")) {
        findOnline()
        withContext(main) { model.refreshAllServers() }
        awaitTrue { transport.calls.size == 3 }
        assertEquals("connecting", row(ids[0]).status)
        cancelAutomaticChecks()
        awaitTheProbeLock()
        assertEquals("online", row(ids[0]).status)
    }

    /**
     * Stops the automatic checks and answers whichever gated probe is holding the host's probe
     * lock (the startup one, or the drain check queued behind it), leaving the lock free.
     */
    private suspend fun Harness.drainStartupProbe() {
        val id = ids[0]
        cancelAutomaticChecks()
        val drain = withContext(main) { model.refreshServer(id, markChecking = false) }
        awaitTrue { transport.calls.size >= 1 }
        transport.calls[0].answer.complete(UNREACHABLE)
        awaitTrue { transport.calls.size >= 2 || drain.isCompleted }
        if (!drain.isCompleted) {
            transport.calls[1].answer.complete(UNREACHABLE)
            drain.join()
        }
    }

    /** The host's startup check and one by hand find it online; the second runs once the first is over. */
    private suspend fun Harness.findOnline() {
        awaitTrue { transport.calls.size == 1 }
        answerOnline(transport.calls[0])
        awaitTheProbeLock()
        answerOnline(transport.calls[1])
        assertEquals("online", row(ids[0]).status)
    }

    /** Answers [call] after a while, so its latency is not 0, and waits until that check has its verdict. */
    private suspend fun Harness.answerOnline(call: GatedTransport.Call) {
        val checkedBefore = withContext(main) { model.lastCheckedAt[ids[0]] }
        delay(20)
        call.answer.complete(LOGIN_REFUSED)
        waitWhileOnMain(main, 10_000) { model.lastCheckedAt[ids[0]] == checkedBefore }
    }

    /**
     * One check of the host holds its probe lock. A pull launches a second one, which reads the host
     * as offline and waits for the lock; then the first finds the host online. Returns with the
     * second check at the host.
     */
    private suspend fun Harness.launchACheckAndFindTheHostOnlineBeforeItRuns() {
        val id = ids[0]
        cancelAutomaticChecks()
        withContext(main) { model.refreshServer(id) }
        awaitTrue { transport.calls.size == 1 }
        repository.updateAutoRefresh(id, true)
        repository.updateReachability(id, "offline", 0)
        // The pull reads the row before it marks it as being checked.
        withContext(main) { model.refreshAllServers() }
        awaitTrue { row(id).status == "connecting" }
        answerOnline(transport.calls[0])
        awaitTrue { transport.calls.size == 2 }
    }

    /** What sending the app to the background does, also when it is there already. */
    private fun Harness.cancelAutomaticChecks() {
        model.setTelemetryProbingStopped(false)
        model.setTelemetryProbingStopped(true)
    }

    /** Waits until the cancelled check has put its status back: only then can the user's own check reach the host. */
    private suspend fun Harness.awaitTheProbeLock() {
        val calls = transport.calls.size
        withContext(main) { model.refreshServer(ids[0], markChecking = false) }
        awaitTrue { transport.calls.size > calls }
    }

    private class Harness(
        val model: AppViewModel,
        val repository: AppRepository,
        val transport: GatedTransport,
        val main: ExecutorCoroutineDispatcher,
        val ids: List<Int>,
    ) {
        suspend fun row(id: Int): ServerEntity = checkNotNull(repository.getServerById(id))
    }

    /** Behind a proxy, so its checks open no socket of their own and go only through the fake transport. */
    private fun fixture(name: String, autoRefresh: Boolean = true) = ServerEntity(
        name = name, host = "${name.lowercase()}.invalid", username = "fixture", autoRefresh = autoRefresh,
        proxyType = "http", proxyHost = "fixture-proxy.invalid", proxyPort = 8080,
    )

    private fun withHosts(vararg hosts: ServerEntity, body: suspend Harness.() -> Unit) = runBlocking {
        val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        Dispatchers.setMain(main)
        val store = ViewModelStore()
        val transport = GatedTransport()
        try {
            TerminalSessionManager.clearAll()
            val application = ApplicationProvider.getApplicationContext<Application>()
            val db = AppDatabase.getDatabase(application)
            withContext(Dispatchers.IO) { db.clearAllTables() }
            val repository = AppRepository(db)
            val ids = hosts.map { repository.insertServer(it).toInt() }
            val model = withContext(main) { AppViewModel(application, transport) }
            store.put("test", model)
            Harness(model, repository, transport, main, ids).body()
        } finally {
            transport.answerAll(UNREACHABLE)
            try {
                clearViewModelsAndAwaitTerminalJobs(store, main)
            } finally {
                Dispatchers.resetMain()
                main.close()
            }
        }
    }

    private suspend fun awaitTrue(condition: suspend () -> Boolean) = withTimeout(10_000) {
        while (!condition()) delay(10)
    }

    /** A check's first command waits until the test answers it; any other command answers nothing. */
    private class GatedTransport : SshTransport {
        class Call { val answer = CompletableDeferred<String>() }

        val calls = CopyOnWriteArrayList<Call>()
        private var answerToAll: String? = null

        /** Answers every check, those still to come too. */
        fun answerAll(text: String) {
            synchronized(this) { answerToAll = text }
            calls.forEach { it.answer.complete(text) }
        }

        override suspend fun exec(creds: SshCredentials, command: String, stdin: String?): String {
            if (command != RemoteCommands.OS_PROBE) return ""
            val call = Call()
            synchronized(this) { answerToAll?.let(call.answer::complete) ?: calls.add(call) }
            return call.answer.await()
        }

        override suspend fun execStream(
            creds: SshCredentials,
            command: String,
            stdin: String?,
            onChunk: suspend (String) -> Unit,
        ): String = exec(creds, command, stdin)

        override suspend fun testConnection(creds: SshCredentials): String? = "connect timed out"

        override suspend fun openShell(
            creds: SshCredentials,
            cols: Int,
            rows: Int,
            onPhaseChange: ((String) -> Unit)?,
        ): TerminalSession = error("No shell is opened in these tests")
    }

    private companion object {
        /** The host cannot be reached: offline. */
        const val UNREACHABLE = "SSH Error: connect timed out"

        /** The host answered and refused the login: online, after one command. */
        const val LOGIN_REFUSED = "SSH Error: Auth fail"
    }
}
