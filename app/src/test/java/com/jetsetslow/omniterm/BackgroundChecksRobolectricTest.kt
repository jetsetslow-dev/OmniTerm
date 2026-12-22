package com.jetsetslow.omniterm

import android.app.Application
import android.app.job.JobInfo
import android.app.job.JobScheduler
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.background.BackgroundChecks
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.HEALTH_SCORE_UNKNOWN
import com.jetsetslow.omniterm.data.RemoteCommands
import com.jetsetslow.omniterm.data.RemoteParsers
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.data.ssh.SshCredentials
import com.jetsetslow.omniterm.data.ssh.SshHostKeyTrust
import com.jetsetslow.omniterm.data.ssh.SshTransport
import com.jetsetslow.omniterm.data.ssh.TerminalSession
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The background check round: it does nothing while the switch is off, and when it runs it sends
 * exactly the in-app host-metrics commands and stores what the app's own parser reads.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class BackgroundChecksRobolectricTest {
    private val metricsOutput =
        "@OS\nLinux\n@CPU\n100.0 id\n@MEM\nMem: 100 20 0 0 0 80\n@DISK\n/dev/root 100 10 90 10% /\n"

    @Test
    fun doesNothingWhenOff() = runBlocking {
        val (repository, hostId) = freshRepository()
        val transport = RecordingHost("")
        assertFalse(BackgroundChecks.runOnce(application, repository, transport))
        assertTrue("no command reached any host", transport.commands.isEmpty())
        assertTrue("and nothing was stored", repository.getMetricsForServer(hostId).isEmpty())
        assertEquals(0, transport.openedShells.get())
    }

    @Test
    fun runsTheAppHostCheckAndStoresWhatItsParserReads() = runBlocking {
        val (repository, hostId) = freshRepository()
        repository.insertSetting(BackgroundChecks.SETTING_KEY, "true")
        val transport = RecordingHost(metricsOutput)
        assertTrue(BackgroundChecks.runOnce(application, repository, transport))

        // The same commands the open app's telemetry probe sends (AppViewModel.probeServerInner).
        assertEquals(listOf(RemoteCommands.OS_PROBE, RemoteCommands.metricsFor("Linux")), transport.commands)
        assertEquals("no interactive session is opened", 0, transport.openedShells.get())

        val stored = repository.latestMetric(hostId)!!
        val parsed = RemoteParsers.parseMetrics(metricsOutput, "Lab")
        assertEquals(parsed.cpuPercent, stored.cpuUsage, 0f)
        assertEquals(parsed.memPercent, stored.ramUsage, 0f)
        assertEquals(parsed.diskPercent, stored.diskUsage, 0f)
        // The row the widget's own query reads.
        val widgetRow = AppDatabase.getDatabase(application).metricHistoryDao()
            .getLatestMetricsForAllServers().single { it.serverId == hostId }
        assertEquals(stored.id, widgetRow.id)

        val host = repository.getServerById(hostId)!!
        assertEquals("online", host.status)
        assertEquals("ok", host.authStatus)
        assertTrue("a real health score was stored", host.healthScore != HEALTH_SCORE_UNKNOWN)
    }

    @Test
    fun thePeriodicJobIsFifteenMinutesAndIsCancelable() {
        val scheduler = application.getSystemService(JobScheduler::class.java)
        scheduler.cancelAll()
        BackgroundChecks.ensureScheduled(application)
        val job = scheduler.getPendingJob(BackgroundChecks.JOB_ID)!!
        assertEquals("Android's minimum period", TimeUnit.MINUTES.toMillis(15), job.intervalMillis)
        assertEquals(JobInfo.NETWORK_TYPE_ANY, job.networkType)
        assertTrue("it survives a restart", job.isPersisted)
        assertTrue("a low battery waits for the charger", job.isRequireBatteryNotLow)
        BackgroundChecks.ensureScheduled(application)
        assertEquals("arming again keeps the pending job", job, scheduler.getPendingJob(BackgroundChecks.JOB_ID))
        BackgroundChecks.cancel(application)
        assertNull(scheduler.getPendingJob(BackgroundChecks.JOB_ID))
    }

    /**
     * A job started in a fresh process, with no screen open, must have the host-key store the
     * interactive sessions use: without it every connection fails before it checks the key.
     */
    /** Android 7 has no "battery not low" constraint: turning the checks on there must not crash. */
    @Test
    @Config(sdk = [24])
    fun thePeriodicJobIsArmedOnAndroid7() {
        BackgroundChecks.ensureScheduled(application)
        val scheduler = application.getSystemService(JobScheduler::class.java)
        assertTrue(scheduler.getPendingJob(BackgroundChecks.JOB_ID)!!.isPeriodic)
        BackgroundChecks.cancel(application)
        assertNull(scheduler.getPendingJob(BackgroundChecks.JOB_ID))
    }

    @Test
    fun aRoundInAFreshProcessHasTheHostKeyStore() = runBlocking {
        val (repository, _) = freshRepository()
        repository.insertSetting(BackgroundChecks.SETTING_KEY, "true")
        SshHostKeyTrust::class.java.getDeclaredField("prefs").apply { isAccessible = true }
            .set(SshHostKeyTrust, null)
        val transport = object : SshTransport by RecordingHost(metricsOutput) {
            override suspend fun exec(creds: SshCredentials, command: String, stdin: String?): String {
                SshHostKeyTrust.repository() // what the real transport does before it dials
                return "Linux\n/bin/bash\n"
            }
        }
        assertTrue(BackgroundChecks.runOnce(application, repository, transport))
        // The check ran to the end: no host failed with "init must be called".
        assertEquals("ok", repository.getAllServers().single().authStatus)
    }

    private val application: Application get() = ApplicationProvider.getApplicationContext()

    private suspend fun freshRepository(): Pair<AppRepository, Int> {
        val db = AppDatabase.getDatabase(application)
        withContext(Dispatchers.IO) { db.clearAllTables() }
        val repository = AppRepository(db)
        val hostId = repository.insertServer(ServerEntity(name = "Lab", host = "lab.invalid", username = "fixture")).toInt()
        return repository to hostId
    }

    /** Answers as a Linux host would; records every command and any attempt at a shell. */
    private class RecordingHost(private val metricsOutput: String) : SshTransport {
        val commands = mutableListOf<String>()
        val openedShells = AtomicInteger()

        override suspend fun exec(creds: SshCredentials, command: String, stdin: String?): String {
            commands += command
            return when (command) {
                RemoteCommands.OS_PROBE -> "Linux\n/bin/bash\n"
                RemoteCommands.metricsFor("Linux") -> metricsOutput
                else -> ""
            }
        }

        override suspend fun execStream(
            creds: SshCredentials,
            command: String,
            stdin: String?,
            onChunk: suspend (String) -> Unit,
        ): String = exec(creds, command, stdin)

        override suspend fun testConnection(creds: SshCredentials): String? = null

        override suspend fun openShell(
            creds: SshCredentials,
            cols: Int,
            rows: Int,
            onPhaseChange: ((String) -> Unit)?,
        ): TerminalSession {
            openedShells.incrementAndGet()
            error("Background checks never open an interactive session")
        }
    }
}
