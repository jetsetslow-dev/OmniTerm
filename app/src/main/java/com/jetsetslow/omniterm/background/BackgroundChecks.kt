package com.jetsetslow.omniterm.background

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.os.Build
import android.util.Log
import com.jetsetslow.omniterm.CrashGuard
import com.jetsetslow.omniterm.automation.AutomationJobs
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.HEALTH_SCORE_UNKNOWN
import com.jetsetslow.omniterm.data.HealthScoringConfig
import com.jetsetslow.omniterm.data.HostCredentials
import com.jetsetslow.omniterm.data.RemoteCommands
import com.jetsetslow.omniterm.data.RemoteParsers
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.data.build
import com.jetsetslow.omniterm.data.historyRow
import com.jetsetslow.omniterm.data.ssh.JschSshTransport
import com.jetsetslow.omniterm.data.ssh.SshHostKeyTrust
import com.jetsetslow.omniterm.data.ssh.SshTransport
import com.jetsetslow.omniterm.ui.SshConnectionFailure
import com.jetsetslow.omniterm.ui.classifySshConnectionFailure
import com.jetsetslow.omniterm.ui.sshFailureProvesEndpointUnreachable
import com.jetsetslow.omniterm.ui.widget.OmniTermWidgetUpdater
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/**
 * The opt-in periodic check: off unless the user turned it on in Settings after the battery
 * warning. One round runs the same host-metrics probe the open app's telemetry loop runs (the
 * same commands and parsers) over an exec-only SSH connection, and stores what the widget and
 * the metrics history read. Alert rules are not evaluated here; they stay with the open app.
 *
 * The job is Android's own [JobScheduler] one, not WorkManager: WorkManager is only a
 * transitive runtime dependency of Glance here, and declaring it directly would need
 * dependency-verification metadata for its legacy transitive POMs. JobScheduler is the
 * scheduler WorkManager itself uses on this API range, with the same 15-minute periodic
 * minimum, Doze deferral and network constraint.
 */
object BackgroundChecks {
    const val SETTING_KEY = "background_checks"

    /** The app's own periodic job id, stable so re-arming replaces it rather than stacking. */
    const val JOB_ID = 0x4F_4D_10_00

    /** Android's own floor for periodic jobs; asking for less is silently raised to it. */
    const val PERIOD_MINUTES = 15L

    /** How many hosts one round checks at the same time. */
    private const val PARALLEL_HOSTS = 4

    /** Only the explicit "true" is on: a fresh install and an upgrade (no row) read as off. */
    fun isEnabled(stored: String?): Boolean = stored == "true"

    /**
     * What to store when the switch moves. Turning it on needs the battery warning confirmed
     * first, so an unconfirmed enable stores nothing and it stays off; turning it off always saves.
     */
    fun storedValue(enabled: Boolean, warningConfirmed: Boolean): String? = when {
        !enabled -> "false"
        warningConfirmed -> "true"
        else -> null
    }

    /** Arms the periodic job once; Android's 15-minute minimum, Doze and battery saver still apply. */
    fun ensureScheduled(context: Context) {
        val scheduler = context.getSystemService(JobScheduler::class.java) ?: return
        // Scheduling again would replace the pending job and restart its period, so an app opened
        // often would keep postponing it; it is only armed when missing.
        if (scheduler.getPendingJob(JOB_ID) != null) return
        val job = JobInfo.Builder(JOB_ID, ComponentName(context, BackgroundCheckJobService::class.java))
            .setPeriodic(TimeUnit.MINUTES.toMillis(PERIOD_MINUTES))
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
            // Survives a restart, as the fleet schedules' jobs do (RECEIVE_BOOT_COMPLETED).
            .setPersisted(true)
        // The warning promises it spares a low battery; Android holds the job until it is not low.
        // Android 7 has no such constraint; its battery saver still delays the job.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) job.setRequiresBatteryNotLow(true)
        scheduler.schedule(job.build())
    }

    fun cancel(context: Context) {
        context.getSystemService(JobScheduler::class.java)?.cancel(JOB_ID)
    }

    /**
     * One background round over every host that is checked automatically. False when it did
     * nothing because the setting is off (the job's own gate, so a stale queued job is harmless).
     * One host failing does not stop the others; a cancelled round is still propagated.
     */
    suspend fun runOnce(
        context: Context,
        repository: AppRepository,
        transport: SshTransport,
    ): Boolean {
        if (!isEnabled(repository.getSetting(SETTING_KEY))) return false
        val hosts = repository.getAllServers().filter { it.autoRefresh }
        checkHosts(context, repository, transport, hosts)
        if (hosts.isNotEmpty()) OmniTermWidgetUpdater.updateAllLogged(context)
        return true
    }

