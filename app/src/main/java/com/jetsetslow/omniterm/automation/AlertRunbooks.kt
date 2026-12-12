package com.jetsetslow.omniterm.automation

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Context
import android.os.Build
import android.os.PersistableBundle
import com.jetsetslow.omniterm.R
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.Automation
import com.jetsetslow.omniterm.data.FleetRunHistory
import com.jetsetslow.omniterm.data.RunNotify
import com.jetsetslow.omniterm.data.UnattendedScripts
import com.jetsetslow.omniterm.data.ssh.JschSshTransport
import com.jetsetslow.omniterm.data.ssh.SshTransport
import com.jetsetslow.omniterm.ui.NotificationLinks
import com.jetsetslow.omniterm.ui.commandDangerHits
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.ConcurrentHashMap

/**
 * Runbooks an alert runs on its own: a rule the user set to run its runbook when an incident opens
 * runs it on that host, once, in the background, with nobody there to confirm it, so it refuses
 * what automation refuses. Each rule and host runs at most once every [COOLDOWN_MS], so a service
 * that keeps falling over is not restarted in a loop. The run is in Fleet's history, and the
 * incident links to it.
 *
 * Idea credit: Termix's Automations (alert-triggered runs).
 */
object AlertRunbooks {
    // Automation 0x4F4D_xxxx, schedules 0x4F4E_xxxx and 0x4F4F_xxxx; a rule and host here.
    private const val JOB_ID_BASE = 0x4F_50_00_00
    internal const val KEY_RULE = "rule"
    internal const val KEY_SERVER = "server"
    const val COOLDOWN_MS = 30 * 60_000L

    /** Setting holding each rule+host's last start, so the cooldown survives process death. */
    const val COOLDOWN_SETTING = "alert_runbook_cooldowns"

    /** What [start] did: ran, is cooling down, or Android refused the job (now surfaced). */
    enum class StartResult { STARTED, COOLDOWN, FAILED }

    /** How to tell the user a runbook could not be scheduled, as [AlertRunbookRunner]'s refusal
     *  does: the run's notification, on the alert-runs channel, linking to the alerts. */
    data class FailureNotice(val scriptName: String, val by: String, val policy: String)

    private val lastStarted = ConcurrentHashMap<Pair<Int, Int>, Long>()
    private val cooldownMutex = Mutex()

    internal fun jobId(ruleId: Int, serverId: Int) = JOB_ID_BASE + (Math.floorMod(31 * ruleId + serverId, 0x10000))

    private val realScheduleAttempt: (Context, Int, Int) -> Boolean = { context, ruleId, serverId ->
        fun builder() = JobInfo.Builder(jobId(ruleId, serverId), ComponentName(context, AlertRunbookJobService::class.java))
            .setExtras(PersistableBundle().apply { putInt(KEY_RULE, ruleId); putInt(KEY_SERVER, serverId) })
        val scheduler = context.getSystemService(JobScheduler::class.java)
        scheduler != null && runCatching {
            (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && scheduler.schedule(builder().setExpedited(true).build()) == JobScheduler.RESULT_SUCCESS) ||
                scheduler.schedule(builder().setOverrideDeadline(0).build()) == JobScheduler.RESULT_SUCCESS
        }.getOrDefault(false)
    }

    /** The scheduling step itself; tests replace it to make Android refuse the job. */
    internal var scheduleAttempt: (Context, Int, Int) -> Boolean = realScheduleAttempt

    /**
     * Starts [ruleId]'s runbook on [serverId] as soon as Android allows, unless it started there in
     * the last [COOLDOWN_MS]. The last starts are read from and written back to [repository] on
     * every call, so a process death (or a new view model) cannot reset the cooldown and run the
     * runbook again at once. A scheduling failure is [StartResult.FAILED] — and, when
     * [failureNotice] is given, reported like a run that was turned away, instead of vanishing:
     * the incident stays open, so nothing retries or tells the user.
     */
    suspend fun start(
        context: Context,
        repository: AppRepository,
        ruleId: Int,
        serverId: Int,
        failureNotice: FailureNotice? = null,
        now: Long = System.currentTimeMillis(),
    ): StartResult = cooldownMutex.withLock {
        loadPersisted(repository)
        val key = ruleId to serverId
        val last = lastStarted[key]
        if (last != null && now - last < COOLDOWN_MS) return@withLock StartResult.COOLDOWN
        if (!runCatching { scheduleAttempt(context, ruleId, serverId) }.getOrDefault(false)) {
            reportScheduleFailure(context, failureNotice)
            return@withLock StartResult.FAILED
        }
        lastStarted[key] = now
        persist(repository, now)
        StartResult.STARTED
    }

