package com.jetsetslow.omniterm.automation

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Context
import android.os.Build
import android.os.PersistableBundle
import android.os.SystemClock
import android.provider.Settings
import com.jetsetslow.omniterm.R
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.Automation
import com.jetsetslow.omniterm.data.FleetRunHistory
import com.jetsetslow.omniterm.data.RunNotify
import com.jetsetslow.omniterm.data.UnattendedScripts
import com.jetsetslow.omniterm.data.ssh.JschSshTransport
import com.jetsetslow.omniterm.data.ssh.SshTransport
import com.jetsetslow.omniterm.ui.NotificationLinks
import com.jetsetslow.omniterm.data.commandDangerHits
import kotlinx.coroutines.CancellationException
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
    internal const val KEY_RULE = "rule"
    internal const val KEY_SERVER = "server"
    /** The runbook script id snapshotted at schedule time; the job runs that script, or refuses
     *  when it has been deleted since, never whatever the rule points at by the time it runs. */
    internal const val KEY_SCRIPT = "script"
    const val COOLDOWN_MS = 30 * 60_000L

    /** Setting holding each rule+host's last start, so the cooldown survives process death. */
    const val COOLDOWN_SETTING = "alert_runbook_cooldowns"

    /** What [start] did: ran, is cooling down, or could not be started (now surfaced). */
    enum class StartResult { STARTED, COOLDOWN, FAILED }

    /** How to tell the user a runbook could not be scheduled, as [AlertRunbookRunner]'s refusal
     *  does: the run's notification, on the alert-runs channel, linking to the alerts. */
    data class FailureNotice(val scriptName: String, val by: String, val policy: String)

    /**
     * One rule+host's last runbook start, in elapsed-realtime terms for one boot (the PIN lockout
     * pattern): moving the wall clock cannot shorten or stretch the cooldown, and a start from
     * another boot lapses, because elapsed time is not comparable across boots.
     */
    internal data class CooldownStamp(val elapsedStartMs: Long, val bootCount: Int?)

    private val lastStarted = ConcurrentHashMap<Pair<Int, Int>, CooldownStamp>()

    /**
     * Rule+host pairs whose stamp this process removed locally but whose removal write failed:
     * the stored map still holds the stamp, so [loadPersisted]'s clear-replace would resurrect
     * it and refuse a start that was already judged not to have run. Consulted right after every
     * load; a pair leaves the set when a write of the map finally lands without it (the failed
     * scheduling's removal) or with a fresh stamp for it (a later start's persist).
     */
    private val suppressedCooldownKeys = ConcurrentHashMap.newKeySet<Pair<Int, Int>>()
    private val cooldownMutex = Mutex()

    /**
     * The job id for ([ruleId], [serverId]): a full-range hash (JobInfo ids are arbitrary Ints,
     * masked positive), so unlike the old 16-bit space two rule+host pairs no longer share a job
     * merely because 31*rule+server agreed modulo 65536 — the later schedule silently replaced
     * the earlier job. A hash landing in the automation/schedule id ranges (0x4F4D_0000 to
     * 0x4F51_FFFF) is flipped out of them, so a runbook job can never replace one of those.
     */
    internal fun jobId(ruleId: Int, serverId: Int): Int {
        var h = (ruleId.toLong() * 0x9E3779B1L) xor (serverId.toLong() * 0x85EBCA6BL)
        h = h xor (h ushr 33)
        h *= 0xC2B2AE3DL
        h = h xor (h ushr 29)
        val id = (h and 0x7FFFFFFFL).toInt()
        return if (id in 0x4F4D0000..0x4F51FFFF) id xor 0x20000000 else id
    }

    /**
     * Whether a stamp from boot [stored] is from the boot [current]: counts are equal, null
     * included. Two unknown boots compare equal (both are "we do not know"), and the elapsed
     * regression guard in [cooldownActive] is what lapses a stamp taken before an unreported
     * reboot: elapsed realtime resets there, so a later reading smaller than the stamp cannot
     * be this boot's clock at all.
     */
    internal fun sameBoot(stored: Int?, current: Int?): Boolean = stored == current

    /**
     * Whether [stamp] still cools [elapsedNowMs] down in boot [current]: the same boot, the
     * stamp not in the future (an elapsed reading before the stamp is a regressed clock — the
     * boundary elapsed numbers cannot be compared across — so the cooldown lapses), and the
     * reading still inside the cooldown window.
     */
    internal fun cooldownActive(stamp: CooldownStamp, elapsedNowMs: Long, currentBoot: Int?): Boolean =
        sameBoot(stamp.bootCount, currentBoot) &&
            elapsedNowMs >= stamp.elapsedStartMs &&
            elapsedNowMs < stamp.elapsedStartMs + COOLDOWN_MS

    /** This boot's count (`Settings.Global.BOOT_COUNT`), or null when the phone reports none. */
    internal fun bootCount(context: Context): Int? = runCatching {
        Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1)
    }.getOrDefault(-1).takeIf { it >= 0 }

    private val realScheduleAttempt: (Context, Int, Int, Int?) -> Boolean = { context, ruleId, serverId, scriptId ->
        fun builder() = JobInfo.Builder(jobId(ruleId, serverId), ComponentName(context, AlertRunbookJobService::class.java))
            .setExtras(PersistableBundle().apply {
                putInt(KEY_RULE, ruleId)
                putInt(KEY_SERVER, serverId)
                scriptId?.let { putInt(KEY_SCRIPT, it) }
            })
        val scheduler = context.getSystemService(JobScheduler::class.java)
        scheduler != null && runCatching {
            (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && scheduler.schedule(builder().setExpedited(true).build()) == JobScheduler.RESULT_SUCCESS) ||
                scheduler.schedule(builder().setOverrideDeadline(0).build()) == JobScheduler.RESULT_SUCCESS
        }.getOrDefault(false)
    }

    /** The scheduling step itself; tests replace it to make Android refuse the job. */
    internal var scheduleAttempt: (Context, Int, Int, Int?) -> Boolean = realScheduleAttempt

    /** The cooldown write itself; tests replace it to make the settings write fail. */
    internal var cooldownWriter: suspend (AppRepository, String) -> Unit = { repository, value ->
        repository.insertSetting(COOLDOWN_SETTING, value)
    }

    /**
     * Starts [ruleId]'s runbook on [serverId] as soon as Android allows, unless it started there in
     * the last [COOLDOWN_MS]. [scriptId] is the script snapshotted now, carried into the job so
     * the job runs that script (or refuses, if it is deleted by then) even if the rule is edited
     * in between. The last starts are read from and written back to [repository] on every call,
     * so a process death (or a new view model) cannot reset the cooldown and run the runbook
     * again at once. The cooldown is persisted FIRST and the job scheduled second: if that
     * write fails nothing is scheduled at all and the result is [StartResult.FAILED] (reported
     * like a scheduling failure when [failureNotice] is given) — a start that was not recorded
     * must not run unrecorded, or the next process would run it again inside the cooldown. A
     * scheduling failure after the persist removes the stamp again (the safe direction: a
     * cooldown for a run that never happened would silence the next incident for half an
     * hour) and is likewise [StartResult.FAILED], with the incident staying open so nothing
     * else would retry or tell the user.
     */
    suspend fun start(
        context: Context,
        repository: AppRepository,
        ruleId: Int,
        serverId: Int,
        scriptId: Int? = null,
        failureNotice: FailureNotice? = null,
        elapsedNowMs: Long = SystemClock.elapsedRealtime(),
        bootCount: Int? = bootCount(context),
    ): StartResult = cooldownMutex.withLock {
        loadPersisted(repository, bootCount)
        val key = ruleId to serverId
        val last = lastStarted[key]
        if (last != null && cooldownActive(last, elapsedNowMs, bootCount)) {
            return@withLock StartResult.COOLDOWN
        }
        // Persist before scheduling: a start that could not be recorded must never be
        // scheduled (there would be no job to cancel before it ran, had it been scheduled
        // first), so a persist failure schedules nothing and runs nothing.
        lastStarted[key] = CooldownStamp(elapsedNowMs, bootCount)
        val persisted = try {
            persist(repository, elapsedNowMs, bootCount)
        } catch (e: CancellationException) {
            lastStarted.remove(key)
            throw e
        }
        if (!persisted) {
            lastStarted.remove(key)
            reportFailure(context, failureNotice, "OmniTerm could not record the runbook start, so it did not run.")
            return@withLock StartResult.FAILED
        }
        // The fresh stamp is stored now, so any earlier locally-removed stamp for this pair
        // must no longer be suppressed: the next load has to see this start's cooldown.
        suppressedCooldownKeys.remove(key)
        val scheduled = try {
            scheduleAttempt(context, ruleId, serverId, scriptId)
        } catch (e: CancellationException) {
            lastStarted.remove(key)
            throw e
        } catch (e: Exception) {
            false
        }
        if (!scheduled) {
            // The run never happened, so its cooldown must not stand: remove the stamp from
            // memory and from the stored map. The pair is suppressed first, so a removal
            // write that fails cannot resurrect the stamp through the next start's
            // loadPersisted clear-replace; the suppression lifts only once that removal
            // actually lands (the stored map then agrees with this process again).
            lastStarted.remove(key)
            suppressedCooldownKeys.add(key)
            val removed = try {
                persist(repository, elapsedNowMs, bootCount)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // persist() already reports ordinary failures as false; nothing else to do.
                false
            }
            if (removed) suppressedCooldownKeys.remove(key)
            reportFailure(context, failureNotice, "Android would not schedule the runbook, so it did not run.")
            return@withLock StartResult.FAILED
        }
        StartResult.STARTED
    }

    private fun reportFailure(context: Context, notice: FailureNotice?, message: String) {
        notice ?: return
        RunNotifications(
            context, "alert-" + java.util.UUID.randomUUID(), notice.scriptName, notice.by, notice.policy,
            channel = RunNotifications.Channel.ALERT_RUNS, link = NotificationLinks.alerts(),
        ).finished(Automation.RunResult(emptyList(), message))
    }

    /**
     * This process's cache from the stored cooldowns; the stored map is the authority. Entries
     * from another boot are dropped: their elapsed starts cannot be compared with this boot's
     * clock, so the cooldown lapses across a reboot (the PIN lockout's accepted tradeoff).
     * Cancellation is never swallowed into "nothing stored": the caller is being torn down and
     * must stop, not proceed as if the cooldown were unknown.
     */
    private suspend fun loadPersisted(repository: AppRepository, bootCount: Int?) {
        val stored = try {
            repository.getSetting(COOLDOWN_SETTING)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        } ?: return
        lastStarted.clear()
        lastStarted.putAll(decodeCooldowns(stored).filterValues { sameBoot(it.bootCount, bootCount) })
        // Stamps this process already removed (their removal write failed) stay removed,
        // even though the stored map still carries them.
        lastStarted.keys.removeAll(suppressedCooldownKeys)
    }

    /**
     * Writes the cooldowns back, dropping entries that can never refuse a start again (expired,
     * or from another boot) so the stored map stays as small as the rules and hosts that ran.
     * False when the write failed: the caller then un-records its start. Cancellation propagates.
     */
    private suspend fun persist(repository: AppRepository, elapsedNowMs: Long, bootCount: Int?): Boolean {
        lastStarted.entries.retainAll { (_, stamp) -> cooldownActive(stamp, elapsedNowMs, bootCount) }
        return try {
            cooldownWriter(repository, encodeCooldowns(lastStarted))
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            false
        }
    }

    /**
     * The stored form: `rule:server:e<elapsedStartMs>b<bootCount>;…` (boot -1 when unknown).
     * The `e…b…` shape is the version marker: entries in the pre-elapsed wall-clock form
     * (`rule:server:<wallMs>`) do not match it and parse-fail here, so a stored map written by
     * an older build decodes as expired — the first runbook after upgrading may run inside what
     * would have been its wall-clock cooldown, and no start is ever refused on a stale wall time.
     */
    internal fun encodeCooldowns(started: Map<Pair<Int, Int>, CooldownStamp>): String =
        started.entries.joinToString(";") { "${it.key.first}:${it.key.second}:e${it.value.elapsedStartMs}b${it.value.bootCount ?: -1}" }

    internal fun decodeCooldowns(stored: String): Map<Pair<Int, Int>, CooldownStamp> =
        stored.split(';').mapNotNull { entry ->
            val parts = entry.split(':')
            if (parts.size != 3) return@mapNotNull null
            val ruleId = parts[0].toIntOrNull() ?: return@mapNotNull null
            val serverId = parts[1].toIntOrNull() ?: return@mapNotNull null
            val stamp = STAMP_TOKEN.matchEntire(parts[2]) ?: return@mapNotNull null
            val at = stamp.groupValues[1].toLongOrNull() ?: return@mapNotNull null
            val boot = stamp.groupValues[2].toIntOrNull()?.takeIf { it >= 0 }
            (ruleId to serverId) to CooldownStamp(at, boot)
        }.toMap()

    private val STAMP_TOKEN = Regex("e(\\d+)b(-?\\d+)")

    /** Forgets when runbooks last started (in this process only), for tests. */
    internal fun resetCooldowns() {
        lastStarted.clear()
        suppressedCooldownKeys.clear()
        scheduleAttempt = realScheduleAttempt
        cooldownWriter = { repository, value -> repository.insertSetting(COOLDOWN_SETTING, value) }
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
     * refresh is off. [scriptId] is the script snapshotted when the job was scheduled: that
     * script runs (the rule being edited to another script meanwhile changes nothing), and a
     * snapshotted script deleted since refuses like a missing one. Without it, the rule's
     * current runbook script is the one to run.
     */
    suspend fun run(ruleId: Int, serverId: Int, scriptId: Int? = null): Automation.RunResult? {
        val rule = repository.getAllRules().find { it.id == ruleId }?.takeIf { it.enabled && it.runbookAuto } ?: return null
        val alert = repository.getActiveAlerts().find { it.ruleId == ruleId && it.serverId == serverId } ?: return null
        val server = repository.getServerById(serverId)?.takeIf { it.autoRefresh } ?: return null
        val script = (scriptId ?: rule.runbookScriptId)?.let { id -> repository.getAllScripts().find { it.id == id } }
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
        val scriptId = params.extras.getInt(AlertRunbooks.KEY_SCRIPT, 0).takeIf { it > 0 }
        return {
            val transport = JschSshTransport()
            try {
                AlertRunbookRunner(applicationContext, AutomationJobs.repository(applicationContext), transport).run(ruleId, serverId, scriptId)
            } finally {
                transport.shutdown()
            }
        }
    }
}
