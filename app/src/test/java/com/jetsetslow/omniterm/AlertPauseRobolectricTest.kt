package com.jetsetslow.omniterm

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.data.ActiveAlertEntity
import com.jetsetslow.omniterm.data.AlertHistoryEntity
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.HostChecks
import com.jetsetslow.omniterm.data.OpenAlerts
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.mcp.AppMcpBackend
import com.jetsetslow.omniterm.mcp.McpConfig
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.TerminalSessionManager
import com.jetsetslow.omniterm.ui.alertNotificationId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExecutorCoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.Executors

/**
 * An open alert pauses with its host's auto refresh (owner, 2026-11-30): it stays listed, marked
 * paused, but sends no notification and counts nowhere (the badge's count, the Alerts screen's,
 * MCP's host status). Turned back on, the first check decides: still failing, the alert opens again
 * with one notification, as a new one does; passing, it is resolved. The history notes when it was
 * paused and resumed. Each test opens a real "Host offline" incident on a loopback port nothing
 * listens on, through the app's own polling.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@OptIn(ExperimentalCoroutinesApi::class)
class AlertPauseRobolectricTest {
    @get:Rule val keyStore = TestAndroidKeyStore()

    private val application get() = ApplicationProvider.getApplicationContext<Application>()
    private val manager get() = application.getSystemService(NotificationManager::class.java)
    private val notifications get() = shadowOf(manager)

    @Test
    fun anOpenAlertPausesWithItsHostSendsNothingAndCountsNowhere() = withIncident { model, main, repo, incident ->
        val id = alertNotificationId(incident.ruleId, incident.serverId)
        assertNotNull("the incident notified when it opened", notifications.getNotification(id))

        withContext(main) { model.setAutoRefresh(incident.serverId, on = false) }
        val paused = waitFor("the alert pauses") { repo.getActiveAlerts().singleOrNull { OpenAlerts.isPaused(it) } }
        assertEquals("it stays listed", listOf(incident.id), repo.getActiveAlerts().map { it.id })
        assertNull("its notification is withdrawn", notifications.getNotification(id))
        val now = System.currentTimeMillis()
        assertEquals("it is no firing alert", 0, repo.getActiveAlerts().count { OpenAlerts.isFiring(it, now) })
        val mcp = AppMcpBackend(application, repo, RecordingShellTransport()) { McpConfig(hostIds = setOf(incident.serverId)) }
        assertEquals("nor one MCP's host status reports", emptyList<Any>(), mcp.activeAlerts(incident.serverId))
        val history = history(repo, incident)
        assertEquals("paused", history.status)
        assertEquals("the history says when", paused.pausedAt, history.pausedAt)
        assertEquals(0L, history.resumedAt)

        // Nothing makes it notify while paused: alerts turned off and on, unmuting, polling rounds.
        withContext(main) { model.saveAlertsEnabled(false) }
        waitFor("alerts off") { repo.getSetting("alerts_enabled")?.takeIf { it == "false" } }
        withContext(main) { model.saveAlertsEnabled(true) }
        waitFor("alerts on") { repo.getSetting("alerts_enabled")?.takeIf { it == "true" } }
        delay(1_000)
        assertNull("turning alerts on again does not notify it", notifications.getNotification(id))
        withContext(main) { model.muteAlertForOneHour(incident.id) }
        waitFor("muted") { repo.getActiveAlerts().single().takeIf { it.mutedUntil > 0 } }
        withContext(main) { model.unmuteAlert(incident.id) }
        waitFor("unmuted") { repo.getActiveAlerts().single().takeIf { it.mutedUntil == 0L } }
        delay(1_000)
        assertNull("nor does unmuting it", notifications.getNotification(id))
        waitForPollingRounds(model, main, 2)
        assertNull("nor do the polling rounds", notifications.getNotification(id))
        assertTrue("still paused", OpenAlerts.isPaused(repo.getActiveAlerts().single()))
    }

    @Test
    fun backOnAndStillFailingItOpensAgainWithOneNotification() = withIncident { model, main, repo, incident ->
        val id = alertNotificationId(incident.ruleId, incident.serverId)
        withContext(main) { model.setAutoRefresh(incident.serverId, on = false) }
        val paused = waitFor("the alert pauses") { repo.getActiveAlerts().singleOrNull { OpenAlerts.isPaused(it) } }
        manager.cancelAll()

        withContext(main) { model.setAutoRefresh(incident.serverId, on = true) }
        waitFor("the next check opens it again with a notification") { notifications.getNotification(id) }

        // One notification, not one per check.
        manager.cancelAll()
        waitForPollingRounds(model, main, 2)
        assertNull("no second notification from the checks after", notifications.getNotification(id))

        val reopened = repo.getActiveAlerts().single()
        assertEquals("the same incident", incident.id, reopened.id)
        assertTrue("open again", OpenAlerts.isFiring(reopened, System.currentTimeMillis()))
        val history = history(repo, incident)
        assertEquals("reopened", history.status)
        assertEquals("the history says when it paused", paused.pausedAt, history.pausedAt)
        assertTrue("and when it resumed", history.resumedAt >= history.pausedAt)
    }

    @Test
    fun backOnAndPassingItIsResolved() = withIncident { model, main, repo, incident ->
        val id = alertNotificationId(incident.ruleId, incident.serverId)
        withContext(main) { model.setAutoRefresh(incident.serverId, on = false) }
        val paused = waitFor("the alert pauses") { repo.getActiveAlerts().singleOrNull { OpenAlerts.isPaused(it) } }
        manager.cancelAll()

        // The host answers again before auto refresh is back on.
        val port = repo.getServerById(incident.serverId)!!.port
        ServerSocket(port, 50, InetAddress.getByName(LOOPBACK)).use { listener ->
            val acceptor = Thread { while (!listener.isClosed) runCatching { listener.accept().close() } }.apply { isDaemon = true; start() }
            withContext(main) { model.setAutoRefresh(incident.serverId, on = true) }
            waitFor("the next check resolves it") { repo.getActiveAlerts().takeIf { it.isEmpty() } }
            val history = history(repo, incident)
            assertEquals("resolved", history.status)
            assertEquals("the history says when it paused", paused.pausedAt, history.pausedAt)
            assertTrue("and when it resumed", history.resumedAt >= history.pausedAt)
            assertNull("a resolved alert sends no notification", notifications.getNotification(id))
            listener.close()
            acceptor.join(1_000)
        }
    }

    @Test
    fun ackAllLeavesAPausedAlertToItsNextCheck() = withIncident { model, main, repo, paused ->
        val firing = openIncident(model, main, repo, "router")
        val pausedNotification = alertNotificationId(paused.ruleId, paused.serverId)
        withContext(main) { model.setAutoRefresh(paused.serverId, on = false) }
        waitFor("the alert pauses") { repo.getActiveAlerts().singleOrNull { OpenAlerts.isPaused(it) } }

        withContext(main) { model.acknowledgeAllAlerts() }
        waitFor("Ack All acknowledges the firing alert") { repo.getActiveAlerts().singleOrNull { it.id == firing.id && it.acknowledged } }
        assertEquals("acknowledged", history(repo, firing).status)
        assertNull("and withdraws its notification", notifications.getNotification(alertNotificationId(firing.ruleId, firing.serverId)))
        val untouched = repo.getActiveAlerts().single { it.id == paused.id }
        assertFalse("Ack All leaves the paused alert unacknowledged", untouched.acknowledged)
        assertTrue("and paused", OpenAlerts.isPaused(untouched))
        assertEquals("its history still says paused", "paused", history(repo, paused).status)

        // So the first check after auto refresh is back on opens it again as a firing alert, notifying.
        manager.cancelAll()
        withContext(main) { model.setAutoRefresh(paused.serverId, on = true) }
        waitFor("the next check opens it again with a notification") { notifications.getNotification(pausedNotification) }
        val reopened = repo.getActiveAlerts().single { it.id == paused.id }
        assertTrue("firing, not acknowledged", OpenAlerts.isFiring(reopened, System.currentTimeMillis()))
        assertEquals("reopened", history(repo, paused).status)
    }

    private suspend fun history(repo: AppRepository, incident: ActiveAlertEntity): AlertHistoryEntity =
        repo.getAlertHistory().single { it.activeAlertId == incident.id }

    private suspend fun <T : Any> waitFor(what: String, timeoutMs: Long = 30_000, read: suspend () -> T?): T {
        var value: T? = null
        runCatching { withTimeout(timeoutMs) { while (read().also { value = it } == null) delay(50) } }
        return checkNotNull(value) { "timed out: $what" }
    }

    /** Waits until the app's polling has started [rounds] more rounds. */
    private suspend fun waitForPollingRounds(model: AppViewModel, main: ExecutorCoroutineDispatcher, rounds: Int) {
        var last = withContext(main) { model.lastTelemetryStartMs }
        repeat(rounds) {
            last = waitFor("polling round ${it + 1}", 30_000) { withContext(main) { model.lastTelemetryStartMs }.takeIf { started -> started != last } }
        }
        // The round's checks finish after it starts.
        delay(1_500)
    }

    /**
     * A host [name] on a loopback port nothing listens on, a "Host offline" rule for it, and the
     * incident the app's own polling opens, notifying.
     */
    private suspend fun openIncident(model: AppViewModel, main: ExecutorCoroutineDispatcher, repo: AppRepository, name: String): ActiveAlertEntity {
        val closedPort = ServerSocket(0, 1, InetAddress.getByName(LOOPBACK)).use { it.localPort }
        val host = repo.insertServer(ServerEntity(name = name, host = LOOPBACK, port = closedPort, username = "fixture")).toInt()
        waitWhileOnMain(main, 10_000) { model.servers.value.none { it.id == host } }
        withContext(main) { model.addAlertRule(host, HostChecks.HOST_OFFLINE, "/", 0f, "CRITICAL", "0m") }
        val incident = waitFor("$name's incident opens", 45_000) { repo.getActiveAlerts().singleOrNull { it.serverId == host } }
        waitFor("its notification") { notifications.getNotification(alertNotificationId(incident.ruleId, host)) }
        return incident
    }

    /** [openIncident] for one host, "nas", with the app polling every 5 s. */
    private fun withIncident(block: suspend (AppViewModel, ExecutorCoroutineDispatcher, AppRepository, ActiveAlertEntity) -> Unit) =
        runBlocking<Unit> {
            shadowOf(application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
            // Real time: AppViewModel deliberately does database work on Dispatchers.IO.
            val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
            Dispatchers.setMain(main)
            val store = ViewModelStore()
            val db = AppDatabase.getDatabase(application)
            try {
                TerminalSessionManager.clearAll()
                withContext(Dispatchers.IO) { db.clearAllTables() }
                val repo = AppRepository(db)
                val model = withContext(main) { AppViewModel(application, RecordingShellTransport { _, _ -> "SSH Error: connection refused" }) }
                store.put("test", model)
                withContext(main) { model.saveTelemetryInterval(5) }
                block(model, main, repo, openIncident(model, main, repo, "nas"))
            } finally {
                try {
                    clearViewModelsAndAwaitTerminalJobs(store, main)
                    withContext(Dispatchers.IO) { db.clearAllTables() }
                } finally {
                    Dispatchers.resetMain()
                    main.close()
                    manager.cancelAll()
                }
            }
        }

    private companion object {
        const val LOOPBACK = "127.0.0.1"
    }
}