    private fun reportScheduleFailure(context: Context, notice: FailureNotice?) {
        notice ?: return
        RunNotifications(
            context, "alert-" + java.util.UUID.randomUUID(), notice.scriptName, notice.by, notice.policy,
            channel = RunNotifications.Channel.ALERT_RUNS, link = NotificationLinks.alerts(),
        ).finished(Automation.RunResult(emptyList(), "Android would not schedule the runbook, so it did not run."))
    }

    /** This process's cache from the stored cooldowns; the stored map is the authority. */
    private suspend fun loadPersisted(repository: AppRepository) {
        val stored = runCatching { repository.getSetting(COOLDOWN_SETTING) }.getOrNull() ?: return
        lastStarted.clear()
        lastStarted.putAll(decodeCooldowns(stored))
    }

    private suspend fun persist(repository: AppRepository, now: Long) {
        // Entries older than the cooldown can never refuse a start again; drop them so the
        // stored map stays as small as the rules and hosts that actually ran.
        lastStarted.entries.retainAll { now - it.value < COOLDOWN_MS }
        runCatching { repository.insertSetting(COOLDOWN_SETTING, encodeCooldowns(lastStarted)) }
    }

    internal fun encodeCooldowns(started: Map<Pair<Int, Int>, Long>): String =
        started.entries.joinToString(";") { "${it.key.first}:${it.key.second}:${it.value}" }

    internal fun decodeCooldowns(stored: String): Map<Pair<Int, Int>, Long> =
        stored.split(';').mapNotNull { entry ->
            val parts = entry.split(':')
            if (parts.size != 3) return@mapNotNull null
            val ruleId = parts[0].toIntOrNull() ?: return@mapNotNull null
            val serverId = parts[1].toIntOrNull() ?: return@mapNotNull null
            val at = parts[2].toLongOrNull() ?: return@mapNotNull null
            (ruleId to serverId) to at
        }.toMap()

    /** Forgets when runbooks last started (in this process only), for tests. */
    internal fun resetCooldowns() {
        lastStarted.clear()
        scheduleAttempt = realScheduleAttempt
    }
}

/** Runs one rule's runbook on one host for the incident that is open there. */
class AlertRunbookRunner(
    context: Context,
    private val repository: AppRepository,
    private val transport: SshTransport,
    private val clock: () -> Long = System::currentTimeMillis,
    private val runTimeoutMs: Long = Automation.RUN_TIMEOUT_MS,
) {
    private val context = context.applicationContext

    /**
     * Runs [ruleId]'s runbook on [serverId]; null when there is nothing to do: the rule no longer
     * runs it on its own, the incident has closed, the rule or host is gone, or the host's auto
     * refresh is off.
     */
    suspend fun run(ruleId: Int, serverId: Int): Automation.RunResult? {
        val rule = repository.getAllRules().find { it.id == ruleId }?.takeIf { it.enabled && it.runbookAuto } ?: return null
        val alert = repository.getActiveAlerts().find { it.ruleId == ruleId && it.serverId == serverId } ?: return null
        val server = repository.getServerById(serverId)?.takeIf { it.autoRefresh } ?: return null
        val script = rule.runbookScriptId?.let { id -> repository.getAllScripts().find { it.id == id } }
        val by = context.getString(R.string.alert_runbook_by, rule.metricName, server.name)
        val runKey = "alert-" + java.util.UUID.randomUUID()
        UnattendedScripts.problem(script, script?.let { commandDangerHits(it.command) }.orEmpty(), UnattendedScripts.Runner.ALERT)?.let { reason ->
            val result = Automation.RunResult(emptyList(), reason)
            // Nothing ran, so there is nothing in the history: the alerts are where to look.
            RunNotifications(
                context, runKey, script?.name ?: rule.metricName, by, RunNotify.of(rule.runbookNotify),
                channel = RunNotifications.Channel.ALERT_RUNS, link = NotificationLinks.alerts(),
            ).finished(result)
            return result
        }
        repository.setAlertRunbookRunKey(alert.id, runKey)
        return AutomationRunner(context, repository, transport, clock, runTimeoutMs).runScript(
            script!!, listOf(server), emptyMap(), FleetRunHistory.SOURCE_ALERT, RunNotify.of(rule.runbookNotify), by, runKey,
            channel = RunNotifications.Channel.ALERT_RUNS,
        )
    }
}

/** Runs an alert's runbook job. */
class AlertRunbookJobService : RunJobService() {
    override fun workFor(params: JobParameters): (suspend () -> Unit)? {
        val ruleId = params.extras.getInt(AlertRunbooks.KEY_RULE, 0).takeIf { it > 0 } ?: return null
        val serverId = params.extras.getInt(AlertRunbooks.KEY_SERVER, 0).takeIf { it > 0 } ?: return null
        return {
            val transport = JschSshTransport()
            try {
                AlertRunbookRunner(applicationContext, AutomationJobs.repository(applicationContext), transport).run(ruleId, serverId)
            } finally {
                transport.shutdown()
            }
        }
    }
}
