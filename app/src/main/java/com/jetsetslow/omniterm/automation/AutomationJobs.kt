package com.jetsetslow.omniterm.automation

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.PersistableBundle
import android.util.Log
import com.jetsetslow.omniterm.CrashGuard
import com.jetsetslow.omniterm.R
import com.jetsetslow.omniterm.background.BackgroundChecks
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.Automation
import com.jetsetslow.omniterm.data.TaskerPlugin
import com.jetsetslow.omniterm.data.ssh.JschSshTransport
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

/**
 * One request to run a grant, as it travels from a receiver to [AutomationJobService]: the grant
 * and its token's hash (never the token), where the result goes, and the grant's scope as it
 * stood when the request was queued ([snapshotScriptId], [snapshotServerIds]) — a queued job
 * runs that scope intersected with the grant as it stands at execution, so widening the grant
 * after enqueue cannot widen a run already waiting (see AutomationRunner.runGrant).
 */
data class AutomationRequest(
    val grantId: Int,
    val tokenHash: String,
    /** Tasker's completion intent, as an intent: URI. */
    val completionIntent: String? = null,
    val replyPackage: String? = null,
    val replyAction: String? = null,
    val requestId: String? = null,
    val snapshotScriptId: Int? = null,
    /** The grant's host ids at enqueue, comma-joined as [Automation.parseServerIds] reads. */
    val snapshotServerIds: String? = null,
) {
    fun toExtras(): PersistableBundle = PersistableBundle().apply {
        putInt(KEY_GRANT, grantId)
        putString(KEY_HASH, tokenHash)
        completionIntent?.let { putString(KEY_COMPLETION, it) }
        replyPackage?.let { putString(KEY_REPLY_PACKAGE, it) }
        replyAction?.let { putString(KEY_REPLY_ACTION, it) }
        requestId?.let { putString(KEY_REQUEST_ID, it) }
        snapshotScriptId?.let { putInt(KEY_SNAP_SCRIPT, it) }
        // An empty snapshot (a grant naming no hosts at enqueue) is not an absent one: absent
        // means "no snapshot was taken" and execution falls back to the grant's current hosts,
        // while empty must intersect to nothing and refuse. PersistableBundle cannot tell a
        // missing key from a blank value we skip, so empty travels as [SNAPSHOT_NO_SERVERS].
        snapshotServerIds?.let { putString(KEY_SNAP_SERVERS, it.ifBlank { SNAPSHOT_NO_SERVERS }) }
    }

    companion object {
        private const val KEY_GRANT = "grant"
        private const val KEY_HASH = "hash"
        private const val KEY_COMPLETION = "completion"
        private const val KEY_REPLY_PACKAGE = "replyPackage"
        private const val KEY_REPLY_ACTION = "replyAction"
        private const val KEY_REQUEST_ID = "requestId"
        private const val KEY_SNAP_SCRIPT = "snapScript"
        private const val KEY_SNAP_SERVERS = "snapServers"

        /** How an empty (named-no-hosts) server snapshot travels in the extras; see toExtras. */
        internal const val SNAPSHOT_NO_SERVERS = "none"

        fun from(extras: PersistableBundle): AutomationRequest? {
            val grantId = extras.getInt(KEY_GRANT, 0).takeIf { it > 0 } ?: return null
            val hash = extras.getString(KEY_HASH)?.takeIf { it.isNotBlank() } ?: return null
            return AutomationRequest(
                grantId, hash,
                completionIntent = extras.getString(KEY_COMPLETION),
                replyPackage = extras.getString(KEY_REPLY_PACKAGE),
                replyAction = extras.getString(KEY_REPLY_ACTION),
                requestId = extras.getString(KEY_REQUEST_ID),
                snapshotScriptId = extras.getInt(KEY_SNAP_SCRIPT, 0).takeIf { it > 0 },
                snapshotServerIds = extras.getString(KEY_SNAP_SERVERS)?.let {
                    if (it == SNAPSHOT_NO_SERVERS) "" else it.takeIf { s -> s.isNotBlank() }
                },
            )
        }
    }
}

