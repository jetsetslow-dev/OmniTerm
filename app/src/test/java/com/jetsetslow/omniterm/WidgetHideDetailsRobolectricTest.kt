package com.jetsetslow.omniterm

import android.app.Application
import android.appwidget.AppWidgetManager
import android.content.Intent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.RemoteViewsService
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.MetricHistoryEntity
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.ui.widget.OmniTermWidgetService
import com.jetsetslow.omniterm.ui.widget.widgetCheckTime
import java.util.Calendar
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSettings

/**
 * What the widget's own rows show for the two privacy switches. "Hide sensitive info" replaces
 * addresses with host names, and the widget shows no address, so it changes nothing there; only
 * "Hide details on widgets" takes the names and readings away.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class WidgetHideDetailsRobolectricTest {

    private val application = ApplicationProvider.getApplicationContext<Application>()

    @Test
    fun hideSensitiveInfoLeavesNamesHealthAndMetricsOnTheWidget() = withRows { repository, factory ->
        repository.insertSetting("hide_sensitive_info", "true")
        val rows = render(factory)

        assertTrue("$rows", rows.any { "prod-db" in it && "HP 93" in it && "CPU 12%" in it && "checked " in it })
        assertTrue("$rows", rows.any { "Unnamed host" in it && "HP 71" in it && "CPU 21%" in it })
        assertNoAddress(rows)
    }

    @Test
    fun hideDetailsOnWidgetsNumbersTheHostsAndHidesTheReadings() = withRows { repository, factory ->
        repository.insertSetting("hide_widget_details", "true")
        val rows = render(factory)

        assertEquals(listOf("Host 1", "Host 2"), rows.map { it.substringBefore(" | ") })
        assertFalse("$rows", rows.any { "prod-db" in it || "HP" in it || "CPU" in it })
        assertNoAddress(rows)
    }

    @Test
    fun aRowComesBackWholeOnTheSameViewWhenDetailsAreShownAgain() = withRows { repository, factory ->
        repository.insertSetting("hide_widget_details", "true")
        withContext(Dispatchers.IO) { factory.onDataSetChanged() }
        val at = (0 until factory.count).first { factory.getItemId(it) == namedId.toLong() }
        val view = factory.getViewAt(at).apply(application, FrameLayout(application))
        assertEquals(View.GONE, view.findViewById<View>(R.id.widget_server_metrics).visibility)

        repository.insertSetting("hide_widget_details", "false")
        withContext(Dispatchers.IO) { factory.onDataSetChanged() }
        factory.getViewAt(at).reapply(application, view)

        val shown = visibleText(view)
        assertTrue(shown, "prod-db" in shown && "HP 93" in shown && "CPU 12%" in shown)
        assertEquals(0xFF22D3EE.toInt(), view.findViewById<TextView>(R.id.widget_server_health).currentTextColor)
        assertEquals(0xFFD1D5DB.toInt(), view.findViewById<TextView>(R.id.widget_server_metrics).currentTextColor)
    }

    @Test
    fun aCheckIsShownWithItsClockTimeAndOnAnotherDayWithItsDate() {
        fun at(day: Int, hour: Int, minute: Int) = Calendar.getInstance().run {
            clear()
            set(2026, Calendar.DECEMBER, day, hour, minute)
            timeInMillis
        }
        val now = at(29, 15, 46)
        ShadowSettings.set24HourTimeFormat(true)

        assertEquals("15:45", widgetCheckTime(application, at(29, 15, 45), now))
        assertEquals("00:01", widgetCheckTime(application, at(29, 0, 1), now))
        val yesterday = widgetCheckTime(application, at(28, 23, 59), now)
        assertTrue(yesterday, "23:59" in yesterday && "Dec 28" in yesterday)

        ShadowSettings.set24HourTimeFormat(false)
        val afternoon = widgetCheckTime(application, at(29, 15, 45), now)
        assertTrue(afternoon, "3:45" in afternoon && "PM" in afternoon)
    }

    private var namedId = 0

    private fun withRows(check: suspend (AppRepository, RemoteViewsService.RemoteViewsFactory) -> Unit) = runBlocking {
        assumeFalse(
            "Robolectric native runtime is not available on Linux aarch64 hosts.",
            System.getProperty("os.name").equals("Linux", ignoreCase = true) &&
                System.getProperty("os.arch").equals("aarch64", ignoreCase = true),
        )
        val db = AppDatabase.getDatabase(application)
        withContext(Dispatchers.IO) { db.clearAllTables() }
        val repository = AppRepository(db)
        val factory = Robolectric.buildService(OmniTermWidgetService::class.java).create().get()
            .onGetViewFactory(Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, 1))
        try {
            namedId = seed(repository, "prod-db", "10.0.0.7", 93, 12f)
            seed(repository, "", "10.0.0.8", 71, 21f)
            check(repository, factory)
        } finally {
            factory.onDestroy()
            withContext(Dispatchers.IO) { db.clearAllTables() }
        }
    }

    private suspend fun seed(repository: AppRepository, name: String, address: String, health: Int, cpu: Float): Int {
        val id = repository.insertServer(
            ServerEntity(name = name, host = address, username = "deploy", status = "online", healthScore = health),
        ).toInt()
        repository.insertMetric(
            MetricHistoryEntity(
                serverId = id, timestamp = System.currentTimeMillis() - 60_000L, cpuUsage = cpu, ramUsage = 34f,
                diskUsage = 56f, latency = 8, networkIn = 1f, networkOut = 2f,
            ),
        )
        return id
    }

    /** Loads the rows as the launcher does; each as the text a person can see. */
    private suspend fun render(factory: RemoteViewsService.RemoteViewsFactory): List<String> {
        withContext(Dispatchers.IO) { factory.onDataSetChanged() }
        assertEquals(2, factory.count)
        return (0 until factory.count).map {
            visibleText(factory.getViewAt(it).apply(application, FrameLayout(application)))
        }
    }

    private fun visibleText(view: View): String = when {
        view.visibility != View.VISIBLE -> ""
        view is TextView -> view.text.toString()
        view is ViewGroup -> (0 until view.childCount).map { visibleText(view.getChildAt(it)) }
            .filter { it.isNotBlank() }.joinToString(" | ")
        else -> ""
    }

    private fun assertNoAddress(rows: List<String>) =
        assertFalse("$rows", rows.any { "10.0.0." in it })
}
