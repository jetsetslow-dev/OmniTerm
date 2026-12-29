package com.jetsetslow.omniterm.automation

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Context
import android.os.PersistableBundle
import android.util.Log
import com.jetsetslow.omniterm.R
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.Automation
import com.jetsetslow.omniterm.data.FleetRunHistory
import com.jetsetslow.omniterm.data.FleetScheduleEntity
import com.jetsetslow.omniterm.data.FleetScheduleTiming
import com.jetsetslow.omniterm.data.RunNotify
import com.jetsetslow.omniterm.data.UnattendedScripts
import com.jetsetslow.omniterm.data.UseOutcome
import com.jetsetslow.omniterm.data.ssh.JschSshTransport
import com.jetsetslow.omniterm.data.ssh.SshTransport
import com.jetsetslow.omniterm.ui.FleetTargets
import com.jetsetslow.omniterm.ui.fleetHosts
import com.jetsetslow.omniterm.ui.NotificationLinks
import com.jetsetslow.omniterm.data.commandDangerHits
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap
import java.util.TimeZone

/**
 * Fleet's schedules: a saved script run on its targets at set times. Each schedule waits as one
 * JobScheduler job that survives a restart; when it has run, the next is counted from when it
 * started, so a phone asleep through several due times runs once, late, and does not catch up.
 * Android decides the exact moment, so a run may start some minutes after its time.
 *
 * Idea credit: Termix's Automations (scheduled runs across hosts).
 */
object FleetSchedules {
    // Automation's jobs use 0x4F4D_xxxx; a schedule's timer and its Run now are kept apart, so a
    // Run now never replaces the timer. Job ids are a full-range hash (JobInfo ids are arbitrary
    // Ints, masked positive) — like AlertRunbooks.jobId — because the old 16-bit space made
    // schedules 65536 apart share one job, the later silently replacing the earlier. A hash
    // landing in the reserved 0x4F4D_0000..0x4F51_FFFF range (automation, the old schedule
    // bases, alert runbooks) is flipped out of it.
    internal const val KEY_SCHEDULE = "schedule"
    internal const val KEY_NOW = "now"

    private val running = ConcurrentHashMap.newKeySet<Int>()

    // What changes the jobs takes turns: the app start's [reconcile] reads the schedules, then drops
    // the jobs it did not see, so a schedule saved or switched on in between lost its job.
    private val jobs = Mutex()

    private fun nextRunAt(schedule: FleetScheduleEntity, after: Long): Long =
        FleetScheduleTiming.nextRun(schedule, after, TimeZone.getDefault()::getOffset)

    private fun scheduleJobId(scheduleId: Int, now: Boolean): Int {
        var h = (scheduleId.toLong() * 0x9E3779B1L) xor ((if (now) 0x4F4F_0001L else 0x4F4E_0002L) * 0x85EBCA6BL)
        h = h xor (h ushr 33)
        h *= 0xC2B2AE3DL
        h = h xor (h ushr 29)
        val id = (h and 0x7FFFFFFFL).toInt()
        return if (id in 0x4F4D0000..0x4F51FFFF) id xor 0x20000000 else id
    }

    internal fun timerJobId(scheduleId: Int) = scheduleJobId(scheduleId, now = false)
    internal fun nowJobId(scheduleId: Int) = scheduleJobId(scheduleId, now = true)

    /** Whether [scheduleId] is running in this process right now. */
    fun isRunning(scheduleId: Int): Boolean = scheduleId in running

    /** Marks [scheduleId] as running; false when it already is, so one schedule never overlaps itself. */
    internal fun claim(scheduleId: Int): Boolean = running.add(scheduleId)

    internal fun release(scheduleId: Int) {
        running.remove(scheduleId)
    }

    private fun scheduler(context: Context) = context.getSystemService(JobScheduler::class.java)

