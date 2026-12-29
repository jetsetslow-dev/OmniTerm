package com.jetsetslow.omniterm.ui.widget

import com.jetsetslow.omniterm.data.UsageShare
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Looper
import android.text.format.DateUtils
import android.view.View
import android.widget.RemoteViews
import android.widget.RemoteViewsService
import androidx.annotation.StringRes
import com.jetsetslow.omniterm.CrashGuard
import com.jetsetslow.omniterm.MainActivity
import com.jetsetslow.omniterm.R
import com.jetsetslow.omniterm.background.HostCheckTimes
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.MetricHistoryEntity
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.data.phoneHasNetwork
import com.jetsetslow.omniterm.incoming.LaunchProof
import com.jetsetslow.omniterm.ui.MeasurementSystem
import com.jetsetslow.omniterm.ui.OperationGeneration
import com.jetsetslow.omniterm.ui.formatTemperature
import java.util.Calendar
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

/** Bound on every widget data load, so a slow database can never wedge the launcher's binder call. */
private const val WIDGET_LOAD_TIMEOUT_MS = 8_000L

/** Text and dot colour for a row whose sample is stale (or missing), so it never reads as live. */
private val WIDGET_STALE_GREY = 0xFF9CA3AF.toInt()

/** The live colours of the health and metrics lines, as in omniterm_widget_row.xml. */
private val WIDGET_HEALTH_COLOR = 0xFF22D3EE.toInt()
private val WIDGET_METRICS_COLOR = 0xFFD1D5DB.toInt()

/**
 * Run a widget render and classify its outcome: returns the failure to report, or null on success.
 *
 * The ordering of these catches is the contract, not an implementation detail.
 * [TimeoutCancellationException] IS a [CancellationException], so a handler that checks
 * `CancellationException` first swallows the render timeout as if the caller had been cancelled.
 * In a coroutine that means silent termination -- no crash and no log -- so any code after the call
 * (finishing an Activity, clearing a "Saving…" flag) never runs and the UI wedges permanently.
 *
 * A timeout is a *recoverable render failure* and must be returned. Genuine cancellation (the
 * caller's scope going away) must still propagate, or the caller would keep working after teardown.
 */
internal suspend fun runWidgetRender(block: suspend () -> Unit): Throwable? =
    try {
        block()
        null
    } catch (timeout: TimeoutCancellationException) {
        timeout
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Throwable) {
        failure
    }

/** The "Hide details on widgets" setting; off unless stored as "true". */
internal const val HIDE_WIDGET_DETAILS_KEY = "hide_widget_details"

/** The hosts chosen for widget [appWidgetId]; null shows every host. */
internal fun widgetHostIds(context: Context, appWidgetId: Int): Set<Int>? =
    context.getSharedPreferences("widget_prefs", Context.MODE_PRIVATE)
        .getStringSet("widget_$appWidgetId", null)
        ?.mapNotNull { it.toIntOrNull() }
        ?.toSet()
        ?.takeIf { it.isNotEmpty() }

/** When a host's state was last seen: its last check, or its last reading when that is newer. */
internal fun widgetCheckedAt(metric: MetricHistoryEntity?, lastCheckAt: Long?): Long? =
    listOfNotNull(metric?.timestamp, lastCheckAt).maxOrNull()

/** One widget row: the host plus when its state was last seen (null if never). */
internal data class WidgetServerRow(
    val server: ServerEntity,
    val checkedAt: Long?,
)

/**
 * How old a host's last check may be and still count as live: two 30-minute widget update periods.
 * Past it, at least one scheduled refresh saw nothing newer, so the row is stale, not live.
 */
internal const val WIDGET_STALE_AFTER_MS = 2 * 30 * 60 * 1000L

/**
 * One launcher-visible row. It never carries an address, so "Hide sensitive info", which replaces
 * addresses with host names, changes nothing here. With "Hide details on widgets" on
 * ([HIDE_WIDGET_DETAILS_KEY]), the host name, health and metric values are dropped here so they
 * never reach RemoteViews; only the click id, status and check time remain.
 *
 * [metric] is also dropped when a newer check got no reading (the host is offline, say): beside
 * that check's time, the old values would pass for current ones.
 */
internal data class WidgetRowModel(
    val serverId: Int,
    val serverStatus: String,
    val name: String?,
    val healthScore: Int?,
    val metric: MetricHistoryEntity?,
    val checkedAt: Long?,
    val masked: Boolean,
)

