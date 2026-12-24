package com.jetsetslow.omniterm

import android.app.Application
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.MetricHistoryEntity
import com.jetsetslow.omniterm.data.RemoteCommands
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.data.ssh.SshCredentials
import com.jetsetslow.omniterm.data.ssh.SshTransport
import com.jetsetslow.omniterm.data.ssh.TerminalSession
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.TerminalSessionManager
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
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

    @Test
    fun theFirstPruneUsesTheStoredRetentionNotTheStartupDefault(): Unit {
        val oldTimestamp = System.currentTimeMillis() - 10 * 24 * 60 * 60 * 1000L
        val expiredTimestamp = System.currentTimeMillis() - 40 * 24 * 60 * 60 * 1000L
        checkTelemetry(
            initialReply = validMetrics,
            telemetryIntervalSeconds = 5,
            seed = { repo, id ->
                repo.insertSetting("metrics_retention", "30")
                for (timestamp in listOf(oldTimestamp, expiredTimestamp)) {
                    repo.insertMetric(
                        MetricHistoryEntity(
                            serverId = id,
                            timestamp = timestamp,
                            cpuUsage = 10f,
                            ramUsage = 20f,
                            diskUsage = 30f,
                            latency = 5,
                            networkIn = 0f,
                            networkOut = 0f,
                        ),
                    )
                }
            },
        ) { model, repo, id, _ ->
            try {
                // The 40-day row is past any retention, so its removal proves the first prune ran.
                withTimeout(10_000) {
                    while (repo.getMetricsForServer(id).any { it.timestamp == expiredTimestamp }) delay(20)
                }
                assertTrue(
                    "10-day-old history survives a 30-day retention",
                    repo.getMetricsForServer(id).any { it.timestamp == oldTimestamp },
                )
            } finally {
                // The shared database keeps this fixture host for later tests in the class
                // (their probes key on its host name): take this test's row and retention out.
                model.setTelemetryProbingStopped(true)
                repo.deleteServerAndDependents(id)
                repo.deleteSetting("metrics_retention")
            }
        }
    }

    @Test
    fun stoppingProbingFlushesBufferedSamplesAndBumpsTheirRevision() = checkTelemetry(
        initialReply = validMetrics,
        telemetryIntervalSeconds = 5,
    ) { model, repo, id, _ ->
        try {
            waitWhileOnMain(harnessMain, 10_000) { model.hostMetricsById[id] == null }
            assertTrue("coalesced: the sample is buffered, not yet stored", repo.getMetricsForServer(id).isEmpty())
            val revisionBefore = model.metricHistoryRevision(id)

            model.setTelemetryProbingStopped(true)

            withTimeout(10_000) { while (repo.getMetricsForServer(id).isEmpty()) delay(20) }
            // The revision follows the stored sample, so the sample can be seen first.
            waitWhileOnMain(harnessMain, 10_000) { model.metricHistoryRevision(id) <= revisionBefore }
        } finally {
            model.setTelemetryProbingStopped(true)
            repo.deleteServerAndDependents(id)
        }
    }

    @Test
    fun aDeletedHostsBufferedSampleNeverLandsAsAnOrphan() = checkTelemetry(
        initialReply = validMetrics,
        telemetryIntervalSeconds = 5,
    ) { model, repo, id, _ ->
        var otherId: Int? = null
        try {
            waitWhileOnMain(harnessMain, 10_000) { model.hostMetricsById[id] == null }
            val server = checkNotNull(repo.getServerById(id))
            withContext(Dispatchers.Main) { model.deleteServer(server) }
            withTimeout(10_000) { while (repo.getServerById(id) != null) delay(20) }

            otherId = repo.insertServer(
                ServerEntity(
                    name = "Flush trigger", host = "flush-trigger.invalid", username = "fixture",
                    proxyType = "http", proxyHost = "fixture-proxy.invalid", proxyPort = 8080,
                ),
            ).toInt()
            val triggerId = otherId
            // Past one interval from the deleted host's buffered sample, so the next sample
            // flushes the whole pending batch, whatever is still in it.
            delay(6_000)
            withContext(Dispatchers.Main) { model.refreshServer(triggerId) }
            withTimeout(10_000) { while (repo.getMetricsForServer(triggerId).isEmpty()) delay(20) }
            delay(500)
            assertTrue(
                "no metric rows remain for the deleted host",
                repo.getMetricsForServer(id).isEmpty(),
            )
        } finally {
            model.setTelemetryProbingStopped(true)
            repo.deleteServerAndDependents(id)
            otherId?.let { repo.deleteServerAndDependents(it) }
        }
    }

    /**
     * A successful sample schedules a metrics-expiry job (max(3x interval, 30s) out). A
     * failing probe in between invalidates health with the real reason; the pending job
     * must not later overwrite it with "Metrics are stale". Probing is then stopped, so
     * nothing but that job could change the message during the wait.
     */
    @Test
    fun aFailureReasonIsNotOverwrittenByTheMetricsExpiryJob() = checkTelemetry(
        initialReply = validMetrics,
        telemetryIntervalSeconds = 5,
    ) { model, repo, id, ssh ->
        try {
            waitWhileOnMain(harnessMain, 15_000) { model.hostMetricsById[id] == null }
            ssh.reply = "SSH Error: command timed out"
            withContext(Dispatchers.Main) { model.refreshServer(id) }
            withTimeout(10_000) { ssh.failedMetrics.await() }
            waitWhileOnMain(harnessMain, 10_000) { model.metricsErrorsById[id] == null }
            val original = checkNotNull(model.metricsErrorsById[id])
            model.setTelemetryProbingStopped(true)

            delay(34_000)

            assertEquals(original, model.metricsErrorsById[id])
        } finally {
            model.setTelemetryProbingStopped(true)
            repo.deleteServerAndDependents(id)
        }
    }

    /** The running harness's store and Main dispatcher, set by [checkTelemetry]. */
    private lateinit var harnessStore: ViewModelStore
    private lateinit var harnessMain: CoroutineDispatcher

    @Test
    fun clearingTheViewModelFlushesBufferedSamples() = checkTelemetry(
        initialReply = validMetrics,
        telemetryIntervalSeconds = 5,
    ) { model, repo, id, _ ->
        try {
            waitWhileOnMain(harnessMain, 10_000) { model.hostMetricsById[id] == null }
            assertTrue("coalesced: the sample is buffered, not yet stored", repo.getMetricsForServer(id).isEmpty())

            clearViewModelsAndAwaitTerminalJobs(harnessStore, harnessMain)

            withTimeout(10_000) { while (repo.getMetricsForServer(id).isEmpty()) delay(20) }
        } finally {
            model.setTelemetryProbingStopped(true)
            repo.deleteServerAndDependents(id)
        }
    }

    private fun checkTelemetry(
        initialReply: String,
        telemetryIntervalSeconds: Int? = null,
        seed: suspend (AppRepository, Int) -> Unit = { _, _ -> },
        check: suspend (AppViewModel, AppRepository, Int, MetricsTransport) -> Unit,
    ) = runBlocking {
        // Production database and probes use IO; keep these integration checks in bounded real time.
        val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        Dispatchers.setMain(main)
        val store = ViewModelStore()
        val application = ApplicationProvider.getApplicationContext<Application>()
        val repository = AppRepository(AppDatabase.getDatabase(application))
        var id = -1
        harnessStore = store
        harnessMain = main
        try {
            TerminalSessionManager.clearAll()
            id = repository.insertServer(ServerEntity(
                name = "Telemetry reliability fixture", host = "telemetry-fixture.invalid", username = "fixture",
                // The fake SSH route is authoritative; this test must not open a real TCP socket.
                // A complete proxy (host and port), so credential building accepts the fixture.
                proxyType = "http", proxyHost = "fixture-proxy.invalid", proxyPort = 8080,
            )).toInt()
            if (telemetryIntervalSeconds != null) {
                repository.insertSetting("telemetry_interval", telemetryIntervalSeconds.toString())
            }
            seed(repository, id)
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
                // The fork's database is shared: a fixture left behind is probed by the next
                // test's model under the same hostname, moving its per-host counters.
                if (id >= 0) repository.getServerById(id)?.let { repository.deleteServer(it) }
                if (telemetryIntervalSeconds != null) repository.deleteSetting("telemetry_interval")
                Dispatchers.resetMain()
                main.close()
            }
        }
    }

    @Test
    fun theFixtureServerAndIntervalSettingAreRemovedAfterEachCheck() {
        var fixtureId = -1
        checkTelemetry(initialReply = validMetrics, telemetryIntervalSeconds = 5) { _, repo, id, _ ->
            fixtureId = id
            assertTrue(repo.getServerById(id) != null)
            assertEquals("5", repo.getSetting("telemetry_interval"))
        }
        val application = ApplicationProvider.getApplicationContext<Application>()
        runBlocking {
            val repository = AppRepository(AppDatabase.getDatabase(application))
            assertNull("the harness must not leave its fixture server for later tests", repository.getServerById(fixtureId))
            assertNull("nor the interval it set", repository.getSetting("telemetry_interval"))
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

    @Test
    fun turningAutoRefreshOffAtRuntimeStopsSamplesUntilTheUserRefreshes() = checkTelemetry(
        initialReply = validMetrics,
        telemetryIntervalSeconds = 5,
    ) { model, repo, id, ssh ->
        // This host has been sampled by the poll loop (the harness waited for its first probe).
        val host = "telemetry-fixture.invalid"
        withTimeout(20_000) { while (ssh.metricsExecsFor(host) < 1) delay(20) }

        withContext(Dispatchers.Main) { model.setAutoRefresh(id, false) }
        withTimeout(10_000) { while (repo.getServerById(id)?.autoRefresh != false) delay(20) }
        val turnedOffAt = System.currentTimeMillis()
        // Let any probe already in flight land where it may, then pin the counters: from here
        // the automatic loop must not reach this host again, across several cycles. A sample
        // taken before the turn-off may still flush from the coalescing buffer after it, but
        // its timestamp is its sampling time, so nothing newer than the turn-off may appear.
        delay(1_000)
        val execsAtOff = ssh.metricsExecsFor(host)
        delay(11_000)
        assertTrue(
            "an auto-refresh-off host is not probed by itself; metrics execs went $execsAtOff -> ${ssh.metricsExecsFor(host)}",
            ssh.metricsExecsFor(host) == execsAtOff,
        )
        assertTrue(
            "and stores no sample taken after the turn-off (latest is ${repo.latestMetric(id)?.timestamp}, turned off at $turnedOffAt)",
            (repo.latestMetric(id)?.timestamp ?: 0L) <= turnedOffAt,
        )

        // The user's own refresh still reaches it and records a sample (alerts stay gated there).
        withContext(Dispatchers.Main) { model.refreshServer(id) }
        withTimeout(10_000) { while (ssh.metricsExecsFor(host) <= execsAtOff) delay(20) }
    }

    @Test
    fun aProbeInFlightWhenAutoRefreshTurnsOffStoresNoSample() = checkTelemetry(
        initialReply = validMetrics,
        telemetryIntervalSeconds = 5,
    ) { model, repo, id, ssh ->
        // Hold this host's next OS probe on a latch (a blocking exec, as JSch's is): the toggle
        // cannot interrupt the thread, so the probe completes after the host was turned off.
        val host = "telemetry-fixture.invalid"
        val gate = java.util.concurrent.CountDownLatch(1)
        val entered = java.util.concurrent.CountDownLatch(1)
        ssh.osProbeGate = gate
        ssh.osProbeEntered = entered
        try {
            // The poll loop's next cycle reaches the gate (the first probe already completed
            // before the gate was set).
            withTimeout(20_000) { while (entered.count > 0) delay(20) }
            withContext(Dispatchers.Main) { model.setAutoRefresh(id, false) }
            withTimeout(10_000) { while (repo.getServerById(id)?.autoRefresh != false) delay(20) }
            val turnedOffAt = System.currentTimeMillis()
            val execsAtOff = ssh.metricsExecsFor(host)
            gate.countDown()
            delay(3_000)
            assertTrue(
                "the in-flight automatic probe sent no metrics command after the turn-off",
                ssh.metricsExecsFor(host) == execsAtOff,
            )
            assertTrue(
                "and stored no sample taken after the turn-off (latest is ${repo.latestMetric(id)?.timestamp})",
                (repo.latestMetric(id)?.timestamp ?: 0L) <= turnedOffAt,
            )
        } finally {
            gate.countDown()
            ssh.osProbeGate = null
            ssh.osProbeEntered = null
        }
    }

    private class MetricsTransport(@Volatile var reply: String) : SshTransport {
        val failedMetrics = CompletableDeferred<Unit>()
        /** Metrics execs only (the OS probe is not a telemetry sample): one per completed probe route. */
        val metricsExecs = java.util.concurrent.atomic.AtomicInteger(0)
        private val metricsExecsByHost = java.util.concurrent.ConcurrentHashMap<String, java.util.concurrent.atomic.AtomicInteger>()
        /** When set, this host's OS probe blocks on it (signalling [osProbeEntered] first). */
        @Volatile var osProbeGate: java.util.concurrent.CountDownLatch? = null
        @Volatile var osProbeEntered: java.util.concurrent.CountDownLatch? = null

        fun metricsExecsFor(host: String): Int = metricsExecsByHost[host]?.get() ?: 0

        override suspend fun exec(creds: SshCredentials, command: String, stdin: String?): String {
            if (command == RemoteCommands.OS_PROBE) {
                // Awaited on this thread, not cooperatively: cancellation of the calling job
                // cannot stop the wait, exactly as a blocking socket read behaves.
                if (creds.host == "telemetry-fixture.invalid") {
                    osProbeEntered?.countDown()
                    osProbeGate?.await(30, java.util.concurrent.TimeUnit.SECONDS)
                }
                return "Linux"
            }
            metricsExecs.incrementAndGet()
            metricsExecsByHost.computeIfAbsent(creds.host) { java.util.concurrent.atomic.AtomicInteger(0) }.incrementAndGet()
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