    /** Waits for [scheduleId]'s run at [at] (now, if that has passed), with a network, across restarts. */
    internal fun arm(context: Context, scheduleId: Int, at: Long, now: Long): Boolean {
        val scheduler = scheduler(context) ?: return false
        val info = JobInfo.Builder(timerJobId(scheduleId), ComponentName(context, FleetScheduleJobService::class.java))
            .setExtras(PersistableBundle().apply { putInt(KEY_SCHEDULE, scheduleId) })
            .setMinimumLatency((at - now).coerceAtLeast(0))
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
            .setPersisted(true)
            .build()
        return runCatching { scheduler.schedule(info) == JobScheduler.RESULT_SUCCESS }
            .onFailure { Log.w(TAG, "Android refused the schedule's job", it) }
            .getOrDefault(false)
    }

    /** What a Run now did: started, turned away because the schedule is already running, or refused by Android. */
    enum class RunNowOutcome { STARTED, ALREADY_RUNNING, REFUSED }

    /**
     * Runs [scheduleId] once, as soon as Android allows, leaving its timer as it is. Checked
     * before scheduling: a schedule already running in this process is not scheduled again, so
     * the caller can say so instead of mistaking Android's acceptance for a start. A run that
     * starts between this check and the job counts as already running in the runner instead.
     */
    fun runNow(context: Context, scheduleId: Int): RunNowOutcome {
        if (isRunning(scheduleId)) return RunNowOutcome.ALREADY_RUNNING
        val scheduler = scheduler(context) ?: return RunNowOutcome.REFUSED
        val info = JobInfo.Builder(nowJobId(scheduleId), ComponentName(context, FleetScheduleJobService::class.java))
            .setExtras(PersistableBundle().apply { putInt(KEY_SCHEDULE, scheduleId); putBoolean(KEY_NOW, true) })
            .setOverrideDeadline(0)
            .build()
        return if (runCatching { scheduler.schedule(info) == JobScheduler.RESULT_SUCCESS }.getOrDefault(false)) {
            RunNowOutcome.STARTED
        } else {
            RunNowOutcome.REFUSED
        }
    }

    /** Stops waiting for [scheduleId], and stops a run of it in progress. */
    fun cancel(context: Context, scheduleId: Int) {
        val scheduler = scheduler(context) ?: return
        runCatching { scheduler.cancel(timerJobId(scheduleId)) }
        runCatching { scheduler.cancel(nowJobId(scheduleId)) }
    }

    /**
     * After [scheduleId] was saved, switched on or off: its next run counted from [now] when it
     * is on, nothing when off. A run in progress finishes, and sets its own next run when it does.
     */
    suspend fun apply(context: Context, repository: AppRepository, scheduleId: Int, now: Long = System.currentTimeMillis()): Unit = jobs.withLock {
        val schedule = repository.fleetSchedule(scheduleId)
        if (schedule == null) {
            cancel(context, scheduleId)
            return
        }
        val next = if (schedule.enabled) nextRunAt(schedule, now) else null
        repository.setFleetScheduleNextRun(scheduleId, next)
        if (isRunning(scheduleId)) return
        if (next == null) runCatching { scheduler(context)?.cancel(timerJobId(scheduleId)) } else arm(context, scheduleId, next, now)
    }

    /**
     * After a run that started at [startedAt]: the next one, counted from then, or from [now] when
     * the run took longer than the gap between runs.
     */
    internal suspend fun armNext(context: Context, repository: AppRepository, scheduleId: Int, startedAt: Long, now: Long): Unit = jobs.withLock {
        val schedule = repository.fleetSchedule(scheduleId) ?: return
        if (!schedule.enabled) {
            repository.setFleetScheduleNextRun(scheduleId, null)
            runCatching { scheduler(context)?.cancel(timerJobId(scheduleId)) }
            return
        }
        val next = nextRunAt(schedule, startedAt).let { if (it <= now) nextRunAt(schedule, now) else it }
        repository.setFleetScheduleNextRun(scheduleId, next)
        arm(context, scheduleId, next, now)
    }