internal fun widgetRowModel(
    server: ServerEntity,
    metric: MetricHistoryEntity?,
    hideDetails: Boolean,
    lastCheckAt: Long? = null,
): WidgetRowModel = WidgetRowModel(
    serverId = server.id,
    serverStatus = server.status,
    name = if (hideDetails) null else server.name,
    healthScore = if (hideDetails) null else server.healthScore,
    metric = metric?.takeUnless { hideDetails || (server.healthScore < 0 && lastCheckAt != null && lastCheckAt > it.timestamp) },
    checkedAt = widgetCheckedAt(metric, lastCheckAt),
    masked = hideDetails,
)

/** What a row may claim; only [ONLINE] gets the green status dot. */
internal enum class WidgetRowLook { ONLINE, CONNECTING, OFFLINE, STALE, NO_DATA }

internal fun widgetRowLook(
    serverStatus: String,
    checkedAtMs: Long?,
    nowMs: Long,
): WidgetRowLook = when {
    checkedAtMs == null -> WidgetRowLook.NO_DATA
    nowMs - checkedAtMs > WIDGET_STALE_AFTER_MS -> WidgetRowLook.STALE
    serverStatus == "online" -> WidgetRowLook.ONLINE
    serverStatus == "connecting" -> WidgetRowLook.CONNECTING
    else -> WidgetRowLook.OFFLINE
}

/**
 * Renders widgets directly through [AppWidgetManager].
 *
 * Glance 1.1 delegated every update to WorkManager. That made update() return after enqueueing,
 * so a worker that never started could leave the launcher's initial "Loading OmniTerm" layout in
 * place forever. Direct RemoteViews keep the load, render, and launcher update in one bounded
 * operation whose failure can be surfaced immediately.
 */
object OmniTermWidgetUpdater {
    suspend fun updateAll(context: Context) {
        val manager = AppWidgetManager.getInstance(context)
        val ids = manager.getAppWidgetIds(
            android.content.ComponentName(context, OmniTermWidgetReceiver::class.java)
        )
        if (ids.isNotEmpty()) update(context, ids)
    }

    /** [updateAll] for a caller with nobody to tell: a failed render is logged. */
    suspend fun updateAllLogged(context: Context) {
        runWidgetRender { updateAll(context) }
            ?.let { android.util.Log.w("OmniTermWidget", "Widget refresh failed", it) }
    }

    /** Renders [appWidgetIds] from what is stored; [notice] takes the title's place in this render. */
    suspend fun update(
        context: Context,
        appWidgetIds: IntArray,
        @StringRes notice: Int? = null,
        publishIfCurrent: (Int, () -> Unit) -> Unit = { _, publish -> publish() },
    ) {
        if (appWidgetIds.isEmpty()) return
        val appContext = context.applicationContext
        val rows = withContext(Dispatchers.IO) {
            withTimeout(WIDGET_LOAD_TIMEOUT_MS) { loadRows(appContext) }
        }
        val manager = AppWidgetManager.getInstance(appContext)
        withContext(Dispatchers.IO) {
            appWidgetIds.forEach { appWidgetId ->
                publishIfCurrent(appWidgetId) {
                    manager.updateAppWidget(
                        appWidgetId,
                        createRemoteViews(appContext, appWidgetId, rows, notice),
                    )
                    // Keep this off the main thread: the launcher may answer it by re-entering our
                    // RemoteViewsFactory.onDataSetChanged() synchronously, which blocks on a DB read.
                    // Deprecated since API 35; its replacement needs minSdk 31, above this app's 24.
                    manager.notifyAppWidgetViewDataChanged(appWidgetId, R.id.widget_rows)
                }
            }
        }
    }

    fun showLoading(context: Context, appWidgetIds: IntArray) {
        val manager = AppWidgetManager.getInstance(context)
        appWidgetIds.forEach { appWidgetId ->
            manager.updateAppWidget(
                appWidgetId,
                RemoteViews(context.packageName, R.layout.omniterm_widget_loading),
            )
        }
    }