object AutomationJobs {
    /** Receivers check tokens here, off the main thread, while their broadcast waits. */
    internal val scope = CrashGuard.scope("Automation", Dispatchers.IO)

    // Job ids are the app's own; a run's id only has to differ from the others still waiting.
    // The counter is persisted before an id is handed out, so a job still waiting from a
    // previous process is never replaced by a new run that happened to draw its id again
    // (the old random start could). It wraps after 0xFFFF allocations; jobs are short-lived.
    private const val JOB_ID_BASE = 0x4F_4D_00_00
    private const val JOB_PREFS = "automation_jobs"
    private const val KEY_NEXT_JOB_ID = "next_job_id"
    private val jobIdLock = Any()

    /** The next job id, advancing the persisted counter first. */
    internal fun nextJobId(context: Context): Int = synchronized(jobIdLock) {
        val prefs = context.applicationContext.getSharedPreferences(JOB_PREFS, Context.MODE_PRIVATE)
        var next = prefs.getInt(KEY_NEXT_JOB_ID, 0) and 0xFFFF
        // The background checks' periodic job has an id in this range: a run must not replace it.
        if (JOB_ID_BASE + next == BackgroundChecks.JOB_ID) next++
        prefs.edit().putInt(KEY_NEXT_JOB_ID, (next + 1) and 0xFFFF).commit()
        JOB_ID_BASE + next
    }

    fun repository(context: Context): AppRepository {
        // A background run follows the tunnels' Wi-Fi rule too, from what the app last saw.
        com.jetsetslow.omniterm.data.tunnel.TunnelManager.follow(context)
        return AppRepository(AppDatabase.getDatabase(context.applicationContext))
    }

    /**
     * Starts [request]'s run as soon as Android allows: an expedited job on Android 12 and later,
     * which an app may start from a broadcast while a foreground service it may not, and a job
     * with no delay before that. False when Android refused both.
     */
    fun schedule(context: Context, request: AutomationRequest): Boolean {
        val id = nextJobId(context)
        return scheduleNow(context) {
            JobInfo.Builder(id, ComponentName(context, AutomationJobService::class.java)).setExtras(request.toExtras())
        }
    }

    /** Schedules the job [builder] describes to start right away, as [schedule] says. */
    internal fun scheduleNow(context: Context, builder: () -> JobInfo.Builder): Boolean {
        val scheduler = context.getSystemService(JobScheduler::class.java) ?: return false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            // Out of expedited quota, Android refuses the job rather than delaying it; run it as a plain job then.
            if (scheduler.schedule(builder().setExpedited(true).build()) == JobScheduler.RESULT_SUCCESS) return true
        }
        return scheduler.schedule(builder().setOverrideDeadline(0).build()) == JobScheduler.RESULT_SUCCESS
    }
}

/** Sends a finished run's result where the request asked. */
object AutomationReplies {
    fun deliver(context: Context, request: AutomationRequest, result: Automation.RunResult) {
        request.completionIntent?.let(::completionIntent)?.let { intent ->
            intent.putExtra(TaskerPlugin.EXTRA_RESULT_CODE, if (result.succeeded) TaskerPlugin.RESULT_OK else TaskerPlugin.RESULT_FAILED)
            intent.putExtra(TaskerPlugin.EXTRA_VARIABLES, TaskerPlugin.variables(result))
            sendSafely(context, intent)
        }
        replyIntent(request, result)?.let { sendSafely(context, it) }
    }

    /** The plain reply: a broadcast to the one package the request named, or null when it named none. */
    fun replyIntent(request: AutomationRequest, result: Automation.RunResult): Intent? {
        val pkg = request.replyPackage?.takeIf { it.isNotBlank() } ?: return null
        val action = request.replyAction?.takeIf { it.isNotBlank() } ?: return null
        return Intent(action).setPackage(pkg).apply {
            putExtra(Automation.EXTRA_EXIT, result.exit)
            putExtra(Automation.EXTRA_OUTPUT, result.combinedOutput())
            putExtra(Automation.EXTRA_FAILED_HOSTS, result.failed.joinToString(",") { it.name })
            result.errorMessage?.let { putExtra(Automation.EXTRA_ERROR, it) }
            request.requestId?.let { putExtra(Automation.EXTRA_REQUEST_ID, it) }
        }
    }