    /**
     * After a run that started at [startedAt]: the next one, counted as [armNext] does. A Run now
     * leaves an existing timer where it was: but a schedule switched on while that Run now ran
     * has no timer left ([apply] returns early while running), so it arms one here.
     */
    internal suspend fun armAfterRun(
        context: Context,
        repository: AppRepository,
        scheduleId: Int,
        startedAt: Long,
        now: Long,
        runNow: Boolean,
    ) {
        if (runNow) {
            if (repository.fleetSchedule(scheduleId)?.enabled != true) return
            if (scheduler(context)?.getPendingJob(timerJobId(scheduleId)) != null) return
        }
        armNext(context, repository, scheduleId, startedAt, now)
    }

    /**
     * Matches the jobs Android holds to the saved schedules, when the app starts and after a
     * restore: a schedule that is on and has no job gets one (at once, if its time went by while
     * it had none), and a job whose schedule is off or gone is dropped. [schedulesOf] is the
     * tests' way in between reading the schedules and matching the jobs.
     */
    suspend fun reconcile(
        context: Context,
        repository: AppRepository,
        now: Long = System.currentTimeMillis(),
        schedulesOf: suspend () -> List<FleetScheduleEntity> = { repository.fleetSchedules() },
    ): Unit = jobs.withLock {
        val scheduler = scheduler(context) ?: return
        val schedules = schedulesOf()
        val wanted = schedules.filter { it.enabled }.mapTo(mutableSetOf()) { timerJobId(it.id) }
        // Timer jobs are full-range hashes now, so ours are recognised by their component and
        // extras (a Run now job carries KEY_NOW and is left alone), not by an id range — which
        // also catches a pre-hash timer job still held by Android across an update.
        runCatching { scheduler.allPendingJobs }.getOrDefault(emptyList())
            .filter { job ->
                job.id !in wanted &&
                    runCatching {
                        job.service?.className == FleetScheduleJobService::class.java.name &&
                            !job.extras.getBoolean(KEY_NOW, false)
                    }.getOrDefault(false)
            }
            .forEach { job -> runCatching { scheduler.cancel(job.id) } }
        for (schedule in schedules) {
            // A RUNNING marker no run in this process owns is a run a dead process left behind:
            // end it as stopped, so the card does not claim a run is still going.
            if (schedule.lastOutcome == UseOutcome.RUNNING && !isRunning(schedule.id)) {
                try {
                    // Conditional on still being THAT run's marker: the finish of a run that
                    // started after this snapshot must not be overwritten back to "stopped".
                    repository.recordFleetScheduleRunIfRunning(
                        schedule.id, schedule.lastRunAt ?: now, UseOutcome.FAILED,
                        context.getString(R.string.automation_stopped), schedule.lastRunKey, schedule.lastRunKey,
                    )
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "Ending a stale running schedule failed", e)
                }
            }
            if (!schedule.enabled) {
                if (schedule.nextRunAt != null) repository.setFleetScheduleNextRun(schedule.id, null)
                continue
            }
            if (isRunning(schedule.id)) continue
            val pending = runCatching { scheduler.getPendingJob(timerJobId(schedule.id)) }.getOrNull()
            if (pending != null && schedule.nextRunAt != null) continue
            val next = schedule.nextRunAt ?: nextRunAt(schedule, now).also { repository.setFleetScheduleNextRun(schedule.id, it) }
            arm(context, schedule.id, next, now)
        }
    }

    private const val TAG = "OmniTermSchedule"
}

/**
 * Runs one schedule with nobody there to confirm it, so it refuses what automation refuses: a
 * script on the danger list, a value with no default, a script gone. Its hosts are the targets'
 * hosts at the time it runs, online or not, so a host that is down fails and says so. A host with
 * auto refresh off is skipped and says so ("skipped: auto refresh off"), without failing the run.
 * The run is in Fleet's history as Scheduled, and the schedule keeps how its last run went.
 */