    fun showError(
        context: Context,
        appWidgetIds: IntArray,
        publishIfCurrent: (Int, () -> Unit) -> Unit = { _, publish -> publish() },
    ) {
        val manager = AppWidgetManager.getInstance(context)
        appWidgetIds.forEach { appWidgetId ->
            val views = RemoteViews(context.packageName, R.layout.omniterm_widget_error)
            views.setOnClickPendingIntent(
                R.id.widget_error_root,
                refreshPendingIntent(context, appWidgetId),
            )
            publishIfCurrent(appWidgetId) { manager.updateAppWidget(appWidgetId, views) }
        }
    }

    private suspend fun loadRows(context: Context): List<WidgetServerRow> {
        val db = AppDatabase.getDatabase(context)
        val allServers = db.serverDao().getAllServers()
        val latestByServer = db.metricHistoryDao()
            .getLatestMetricsForAllServers()
            .associateBy { it.serverId }
        val checks = HostCheckTimes.all(context)
        return allServers.map { WidgetServerRow(it, widgetCheckedAt(latestByServer[it.id], checks[it.id])) }
    }

    private fun createRemoteViews(
        context: Context,
        appWidgetId: Int,
        allRows: List<WidgetServerRow>,
        @StringRes notice: Int?,
    ): RemoteViews {
        val chosen = widgetHostIds(context, appWidgetId)
        val rows = allRows.filter { chosen == null || it.server.id in chosen }

        val now = System.currentTimeMillis()
        return RemoteViews(context.packageName, R.layout.omniterm_widget).apply {
            setTextViewText(
                R.id.widget_title,
                when {
                    notice != null -> context.getString(notice)
                    rows.isNotEmpty() && WidgetHostCheck.isChecking(appWidgetId) -> context.getString(R.string.widget_checking)
                    else -> context.getString(
                        R.string.widget_fleet_summary,
                        rows.count { widgetRowLook(it.server.status, it.checkedAt, now) == WidgetRowLook.ONLINE },
                        rows.size,
                    )
                },
            )
            setOnClickPendingIntent(R.id.widget_title, openAppPendingIntent(context, appWidgetId))
            setOnClickPendingIntent(R.id.widget_refresh, refreshPendingIntent(context, appWidgetId))

            if (rows.isEmpty()) {
                setViewVisibility(R.id.widget_empty, View.VISIBLE)
                setViewVisibility(R.id.widget_rows, View.GONE)
                setOnClickPendingIntent(
                    R.id.widget_empty,
                    addHostPendingIntent(context, appWidgetId),
                )
                return@apply
            }

            setViewVisibility(R.id.widget_empty, View.GONE)
            setViewVisibility(R.id.widget_rows, View.VISIBLE)
            val serviceIntent = Intent(context, OmniTermWidgetService::class.java)
                .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
                .setData(widgetUri(appWidgetId, "rows"))
            // Deprecated since API 35; RemoteCollectionItems needs minSdk 31, above this app's 24.
            setRemoteAdapter(R.id.widget_rows, serviceIntent)
            setPendingIntentTemplate(
                R.id.widget_rows,
                serverPendingIntentTemplate(context, appWidgetId),
            )
        }
    }

    private fun openAppPendingIntent(context: Context, appWidgetId: Int): PendingIntent =
        activityPendingIntent(
            context,
            appWidgetId,
            "fleet",
            Intent(context, MainActivity::class.java).setAction(Intent.ACTION_MAIN),
        )

    private fun addHostPendingIntent(context: Context, appWidgetId: Int): PendingIntent =
        activityPendingIntent(
            context,
            appWidgetId,
            "new-host",
            Intent(context, MainActivity::class.java)
                .setAction("com.jetsetslow.omniterm.action.NEW_HOST"),
        )

