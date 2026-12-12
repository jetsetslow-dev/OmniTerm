package com.jetsetslow.omniterm

import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.app.job.JobScheduler
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.automation.AlertRunbookRunner
import com.jetsetslow.omniterm.automation.AlertRunbooks
import com.jetsetslow.omniterm.automation.RunNotifications
import com.jetsetslow.omniterm.data.ActiveAlertEntity
import com.jetsetslow.omniterm.data.AlertRuleEntity
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.FleetRunHistory
import com.jetsetslow.omniterm.data.HostChecks
import com.jetsetslow.omniterm.data.QuickScriptEntity
import com.jetsetslow.omniterm.data.RemoteCommands
import com.jetsetslow.omniterm.data.RunNotify
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.data.ssh.SshCredentials
import com.jetsetslow.omniterm.data.ssh.SshTransport
import com.jetsetslow.omniterm.data.ssh.TerminalSession
import com.jetsetslow.omniterm.ui.BroadcastStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList

/**
 * A runbook an alert runs on its own: only for a rule set to, only while its incident is open, on
 * that one host, refusing what automation refuses, at most once every 30 minutes per rule and host.
 * The run is in Fleet's history and the incident links to it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AlertRunbookRobolectricTest {
    private val application: Application get() = ApplicationProvider.getApplicationContext()
    private lateinit var repository: AppRepository

    @Test
    fun itRunsOnTheIncidentsHostAndTheIncidentLinksTheRun() = withLab { hosts ->
        val rule = rule(script("systemctl restart nginx"))
        val alert = incident(rule)

        val result = AlertRunbookRunner(application, repository, hosts).run(rule, nasId)!!

        assertTrue(result.succeeded)
        assertEquals("only the incident's host", listOf("nas"), result.hosts.map { it.name })
        assertTrue(hosts.commands.none { it.first.host == PI })
        val run = repository.fleetRunsFlow.first().single()
        assertEquals(FleetRunHistory.SOURCE_ALERT, run.run.source)
        assertEquals(BroadcastStatus.Success.name, repository.fleetRunHosts(run.run.id).single().status)
        assertEquals("the incident opens its run", run.run.runKey, repository.getActiveAlerts().single { it.id == alert }.runbookRunKey)
        val notice = shadowOf(application.getSystemService(NotificationManager::class.java)).getNotification(RunNotifications.idFor(run.run.runKey))
        assertEquals(RunNotifications.Channel.ALERT_RUNS.id, notice.channelId)
        assertEquals("Alert “${HostChecks.FAILED_SERVICES}” on nas ran $SCRIPT_NAME", notice.extras.getString(Notification.EXTRA_TITLE))
    }

    @Test
    fun nothingRunsOnceTheIncidentClosedOrTheRuleNoLongerRunsIt() = withLab { hosts ->
        val script = script("systemctl restart nginx")
        val closed = rule(script)
        assertNull("no open incident", AlertRunbookRunner(application, repository, hosts).run(closed, nasId))
        val offers = rule(script, auto = false)
        incident(offers)
        assertNull("the rule only offers its runbook", AlertRunbookRunner(application, repository, hosts).run(offers, nasId))
        val off = rule(script, enabled = false)
        incident(off)
        assertNull("the rule is off", AlertRunbookRunner(application, repository, hosts).run(off, nasId))
        assertTrue(hosts.commands.isEmpty())
        assertTrue(repository.fleetRunsFlow.first().isEmpty())
    }

    @Test
    fun itRefusesWhatAutomationRefusesAndSaysSo() = withLab { hosts ->
        val rule = rule(script("rm -rf /var/log/nginx"))
        incident(rule)
        val result = AlertRunbookRunner(application, repository, hosts).run(rule, nasId)!!
        assertTrue(result.error!!, result.error!!.startsWith("An alert runs it without asking, so it must only read"))
        assertTrue(hosts.commands.isEmpty())
        assertTrue(repository.fleetRunsFlow.first().isEmpty())
        assertNull(repository.getActiveAlerts().single().runbookRunKey)
        val shown = shadowOf(application.getSystemService(NotificationManager::class.java)).allNotifications
            .single { it.extras.getString(Notification.EXTRA_TITLE) == "Alert “${HostChecks.FAILED_SERVICES}” on nas could not run $SCRIPT_NAME" }
        assertEquals("omniterm://notification/alerts", shadowOf(shown.contentIntent).savedIntent.dataString)
    }

    @Test
    fun aRuleAndHostStartAtMostOnceEveryThirtyMinutes() = withLab { _ ->
        val scheduler = application.getSystemService(JobScheduler::class.java)
        val elapsed = 1_000_000L
        assertEquals(
            AlertRunbooks.StartResult.STARTED,
            AlertRunbooks.start(application, repository, 7, nasId, scriptId = 42, elapsedNowMs = elapsed, bootCount = 5),
        )
        val job = scheduler.getPendingJob(AlertRunbooks.jobId(7, nasId))!!
        assertEquals(7, job.extras.getInt("rule"))
        assertEquals(nasId, job.extras.getInt("server"))
        assertEquals("the script is snapshotted into the job", 42, job.extras.getInt("script"))
        assertEquals(
            "a second incident soon after starts nothing",
            AlertRunbooks.StartResult.COOLDOWN,
            AlertRunbooks.start(application, repository, 7, nasId, elapsedNowMs = elapsed + 29 * 60_000L, bootCount = 5),
        )
        assertEquals(
            "another host is its own",
            AlertRunbooks.StartResult.STARTED,
            AlertRunbooks.start(application, repository, 7, nasId + 1, elapsedNowMs = elapsed + 60_000L, bootCount = 5),
        )
        assertEquals(
            "after half an hour it may run again",
            AlertRunbooks.StartResult.STARTED,
            AlertRunbooks.start(application, repository, 7, nasId, elapsedNowMs = elapsed + 31 * 60_000L, bootCount = 5),
        )
    }

    @Test
    fun theCooldownSurvivesProcessDeathAndRecreation() = withLab { _ ->
        val elapsed = 1_000_000L
        assertEquals(
            AlertRunbooks.StartResult.STARTED,
            AlertRunbooks.start(application, repository, 7, nasId, elapsedNowMs = elapsed, bootCount = 5),
        )
        // The last start is in the settings, not only in this process's memory.
        val stored = repository.getSetting(AlertRunbooks.COOLDOWN_SETTING)
        assertEquals(
            mapOf((7 to nasId) to AlertRunbooks.CooldownStamp(elapsed, 5)),
            AlertRunbooks.decodeCooldowns(stored ?: ""),
        )

        // Process death forgets the in-memory map; a recreated model (a fresh repository
        // over the same database) must still read the persisted cooldown and refuse.
        AlertRunbooks.resetCooldowns()
        val recreated = AppRepository(AppDatabase.getDatabase(application))
        assertEquals(
            AlertRunbooks.StartResult.COOLDOWN,
            AlertRunbooks.start(application, recreated, 7, nasId, elapsedNowMs = elapsed + 29 * 60_000L, bootCount = 5),
        )
        assertEquals(
            AlertRunbooks.StartResult.STARTED,
            AlertRunbooks.start(application, recreated, 7, nasId, elapsedNowMs = elapsed + 31 * 60_000L, bootCount = 5),
        )
    }

    @Test
    fun theCooldownLapsesAcrossARebootAndOldWallClockEntriesAreExpired() = withLab { _ ->
        // A start stamped in another boot cannot be compared with this boot's elapsed clock.
        assertEquals(
            AlertRunbooks.StartResult.STARTED,
            AlertRunbooks.start(application, repository, 7, nasId, elapsedNowMs = 10_000_000L, bootCount = 5),
        )
        assertEquals(
            "the next boot's small elapsed time is not inside the old boot's cooldown",
            AlertRunbooks.StartResult.STARTED,
            AlertRunbooks.start(application, repository, 7, nasId, elapsedNowMs = 60_000L, bootCount = 6),
        )
        // The pre-elapsed stored form (wall-clock starts) parse-fails as expired: only the new
        // e<elapsed>b<boot> shape decodes.
        assertEquals(
            mapOf((7 to 2) to AlertRunbooks.CooldownStamp(5_000L, 3)),
            AlertRunbooks.decodeCooldowns("7:1:1800000000000;7:2:e5000b3"),
        )
        repository.insertSetting(AlertRunbooks.COOLDOWN_SETTING, "7:$nasId:1800000000000")
        AlertRunbooks.resetCooldowns()
        assertEquals(
            "a stored wall-clock start refuses nothing after upgrading",
            AlertRunbooks.StartResult.STARTED,
            AlertRunbooks.start(application, repository, 7, nasId, elapsedNowMs = 70_000L, bootCount = 6),
        )
    }

    /**
     * An unknown boot count compares equal to itself (null == null), so a stamp taken while the
     * phone reported no boot count still cools its own 30 minutes; but an elapsed reading
     * smaller than the stamp cannot be that boot's clock (elapsed is monotonic within a boot),
     * so a regressed reading lapses the cooldown and the start is allowed.
     */
    @Test
    fun aNullBootStampsItsOwnCooldownAndARegressedElapsedLapsesIt() = withLab { _ ->
        val elapsed = 1_000_000L
        assertEquals(
            AlertRunbooks.StartResult.STARTED,
            AlertRunbooks.start(application, repository, 7, nasId, elapsedNowMs = elapsed, bootCount = null),
        )
        assertEquals(
            "null boot == null boot: still cooling down",
            AlertRunbooks.StartResult.COOLDOWN,
            AlertRunbooks.start(application, repository, 7, nasId, elapsedNowMs = elapsed + 29 * 60_000L, bootCount = null),
        )
        assertEquals(
            "elapsed regressed below the stamp: a different boot's clock, so it lapses",
            AlertRunbooks.StartResult.STARTED,
            AlertRunbooks.start(application, repository, 7, nasId, elapsedNowMs = 60_000L, bootCount = null),
        )
        assertEquals(
            "the regressed start stamps its own cooldown",
            AlertRunbooks.StartResult.COOLDOWN,
            AlertRunbooks.start(application, repository, 7, nasId, elapsedNowMs = 60_000L + 29 * 60_000L, bootCount = null),
        )
        // The same regression rule inside a known boot (defence against a boot count that
        // did not change across the boundary it failed to report).
        assertEquals(
            AlertRunbooks.StartResult.STARTED,
            AlertRunbooks.start(application, repository, 8, nasId, elapsedNowMs = 10_000_000L, bootCount = 5),
        )
        assertEquals(
            AlertRunbooks.StartResult.STARTED,
            AlertRunbooks.start(application, repository, 8, nasId, elapsedNowMs = 5_000_000L, bootCount = 5),
        )
    }

    @Test
    fun jobIdsNoLongerCollideWhereTheOld16BitOnesDid() = withLab { _ ->
        // 31*1+1 and 31*2115+3 differed by exactly 65536: the old space gave these one job.
        val first = AlertRunbooks.jobId(1, 1)
        val second = AlertRunbooks.jobId(2115, 3)
        assertTrue("distinct jobs for distinct rule+host pairs", first != second)
        assertTrue("runbook jobs stay out of the automation/schedule ranges", first !in 0x4F4D0000..0x4F51FFFF && second !in 0x4F4D0000..0x4F51FFFF)
        assertTrue("job ids are non-negative", first >= 0 && second >= 0)
    }

    @Test
    fun aPersistFailureIsFailedAndLeavesNothingScheduledOrRecorded() = withLab { _ ->
        val scheduler = application.getSystemService(JobScheduler::class.java)
        val elapsed = 1_000_000L
        var scheduleAttempts = 0
        AlertRunbooks.scheduleAttempt = { _, _, _, _ -> scheduleAttempts++; true }
        AlertRunbooks.cooldownWriter = { _, _ -> throw IllegalStateException("disk full") }
        val by = application.getString(R.string.alert_runbook_by, HostChecks.FAILED_SERVICES, "nas")
        val notice = AlertRunbooks.FailureNotice(SCRIPT_NAME, by, RunNotify.ALWAYS)
        assertEquals(
            AlertRunbooks.StartResult.FAILED,
            AlertRunbooks.start(application, repository, 7, nasId, failureNotice = notice, elapsedNowMs = elapsed, bootCount = 5),
        )
        assertEquals("persist failed first, so nothing was ever scheduled", 0, scheduleAttempts)
        assertNull("no job is pending", scheduler.getPendingJob(AlertRunbooks.jobId(7, nasId)))
        val shown = shadowOf(application.getSystemService(NotificationManager::class.java)).allNotifications
            .single { it.extras.getString(Notification.EXTRA_TITLE) == "Alert “${HostChecks.FAILED_SERVICES}” on nas could not run $SCRIPT_NAME" }
        assertEquals(
            "OmniTerm could not record the runbook start, so it did not run.",
            shown.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString(),
        )
        // Nothing was recorded as started, so with the write working again the next incident starts.
        AlertRunbooks.resetCooldowns()
        assertEquals(
            AlertRunbooks.StartResult.STARTED,
            AlertRunbooks.start(application, repository, 7, nasId, elapsedNowMs = elapsed + 60_000L, bootCount = 5),
        )
    }

    @Test
    fun cancellingThePersistPropagatesInsteadOfReadingAsNoCooldown() = withLab { _ ->
        AlertRunbooks.cooldownWriter = { _, _ -> throw kotlinx.coroutines.CancellationException("gone") }
        var cancelled = false
        try {
            AlertRunbooks.start(application, repository, 7, nasId, elapsedNowMs = 1_000_000L, bootCount = 5)
        } catch (e: kotlinx.coroutines.CancellationException) {
            cancelled = true
        }
        assertTrue("a cancelled persist is cancellation, not a swallowed failure", cancelled)
    }

    @Test
    fun theSnapshottedScriptRunsEvenWhenTheRuleNowNamesAnotherAndADeletedOneRefuses() = withLab { hosts ->
        val snapshotted = script("systemctl restart snapshotted.service")
        val current = script("systemctl restart current.service")
        val rule = rule(current)
        incident(rule)

        val ran = AlertRunbookRunner(application, repository, hosts).run(rule, nasId, scriptId = snapshotted.id)!!
        assertTrue(ran.succeeded)
        assertTrue(hosts.commands.any { it.second == "systemctl restart snapshotted.service" })
        assertTrue(hosts.commands.none { it.second == "systemctl restart current.service" })

        hosts.commands.clear()
        val refused = AlertRunbookRunner(application, repository, hosts).run(rule, nasId, scriptId = 999_999)!!
        assertEquals("Pick a saved script", refused.error)
        assertTrue("a deleted snapshotted script runs nothing", hosts.commands.isEmpty())
        assertTrue(repository.fleetRunsFlow.first().size == 1)
    }

    @Test
    fun aSchedulingFailureIsReportedInsteadOfSwallowed() = withLab { _ ->
        val elapsed = 1_000_000L
        AlertRunbooks.scheduleAttempt = { _, _, _, _ -> false }
        val by = application.getString(R.string.alert_runbook_by, HostChecks.FAILED_SERVICES, "nas")
        val notice = AlertRunbooks.FailureNotice(SCRIPT_NAME, by, RunNotify.ALWAYS)
        assertEquals(
            AlertRunbooks.StartResult.FAILED,
            AlertRunbooks.start(application, repository, 7, nasId, failureNotice = notice, elapsedNowMs = elapsed, bootCount = 5),
        )
        // As with a runbook that was turned away, the run's notification says it did not run.
        val shown = shadowOf(application.getSystemService(NotificationManager::class.java)).allNotifications
            .single { it.extras.getString(Notification.EXTRA_TITLE) == "Alert “${HostChecks.FAILED_SERVICES}” on nas could not run $SCRIPT_NAME" }
        assertEquals("Android would not schedule the runbook, so it did not run.", shown.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString())
        assertEquals("omniterm://notification/alerts", shadowOf(shown.contentIntent).savedIntent.dataString)
        // The stamp persisted first is removed again when scheduling fails: nothing cools
        // down for a run that never happened, so the stored map no longer names this start.
        assertTrue("the failed start's stamp is removed", repository.getSetting(AlertRunbooks.COOLDOWN_SETTING).isNullOrBlank())
        AlertRunbooks.resetCooldowns()
        assertEquals(
            AlertRunbooks.StartResult.STARTED,
            AlertRunbooks.start(application, repository, 7, nasId, failureNotice = notice, elapsedNowMs = elapsed + 60_000L, bootCount = 5),
        )
    }

    /**
     * A scheduling failure whose stamp-removal write also fails must not resurrect its
     * cooldown through the next start's loadPersisted clear-replace: with scheduling fixed,
     * the very next start runs (STARTED, not COOLDOWN), and only then does its fresh stamp
     * cool the pair down.
     */
    @Test
    fun aFailedStampRemovalIsNotResurrectedByTheNextLoad() = withLab { _ ->
        val elapsed = 1_000_000L
        AlertRunbooks.scheduleAttempt = { _, _, _, _ -> false }
        var writes = 0
        AlertRunbooks.cooldownWriter = { repo, value ->
            writes++
            // The first persist (the start being recorded) lands; the removal after the
            // scheduling failure does not.
            if (writes == 2) throw IllegalStateException("disk full")
            repo.insertSetting(AlertRunbooks.COOLDOWN_SETTING, value)
        }
        assertEquals(
            AlertRunbooks.StartResult.FAILED,
            AlertRunbooks.start(application, repository, 7, nasId, elapsedNowMs = elapsed, bootCount = 5),
        )
        assertTrue(
            "the failed removal left the stamp stored",
            !repository.getSetting(AlertRunbooks.COOLDOWN_SETTING).isNullOrBlank(),
        )

        AlertRunbooks.scheduleAttempt = { _, _, _, _ -> true }
        AlertRunbooks.cooldownWriter = { repo, value -> repo.insertSetting(AlertRunbooks.COOLDOWN_SETTING, value) }
        assertEquals(
            "the removed stamp does not resurrect through the next load",
            AlertRunbooks.StartResult.STARTED,
            AlertRunbooks.start(application, repository, 7, nasId, elapsedNowMs = elapsed + 60_000L, bootCount = 5),
        )
        assertEquals(
            "and the fresh start's own stamp cools the pair down again",
            AlertRunbooks.StartResult.COOLDOWN,
            AlertRunbooks.start(application, repository, 7, nasId, elapsedNowMs = elapsed + 120_000L, bootCount = 5),
        )
    }

    private suspend fun script(command: String): QuickScriptEntity {
        repository.insertScript(QuickScriptEntity(emoji = "", name = SCRIPT_NAME, command = command, color = "cyan"))
        return repository.getAllScripts().last { it.name == SCRIPT_NAME }
    }

    private suspend fun rule(script: QuickScriptEntity, auto: Boolean = true, enabled: Boolean = true): Int {
        repository.insertRule(
            AlertRuleEntity(
                serverId = 0, metricName = HostChecks.FAILED_SERVICES, thresholdValue = 0f, severity = "WARNING",
                triggerWindow = "0m", enabled = enabled, notes = "rule ${repository.getAllRules().size}",
                runbookScriptId = script.id, runbookAuto = auto, runbookNotify = RunNotify.ALWAYS,
            ),
        )
        return repository.getAllRules().maxOf { it.id }
    }

    private suspend fun incident(ruleId: Int): Int {
        repository.insertAlert(
            ActiveAlertEntity(
                ruleId = ruleId, serverId = nasId, metricName = HostChecks.FAILED_SERVICES,
                currentValue = 1f, thresholdValue = 0f, severity = "WARNING", triggeredTime = 1L,
            ),
        )
        return repository.getActiveAlerts().single { it.ruleId == ruleId }.id
    }

    private var nasId = 0

    private fun withLab(block: suspend (FakeHosts) -> Unit) = runBlocking {
        val db = AppDatabase.getDatabase(application)
        withContext(Dispatchers.IO) { db.clearAllTables() }
        repository = AppRepository(db)
        AlertRunbooks.resetCooldowns()
        nasId = repository.insertServer(ServerEntity(name = "nas", host = NAS, username = "fixture")).toInt()
        repository.insertServer(ServerEntity(name = "pi", host = PI, username = "fixture"))
        try {
            block(FakeHosts())
        } finally {
            application.getSystemService(JobScheduler::class.java).cancelAll()
            AlertRunbooks.resetCooldowns()
            withContext(Dispatchers.IO) { db.clearAllTables() }
        }
    }

    private class FakeHosts : SshTransport {
        val commands = CopyOnWriteArrayList<Pair<SshCredentials, String>>()

        override suspend fun exec(creds: SshCredentials, command: String, stdin: String?): String {
            commands.add(creds to command)
            return if (command == RemoteCommands.OS_PROBE) "Linux\n/bin/bash" else ""
        }

        override suspend fun execStream(creds: SshCredentials, command: String, stdin: String?, onChunk: suspend (String) -> Unit): String =
            error("a runbook reads whole results")

        override suspend fun testConnection(creds: SshCredentials): String? = null

        override suspend fun openShell(creds: SshCredentials, cols: Int, rows: Int, onPhaseChange: ((String) -> Unit)?): TerminalSession =
            error("a runbook opens no shell")
    }

    private companion object {
        const val NAS = "10.0.0.10"
        const val PI = "10.0.0.11"
        const val SCRIPT_NAME = "runbook fixture"
    }
}
