package com.jetsetslow.omniterm

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.app.job.JobScheduler
import android.net.ConnectivityManager
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.automation.AlertRunbooks
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.BackupChecks
import com.jetsetslow.omniterm.data.AlertForwarding
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.HostChecks
import com.jetsetslow.omniterm.data.QuickScriptEntity
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.data.ssh.SshCredentials
import com.jetsetslow.omniterm.data.ssh.SshTransport
import com.jetsetslow.omniterm.data.ssh.TerminalSession
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.alertNotificationId
import com.jetsetslow.omniterm.ui.BackupSelection
import com.jetsetslow.omniterm.ui.FleetTargetMode
import com.jetsetslow.omniterm.ui.NotificationLinks
import com.jetsetslow.omniterm.ui.Screen
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExecutorCoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import com.sun.net.httpserver.HttpServer
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** Host checks open incidents from what the host says, and only from that. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class HostCheckAlertsRobolectricTest {
    // A Backup Age rule's password is encrypted with the phone's key store.
    @get:Rule val keyStore = TestAndroidKeyStore()

    @Test
    fun anUnreachableHostOpensAHostOfflineIncident() = withModel(Unreachable()) { repository, model, hostId ->
        withContext(main) { model.addAlertRule(hostId, HostChecks.HOST_OFFLINE, "/", 0f, "CRITICAL", "0m") }
        val alert = withTimeout(15_000) {
            while (repository.getActiveAlerts().isEmpty()) {
                withContext(main) { model.refreshServer(hostId) }
                delay(200)
            }
            repository.getActiveAlerts().single()
        }
        assertEquals(hostId, alert.serverId)
        assertEquals(HostChecks.HOST_OFFLINE, alert.metricName)
        assertEquals(1f, alert.currentValue)
        val ruleId = repository.getAllRules().single().id
        assertEquals("offline", model.hostCheckResults.getValue(ruleId to hostId).summary)
    }

    /** Off because the user shut it down from here is no incident; going down by itself later is. */
    @Test
    fun aHostShutDownFromHereOpensNoIncidentUntilItHasBeenBack() {
        val host = SwitchedHost()
        withModel(host) { repository, model, hostId ->
            shutDownFromHere(repository, model, hostId)
            host.up = false
            refreshUntil(model, hostId) { repository.getServerById(hostId)?.status == "offline" }
            val ruleId = repository.getAllRules().single().id
            refreshUntil(model, hostId) { model.hostCheckResults[ruleId to hostId]?.summary == "offline" }
            repeat(3) { withContext(main) { model.refreshServer(hostId) }; delay(300) }
            withContext(main) { model.awaitAlertSampleApplied() }
            assertEquals(emptyList<Any>(), repository.getActiveAlerts())

            host.up = true
            refreshUntil(model, hostId) { repository.getServerById(hostId)?.status == "online" }
            host.up = false
            refreshUntil(model, hostId) { repository.getActiveAlerts().isNotEmpty() }
        }
    }

    @Test
    fun aHostThatRefusedToShutDownStillAlertsWhenItGoesOffline() {
        val host = SwitchedHost(powerAnswer = "SSH Error: command failed (1): sudo: a password is required")
        withModel(host) { repository, model, hostId ->
            shutDownFromHere(repository, model, hostId)
            host.up = false
            refreshUntil(model, hostId) { repository.getActiveAlerts().isNotEmpty() }
        }
    }

    /** Adds a Host Offline rule, waits for the host to be online and shuts it down as Monitor does. */
    private suspend fun shutDownFromHere(repository: AppRepository, model: AppViewModel, hostId: Int) {
        withContext(main) { model.addAlertRule(hostId, HostChecks.HOST_OFFLINE, "/", 0f, "CRITICAL", "0m") }
        refreshUntil(model, hostId) { repository.getServerById(hostId)?.status == "online" && repository.getAllRules().isNotEmpty() }
        val row = repository.getServerById(hostId)!!
        withContext(main) { model.shutDownSelectedServer(row) }
        waitWhileOnMain(main, 10_000) { model.pendingSudoAction == null }
        withContext(main) { model.confirmPendingSudoAction() }
        waitWhileOnMain(main, 10_000) { model.actionStreamRunning || model.actionStreamOutput.isBlank() }
    }

    private suspend fun refreshUntil(model: AppViewModel, hostId: Int, reached: suspend () -> Boolean) = withTimeout(20_000) {
        while (!reached()) {
            withContext(main) { model.refreshServer(hostId) }
            delay(200)
        }
    }

    /** A host that answers while [up], and [powerAnswer] to a power command. */
    private class SwitchedHost(private val powerAnswer: String = "") : FakeTransport() {
        @Volatile var up = true
        override suspend fun exec(creds: SshCredentials, command: String, stdin: String?): String = when {
            !up -> "SSH Error: connect timed out"
            "poweroff" in command -> powerAnswer
            else -> ""
        }
        override suspend fun testConnection(creds: SshCredentials): String? = if (up) null else "connect timed out"
    }

    /** A rule set to run its runbook starts it on the host when the incident opens; one that only offers it does not. */
    @Test
    fun anIncidentStartsTheRunbookOnlyForARuleSetToRunIt() {
        for (auto in listOf(true, false)) {
            withModel(Unreachable()) { repository, model, hostId ->
                AlertRunbooks.resetCooldowns()
                val scheduler = ApplicationProvider.getApplicationContext<Application>().getSystemService(JobScheduler::class.java)
                scheduler.cancelAll()
                val runbook = saveScript(repository, "Wake it", "systemctl restart networking")
                withContext(main) {
                    model.addAlertRule(hostId, HostChecks.HOST_OFFLINE, "/", 0f, "CRITICAL", "0m", runbookScriptId = runbook, runbookAuto = auto)
                }
                withTimeout(15_000) {
                    while (repository.getActiveAlerts().isEmpty()) {
                        withContext(main) { model.refreshServer(hostId) }
                        delay(200)
                    }
                }
                // The row is inserted before the same evaluation starts the runbook, so looking
                // straight after it appears can land in between. Wait for that evaluation to end.
                withContext(main) { model.awaitAlertSampleApplied() }
                val ruleId = repository.getAllRules().single().id
                assertEquals("auto=$auto", auto, scheduler.getPendingJob(AlertRunbooks.jobId(ruleId, hostId)) != null)
                scheduler.cancelAll()
            }
        }
    }

    /** With the phone itself off the network every host looks down, which says nothing about them. */
    @Test
    fun noHostOfflineIncidentWhileThePhoneHasNoNetwork() = withModel(Unreachable()) { repository, model, hostId ->
        val application = ApplicationProvider.getApplicationContext<Application>()
        val connectivity = shadowOf(application.getSystemService(ConnectivityManager::class.java))
        connectivity.setDefaultNetworkActive(false)
        connectivity.setActiveNetworkInfo(null)
        withContext(main) { model.addAlertRule(hostId, HostChecks.HOST_OFFLINE, "/", 0f, "CRITICAL", "0m") }
        withTimeout(15_000) {
            while (repository.getServerById(hostId)?.status != "offline") delay(50)
        }
        repeat(5) {
            withContext(main) { model.refreshServer(hostId) }
            delay(300)
        }
        // The status poll proves a row landed, not that its evaluation ran (the same gap
        // awaitAlertSampleApplied covers above): wait for the last evaluation to end.
        withContext(main) { model.awaitAlertSampleApplied() }
        assertTrue(repository.getActiveAlerts().isEmpty())
    }

    /**
     * A failed unit opens an incident naming it, and the metrics polls that follow leave it open:
     * they carry no reading for a host check, which must not count as "recovered".
     */
    @Test
    fun aFailedServiceOpensAnIncidentThatMetricsPollsLeaveOpen() {
        val host = AnsweringHost()
        withModel(host) { repository, model, hostId ->
            withContext(main) { model.addAlertRule(hostId, HostChecks.FAILED_SERVICES, "/", 0f, "WARNING", "0m") }
            val alert = withTimeout(15_000) {
                while (repository.getActiveAlerts().isEmpty()) {
                    withContext(main) { model.refreshServer(hostId) }
                    delay(200)
                }
                repository.getActiveAlerts().single()
            }
            assertEquals(HostChecks.FAILED_SERVICES, alert.metricName)
            assertEquals(2f, alert.currentValue)
            val ruleId = repository.getAllRules().single().id
            assertEquals(
                "2 failed services: nginx.service, smartd.service",
                model.hostCheckResults.getValue(ruleId to hostId).summary,
            )

            val polled = host.metricsRuns.get()
            withTimeout(15_000) {
                while (host.metricsRuns.get() < polled + 6) {
                    withContext(main) { model.refreshServer(hostId) }
                    delay(100)
                }
            }
            assertEquals(1, repository.getActiveAlerts().size)
            assertEquals("the probe ran once: it is due once a minute", 1, host.probeRuns.get())
        }
    }

    /**
     * A full disk whose mount then stops answering was not seen to recover: its incident stays open
     * while the rest of the disk list is still read, and closes once the mount reads below the limit.
     */
    @Test
    fun aDiskIncidentStaysOpenWhileItsMountDoesNotAnswer() {
        val full = "/dev/sdb 100 95 5 95% /mnt/nas\n"
        val host = AnsweringHost().apply { disks = full }
        withModel(host) { repository, model, hostId ->
            withContext(main) { model.addAlertRule(hostId, "Disk Usage", "/mnt/nas", 80f, "WARNING", "0m") }
            refreshUntil(model, hostId) { repository.getActiveAlerts().isNotEmpty() }

            host.disks = "!PARTIAL df did not answer within 5s - an unreachable network mount (NFS/SMB) blocks it. Not read: /mnt/nas\n"
            refreshUntil(model, hostId) { withContext(main) { model.hostMetricsById[hostId]?.disksUnread == true } }
            val polled = host.metricsRuns.get()
            refreshUntil(model, hostId) { host.metricsRuns.get() >= polled + 3 }
            model.awaitAlertSampleApplied()
            assertEquals("not measured is not recovered", 1, repository.getActiveAlerts().size)

            host.disks = full.replace("95 5 95%", "20 80 20%")
            refreshUntil(model, hostId) { repository.getActiveAlerts().isEmpty() }
        }
    }

    /**
     * A failing Script Check opens an incident with the script's exit status and the line it printed,
     * and the metrics polls that follow leave it open. The script runs once a minute; the probe,
     * which no rule needs, never runs.
     */
    @Test
    fun aFailingScriptCheckOpensAnIncidentThatMetricsPollsLeaveOpen() {
        val host = AnsweringHost()
        withModel(host) { repository, model, hostId ->
            val scriptId = saveScript(repository, "Backups fresh", "check-backups --max-age {{age=1d}}")
            withContext(main) {
                model.addAlertRule(hostId, HostChecks.SCRIPT_CHECK, "/", 0f, "WARNING", "0m", target = scriptId.toString())
            }
            val alert = withTimeout(15_000) {
                while (repository.getActiveAlerts().isEmpty()) {
                    withContext(main) { model.refreshServer(hostId) }
                    delay(200)
                }
                repository.getActiveAlerts().single()
            }
            assertEquals(HostChecks.SCRIPT_CHECK, alert.metricName)
            assertEquals(2f, alert.currentValue)
            val ruleId = repository.getAllRules().single().id
            assertEquals("exit 2: nas is 3 days old", model.hostCheckResults.getValue(ruleId to hostId).summary)
            assertTrue("the placeholder took its default", host.commands.any { "check-backups --max-age 1d" in it })

            val polled = host.metricsRuns.get()
            withTimeout(15_000) {
                while (host.metricsRuns.get() < polled + 6) {
                    withContext(main) { model.refreshServer(hostId) }
                    delay(100)
                }
            }
            assertEquals(1, repository.getActiveAlerts().size)
            assertEquals("the script ran once: it is due once a minute", 1, host.scriptRuns.get())
            assertEquals(0, host.probeRuns.get())
        }
    }

    /** A check runs without anyone confirming it, so a script that looks destructive never runs as one. */
    @Test
    fun aDestructiveScriptNeverRunsAsACheck() {
        val host = AnsweringHost()
        withModel(host) { repository, model, hostId ->
            val scriptId = saveScript(repository, "Prune", "rm -rf /srv/backup/old")
            withContext(main) {
                model.addAlertRule(hostId, HostChecks.SCRIPT_CHECK, "/", 0f, "WARNING", "0m", target = scriptId.toString())
            }
            val ruleId = withTimeout(5_000) {
                while (repository.getAllRules().isEmpty()) delay(20)
                repository.getAllRules().single().id
            }
            withTimeout(15_000) {
                while (host.metricsRuns.get() < 2) {
                    withContext(main) { model.refreshServer(hostId) }
                    delay(200)
                }
            }
            waitWhileOnMain(main, 15_000) { model.hostCheckResults[ruleId to hostId] == null }
            val result = model.hostCheckResults.getValue(ruleId to hostId)
            assertNull(result.value)
            assertTrue(result.summary, result.summary.startsWith("Not checked: A check runs every minute without asking"))
            assertTrue(host.commands.none { "rm -rf" in it })
            assertTrue(repository.getActiveAlerts().isEmpty())
        }
    }

    /**
     * An alert's runbook fills in Broadcast with that script and that host, and waits for the Run
     * confirmation Fleet shows: nothing reaches the host before it.
     */
    @Test
    fun anAlertsRunbookWaitsInFleetForConfirmation() {
        val host = AnsweringHost()
        withModel(host) { repository, model, hostId ->
            val runbookId = saveScript(repository, "Restart backups", "systemctl restart backup.service")
            withContext(main) {
                model.addAlertRule(hostId, HostChecks.FAILED_SERVICES, "/", 0f, "WARNING", "0m", runbookScriptId = runbookId)
            }
            val rule = withTimeout(5_000) {
                while (repository.getAllRules().isEmpty()) delay(20)
                repository.getAllRules().single()
            }
            assertEquals(runbookId, rule.runbookScriptId)
            withContext(main) { model.openRunbook(rule.id, hostId) }
            waitWhileOnMain(main) { !model.pendingRunbookConfirm }
            withContext(main) {
                // It opens over the current screen, in Fleet's Broadcast popup, not on Fleet.
                assertNotEquals(Screen.Fleet, model.currentScreen)
                assertEquals(hostId, model.runbookHostId)
                assertEquals(FleetTargetMode.Servers, model.broadcastTargetMode)
                assertEquals(listOf(hostId), model.broadcastTargetServerIds.toList())
                assertEquals("systemctl restart backup.service", model.broadcastCommandText)
                assertEquals(runbookId, model.broadcastPreset?.id)
            }
            assertTrue(host.commands.none { "backup.service" in it })

            // Deleting the script takes it off the rule.
            repository.deleteScript(repository.getAllScripts().single { it.id == runbookId })
            assertNull(repository.getAllRules().single().runbookScriptId)
        }
    }

    /**
     * A host check added while the host's probe runs is read by a probe right after that one, not
     * at the next poll: the running probe was sent before the rule existed.
     */
    @Test
    fun aHostCheckAddedDuringAProbeIsReadRightAfterIt() {
        val answer = CountDownLatch(1)
        val host = AnsweringHost(probeGate = answer)
        withModel(host) { repository, model, hostId ->
            try {
                withContext(main) { model.addAlertRule(hostId, HostChecks.FAILED_SERVICES, "/", 0f, "WARNING", "0m") }
                withTimeout(15_000) {
                    while (host.probeStarted.count > 0) {
                        withContext(main) { model.refreshServer(hostId) }
                        delay(200)
                    }
                }
                withContext(main) { model.addAlertRule(hostId, HostChecks.REBOOT_REQUIRED, "/", 0f, "WARNING", "0m") }
                val rebootRule = withTimeout(5_000) {
                    while (repository.getAllRules().size < 2) delay(10)
                    repository.getAllRules().single { it.metricName == HostChecks.REBOOT_REQUIRED }.id
                }
                // Let the new rule's own start request land while the first probe still runs.
                delay(500)
                answer.countDown()

                // No refresh: the next poll is 15 s away, so only the queued probe can read it now.
                waitWhileOnMain(main, timeoutMillis = 5_000) { model.hostCheckResults[rebootRule to hostId] == null }
                assertEquals(2, host.probeRuns.get())
            } finally {
                answer.countDown()
            }
        }
    }

    /**
     * U4-10: a poll that lands while a host check is being added waits for the add, so the new
     * rule is probed at once by that poll. Before the shared lock, a poll slipping between the
     * add's due-time clear and its insert set the due time with the old rules and probed
     * without the new one, which then waited a whole interval. The seams hold the add between
     * its clear and its insert, and report the poll that found the lock taken.
     */
    @Test
    fun aPollDuringAHostCheckRuleAddStillChecksTheNewRuleAtOnce() {
        val host = AnsweringHost()
        withModel(host) { repository, model, hostId ->
            val entered = CompletableDeferred<Unit>()
            val gate = CompletableDeferred<Unit>()
            val contended = CompletableDeferred<Unit>()
            try {
                withContext(main) { model.addAlertRule(hostId, HostChecks.FAILED_SERVICES, "/", 0f, "WARNING", "0m") }
                withTimeout(15_000) {
                    while (true) {
                        val failedRule = repository.getAllRules().singleOrNull()?.id
                        if (host.probeRuns.get() == 1 && failedRule != null &&
                            withContext(main) { model.hostCheckResults[failedRule to hostId] } != null
                        ) break
                        withContext(main) { model.refreshServer(hostId) }
                        delay(200)
                    }
                }
                model.beforeHostCheckRuleInsert = {
                    entered.complete(Unit)
                    gate.await()
                }
                model.onHostCheckLockContended = { contended.complete(Unit) }

                withContext(main) { model.addAlertRule(hostId, HostChecks.REBOOT_REQUIRED, "/", 0f, "WARNING", "0m") }
                withTimeout(15_000) { entered.await() }

                withContext(main) { model.refreshServer(hostId) }
                // The old code probes here with the rules read before the insert; the new one
                // finds the add holding the lock and waits.
                withTimeout(15_000) {
                    while (!contended.isCompleted && host.probeRuns.get() < 2) delay(10)
                }
                gate.complete(Unit)

                val rebootRule = withTimeout(5_000) {
                    while (repository.getAllRules().size < 2) delay(10)
                    repository.getAllRules().single { it.metricName == HostChecks.REBOOT_REQUIRED }.id
                }
                // No refresh: only the poll that waited can read the new rule now.
                waitWhileOnMain(main, timeoutMillis = 5_000) { model.hostCheckResults[rebootRule to hostId] == null }
                assertEquals(2, host.probeRuns.get())
            } finally {
                gate.complete(Unit)
                model.beforeHostCheckRuleInsert = null
                model.onHostCheckLockContended = null
            }
        }
    }

    /**
     * A host-check probe that finishes after its host was deleted opens nothing for that host:
     * neither from a rule the deletion took with it, nor from a global rule that survives it.
     * The probe answers only once the gate opens, by which time the host is gone.
     */
    @Test
    fun probeCompletingAfterHostDeletionCreatesNoIncident() {
        for (global in listOf(false, true)) {
            val gate = CountDownLatch(1)
            val host = AnsweringHost(probeGate = gate)
            withModel(host) { repository, model, hostId ->
                try {
                    val application = ApplicationProvider.getApplicationContext<Application>()
                    shadowOf(application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
                    withContext(main) {
                        model.addAlertRule(if (global) 0 else hostId, HostChecks.FAILED_SERVICES, "/", 0f, "WARNING", "0m")
                    }
                    withTimeout(15_000) {
                        while (host.probeStarted.count > 0) {
                            withContext(main) { model.refreshServer(hostId) }
                            delay(200)
                        }
                    }
                    val ruleId = repository.getAllRules().single().id
                    withContext(Dispatchers.IO) { repository.deleteServerAndDependents(hostId) }
                    assertNull(repository.getServerById(hostId))
                    if (global) {
                        assertEquals("a global rule survives its host", ruleId, repository.getAllRules().single().id)
                    }

                    gate.countDown()
                    // Nothing should ever appear, so this waits it out; with the defect the
                    // probe's reading opens an incident for the deleted host within milliseconds.
                    val raised = withTimeoutOrNull(5_000) {
                        while (repository.getActiveAlerts().none { it.serverId == hostId }) delay(50)
                    }
                    assertNull("no incident for the deleted host (global=$global)", raised)
                    assertTrue(repository.getActiveAlerts().isEmpty())
                    val manager = application.getSystemService(NotificationManager::class.java)
                    assertNull(
                        "nor a notification",
                        shadowOf(manager).getNotification(alertNotificationId(ruleId, hostId)),
                    )
                } finally {
                    gate.countDown()
                }
            }
        }
    }

    /**
     * A Script Check probe that finishes after its script was deleted opens nothing: the delete
     * (which now takes the alert lock and collects the doomed rules before its cascade) wins the
     * race, and the probe's reading is dropped when it re-reads its rule under the same lock.
     * The probe answers only once the gate opens, by which time the script, its rule and any
     * incident are gone.
     */
    @Test
    fun probeCompletingAfterScriptDeletionCreatesNoIncident() {
        val gate = CountDownLatch(1)
        val host = AnsweringHost(scriptGate = gate)
        withModel(host) { repository, model, hostId ->
            try {
                val application = ApplicationProvider.getApplicationContext<Application>()
                shadowOf(application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
                val scriptId = saveScript(repository, "Backups fresh", "check-backups one")
                withContext(main) {
                    model.addAlertRule(hostId, HostChecks.SCRIPT_CHECK, "/", 0f, "WARNING", "0m", target = scriptId.toString())
                }
                withTimeout(15_000) {
                    while (host.scriptStarted.count > 0) {
                        withContext(main) { model.refreshServer(hostId) }
                        delay(200)
                    }
                }
                val ruleId = repository.getAllRules().single().id
                val script = repository.getAllScripts().single { it.id == scriptId }
                withContext(main) { model.deleteQuickScript(script) }
                withTimeout(15_000) {
                    while (repository.getAllScripts().any { it.id == scriptId }) delay(50)
                }
                assertTrue("its script check went with it", repository.getAllRules().none { it.id == ruleId })

                gate.countDown()
                val raised = withTimeoutOrNull(5_000) {
                    while (repository.getActiveAlerts().none { it.serverId == hostId }) delay(50)
                }
                assertNull("no incident for the deleted script's rule", raised)
                assertTrue(repository.getActiveAlerts().isEmpty())
                val manager = application.getSystemService(NotificationManager::class.java)
                assertNull(
                    "nor a notification",
                    shadowOf(manager).getNotification(alertNotificationId(ruleId, hostId)),
                )
            } finally {
                gate.countDown()
            }
        }
    }

    /**
     * Backgrounding the app pauses host checks between checks: a round already running finishes
     * the check in flight (its exec cannot be un-sent), but the next check in the round never
     * reaches the host while probing is stopped.
     */
    @Test
    fun stoppingPausesHostChecksBetweenChecks() {
        val gate = CountDownLatch(1)
        val host = AnsweringHost(scriptGate = gate)
        withModel(host) { repository, model, hostId ->
            try {
                val first = saveScript(repository, "First check", "check-backups one")
                val second = saveScript(repository, "Second check", "check-backups two")
                withContext(main) {
                    model.addAlertRule(hostId, HostChecks.SCRIPT_CHECK, "/", 0f, "WARNING", "0m", target = first.toString())
                    model.addAlertRule(hostId, HostChecks.SCRIPT_CHECK, "/", 0f, "WARNING", "0m", target = second.toString())
                }
                withTimeout(15_000) {
                    while (host.scriptStarted.count > 0) {
                        withContext(main) { model.refreshServer(hostId) }
                        delay(200)
                    }
                }
                model.setTelemetryProbingStopped(true)
                gate.countDown()
                delay(4_000)
                assertEquals("only the check in flight ran", 1, host.scriptRuns.get())
                assertTrue(
                    "the next check in the round never reached the host",
                    host.commands.none { "check-backups two" in it },
                )
            } finally {
                gate.countDown()
                model.setTelemetryProbingStopped(false)
            }
        }
    }

    /**
     * Probing stopped while a script check is in flight: its reading is rechecked inside the
     * alert lock and dropped — no incident and no notification while stopped — and the due
     * time is rewound, so the first poll after resume checks again and raises the incident.
     */
    @Test
    fun stoppingMidFlightDropsTheReadingAndResumeRechecks() {
        val gate = CountDownLatch(1)
        val host = AnsweringHost(scriptGate = gate)
        withModel(host) { repository, model, hostId ->
            try {
                val scriptId = saveScript(repository, "Gated check", "check-backups gated")
                var ruleId = 0
                withContext(main) {
                    model.addAlertRule(hostId, HostChecks.SCRIPT_CHECK, "/", 0f, "WARNING", "0m", target = scriptId.toString())
                }
                withTimeout(15_000) {
                    while (host.scriptStarted.count > 0) {
                        withContext(main) { model.refreshServer(hostId) }
                        delay(200)
                    }
                }
                ruleId = repository.getAllRules().single { it.metricName == HostChecks.SCRIPT_CHECK }.id
                model.setTelemetryProbingStopped(true)
                gate.countDown()
                delay(4_000)
                assertTrue("no incident from the stopped reading", repository.getActiveAlerts().isEmpty())
                val application = ApplicationProvider.getApplicationContext<Application>()
                val manager = application.getSystemService(NotificationManager::class.java)
                assertNull(
                    "and no notification while stopped",
                    shadowOf(manager).getNotification(alertNotificationId(ruleId, hostId)),
                )

                // Resume: the rewound due time makes the next poll check again at once.
                model.setTelemetryProbingStopped(false)
                withTimeout(15_000) {
                    while (repository.getActiveAlerts().none { it.ruleId == ruleId }) {
                        withContext(main) { model.refreshServer(hostId) }
                        delay(200)
                    }
                }
                assertEquals(2, host.scriptRuns.get())
            } finally {
                gate.countDown()
                model.setTelemetryProbingStopped(false)
            }
        }
    }

    /**
     * A forwarded alert whose first delivery fails with a server error is retried from the
     * settings as they stand when the retry comes: switching forwarding off in between stops it.
     */
    @Test
    fun forwardingRetryStopsWhenForwardingIsSwitchedOff() {
        val hits = AtomicInteger()
        val reached = CountDownLatch(1)
        val site = HttpServer.create(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0)
        site.createContext("/hook") { exchange ->
            hits.incrementAndGet()
            reached.countDown()
            exchange.sendResponseHeaders(500, -1)
            exchange.close()
        }
        site.start()
        try {
            withModel(Unreachable()) { repository, model, hostId ->
                withContext(main) {
                    model.saveAlertForwarding(
                        AlertForwarding.Config(
                            kind = AlertForwarding.KIND_WEBHOOK,
                            url = "http://127.0.0.1:${site.address.port}/hook",
                        ),
                    )
                    model.addAlertRule(hostId, HostChecks.HOST_OFFLINE, "/", 0f, "CRITICAL", "0m")
                }
                withTimeout(15_000) {
                    while (reached.count > 0) {
                        withContext(main) { model.refreshServer(hostId) }
                        delay(200)
                    }
                }
                // The first delivery failed with a 500; its retry is due in a few seconds.
                withContext(main) { model.saveAlertForwarding(AlertForwarding.Config()) }
                delay(7_000)
                assertEquals("no retry once forwarding is off", 1, hits.get())
                assertTrue(repository.getActiveAlerts().single().serverId == hostId)
            }
        } finally {
            site.stop(0)
        }
    }

    /**
     * A Backup Age rule reads its repository with the password on the command's input, opens an
     * incident for a backup older than its limit, and reads the repository once in 15 minutes
     * however often the host is polled. The password is kept only encrypted.
     */
    @Test
    fun anOldBackupOpensAnIncidentAndThePasswordTravelsOnlyOnInput() {
        val host = AnsweringHost()
        withModel(host) { repository, model, hostId ->
            val target = BackupChecks.encode(BackupChecks.Target(BackupChecks.Tool.RESTIC, "/srv/restic"))
            withContext(main) {
                model.addAlertRule(hostId, HostChecks.BACKUP_AGE, "/", 26f, "WARNING", "0m", target = target, secret = BACKUP_PASSWORD)
            }
            val alert = withTimeout(15_000) {
                while (repository.getActiveAlerts().isEmpty()) {
                    withContext(main) { model.refreshServer(hostId) }
                    delay(200)
                }
                repository.getActiveAlerts().single()
            }
            assertEquals(HostChecks.BACKUP_AGE, alert.metricName)
            assertTrue("the fixture snapshot is from 2026-01-01", alert.currentValue > 26f)
            val ruleId = repository.getAllRules().single().id
            assertTrue(model.hostCheckResults.getValue(ruleId to hostId).summary.endsWith("old (snapshot 718e5335)"))
            assertEquals(listOf("$BACKUP_PASSWORD\n"), host.backupInputs.toList())
            assertTrue("never in a command", host.commands.none { BACKUP_PASSWORD in it })
            val stored = withContext(Dispatchers.IO) { AppDatabase.getDatabase(ApplicationProvider.getApplicationContext()).alertRuleDao().getAllRules() }.single()
            assertTrue("stored encrypted", stored.secret.startsWith("enc:v1:") && BACKUP_PASSWORD !in stored.secret)
            assertEquals("and read back as typed", BACKUP_PASSWORD, repository.getAllRules().single().secret)

            val polled = host.metricsRuns.get()
            withTimeout(15_000) {
                while (host.metricsRuns.get() < polled + 6) {
                    withContext(main) { model.refreshServer(hostId) }
                    delay(100)
                }
            }
            assertEquals("the repository is read once in 15 minutes", 1, host.backupInputs.size)
            assertEquals(1, repository.getActiveAlerts().size)
        }
    }

    /**
     * An Image Updates rule counts the images whose registry digest the host never pulled, and the
     * registries are asked once however often the host is polled (the rule path reuses a check up
     * to 6 hours old). Containers → Images then shows that same check, but its button is a deliberate
     * tap: it always asks again, however fresh the report is — the busy state while one runs is
     * the only throttle.
     */
    @Test
    fun anImageWithANewerBuildOpensAnIncidentAndRegistriesAreAskedOnce() {
        val host = AnsweringHost()
        withModel(host) { repository, model, hostId ->
            val application = ApplicationProvider.getApplicationContext<Application>()
            shadowOf(application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
            withContext(main) { model.addAlertRule(hostId, HostChecks.IMAGE_UPDATES, "/", 0f, "WARNING", "0m") }
            val alert = withTimeout(15_000) {
                while (repository.getActiveAlerts().isEmpty()) {
                    withContext(main) { model.refreshServer(hostId) }
                    delay(200)
                }
                repository.getActiveAlerts().single()
            }
            assertEquals(HostChecks.IMAGE_UPDATES, alert.metricName)
            assertEquals(1f, alert.currentValue)
            val ruleId = repository.getAllRules().single().id
            assertEquals("1 image with an update: registry:5000/team/app:latest", model.hostCheckResults.getValue(ruleId to hostId).summary)
            // Its notification names the image too, and opens the list of them.
            val shown = withTimeout(10_000) {
                val manager = shadowOf(application.getSystemService(NotificationManager::class.java))
                var notice = manager.getNotification(alertNotificationId(ruleId, hostId))
                while (notice == null) { delay(50); notice = manager.getNotification(alertNotificationId(ruleId, hostId)) }
                notice
            }
            assertTrue("registry:5000/team/app:latest" in shown.extras.getCharSequence(Notification.EXTRA_BIG_TEXT).toString())
            assertEquals(NotificationLinks.imageUpdates(hostId), shadowOf(shown.contentIntent).savedIntent.dataString)
            withContext(main) { model.openImageUpdates(hostId) }
            waitWhileOnMain(main, 10_000) { model.currentScreen != Screen.Infra }
            withContext(main) {
                assertEquals(hostId, model.imageUpdateListHostId)
                assertEquals(hostId, model.selectedServerId)
                model.imageUpdateListHostId = null
            }
            val polled = host.metricsRuns.get()
            withTimeout(15_000) {
                while (host.metricsRuns.get() < polled + 6) {
                    withContext(main) { model.refreshServer(hostId) }
                    delay(100)
                }
            }
            assertEquals("the rule check asked the registries once", 1, host.registryChecks.get())

            // A manual tap is deliberate, so it forces a fresh check even though the rule's
            // report is seconds old; a second tap, once the first has finished (the busy
            // state is the only throttle), forces another.
            val ruleCheckedAt = withContext(main) {
                model.selectedServerId = hostId
                assertEquals(1, model.imageUpdateReports.getValue(hostId).updates.size)
                model.imageUpdateReports.getValue(hostId).checkedAt
            }
            withContext(main) { model.checkImageUpdates() }
            waitWhileOnMain(main, 15_000) {
                model.imageUpdateReports[hostId]?.checkedAt == ruleCheckedAt || hostId in model.imageUpdatesChecking
            }
            val firstManualCheckedAt = withContext(main) {
                assertEquals(1, model.imageUpdateReports.getValue(hostId).updates.size)
                model.imageUpdateReports.getValue(hostId).checkedAt
            }
            assertEquals("a manual check always re-asks", 2, host.registryChecks.get())
            assertTrue("the manual check replaced the rule's report", firstManualCheckedAt > ruleCheckedAt)

            // Let the clock tick past that timestamp, so the next check's is strictly later.
            delay(100)
            withContext(main) { model.checkImageUpdates() }
            waitWhileOnMain(main, 15_000) {
                model.imageUpdateReports[hostId]?.checkedAt == firstManualCheckedAt || hostId in model.imageUpdatesChecking
            }
            val secondManualCheckedAt = withContext(main) { model.imageUpdateReports.getValue(hostId).checkedAt }
            assertEquals("a second manual check re-asks again", 3, host.registryChecks.get())
            assertTrue("the second manual check advanced the report", secondManualCheckedAt > firstManualCheckedAt)

            // The automatic rule path still reuses that fresh report: polling the host again
            // within its interval asks nothing more.
            val polledAfterManual = host.metricsRuns.get()
            withTimeout(15_000) {
                while (host.metricsRuns.get() < polledAfterManual + 6) {
                    withContext(main) { model.refreshServer(hostId) }
                    delay(100)
                }
            }
            assertEquals("the rule check reuses the fresh report within its interval", 3, host.registryChecks.get())

            // An update or a pull ran since: the report no longer holds, however fresh it is.
            // Host checks run at most once a minute; adding a rule makes them due at once.
            withContext(main) { model.imageUpdateReports[hostId] = model.imageUpdateReports.getValue(hostId).copy(outdated = true) }
            withContext(main) { model.addAlertRule(hostId, HostChecks.REBOOT_REQUIRED, "/", 0f, "WARNING", "0m") }
            withTimeout(15_000) {
                while (host.registryChecks.get() < 4) {
                    withContext(main) { model.refreshServer(hostId) }
                    delay(100)
                }
            }
            waitWhileOnMain(main, 10_000) { model.imageUpdateReports.getValue(hostId).outdated }
        }
    }

    /**
     * A Backup Age rule comes back from a backup with its repository and password, switched off:
     * it runs a command on the host by itself, so it waits until it is turned on again. So does an
     * Image Updates rule, whose host asks registries on the internet.
     */
    @Test
    fun aRestoredBackupCheckKeepsItsPasswordAndComesBackOff() = withModel(Unreachable()) { repository, model, _ ->
        val application = ApplicationProvider.getApplicationContext<Application>()
        val target = BackupChecks.encode(BackupChecks.Target(BackupChecks.Tool.BORG, "/srv/borg", "nas-*"))
        withContext(main) {
            model.addAlertRule(0, HostChecks.BACKUP_AGE, "/", 30f, "WARNING", "0m", target = target, secret = BACKUP_PASSWORD)
            model.addAlertRule(0, HostChecks.FAILED_SERVICES, "/", 0f, "WARNING", "0m")
            model.addAlertRule(0, HostChecks.IMAGE_UPDATES, "/", 0f, "WARNING", "0m")
        }
        withTimeout(5_000) { while (repository.getAllRules().size < 3) delay(20) }
        val selection = BackupSelection.NONE.copy(alertRules = true)
        val uri = android.net.Uri.parse("content://backup-fixture/backup-age.json")
        val bytes = java.io.ByteArrayOutputStream()
        shadowOf(application.contentResolver).registerOutputStream(uri, bytes)
        val exported = kotlinx.coroutines.CompletableDeferred<Boolean>()
        withContext(main) { model.exportBackup(uri, "backup-age-passphrase", application, selection) { ok, _ -> exported.complete(ok) } }
        assertTrue(withTimeout(10_000) { exported.await() })
        waitWhileOnMain(main) { model.backupExportRunning }
        val backup = bytes.toString(Charsets.UTF_8)
        assertFalse("the backup file is encrypted", BACKUP_PASSWORD in backup)

        withContext(Dispatchers.IO) { AppDatabase.getDatabase(application).alertRuleDao().getAllRules().forEach { repository.deleteRule(it) } }
        val restored = kotlinx.coroutines.CompletableDeferred<Pair<Boolean, String>>()
        withContext(main) { model.restoreEncryptedBackup(backup, "backup-age-passphrase", selection) { ok, message -> restored.complete(ok to message) } }
        val (ok, message) = withTimeout(10_000) { restored.await() }
        assertTrue(message, ok)
        waitWhileOnMain(main) { model.backupRestoreRunning }
        val rules = repository.getAllRules()
        val backupRule = rules.single { it.metricName == HostChecks.BACKUP_AGE }
        assertEquals(target, backupRule.target)
        assertEquals(BACKUP_PASSWORD, backupRule.secret)
        assertFalse("restored switched off", backupRule.enabled)
        assertFalse("an image check too", rules.single { it.metricName == HostChecks.IMAGE_UPDATES }.enabled)
        assertTrue("other rules keep their state", rules.single { it.metricName == HostChecks.FAILED_SERVICES }.enabled)
    }

    private suspend fun saveScript(repository: AppRepository, name: String, command: String): Int {
        repository.insertScript(QuickScriptEntity(emoji = "LIN", name = name, command = command, color = "cyan"))
        return repository.getAllScripts().single { it.name == name }.id
    }

    private lateinit var main: ExecutorCoroutineDispatcher

    private companion object {
        const val BACKUP_PASSWORD = "correct horse battery"
    }

    private fun withModel(transport: SshTransport, body: suspend (AppRepository, AppViewModel, Int) -> Unit) = runBlocking {
        // Real time: AppViewModel deliberately does database work on Dispatchers.IO.
        main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        Dispatchers.setMain(main)
        val store = ViewModelStore()
        try {
            val application = ApplicationProvider.getApplicationContext<Application>()
            val db = AppDatabase.getDatabase(application)
            withContext(Dispatchers.IO) { db.clearAllTables() }
            val repository = AppRepository(db)
            // .invalid never resolves, so the direct port probe fails and the SSH route is tried.
            val hostId = repository.insertServer(ServerEntity(name = "Lab", host = "lab.invalid", username = "fixture")).toInt()
            val model = withContext(main) { AppViewModel(application, transport) }
            store.put("test", model)
            body(repository, model, hostId)
        } finally {
            try {
                clearViewModelsAndAwaitTerminalJobs(store, main)
            } finally {
                Dispatchers.resetMain()
                main.close()
            }
        }
    }

    private abstract class FakeTransport : SshTransport {
        override suspend fun execStream(
            creds: SshCredentials,
            command: String,
            stdin: String?,
            onChunk: suspend (String) -> Unit,
        ): String = exec(creds, command, stdin)

        override suspend fun testConnection(creds: SshCredentials): String? = null

        override suspend fun openShell(
            creds: SshCredentials,
            cols: Int,
            rows: Int,
            onPhaseChange: ((String) -> Unit)?,
        ): TerminalSession = error("No shell is opened in these tests")
    }

    /** Every command fails as an unreachable server does. */
    private class Unreachable : FakeTransport() {
        override suspend fun exec(creds: SshCredentials, command: String, stdin: String?): String = "SSH Error: connect timed out"
        override suspend fun testConnection(creds: SshCredentials): String? = "connect timed out"
    }

    /**
     * A Linux host with healthy metrics, two failed systemd units and a backup check that fails with
     * exit 2. It keeps every command it was sent. Given [probeGate], the host-check probe answers
     * only once the gate opens.
     */
    private class AnsweringHost(
        private val probeGate: CountDownLatch? = null,
        private val scriptGate: CountDownLatch? = null,
    ) : FakeTransport() {
        val probeRuns = AtomicInteger()
        val probeStarted = CountDownLatch(1)
        val metricsRuns = AtomicInteger()
        val scriptRuns = AtomicInteger()
        val scriptStarted = CountDownLatch(1)
        val commands = ConcurrentLinkedQueue<String>()
        val backupInputs = ConcurrentLinkedQueue<String>()
        val registryChecks = AtomicInteger()
        /** Rows of the metrics' disk list, after the root one. */
        @Volatile var disks = ""

        override suspend fun exec(creds: SshCredentials, command: String, stdin: String?): String {
            commands.add(command)
            return when {
                "!RUNTIME" in command -> "!RUNTIME docker\n" +
                    "docker\tregistry:5000/team/app:latest\t[\"registry:5000/team/app@sha256:old\"]\n" +
                    "docker\tnginx:1.27\t[\"nginx@sha256:aaa\"]\n"
                "ck(){" in command -> {
                    registryChecks.incrementAndGet()
                    "!OK\tregistry:5000/team/app:latest\tsha256:new\n!OK\tdocker.io/library/nginx:1.27\tsha256:aaa\n"
                }
                "echo '@BACKUP'" in command -> {
                    backupInputs.add(stdin.orEmpty())
                    if (stdin == "$BACKUP_PASSWORD\n") {
                        "@BACKUP\n[{\"time\":\"2026-01-01T00:00:00Z\",\"short_id\":\"718e5335\"}]\n\n!RC 0\n@ERR\n"
                    } else {
                        "@BACKUP\n\n!RC 12\n@ERR\n{\"message_type\":\"exit_error\",\"code\":12,\"message\":\"Fatal: wrong password or no key found\"}\n"
                    }
                }
                "check-backups" in command -> {
                    scriptRuns.incrementAndGet()
                    scriptStarted.countDown()
                    scriptGate?.await(10, TimeUnit.SECONDS)
                    "SSH Error: command failed (2): nas is 3 days old"
                }
                "echo '@FAILED'" in command -> {
                    probeRuns.incrementAndGet()
                    probeStarted.countDown()
                    probeGate?.await(10, TimeUnit.SECONDS)
                    "@FAILED\n!OK\nnginx.service\nsmartd.service\n@CONTAINERS\n@ZFS\n@MDSTAT\n@UPS\n@REBOOT\n"
                }
                "echo '@MEM'" in command -> {
                    metricsRuns.incrementAndGet()
                    "@OS\nLinux\n@CPU\n100.0 id\n@MEM\nMem: 100 20 0 0 0 80\n@DISK\n/dev/root 100 10 90 10% /\n@DISKS\n/dev/root 100 10 90 10% /\n$disks"
                }
                else -> "Linux\n/bin/bash\n"
            }
        }
    }
}
