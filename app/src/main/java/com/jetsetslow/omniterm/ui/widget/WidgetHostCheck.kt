package com.jetsetslow.omniterm.ui.widget

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Context
import android.os.PersistableBundle
import com.jetsetslow.omniterm.automation.AutomationJobs
import com.jetsetslow.omniterm.automation.RunJobService
import com.jetsetslow.omniterm.background.BackgroundChecks
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.ssh.JschSshTransport
import com.jetsetslow.omniterm.data.ssh.SshTransport
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * What a tap on a widget's refresh button does: checks the hosts that widget shows, with OmniTerm
 * closed too. It runs as a job because Android gives the tap's broadcast only about ten seconds,
 * less than one unreachable host takes. The tap is the user asking for these hosts, so it neither
 * needs "Background checks" nor skips a host whose auto refresh is off.
 */
internal object WidgetHostCheck {
    /** One job per widget, in the id range the hashed schedule and runbook jobs keep out of. */
    private const val JOB_ID_BASE = 0x4F_51_00_00
    internal const val KEY_WIDGET_ID = "widget_id"

    /** The widgets whose check has not ended: their title says so on every render. */
    private val checking = ConcurrentHashMap.newKeySet<Int>()

    fun isChecking(appWidgetId: Int): Boolean = appWidgetId in checking

    internal fun jobId(appWidgetId: Int): Int = JOB_ID_BASE + (appWidgetId and 0xFFFF)

    /** Marks [appWidgetId] as being checked. False when a check of it is already waiting or running. */
    fun begin(context: Context, appWidgetId: Int): Boolean {
        val waiting = context.getSystemService(JobScheduler::class.java)?.getPendingJob(jobId(appWidgetId)) != null
        return checking.add(appWidgetId) || !waiting
    }

    /** Starts the check as soon as Android allows. False when Android refused it; it is over then. */
    fun schedule(context: Context, appWidgetId: Int): Boolean {
        val started = AutomationJobs.scheduleNow(context) {
            JobInfo.Builder(jobId(appWidgetId), ComponentName(context, WidgetHostCheckJobService::class.java))
                .setExtras(PersistableBundle().apply { putInt(KEY_WIDGET_ID, appWidgetId) })
        }
        if (!started) checking -= appWidgetId
        return started
    }

    /**
     * Checks the widget's hosts and shows each result as it comes. However it ends, Android stopping
     * the job included, the widget stops saying that it is checking.
     */
    suspend fun run(context: Context, repository: AppRepository, transport: SshTransport, appWidgetId: Int) {
        val renders = Mutex()
        checking += appWidgetId
        try {
            val chosen = widgetHostIds(context, appWidgetId)
            val hosts = repository.getAllServers().filter { chosen == null || it.id in chosen }
            BackgroundChecks.checkHosts(context, repository, transport, hosts) {
                renders.withLock { render(context, appWidgetId) }
            }
        } finally {
            checking -= appWidgetId
            withContext(NonCancellable) { OmniTermWidgetUpdater.updateAllLogged(context) }
        }
    }

    private suspend fun render(context: Context, appWidgetId: Int) {
        runWidgetRender { OmniTermWidgetUpdater.update(context, intArrayOf(appWidgetId)) }
            ?.let { android.util.Log.w("OmniTermWidget", "Widget refresh failed", it) }
    }
}

/** Runs one [WidgetHostCheck] for the widget its extras name. */
class WidgetHostCheckJobService : RunJobService() {
    override fun workFor(params: JobParameters): (suspend () -> Unit)? {
        val appWidgetId = params.extras.getInt(WidgetHostCheck.KEY_WIDGET_ID, -1).takeIf { it >= 0 } ?: return null
        return {
            val transport = JschSshTransport()
            try {
                WidgetHostCheck.run(applicationContext, AutomationJobs.repository(applicationContext), transport, appWidgetId)
            } finally {
                transport.shutdown()
            }
        }
    }
}