    /**
     * Checks [hosts], [PARALLEL_HOSTS] at a time so one that does not answer does not hold up the
     * others, and calls [onChecked] after each one that got a result.
     */
    suspend fun checkHosts(
        context: Context,
        repository: AppRepository,
        transport: SshTransport,
        hosts: List<ServerEntity>,
        onChecked: suspend (ServerEntity) -> Unit = {},
    ) {
        // The same pinned-key store (TOFU) the interactive sessions use. A job may start the
        // process with no screen open, and nobody is there to approve an unknown key: an unpinned
        // host fails closed, never trusted silently.
        SshHostKeyTrust.init(context)
        val permits = Semaphore(PARALLEL_HOSTS)
        coroutineScope {
            for (srv in hosts) launch {
                permits.withPermit {
                    try {
                        checkHost(repository, transport, srv)
                        HostCheckTimes.record(context, srv.id)
                        onChecked(srv)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.w("OmniTermBackground", "Background check of \"${srv.name}\" failed", e)
                    }
                }
            }
        }
    }

    /** The metrics probe for one host, followed by the same writes the app makes for its reading. */
    private suspend fun checkHost(repository: AppRepository, transport: SshTransport, srv: ServerEntity) {
        // The OS probe is the one command sent as written: the login shell must read it.
        val osProbe = transport.exec(HostCredentials.build(repository, srv, posixShell = false), RemoteCommands.OS_PROBE)
        val osFailure = osProbe.takeIf { it.startsWith("SSH Error") }?.let(::classifySshConnectionFailure)
        // Nothing is reachable through a dead route (or tunnel): one attempt says it, not two.
        if (osFailure != null && sshFailureProvesEndpointUnreachable(osFailure)) {
            return recordFailure(repository, srv, osFailure, latency = 0)
        }
        val os = RemoteCommands.normaliseOs(osProbe)
        // Once the OS is known, a Unix host runs the app's own commands through `sh` (its login
        // shell may be csh or fish); Windows keeps its own shell.
        val creds = HostCredentials.build(repository, srv, posixShell = RemoteCommands.hasUnixShell(os))
        val startedAt = System.currentTimeMillis()
        val raw = transport.exec(creds, RemoteCommands.metricsFor(os))
        val latency = (System.currentTimeMillis() - startedAt).toInt().coerceAtLeast(0)
        if (raw.startsWith("SSH Error")) {
            return recordFailure(repository, srv, classifySshConnectionFailure(raw), latency)
        }
        repository.updateAuthState(srv.id, "ok", null)
        val metrics = RemoteParsers.parseMetrics(raw, srv.name)
        if (!RemoteParsers.hasReliableHealthMetrics(raw, metrics)) {
            repository.updateHealthScore(srv.id, HEALTH_SCORE_UNKNOWN)
            repository.updateReachability(srv.id, "online", latency)
            return
        }
        val health = HealthScoringConfig.decode(repository.getSetting("health_scoring"))
            .score(metrics.cpuPercent, metrics.memPercent, metrics.diskPercent, latency)
        repository.updateConnectionState(srv.id, "online", health, latency)
        repository.insertMetrics(listOf(metrics.historyRow(srv.id, System.currentTimeMillis(), latency)))
    }

    /**
     * A host that could not be read: says why, and marks it offline only when the failure proves
     * the address or SSH listener could not be reached (an auth failure proves it answered).
     */
    private suspend fun recordFailure(
        repository: AppRepository,
        srv: ServerEntity,
        failure: SshConnectionFailure,
        latency: Int,
    ) {
        repository.updateAuthState(srv.id, "failed", failure.userMessage)
        val unreachable = sshFailureProvesEndpointUnreachable(failure)
        repository.updateReachability(srv.id, if (unreachable) "offline" else "online", if (unreachable) 0 else latency)
        repository.updateHealthScore(srv.id, HEALTH_SCORE_UNKNOWN)
    }
}

/**
 * Runs one [BackgroundChecks] round as a periodic job. The round itself re-reads the setting from
 * the database, so a job left queued after it was turned off does nothing.
 */
class BackgroundCheckJobService : JobService() {
    private val scope = CrashGuard.scope("Background checks", Dispatchers.IO)
    private val runs = ConcurrentHashMap<Int, Job>()

    override fun onStartJob(params: JobParameters): Boolean {
        runs[params.jobId] = scope.launch {
            var retry = false
            try {
                val repository = AutomationJobs.repository(applicationContext)
                val transport = JschSshTransport()
                try {
                    BackgroundChecks.runOnce(applicationContext, repository, transport)
                } finally {
                    transport.shutdown()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("OmniTermBackground", "Background checks failed", e)
                retry = true
            }
            runs.remove(params.jobId)
            jobFinished(params, retry)
        }
        return true
    }

    /** Android stopped the job: the round ends, and it runs again at the next period. */
    override fun onStopJob(params: JobParameters): Boolean {
        runs.remove(params.jobId)?.cancel()
        return true
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