    private fun serverPendingIntentTemplate(
        context: Context,
        appWidgetId: Int,
    ): PendingIntent {
        val mutableFlag =
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
                PendingIntent.FLAG_MUTABLE
            } else {
                0
            }
        return PendingIntent.getActivity(
            context,
            appWidgetId,
            Intent(context, MainActivity::class.java)
                .setAction(Intent.ACTION_VIEW)
                .setData(widgetUri(appWidgetId, "server"))
                .also { LaunchProof.addTo(context, it) },
            PendingIntent.FLAG_UPDATE_CURRENT or mutableFlag,
        )
    }

    private fun activityPendingIntent(
        context: Context,
        appWidgetId: Int,
        destination: String,
        intent: Intent,
    ): PendingIntent {
        intent.data = widgetUri(appWidgetId, destination)
        return PendingIntent.getActivity(
            context,
            0,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun refreshPendingIntent(context: Context, appWidgetId: Int): PendingIntent {
        val intent = Intent(context, OmniTermWidgetReceiver::class.java)
            .setAction(OmniTermWidgetReceiver.ACTION_REFRESH)
            .setData(widgetUri(appWidgetId, "refresh"))
            .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
        return PendingIntent.getBroadcast(
            context,
            0,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun widgetUri(appWidgetId: Int, destination: String): Uri =
        Uri.parse("omniterm://widget/$appWidgetId/$destination")
}

/**
 * Builds one launcher row. The launcher recycles row views and applies each RemoteViews on top of
 * the previous one, so every property a branch changes is set on every branch: a row that was
 * stale or masked and is live or unmasked now must not keep the grey colour or the hidden views.
 */
internal fun bindWidgetRow(
    context: Context,
    appWidgetId: Int,
    row: WidgetRowModel,
    position: Int,
    now: Long,
    measurementSystem: MeasurementSystem,
): RemoteViews {
    val look = widgetRowLook(row.serverStatus, row.checkedAt, now)
    val stale = look == WidgetRowLook.STALE || look == WidgetRowLook.NO_DATA
    return RemoteViews(context.packageName, R.layout.omniterm_widget_row).apply {
        setImageViewResource(
            R.id.widget_status,
            when (look) {
                WidgetRowLook.ONLINE -> R.drawable.widget_status_online
                WidgetRowLook.CONNECTING -> R.drawable.widget_status_connecting
                else -> R.drawable.widget_status_offline
            },
        )
        // A transparent filter (0) clears a grey one left on a recycled view.
        setInt(R.id.widget_status, "setColorFilter", if (stale) WIDGET_STALE_GREY else 0)
        setTextViewText(
            R.id.widget_server_name,
            when {
                row.name == null -> context.getString(R.string.widget_host_numbered, position + 1)
                row.name.isBlank() -> context.getString(R.string.widget_unnamed_host)
                else -> row.name
            },
        )
        val detailVisibility = if (row.masked) View.GONE else View.VISIBLE
        setViewVisibility(R.id.widget_server_health, detailVisibility)
        setViewVisibility(R.id.widget_server_metrics, detailVisibility)
        if (!row.masked) {
            setTextViewText(
                R.id.widget_server_health,
                when (look) {
                    WidgetRowLook.ONLINE -> row.healthScore
                        ?.takeIf { it >= 0 }
                        ?.let { context.getString(R.string.widget_health, it) }
                        ?: "Health unavailable"
                    WidgetRowLook.CONNECTING -> context.getString(R.string.widget_connecting)
                    WidgetRowLook.STALE -> context.getString(R.string.widget_stale)
                    WidgetRowLook.NO_DATA -> context.getString(R.string.widget_no_data)
                    WidgetRowLook.OFFLINE -> context.getString(R.string.widget_offline)
                },
            )
            setTextViewText(
                R.id.widget_server_metrics,
                widgetMetricsText(context, row.metric, measurementSystem),
            )
        }
        setTextColor(R.id.widget_server_health, if (stale) WIDGET_STALE_GREY else WIDGET_HEALTH_COLOR)
        setTextColor(R.id.widget_server_metrics, if (stale) WIDGET_STALE_GREY else WIDGET_METRICS_COLOR)
        val checked = row.checkedAt?.let { widgetCheckTime(context, it, now) }
        setTextViewText(
            R.id.widget_server_age,
            when {
                checked == null -> context.getString(R.string.widget_no_data)
                stale -> context.getString(R.string.widget_checked_at_stale, checked)
                else -> context.getString(R.string.widget_checked_at, checked)
            },
        )
        setOnClickFillInIntent(
            R.id.widget_server_row,
            Intent()
                .setData(Uri.parse("omniterm://widget/$appWidgetId/server/${row.serverId}"))
                .putExtra("shortcut_server_id", row.serverId),
        )
    }
}

/**
 * When a host was checked, as a clock time in the phone's own format, with the date when that was not today.
 * Not an age: a widget is only drawn now and then, and a "1m ago" drawn once goes on saying so.
 */
internal fun widgetCheckTime(context: Context, checkedAtMs: Long, nowMs: Long): String {
    fun day(ms: Long) = Calendar.getInstance().run {
        timeInMillis = ms
        get(Calendar.YEAR) to get(Calendar.DAY_OF_YEAR)
    }
    val date = if (day(checkedAtMs) == day(nowMs)) 0 else DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_ABBREV_MONTH
    return DateUtils.formatDateTime(context, checkedAtMs, DateUtils.FORMAT_SHOW_TIME or date)
}

private fun widgetMetricsText(
    context: Context,
    metric: MetricHistoryEntity?,
    measurementSystem: MeasurementSystem,
): String {
    if (metric == null) return "CPU — · RAM — · TEMP — · DISK —"
    val temperature = metric.cpuTemperatureC?.let {
        formatTemperature(it, measurementSystem)
    } ?: "—"
    return context.getString(
        R.string.widget_metrics,
        UsageShare.clamp(metric.cpuUsage).toInt(),
        UsageShare.clamp(metric.ramUsage).toInt(),
        temperature,
        UsageShare.clamp(metric.diskUsage).toInt(),
    )
}

/** Supplies scrollable host rows to the launcher-owned widget collection. */
class OmniTermWidgetService : RemoteViewsService() {
    override fun onGetViewFactory(intent: Intent): RemoteViewsFactory =
        OmniTermWidgetRowFactory(
            applicationContext,
            intent.getIntExtra(
                AppWidgetManager.EXTRA_APPWIDGET_ID,
                AppWidgetManager.INVALID_APPWIDGET_ID,
            ),
        )
}

private class OmniTermWidgetRowFactory(
    private val context: Context,
    private val appWidgetId: Int,
) : RemoteViewsService.RemoteViewsFactory {
    // onDataSetChanged() loads on one thread while getCount()/getViewAt() read from the launcher's
    // binder thread. Without a memory barrier the launcher can pair a fresh getCount() with a stale
    // row, rendering one host's metrics under another's name.
    @Volatile
    private var rows: List<WidgetRowModel> = emptyList()

    @Volatile
    private var measurementSystem = MeasurementSystem.Metric

    private val loadScope = CrashGuard.scope("Widget rows", Dispatchers.IO)

    override fun onCreate() = Unit

    override fun onDataSetChanged() {
        // The launcher normally calls this on a binder thread, where blocking is expected. But when
        // our own process triggers notifyAppWidgetViewDataChanged() while a widget is visible, the
        // callback can re-enter here on the main thread -- and blocking there ANRs the app. Hand the
        // load to an IO thread and wait only off the main thread, so rows still refresh either way.
        val load = loadScope.async { loadRows() }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            // Cannot block the main thread. The load still completes and publishes rows; the
            // launcher picks them up on its next bind, which this update already schedules.
            android.util.Log.w("OmniTermWidget", "onDataSetChanged() on main thread; loading async")
            return
        }
        runBlocking { load.join() }
    }

    /** Reads the selection and telemetry, then publishes both in one write. */
    private suspend fun loadRows() {
        runCatching {
            withTimeout(WIDGET_LOAD_TIMEOUT_MS) {
                val db = AppDatabase.getDatabase(context)
                val chosen = widgetHostIds(context, appWidgetId)
                val checks = HostCheckTimes.all(context)
                val metrics = db.metricHistoryDao()
                    .getLatestMetricsForAllServers()
                    .associateBy { it.serverId }
                val hideDetails = db.appSettingDao()
                    .getSetting(HIDE_WIDGET_DETAILS_KEY)?.value
                    ?.toBooleanStrictOrNull() ?: false
                val loaded = db.serverDao().getAllServers()
                    .filter { chosen == null || it.id in chosen }
                    .map { widgetRowModel(it, metrics[it.id], hideDetails, checks[it.id]) }
                val system = MeasurementSystem.fromSetting(
                    db.appSettingDao().getSetting("measurement_system")?.value
                )
                // Publish the unit before the rows: getViewAt() formats using it, and the rows write
                // is what makes the new data visible to the launcher's thread.
                measurementSystem = system
                rows = loaded
            }
        }.onFailure {
            android.util.Log.w("OmniTermWidget", "Widget row load failed", it)
            rows = emptyList()
        }
    }

    override fun onDestroy() {
        loadScope.cancel()
        rows = emptyList()
    }

    override fun getCount(): Int = rows.size

    override fun getViewAt(position: Int): RemoteViews? {
        val row = rows.getOrNull(position) ?: return null
        return bindWidgetRow(
            context, appWidgetId, row, position, System.currentTimeMillis(), measurementSystem,
        )
    }

    override fun getLoadingView(): RemoteViews? = null
    override fun getViewTypeCount(): Int = 1
    override fun getItemId(position: Int): Long =
        rows.getOrNull(position)?.serverId?.toLong() ?: position.toLong()
    override fun hasStableIds(): Boolean = true
}

class OmniTermWidgetReceiver : AppWidgetProvider() {
    companion object {
        const val ACTION_REFRESH = "com.jetsetslow.omniterm.action.REFRESH_WIDGET"
        private val refreshGenerations = OperationGeneration<Int>()
    }

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray,
    ) {
        super.onUpdate(context, appWidgetManager, appWidgetIds)
        renderAsync(context, appWidgetIds)
    }

    override fun onAppWidgetOptionsChanged(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetId: Int,
        newOptions: android.os.Bundle,
    ) {
        super.onAppWidgetOptionsChanged(context, appWidgetManager, appWidgetId, newOptions)
        renderAsync(context, intArrayOf(appWidgetId))
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        if (intent.action == ACTION_REFRESH) {
            val appWidgetId = intent.getIntExtra(
                AppWidgetManager.EXTRA_APPWIDGET_ID,
                AppWidgetManager.INVALID_APPWIDGET_ID,
            )
            if (appWidgetId != AppWidgetManager.INVALID_APPWIDGET_ID) {
                checkHosts(context, appWidgetId)
            }
        }
    }

    /**
     * The refresh button: starts a check of the widget's hosts, with the title saying so while the
     * rows stay readable. [WidgetHostCheck] then shows each result as it comes.
     */
    private fun checkHosts(context: Context, appWidgetId: Int) {
        render(context, intArrayOf(appWidgetId)) { publishIfCurrent ->
            suspend fun show(@StringRes notice: Int? = null) =
                OmniTermWidgetUpdater.update(context, intArrayOf(appWidgetId), notice, publishIfCurrent)
            when {
                // Without a network every host would look offline, which says nothing about them.
                !phoneHasNetwork(context) -> show(R.string.widget_no_network)
                !WidgetHostCheck.begin(context, appWidgetId) -> show()
                else -> {
                    // Shown before the job starts, so it can never land on top of the job's result.
                    try {
                        show()
                    } finally {
                        if (!WidgetHostCheck.schedule(context, appWidgetId)) show(R.string.widget_check_failed)
                    }
                }
            }
        }
    }

    override fun onDeleted(context: Context, appWidgetIds: IntArray) {
        super.onDeleted(context, appWidgetIds)
        val editor = context.getSharedPreferences("widget_prefs", Context.MODE_PRIVATE).edit()
        appWidgetIds.forEach { editor.remove("widget_$it") }
        editor.apply()
        refreshGenerations.forget(appWidgetIds.toList())
    }

    private fun renderAsync(context: Context, appWidgetIds: IntArray) {
        // RemoteViews has no implicit busy state: this is what shows until the rows are read.
        OmniTermWidgetUpdater.showLoading(context, appWidgetIds)
        render(context, appWidgetIds) { publishIfCurrent ->
            OmniTermWidgetUpdater.update(context, appWidgetIds, publishIfCurrent = publishIfCurrent)
        }
    }

    /** Runs [update] off the main thread; a newer render of the same widget wins, and a failure shows the error card. */
    private fun render(
        context: Context,
        appWidgetIds: IntArray,
        update: suspend (publishIfCurrent: (Int, () -> Unit) -> Unit) -> Unit,
    ) {
        val generations = refreshGenerations.begin(appWidgetIds.toList())
        val publishIfCurrent: (Int, () -> Unit) -> Unit = { id, publish ->
            refreshGenerations.publishIfCurrent(id, generations.getValue(id), publish)
        }
        val pendingResult = goAsync()
        CrashGuard.scope("Widget refresh", Dispatchers.IO).launch {
            try {
                runWidgetRender { update(publishIfCurrent) }?.let { failure ->
                    android.util.Log.w("OmniTermWidget", "Widget refresh failed", failure)
                    OmniTermWidgetUpdater.showError(context, appWidgetIds, publishIfCurrent)
                }
            } finally {
                pendingResult.finish()
            }
        }
    }
}
