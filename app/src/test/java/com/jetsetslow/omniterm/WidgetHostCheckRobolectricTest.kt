package com.jetsetslow.omniterm

import android.app.Application
import android.app.job.JobScheduler
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.widget.RemoteViews
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.background.BackgroundChecks
import com.jetsetslow.omniterm.background.HostCheckTimes
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.RemoteCommands
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.data.ssh.SshCredentials
import com.jetsetslow.omniterm.data.ssh.SshTransport
import com.jetsetslow.omniterm.ui.widget.OmniTermWidgetReceiver
import com.jetsetslow.omniterm.ui.widget.WidgetHostCheck
import java.util.Collections
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowLog

/** The widget's refresh button: it asks the hosts themselves, with OmniTerm closed. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], shadows = [WidgetHostCheckRobolectricTest.RowsWithoutLauncher::class])
class WidgetHostCheckRobolectricTest {
    private val application = ApplicationProvider.getApplicationContext<Application>()
    private val widgets = AppWidgetManager.getInstance(application)
    private val scheduler = application.getSystemService(JobScheduler::class.java)
    private val db = AppDatabase.getDatabase(application)
    private val repository = AppRepository(db)

    @Before
    fun setUp() = runBlocking {
        withContext(Dispatchers.IO) { db.clearAllTables() }
        HostCheckTimes.clear(application)
        scheduler.cancelAll()
        shadowOf(widgets).setAllowedToBindAppWidgets(true)
        assertTrue(widgets.bindAppWidgetIdIfAllowed(WIDGET, ComponentName(application, OmniTermWidgetReceiver::class.java)))
    }

    /** Ends the check a test left marked as waiting. */
    @After
    fun tearDown() = runBlocking {
        withContext(Dispatchers.IO) { db.clearAllTables() }
        WidgetHostCheck.run(application, repository, Hosts(), WIDGET)
    }

    @Test
    fun aTapChecksTheHostsWithBackgroundChecksOffAndShowsStateAndTime() = runBlocking {
        val up = addHost("up")
        val down = addHost("down", autoRefresh = false)
        assertNull(repository.getSetting(BackgroundChecks.SETTING_KEY))

        tap()
        awaitTitle("Checking hosts…")
        withTimeout(10_000) { while (pendingJob() == null) delay(20) }
        assertEquals(WIDGET, pendingJob()!!.extras.getInt(WidgetHostCheck.KEY_WIDGET_ID))

        val before = System.currentTimeMillis()
        WidgetHostCheck.run(application, repository, Hosts(down = setOf("down.invalid")), WIDGET)

        assertEquals("online", repository.getServerById(up)!!.status)
        assertEquals("offline", repository.getServerById(down)!!.status)
        val times = HostCheckTimes.all(application)
        assertTrue("both have the time of this check: $times", listOf(up, down).all { times.getValue(it) >= before })
        assertEquals("OmniTerm (1/2)", title())
    }

    @Test
    fun anotherTapWhileOneCheckIsWaitingStartsNoSecondOne() = runBlocking {
        addHost("up")
        assertTrue(WidgetHostCheck.begin(application, WIDGET))
        assertTrue(WidgetHostCheck.schedule(application, WIDGET))
        assertFalse(WidgetHostCheck.begin(application, WIDGET))
        WidgetHostCheck.run(application, repository, Hosts(), WIDGET)
        assertFalse(WidgetHostCheck.isChecking(WIDGET))
        assertTrue("the next tap checks again", WidgetHostCheck.begin(application, WIDGET))
    }

    @Test
    fun withoutANetworkNothingIsCheckedOrRecorded() = runBlocking {
        val id = addHost("up", status = "online")
        shadowOf(application.getSystemService(ConnectivityManager::class.java)).setActiveNetworkInfo(null)

        tap()

        awaitTitle("No network: hosts not checked")
        assertNull(pendingJob())
        assertEquals("online", repository.getServerById(id)!!.status)
        assertTrue(HostCheckTimes.all(application).isEmpty())
    }

    @Test
    fun onlyTheHostsTheWidgetShowsAreChecked() = runBlocking {
        val shown = addHost("shown")
        addHost("other")
        val prefs = application.getSharedPreferences("widget_prefs", Context.MODE_PRIVATE)
        prefs.edit().putStringSet("widget_$WIDGET", setOf(shown.toString())).commit()
        try {
            val hosts = Hosts()
            WidgetHostCheck.run(application, repository, hosts, WIDGET)
            assertEquals(setOf("shown.invalid"), hosts.asked.toSet())
        } finally {
            prefs.edit().clear().commit()
        }
    }

    @Test
    fun aHostThatHangsHoldsUpNoOtherAndAStoppedCheckStopsSayingItChecks() = runBlocking {
        val up = addHost("up")
        addHost("hangs")
        val hosts = Hosts(hangs = "hangs.invalid")
        val check = launch(Dispatchers.IO) { WidgetHostCheck.run(application, repository, hosts, WIDGET) }
        withTimeout(10_000) {
            hosts.hanging.await()
            while (up !in HostCheckTimes.all(application)) delay(20)
        }
        awaitTitle("Checking hosts…")

        check.cancelAndJoin()

        assertEquals("OmniTerm (1/2)", title())
        assertNotNull(HostCheckTimes.all(application)[up])
    }

    private fun tap() = application.sendBroadcast(
        Intent(application, OmniTermWidgetReceiver::class.java)
            .setAction(OmniTermWidgetReceiver.ACTION_REFRESH)
            .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, WIDGET),
    ).also { shadowOf(application.mainLooper).idle() }

    private fun pendingJob() = scheduler.getPendingJob(WidgetHostCheck.jobId(WIDGET))

    private fun title(): String? =
        shadowOf(widgets).getViewFor(WIDGET)?.findViewById<TextView>(R.id.widget_title)?.text?.toString()

    private suspend fun awaitTitle(expected: String) {
        withTimeoutOrNull(10_000) { while (title() != expected) delay(20) }
        assertEquals("the widget logged ${ShadowLog.getLogsForTag("OmniTermWidget").map { it.throwable }}", expected, title())
    }

    private suspend fun addHost(name: String, autoRefresh: Boolean = true, status: String = "offline"): Int =
        repository.insertServer(
            ServerEntity(name = name, host = "$name.invalid", username = "fixture", autoRefresh = autoRefresh, status = status),
        ).toInt()

    /** Linux hosts; those in [down] cannot be reached and [hangs] never answers. */
    private class Hosts(
        private val down: Set<String> = emptySet(),
        private val hangs: String? = null,
    ) : SshTransport by QuietHosts() {
        val asked: MutableList<String> = Collections.synchronizedList(mutableListOf())
        val hanging = CompletableDeferred<Unit>()

        override suspend fun exec(creds: SshCredentials, command: String, stdin: String?): String {
            asked += creds.host
            if (creds.host == hangs) {
                hanging.complete(Unit)
                awaitCancellation()
            }
            return when {
                creds.host in down -> "SSH Error: java.net.ConnectException: Connection refused"
                command == RemoteCommands.OS_PROBE -> "Linux\n/bin/bash\n"
                else -> "@OS\nLinux\n@CPU\n100.0 id\n@MEM\nMem: 100 20 0 0 0 80\n@DISK\n/dev/root 100 10 90 10% /\n"
            }
        }
    }

    /**
     * Robolectric draws the widget on the thread that updates it, which has no looper, and Android's
     * list needs one to bind to the row service. A launcher does that on its main thread; here just
     * the title is looked at.
     */
    @Implements(RemoteViews::class)
    class RowsWithoutLauncher {
        @Implementation
        @Suppress("UNUSED_PARAMETER")
        protected fun setRemoteAdapter(viewId: Int, intent: Intent) = Unit
    }

    private companion object {
        const val WIDGET = 11
    }
}