    /**
     * Tasker's completion intent from its URI, fit only to be broadcast to the app it names: one
     * that names no app is dropped, since anything listening could read the output, and so is a
     * selector, which could send it somewhere else. (Parsed without `URI_ALLOW_UNSAFE`, the URI
     * cannot grant access to any of OmniTerm's files either: Android drops those flags.)
     */
    fun completionIntent(uri: String): Intent? {
        val intent = runCatching { Intent.parseUri(uri, Intent.URI_INTENT_SCHEME) }.getOrNull() ?: return null
        if (intent.component == null && intent.`package`.isNullOrBlank()) return null
        intent.selector = null
        return intent
    }

    private fun sendSafely(context: Context, intent: Intent) {
        try {
            context.sendBroadcast(intent)
        } catch (e: RuntimeException) {
            Log.w("OmniTermAutomation", "Sending the result failed", e)
        }
    }
}

/**
 * A job that runs one script run in the background: automation's, a schedule's, or an alert's
 * runbook. Each job's work runs in its own coroutine; Android stopping the job cancels it, and the
 * work says how far it got. Never rescheduled: a run that did not finish is in the history as such.
 */
abstract class RunJobService : JobService() {
    private val scope = CrashGuard.scope("Automation run", Dispatchers.IO)
    private val runs = ConcurrentHashMap<Int, Job>()

    /** The work [params] asks for, or null when they name none, which ends the job at once. */
    protected abstract fun workFor(params: JobParameters): (suspend () -> Unit)?

    final override fun onStartJob(params: JobParameters): Boolean {
        val work = workFor(params) ?: return false
        runs[params.jobId] = scope.launch {
            try {
                work()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("OmniTermRunJob", "The run failed", e)
            }
            runs.remove(params.jobId)
            jobFinished(params, false)
        }
        return true
    }

    /** Android stopped the job: the run ends, and its record says so. */
    final override fun onStopJob(params: JobParameters): Boolean {
        runs.remove(params.jobId)?.cancel()
        return false
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}

/**
 * Runs [run] and delivers its result however it ends. A cancellation (Android stopping the
 * job) still delivers its stopped result — under [NonCancellable], so the delivery itself
 * cannot be cut short by the cancellation it answers — and is then rethrown, so the cancelled
 * job reads as cancelled instead of as a normal finish.
 */
internal suspend fun runAutomationAndDeliver(
    run: suspend () -> Automation.RunResult,
    stopped: () -> Automation.RunResult,
    failed: (Exception) -> Automation.RunResult,
    shutdown: () -> Unit,
    deliver: suspend (Automation.RunResult) -> Unit,
) {
    var cancelled: CancellationException? = null
    val result = try {
        run()
    } catch (e: CancellationException) {
        cancelled = e
        stopped()
    } catch (e: Exception) {
        failed(e)
    } finally {
        shutdown()
    }
    withContext(NonCancellable) { deliver(result) }
    cancelled?.let { throw it }
}

/** Runs one [AutomationRequest] and sends its result, however the run ends. */
class AutomationJobService : RunJobService() {
    override fun workFor(params: JobParameters): (suspend () -> Unit)? {
        val request = AutomationRequest.from(params.extras) ?: return null
        return {
            val transport = JschSshTransport()
            runAutomationAndDeliver(
                run = {
                    AutomationRunner(applicationContext, AutomationJobs.repository(applicationContext), transport)
                        .run(request.grantId, request.tokenHash, request.snapshotScriptId, request.snapshotServerIds)
                },
                stopped = { Automation.RunResult(emptyList(), getString(R.string.automation_stopped)) },
                failed = { e ->
                    Log.w("OmniTermAutomation", "The run failed", e)
                    Automation.RunResult(emptyList(), e.message ?: e.javaClass.simpleName)
                },
                shutdown = { transport.shutdown() },
                deliver = { result -> AutomationReplies.deliver(applicationContext, request, result) },
            )
        }
    }
}
