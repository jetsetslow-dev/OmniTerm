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
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.Executors

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class TelemetryReliabilityRobolectricTest {
    @Test
    fun emptyMetricsCannotAdvertisePerfectHealth() = checkTelemetry(initialReply = "") { model, repo, id, _ ->
        val row = checkNotNull(repo.getServerById(id))
        assertTrue("Health must be unavailable until metrics are verified; got ${row.healthScore}", row.healthScore < 0)
        assertNull("Empty command output is not a current sample", model.hostMetricsById[id])
        assertTrue("Missing readings must not enter retained history", repo.getMetricsForServer(id).isEmpty())
    }

    @Test
    fun failedMetricsInvalidateThePreviousGreenScore() = checkTelemetry(initialReply = validMetrics) { model, repo, id, ssh ->
        assertTrue(checkNotNull(repo.getServerById(id)).healthScore >= 0)
        // Telemetry writes coalesce (flush at 32 samples or one interval old): drive
        // refreshes until the first samples actually persist, as production would.
        withTimeout(10_000) {
            while (repo.getMetricsForServer(id).isEmpty()) {
                withContext(Dispatchers.Main) { model.refreshServer(id) }
                delay(20)
            }
        }
        ssh.reply = "SSH Error: command timed out"
        withContext(Dispatchers.Main) { model.refreshServer(id) }
        withTimeout(5_000) { ssh.failedMetrics.await() }
        withTimeout(5_000) {
            while (repo.getServerById(id)?.status != "online") delay(10)
        }
        val row = checkNotNull(repo.getServerById(id))
        assertTrue("A failed refresh must invalidate current health; got ${row.healthScore}", row.healthScore < 0)
        assertNull("The previous sample cannot remain current after failure", model.hostMetricsById[id])
        assertTrue("Historical readings must still be retained", repo.getMetricsForServer(id).isNotEmpty())
    }

    private fun checkTelemetry(
        initialReply: String,
        telemetryIntervalSeconds: Int? = null,
        check: suspend (AppViewModel, AppRepository, Int, MetricsTransport) -> Unit,
    ) = runBlocking {
        // Production database and probes use IO; keep these integration checks in bounded real time.
        val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        Dispatchers.setMain(main)
        val store = ViewModelStore()
        try {
            TerminalSessionManager.clearAll()
            val application = ApplicationProvider.getApplicationContext<Application>()
            val repository = AppRepository(AppDatabase.getDatabase(application))
            val id = repository.insertServer(ServerEntity(
                name = "Telemetry reliability fixture", host = "telemetry-fixture.invalid", username = "fixture",
                // The fake SSH route is authoritative; this test must not open a real TCP socket.
                // A complete proxy (host and port), so credential building accepts the fixture.
                proxyType = "http", proxyHost = "fixture-proxy.invalid", proxyPort = 8080,
            )).toInt()
            if (telemetryIntervalSeconds != null) {
                repository.insertSetting("telemetry_interval", telemetryIntervalSeconds.toString())
            }
            val transport = MetricsTransport(initialReply)
            val model = withContext(main) { AppViewModel(application, transport) }
            store.put("test", model)
            waitWhileOnMain(main, 10_000) { !model.probedServerIds.containsKey(id) }
            if (telemetryIntervalSeconds != null) {
                waitWhileOnMain(main, 10_000) { model.telemetryIntervalMs != telemetryIntervalSeconds * 1_000L }
            }
            check(model, repository, id, transport)
        } finally {
            try {
                clearViewModelsAndAwaitTerminalJobs(store, main)
            } finally {
                Dispatchers.resetMain()
                main.close()
            }
        }
    }

    @Test
    fun stoppedActivityPausesProbingAndStartResumesIt() = checkTelemetry(
        initialReply = validMetrics,
        telemetryIntervalSeconds = 5,
    ) { model, _, id, ssh ->
        // A second automatic probe proves the loop is cycling at the short interval.
        withTimeout(20_000) { while (ssh.metricsExecs.get() < 2) delay(10) }

        // Backgrounded: no automatic probe runs across a whole interval.
        model.setTelemetryProbingStopped(true)
        delay(500)
        val stoppedAt = ssh.metricsExecs.get()
        delay(6_000)
        assertTrue(
            "Stopped must launch no probes; metrics execs went $stoppedAt -> ${ssh.metricsExecs.get()}",
            ssh.metricsExecs.get() == stoppedAt,
        )

        // Manual refresh is user work, not the automatic loop: it still probes while stopped.
        withContext(Dispatchers.Main) { model.refreshServer(id) }
        withTimeout(10_000) { while (ssh.metricsExecs.get() <= stoppedAt) delay(10) }

        // Started again: the stopped loop wakes on the flip instead of waiting out its
        // interval, so a probe lands at once. (How many execs a cycle makes depends on how
        // many fixture servers earlier tests left in the shared database, so cadence counts
        // are not asserted; the single polling job is what keeps this to one loop.)
        val resumedFrom = ssh.metricsExecs.get()
        val flipAt = System.nanoTime()
        model.setTelemetryProbingStopped(false)
        withTimeout(10_000) { while (ssh.metricsExecs.get() <= resumedFrom) delay(10) }
        val resumeMs = (System.nanoTime() - flipAt) / 1_000_000
        assertTrue("Resume must probe promptly after the flip; took ${resumeMs}ms", resumeMs < 3_000)
    }

    private class MetricsTransport(@Volatile var reply: String) : SshTransport {
        val failedMetrics = CompletableDeferred<Unit>()
        /** Metrics execs only (the OS probe is not a telemetry sample): one per completed probe route. */
        val metricsExecs = java.util.concurrent.atomic.AtomicInteger(0)
        override suspend fun exec(creds: SshCredentials, command: String, stdin: String?): String {
            if (command == RemoteCommands.OS_PROBE) return "Linux"
            metricsExecs.incrementAndGet()
            val result = reply
            if (result.startsWith("SSH Error")) failedMetrics.complete(Unit)
            return result
        }
        override suspend fun execStream(creds: SshCredentials, command: String, stdin: String?, onChunk: suspend (String) -> Unit): String = exec(creds, command, stdin)
        override suspend fun testConnection(creds: SshCredentials): String? = null
        override suspend fun openShell(creds: SshCredentials, cols: Int, rows: Int, onPhaseChange: ((String) -> Unit)?): TerminalSession = error("No terminal is needed for telemetry")
    }

    companion object {
        private const val validMetrics = "@OS\nLinux\n@CPU\n%Cpu(s): 100.0 id\n@MEM\nMem: 1000 200 800 0 0 800\n@DISK\n/dev/sda 1000 100 900 10% /\n@DISKS\nFilesystem 1K-blocks Used Available Use% Mounted on\n/dev/sda 1000 100 900 10% /\n"
    }
}