class FleetScheduleRunner(
    context: Context,
    private val repository: AppRepository,
    private val transport: SshTransport,
    private val clock: () -> Long = System::currentTimeMillis,
    private val runTimeoutMs: Long = Automation.RUN_TIMEOUT_MS,
) {
    private val context = context.applicationContext

    /**
     * Runs [scheduleId]; null when it is gone, already running, or paused and this is its timer
     * rather than a Run now ([evenIfPaused]).
     */
    suspend fun run(scheduleId: Int, evenIfPaused: Boolean = true): Automation.RunResult? {
        val schedule = repository.fleetSchedule(scheduleId) ?: return null
        if (!schedule.enabled && !evenIfPaused) return null
        if (!FleetSchedules.claim(scheduleId)) {
            // Scheduled before the running run started (or a second Run now raced past the
            // pre-check): the dropped attempt is recorded only conditionally — never over the
            // live run's RUNNING marker, which the winner's own finish then overwrites. (An
            // unconditional record here flipped the card to REFUSED mid-run, and the Run now
            // poller, which also requires the run to have stopped, read a finished attempt
            // where the live run was still going.)
            try {
                repository.recordFleetScheduleRunIfNotRunning(
                    scheduleId, clock(), UseOutcome.REFUSED,
                    context.getString(R.string.fleet_schedule_already_running), null,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("OmniTermSchedule", "Saving the already-running attempt failed", e)
            }
            return null
        }
        val at = clock()
        val runKey = "schedule-" + java.util.UUID.randomUUID()
        var outcome: Pair<String, Automation.RunResult>? = null
        try {
            // Say it started now, not only when it ends: a run the process does not survive then
            // leaves this behind instead of the previous run's outcome, and [reconcile] ends a
            // marker no live run here owns. The finally below overwrites it however the run ends.
            try {
                // The marker carries this run's key, so the finish (and a stale-marker
                // reconcile) can record conditionally over exactly this run's marker.
                repository.recordFleetScheduleRun(
                    scheduleId, at, UseOutcome.RUNNING, context.getString(R.string.fleet_schedule_running), runKey,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("OmniTermSchedule", "Saving the schedule's running marker failed", e)
            }
            val result = runSchedule(schedule, runKey, evenIfPaused)
            outcome = when {
                result.error != null && result.hosts.isEmpty() -> UseOutcome.REFUSED
                // Every host it names has auto refresh off: nothing ran, and nothing failed.
                result.allSkipped -> UseOutcome.SKIPPED
                result.succeeded -> UseOutcome.OK
                else -> UseOutcome.FAILED
            } to result
            return result
        } finally {
            withContext(NonCancellable) {
                val (kind, result) = outcome ?: (
                    UseOutcome.FAILED to Automation.RunResult(emptyList(), context.getString(R.string.automation_stopped), runKey)
                )
                val ran = runCatching { repository.fleetRunByKey(runKey) }.getOrNull() != null
                // Conditional on this run's RUNNING marker still standing: a finish that loses
                // the race to a newer run's marker must not overwrite the newer run's state.
                // The fallback covers the marker write itself having failed: while this process
                // still owns the claim no newer run can hold the marker, so recording
                // unconditionally then is safe.
                runCatching {
                    val updated = repository.recordFleetScheduleRunIfRunning(
                        scheduleId, at, kind, result.useDetail(), runKey.takeIf { ran }, runKey,
                    )
                    if (updated == 0 && FleetSchedules.isRunning(scheduleId)) {
                        repository.recordFleetScheduleRun(
                            scheduleId, at, kind, result.useDetail(), runKey.takeIf { ran },
                        )
                    }
                }.onFailure { Log.w("OmniTermSchedule", "Saving the schedule's last run failed", it) }
                FleetSchedules.release(scheduleId)
            }
        }
    }

    private suspend fun runSchedule(schedule: FleetScheduleEntity, runKey: String, evenIfPaused: Boolean): Automation.RunResult {
        val by = context.getString(R.string.fleet_schedule_by, schedule.name)
        val script = repository.getAllScripts().find { it.id == schedule.scriptId }
        val problem = UnattendedScripts.problem(script, script?.let { commandDangerHits(it.command) }.orEmpty(), UnattendedScripts.Runner.SCHEDULE)
        val (servers, paused) = (if (problem == null) fleetHosts(repository.getAllServers()).filter(FleetTargets.of(schedule)::matches) else emptyList())
            .partition { it.autoRefresh }
        val note = context.getString(R.string.check_skipped_auto_refresh_off)
        val skipped = paused.map { Automation.HostResult(it.id, it.name, exit = null, output = "", note = note, skipped = true) }
        val refusal = problem ?: context.getString(R.string.fleet_schedule_no_hosts).takeIf { servers.isEmpty() && skipped.isEmpty() }
        if (refusal != null) {
            val result = Automation.RunResult(emptyList(), refusal)
            // Nobody saw it not run: say so, and open the schedules, since nothing is in the history.
            RunNotifications(
                context, runKey, script?.name ?: schedule.name, by, RunNotify.of(schedule.notify),
                channel = RunNotifications.Channel.SCHEDULES, link = NotificationLinks.fleetSchedules(),
            ).finished(result)
            return result
        }
        // Re-read per host, as AutomationRunner re-reads its grant: a schedule deleted or
        // switched off, or its script deleted (or the schedule re-pointed at another script),
        // after this run started keeps the hosts that have not run yet from running — each
        // saying so in the run and its history (AutomationRunner asks before each host, and
        // again after its OS probe, before its command). A Run now of a paused schedule
        // ([evenIfPaused]) is the user's explicit once, so paused alone does not stop it;
        // deleted always does.
        val stoppedNote = context.getString(R.string.fleet_schedule_stopped_mid_run)
        val scriptId = script!!.id
        // Paused relative to the start, not to [evenIfPaused]: a Run now of an already-paused
        // schedule is the user's explicit once and stays paused throughout, while a schedule
        // switched off mid-run (however the run started) stops its remaining hosts.
        val startedEnabled = schedule.enabled
        val shouldContinue: suspend (com.jetsetslow.omniterm.data.ServerEntity) -> String? = {
            val current = repository.fleetSchedule(schedule.id)
            when {
                current == null -> stoppedNote
                startedEnabled && !current.enabled -> stoppedNote
                current.scriptId != scriptId -> stoppedNote
                repository.getAllScripts().none { it.id == scriptId } -> stoppedNote
                else -> null
            }
        }
        return AutomationRunner(context, repository, transport, clock, runTimeoutMs).runScript(
            script, servers, emptyMap(), FleetRunHistory.SOURCE_SCHEDULE, RunNotify.of(schedule.notify), by, runKey,
            channel = RunNotifications.Channel.SCHEDULES,
            skipped = skipped,
            shouldContinue = shouldContinue,
        )
    }

}

/** Runs a schedule's job, then sets its next run, however the run ends. */
class FleetScheduleJobService : RunJobService() {
    override fun workFor(params: JobParameters): (suspend () -> Unit)? {
        val scheduleId = params.extras.getInt(FleetSchedules.KEY_SCHEDULE, 0).takeIf { it > 0 } ?: return null
        val runNow = params.extras.getBoolean(FleetSchedules.KEY_NOW, false)
        val startedAt = System.currentTimeMillis()
        return {
            val repository = AutomationJobs.repository(applicationContext)
            val transport = JschSshTransport()
            try {
                // Stopped part-way, the schedule's last run says so.
                FleetScheduleRunner(applicationContext, repository, transport).run(scheduleId, evenIfPaused = runNow)
            } finally {
                transport.shutdown()
                withContext(NonCancellable) {
                    runCatching { FleetSchedules.armAfterRun(applicationContext, repository, scheduleId, startedAt, System.currentTimeMillis(), runNow) }
                        .onFailure { Log.w("OmniTermSchedule", "Setting the next run failed", it) }
                }
            }
        }
    }
}
