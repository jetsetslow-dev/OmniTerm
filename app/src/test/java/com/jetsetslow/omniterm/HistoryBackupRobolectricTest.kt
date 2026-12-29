package com.jetsetslow.omniterm

import android.app.Application
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.net.Uri
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.data.ActiveAlertEntity
import com.jetsetslow.omniterm.data.AlertHistoryEntity
import com.jetsetslow.omniterm.data.AlertRuleEntity
import com.jetsetslow.omniterm.data.AlertSubjects
import com.jetsetslow.omniterm.data.AnsiblePlaybookEntity
import com.jetsetslow.omniterm.data.AlertForwarding
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.Automation
import com.jetsetslow.omniterm.data.AutomationTokens
import com.jetsetslow.omniterm.data.AutomationGrantEntity
import com.jetsetslow.omniterm.data.CrashLog
import com.jetsetslow.omniterm.data.CredentialProfileEntity
import com.jetsetslow.omniterm.data.EndpointChecks
import com.jetsetslow.omniterm.data.FleetRunEntity
import com.jetsetslow.omniterm.data.FleetRunHistory
import com.jetsetslow.omniterm.data.KubeClusterEntity
import com.jetsetslow.omniterm.data.McpCallEntity
import com.jetsetslow.omniterm.data.MetricHistoryEntity
import com.jetsetslow.omniterm.data.NetworkShareEntity
import com.jetsetslow.omniterm.data.OpenAlerts
import com.jetsetslow.omniterm.data.PersistentSessionEntity
import com.jetsetslow.omniterm.data.ProxmoxServerEntity
import com.jetsetslow.omniterm.data.QuickScriptEntity
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.data.SnmpDeviceEntity
import com.jetsetslow.omniterm.data.SshKeyEntity
import com.jetsetslow.omniterm.data.StackRegistryEntity
import com.jetsetslow.omniterm.data.TelnetHostEntity
import com.jetsetslow.omniterm.data.TerraformConfigEntity
import com.jetsetslow.omniterm.data.TunnelEntity
import com.jetsetslow.omniterm.data.TunnelKinds
import com.jetsetslow.omniterm.data.UseOutcome
import com.jetsetslow.omniterm.data.WolTargetEntity
import com.jetsetslow.omniterm.data.mcp.McpSettings
import com.jetsetslow.omniterm.data.ssh.SshHostKeyTrust
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.BackupContents
import com.jetsetslow.omniterm.ui.BackupHistory
import com.jetsetslow.omniterm.ui.BackupSelection
import com.jetsetslow.omniterm.ui.HostSort
import com.jetsetslow.omniterm.ui.KEEP_ALIVE_PROMPT_SETTING
import com.jetsetslow.omniterm.ui.MISSING_TUNNEL_ID
import com.jetsetslow.omniterm.ui.TermSessionScope
import com.jetsetslow.omniterm.ui.backupTooLargeToRestore
import com.jetsetslow.omniterm.ui.hashPinForStorage
import com.jetsetslow.omniterm.ui.widget.OmniTermWidgetReceiver
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executors

/**
 * A backup carries the history and device state too: Fleet runs, monitoring history, tmux
 * sessions, Compose stacks and the AI assistant log. Restored on another phone, each follows its
 * host there; what the phone already has stays, and restoring twice adds nothing. Automation, the
 * AI assistant and App Lock come back too, but switched off, and never taking a lock away.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@OptIn(ExperimentalCoroutinesApi::class)
class HistoryBackupRobolectricTest {
    @get:Rule val keyStore = TestAndroidKeyStore()

    private val application = ApplicationProvider.getApplicationContext<Application>()

    @Test
    fun historyFollowsItsHostsToAnotherPhoneAndIsNotAddedTwice() = withModel { model, main, repo, db ->
        val minute = System.currentTimeMillis() / 60_000 * 60_000 - 3 * 60 * 60_000L
        // web's new tmux sessions start in control mode, as last chosen there, and its auto refresh
        // is off: OmniTerm leaves it alone on the other phone too.
        val web = repo.insertServer(host("web").copy(tmuxControlMode = true, autoRefresh = false)).toInt()
        val dbHost = repo.insertServer(host("db")).toInt()
        repo.recordFleetRun(
            // A push, written with sudo: the file by name, where it went as the command.
            // Run one host at a time, stopping after a quarter of them failed, within 5 minutes.
            FleetRunEntity(
                runKey = "run-1", startedAt = minute, finishedAt = minute + 5_000, command = "~/conf/", pushedFile = "app.conf", sudo = true,
                batchSize = 1, stopOnFailure = true, failurePercent = 25, timeoutMs = 300_000,
            ),
            listOf(
                FleetRunHistory.host(web, "web", "Success", null, "up 3 days", false),
                // db failed, and its retry, the run's second attempt there, succeeded.
                FleetRunHistory.host(dbHost, "db", "Failure", "Exited with status 1.", "", false),
                FleetRunHistory.host(dbHost, "db", "Success", null, "up 9 days", false, attempt = 2),
                // A host deleted since: the run still names it.
                FleetRunHistory.host(999, "retired", "Failure", "SSH Error", "", false),
            ),
        )
        repo.recordFleetRun(FleetRunEntity(runKey = "run-2", startedAt = minute + 60_000, finishedAt = minute + 61_000, command = "df -h"), emptyList())
        repo.upsertPersistentSession(PersistentSessionEntity(tmuxName = "omniterm-abc", serverId = web, serverName = "web", createdAt = minute, controlMode = true))
        repo.upsertStacks(listOf(StackRegistryEntity(serverId = dbHost, runtime = "docker", project = "media", workingDir = "/srv/media", configFiles = "/srv/media/compose.yml", lastSeenAt = minute)))
        // Two samples in one minute become their average; the next minute is a point of its own.
        repo.insertMetric(sample(web, minute, cpu = 10f))
        repo.insertMetric(sample(web, minute + 15_000, cpu = 30f))
        repo.insertMetric(sample(web, minute + 60_000, cpu = 50f))
        repo.insertMetric(sample(dbHost, minute, cpu = 1f))
        repo.insertMetric(sample(dbHost, minute + 60_000, cpu = 2f))
        repo.insertMetric(sample(dbHost, minute + 120_000, cpu = 3f))
        repo.recordMcpCall(McpCallEntity(at = minute, client = "Claude", tool = "list_hosts", outcome = UseOutcome.OK, detail = "2 hosts"))
        repo.recordMcpCall(McpCallEntity(at = minute + 1, client = "Claude", tool = "run_command", outcome = UseOutcome.REFUSED, detail = "not allowed"))

        val backup = export(model, main, BackupSelection())
        assertTrue("Fleet output is sensitive, so the backup is encrypted", JSONObject(backup).has("data"))
        val contents = inspect(model, main, backup)
        assertEquals(2, contents.fleetRuns)
        assertEquals("web's two minutes and db's three", 5, contents.monitoringPoints)
        assertEquals(1, contents.tmuxSessions)
        assertEquals(1, contents.composeStacks)
        assertEquals(2, contents.assistantCalls)

        // Another phone, which has db already, with its own history for its middle minute, and
        // run-2 in its own Fleet history.
        withContext(Dispatchers.IO) { db.clearAllTables() }
        val dbHere = repo.insertServer(host("db")).toInt()
        repo.insertMetric(sample(dbHere, minute + 60_000, cpu = 77f))
        repo.recordFleetRun(FleetRunEntity(runKey = "run-2", startedAt = minute + 60_000, finishedAt = minute + 61_000, command = "df -h"), emptyList())

        val message = restore(model, main, backup, BackupSelection())
        val webHere = repo.getAllServers().single { it.name == "web" }.id
        assertTrue(message, "2 Fleet runs" !in message && "1 Fleet runs" !in message && "1 Fleet run" in message)

        val runs = repo.fleetRunsForBackup().associate { (run, hosts) -> run.runKey to hosts }
        assertEquals(setOf("run-1", "run-2"), runs.keys)
        val push = repo.fleetRunsForBackup().single { it.first.runKey == "run-1" }.first
        assertEquals("a push comes back as a push", "app.conf" to "~/conf/", push.pushedFile to push.command)
        assertEquals(null, repo.fleetRunsForBackup().single { it.first.runKey == "run-2" }.first.pushedFile)
        assertEquals("a run with sudo comes back as one, and only that run", true to false, push.sudo to repo.fleetRunsForBackup().single { it.first.runKey == "run-2" }.first.sudo)
        assertEquals(
            "it comes back to run the way it ran, for a retry",
            listOf<Any>(false, 1, true, 25, 300_000L),
            listOf<Any>(push.inTmux, push.batchSize, push.stopOnFailure, push.failurePercent, push.timeoutMs),
        )
        assertEquals(
            "db's both attempts come back",
            listOf("Failure" to 1, "Success" to 2),
            runs.getValue("run-1").filter { it.serverName == "db" }.map { it.status to it.attempt },
        )
        val hosts = runs.getValue("run-1").associateBy { it.serverName }
        assertEquals(webHere, hosts.getValue("web").serverId)
        assertEquals(dbHere, hosts.getValue("db").serverId)
        assertTrue("a host not on this phone matches none of its hosts", hosts.getValue("retired").serverId < 0)
        assertEquals("up 3 days", hosts.getValue("web").output)

        assertEquals(
            "a saved session comes back with the mode it started in",
            listOf(Triple(webHere, "omniterm-abc", true)),
            repo.getPersistentSessions().map { Triple(it.serverId, it.tmuxName, it.controlMode) },
        )
        assertEquals("and its host with its tmux choice", true, repo.getAllServers().single { it.name == "web" }.tmuxControlMode)
        assertEquals(
            "a restored host keeps whether it is checked by itself; the phone's own db keeps its own",
            mapOf("web" to false, "db" to true),
            repo.getAllServers().associate { it.name to it.autoRefresh },
        )
        waitWhileOnMain(main) { model.restorablePersistentSessions.isEmpty() }
        assertEquals("media", repo.getAllStacks().single { it.serverId == dbHere }.project)

        val webPoints = repo.getMetricsForServer(webHere)
        assertEquals(listOf(minute to 20f, minute + 60_000 to 50f), webPoints.map { it.timestamp to it.cpuUsage })
        val dbPoints = repo.getMetricsForServer(dbHere)
        assertEquals("only before and after this phone's own history", listOf(1f, 77f, 3f), dbPoints.map { it.cpuUsage })

        assertEquals(setOf("list_hosts", "run_command"), repo.getMcpCalls().map { it.tool }.toSet())

        // The same backup again changes nothing.
        restore(model, main, backup, BackupSelection())
        assertEquals(2, repo.fleetRunsForBackup().size)
        assertEquals(1, repo.getPersistentSessions().size)
        assertEquals(1, repo.getAllStacks().size)
        assertEquals(2, repo.getMetricsForServer(webHere).size)
        assertEquals(3, repo.getMetricsForServer(dbHere).size)
        assertEquals(2, repo.getMcpCalls().size)
    }

    @Test
    fun untickedHistoryIsNeitherSavedNorRestored() = withModel { model, main, repo, db ->
        val minute = System.currentTimeMillis() / 60_000 * 60_000 - 60 * 60_000L
        val web = repo.insertServer(host("web")).toInt()
        repo.recordFleetRun(FleetRunEntity(runKey = "run-1", startedAt = minute, finishedAt = minute, command = "uptime"), emptyList())
        repo.insertMetric(sample(web, minute, cpu = 10f))
        repo.recordMcpCall(McpCallEntity(at = minute, client = "Claude", tool = "list_hosts", outcome = UseOutcome.OK, detail = ""))

        val none = BackupSelection(fleetHistory = false, monitoringHistory = false, assistantLog = false)
        val withoutHistory = inspect(model, main, export(model, main, none))
        assertEquals(BackupContents(), withoutHistory.copy(servers = 0, settings = 0, alertRules = 0, scripts = 0))

        val backup = export(model, main, BackupSelection())
        withContext(Dispatchers.IO) { db.clearAllTables() }
        restore(model, main, backup, none)
        assertEquals(emptyList<Any>(), repo.fleetRunsForBackup())
        assertEquals(emptyList<Any>(), repo.getMetricsForServer(repo.getAllServers().single().id))
        assertEquals(emptyList<Any>(), repo.getMcpCalls())
    }

    @Test
    fun aBackupsAlertAddressDoesNotGetThisPhonesToken() = withModel { model, main, repo, db ->
        suspend fun saveForwarding(url: String, token: String?) {
            withContext(Dispatchers.IO) { db.clearAllTables() }
            repo.insertSetting(AlertForwarding.SETTING_KIND, AlertForwarding.KIND_WEBHOOK)
            repo.insertSetting(AlertForwarding.SETTING_URL, url)
            if (token != null) repo.insertSetting(AlertForwarding.SETTING_TOKEN, token)
        }
        saveForwarding("https://other.invalid/hook/private-path", token = null)
        val backup = export(model, main, BackupSelection())

        // The same address keeps its token, and nothing is reported.
        saveForwarding("https://other.invalid/hook/private-path", token = "kept")
        assertFalse(restore(model, main, backup, BackupSelection()).contains("token"))
        assertEquals("kept", repo.getSetting(AlertForwarding.SETTING_TOKEN))

        saveForwarding("https://mine.invalid/hook", token = "mine")
        val report = restore(model, main, backup, BackupSelection())
        assertEquals("https://other.invalid/hook/private-path", repo.getSetting(AlertForwarding.SETTING_URL))
        assertEquals("the token stays with the address it was made for", "", repo.getSetting(AlertForwarding.SETTING_TOKEN))
        assertTrue(report, report.contains("The backup sends alerts to other.invalid, so the token saved here"))
        assertFalse("the webhook's path is a secret", report.contains("private-path"))
    }

    @Test
    fun automationAndTheAssistantComeBackPointedAtTheNewHostsAndSwitchedOff() = withModel { model, main, repo, db ->
        val web = repo.insertServer(host("web")).toInt()
        val nas = repo.insertServer(host("nas")).toInt()
        repo.insertScript(QuickScriptEntity(emoji = "", name = "Restart media", command = "systemctl restart jellyfin", color = "cyan", category = "Media"))
        val script = repo.getAllScripts().single { it.name == "Restart media" }.id
        val token = AutomationTokens.hash("omt_tasker-token-for-the-test")
        repo.insertAutomationGrant(
            AutomationGrantEntity(scriptId = script, serverIds = Automation.joinServerIds(listOf(web, nas)), tokenHash = token, label = "Tasker", createdAt = 1_000L),
        )
        repo.insertSetting(Automation.SETTING_ENABLED, "true")
        val assistantToken = AutomationTokens.hash("omt_assistant-token-for-the-test")
        repo.insertSetting(McpSettings.ENABLED, "true")
        repo.insertSetting(McpSettings.TOKEN_HASH, assistantToken)
        repo.insertSetting(McpSettings.HOSTS, web.toString())
        repo.insertSetting(McpSettings.ANY_COMMAND, "true")
        repo.insertSetting(McpSettings.PORT, "47900")
        repo.insertSetting(McpSettings.TUNNEL_HOST, nas.toString())
        repo.insertSetting(McpSettings.TUNNEL_PORT, "8022")

        val backup = export(model, main, BackupSelection())
        val contents = inspect(model, main, backup)
        assertEquals(1, contents.automationGrants)
        assertEquals(1, contents.assistantSettings)

        // Another phone, whose hosts have other ids, with automation and its own assistant on.
        withContext(Dispatchers.IO) { db.clearAllTables() }
        repo.insertServer(host("spare"))
        repo.insertSetting(Automation.SETTING_ENABLED, "true")
        repo.insertSetting(McpSettings.ENABLED, "true")
        repo.insertSetting(McpSettings.TOKEN_HASH, AutomationTokens.hash("omt_this-phones-own-token-x"))

        val message = restore(model, main, backup, BackupSelection())
        assertTrue(message, "Automation and the AI assistant are off until you turn them on in Tools." in message)
        val servers = repo.getAllServers().associate { it.name to it.id }
        val grant = repo.getAutomationGrants().single()
        assertEquals(repo.getAllScripts().single { it.name == "Restart media" }.id, grant.scriptId)
        assertEquals(Automation.joinServerIds(listOf(servers.getValue("web"), servers.getValue("nas"))), grant.serverIds)
        assertEquals("a token Tasker already holds works again", token, grant.tokenHash)
        assertEquals("false", repo.getSetting(Automation.SETTING_ENABLED))
        assertEquals("false", repo.getSetting(McpSettings.ENABLED))
        assertEquals(assistantToken, repo.getSetting(McpSettings.TOKEN_HASH))
        assertEquals(servers.getValue("web").toString(), repo.getSetting(McpSettings.HOSTS))
        assertEquals(servers.getValue("nas").toString(), repo.getSetting(McpSettings.TUNNEL_HOST))
        assertEquals("8022", repo.getSetting(McpSettings.TUNNEL_PORT))
        assertEquals("47900", repo.getSetting(McpSettings.PORT))
        assertEquals("true", repo.getSetting(McpSettings.ANY_COMMAND))

        // Twice changes nothing; unticked, nothing comes back.
        restore(model, main, backup, BackupSelection())
        assertEquals(1, repo.getAutomationGrants().size)
        withContext(Dispatchers.IO) { db.clearAllTables() }
        restore(model, main, backup, BackupSelection(automation = false))
        assertEquals(emptyList<Any>(), repo.getAutomationGrants())
        assertNull(repo.getSetting(McpSettings.TOKEN_HASH))
    }

    /** The answer to "Keep sessions active in background?" comes back with the settings. */
    @Test
    fun theKeepAliveAnswerComesBackWithTheSettings() = withModel { model, main, repo, db ->
        repo.insertSetting("background_keep_alive", "true")
        withContext(main) { model.answerKeepAlivePrompt(grant = false) }
        waitWhileOnMain(main) { !model.keepAlivePromptAnswered }
        withTimeout(5_000) { while (repo.getSetting(KEEP_ALIVE_PROMPT_SETTING) == null) delay(10) }
        val backup = export(model, main, BackupSelection())

        withContext(Dispatchers.IO) { db.clearAllTables() }
        waitWhileOnMain(main) { model.keepAlivePromptAnswered }
        restore(model, main, backup, BackupSelection())
        assertEquals("not_now", repo.getSetting(KEEP_ALIVE_PROMPT_SETTING))
        assertEquals("true", repo.getSetting("background_keep_alive"))
        waitWhileOnMain(main) { !model.keepAlivePromptAnswered }
    }

    /**
     * The fix round's remembered choices come back with the settings, and show at once: each
     * ping count, Host Scan's pings, SNMP and ports, the host sort and its direction, Term's
     * session list choice, and a Ping rule's count. The
     * ping counts and Host Scan's are read when the app starts, so a restore reads them again.
     */
    @Test
    fun theRememberedPingAndScanChoicesComeBackAndShowAtOnce() = withModel { model, main, repo, db ->
        val restored = mapOf(
            "ping_count_tools" to "0", "ping_count_host" to "9", "host_scan_pings" to "3",
            "host_scan_snmp" to "false", "host_scan_ports" to "1161,2222,8007", "host_sort" to "memory",
            // Owner, 2026-12-01: the sort's direction and Term's session list choice.
            "host_sort_direction" to "reversed", "term_session_scope" to "host",
            // Owner, 2026-12-21: the Hosts list card density.
            "host_density" to "compact",
        )
        restored.forEach { (key, value) -> repo.insertSetting(key, value) }
        repo.insertRule(
            AlertRuleEntity(serverId = 0, metricName = EndpointChecks.PING, thresholdValue = 200f, severity = "WARNING", target = "192.0.2.1", pingCount = 5),
        )
        val backup = export(model, main, BackupSelection())

        // A phone as it starts: nothing saved, each choice at its default.
        withContext(Dispatchers.IO) { db.clearAllTables() }
        val fresh = withContext(main) { AppViewModel(application) }
        val freshStore = ViewModelStore().also { it.put("fresh", fresh) }
        try {
            waitWhileOnMain(main) { fresh.hostSort != HostSort.Name }
            fun shown() = listOf(fresh.toolPingCount, fresh.hostPingCount, fresh.hostScanPings, fresh.hostScanSnmp.toString(),
                listOf(fresh.hostScanSnmpPort, fresh.hostScanSshPort, fresh.hostScanProxmoxPort).joinToString(","), fresh.hostSort.settingValue,
                fresh.hostSortDirection.settingValue, fresh.termSessionScope.settingValue, fresh.hostDensity.settingValue)
            val defaults = withContext(main) { shown() }
            assertTrue("the fresh phone starts at its defaults: $defaults", restored.values.toList() != defaults)

            restore(fresh, main, backup, BackupSelection())
            restored.forEach { (key, value) -> assertEquals("$key is saved", value, repo.getSetting(key)) }
            clearsOnMainWithin(main, 5_000) { shown() != restored.values.toList() }
            assertEquals("and shows at once", restored.values.toList(), withContext(main) { shown() })
            assertEquals("the Ping rule keeps its count", listOf(5), repo.getAllRules().filter { it.metricName == EndpointChecks.PING }.map { it.pingCount })
        } finally {
            clearViewModelsAndAwaitTerminalJobs(freshStore, main)
        }
    }

    /** The Hosts card density is remembered the moment it is chosen (and starts as Comfortable). */
    @Test
    fun theHostCardDensityIsSavedWhenChosen() = withModel { model, main, repo, _ ->
        assertEquals(com.jetsetslow.omniterm.ui.HostListDensity.Comfortable, withContext(main) { model.hostDensity })
        withContext(main) { model.updateHostDensity(com.jetsetslow.omniterm.ui.HostListDensity.Compact) }
        kotlinx.coroutines.withTimeout(5_000) { while (repo.getSetting("host_density") != "compact") kotlinx.coroutines.delay(50) }
        assertEquals(com.jetsetslow.omniterm.ui.HostListDensity.Compact, withContext(main) { model.hostDensity })
    }

    /**
     * An open alert comes back as it was: a paused one paused, with when; one on a host whose auto
     * refresh is off pauses, as it would have had auto refresh been turned off on this phone.
     */
    @Test
    fun aPausedAlertComesBackPausedAndOneOnAPausedHostPauses() = withModel { model, main, repo, db ->
        val paused = repo.insertServer(host("nas").copy(autoRefresh = false)).toInt()
        val checked = repo.insertServer(host("web")).toInt()
        for (server in listOf(paused, checked)) {
            repo.insertRule(AlertRuleEntity(serverId = server, metricName = "CPU Usage", thresholdValue = 90f, severity = "WARNING", notes = "cpu $server"))
        }
        val rules = repo.getAllRules().associate { it.serverId to it.id }
        // Paused on the phone the backup came from, and not paused although its host is off.
        repo.insertAlert(ActiveAlertEntity(ruleId = rules.getValue(checked), serverId = checked, metricName = "CPU Usage",
            currentValue = 97f, thresholdValue = 90f, severity = "WARNING", triggeredTime = 1_000L, pausedAt = 5_000L))
        repo.insertAlert(ActiveAlertEntity(ruleId = rules.getValue(paused), serverId = paused, metricName = "CPU Usage",
            currentValue = 95f, thresholdValue = 90f, severity = "WARNING", triggeredTime = 1_000L))
        val backup = export(model, main, BackupSelection())

        withContext(Dispatchers.IO) { db.clearAllTables() }
        restore(model, main, backup, BackupSelection())
        val byHost = repo.getActiveAlerts().associateBy { repo.getServerById(it.serverId)!!.name }
        assertEquals("both come back", setOf("nas", "web"), byHost.keys)
        assertEquals("a paused alert comes back paused, with when", 5_000L, byHost.getValue("web").pausedAt)
        assertTrue(OpenAlerts.isPaused(byHost.getValue("web")))
        assertTrue("one on a host with auto refresh off pauses", OpenAlerts.isPaused(byHost.getValue("nas")))
    }

    @Test
    fun appLockComesBackOnlyToLockAndBiometricsStayWithEachPhone() = withModel { model, main, repo, db ->
        repo.insertServer(host("web"))
        val pin = hashPinForStorage("2468")
        repo.insertSetting("app_pin", pin)
        repo.insertSetting("app_lock_enabled", "true")
        repo.insertSetting("app_lock_grace_ms", "60000")
        repo.insertSetting("biometrics_enabled", "true")
        repo.insertSetting("pin_failed_attempts", "3")
        val locked = export(model, main, BackupSelection())
        withContext(Dispatchers.IO) { db.clearAllTables() }
        repo.insertServer(host("web"))
        // As App Lock's switch leaves it when turned off: the PIN kept, the lock off.
        repo.insertSetting("app_pin", hashPinForStorage("1357"))
        repo.insertSetting("app_lock_enabled", "false")
        val unlocked = export(model, main, BackupSelection())

        // An unlocked phone takes the backup's lock, but not its fingerprint unlock or failed attempts.
        withContext(Dispatchers.IO) { db.clearAllTables() }
        val message = restore(model, main, locked, BackupSelection())
        assertTrue(message, "App Lock now asks for the backup's PIN." in message)
        assertEquals(pin, repo.getSetting("app_pin"))
        assertEquals("true", repo.getSetting("app_lock_enabled"))
        assertEquals("60000", repo.getSetting("app_lock_grace_ms"))
        assertNull(repo.getSetting("biometrics_enabled"))
        assertNull(repo.getSetting("pin_failed_attempts"))

        // A backup made with App Lock off leaves this phone's lock on.
        val again = restore(model, main, unlocked, BackupSelection())
        assertFalse(again, "App Lock" in again)
        assertEquals(pin, repo.getSetting("app_pin"))
        assertEquals("true", repo.getSetting("app_lock_enabled"))
    }

    @Test
    fun monitoringIsSavedPerHostAndDaySoNoArrayIsTooLongForAnOlderApp() {
        val day = 24 * 60 * 60_000L
        val points = (0 until 3 * 1440).map { sample(serverId = 4, time = 10 * day + it * 60_000L, cpu = 12.345f) }
        val json = BackupHistory.monitoringJson(points, 60_000L)
        assertEquals(3, json.length())
        assertEquals(1440, json.getJSONObject(0).getJSONArray("points").length())
        assertEquals("a tenth is kept, not a float's noise", "12.3", json.getJSONObject(0).getJSONArray("points").getJSONArray(0).get(1).toString())

        val read = BackupHistory.monitoringFrom(json).getValue(4)
        assertEquals(points.size, read.size)
        assertNull(read.first().cpuTemperatureC)

        // A point that makes no sense is skipped, not a failed restore.
        val hostile = JSONArray().put(
            JSONObject().put("serverId", 4).put(
                "points",
                JSONArray().put(JSONArray().put(0).put(1)).put("text").put(JSONArray().put(day).put("x").put(1).put(1).put(1).put(1).put(1)),
            ),
        ).put(JSONObject().put("serverId", -1).put("points", JSONArray()))
        assertEquals(emptyMap<Int, List<MetricHistoryEntity>>(), BackupHistory.monitoringFrom(hostile))
    }

    @Test
    fun monitoringUsesTheFinestStepThatFits() = runBlocking {
        val asked = mutableListOf<Long>()
        val step = BackupHistory.monitoringStep { stepMs ->
            asked += stepMs
            if (stepMs < 15 * 60_000L) BackupHistory.MONITORING_MAX_POINTS + 1 else BackupHistory.MONITORING_MAX_POINTS
        }
        assertEquals(15 * 60_000L, step)
        assertEquals(listOf(60_000L, 5 * 60_000L, 15 * 60_000L), asked)
        assertEquals("hourly when nothing fits", 60 * 60_000L, BackupHistory.monitoringStep { Int.MAX_VALUE })
    }

    @Test
    fun aBackupARestoreCouldNotReadIsRefused() {
        val json = "{\"servers\":[]}"
        assertNull(backupTooLargeToRestore(json, json, encrypted = false, maxInputChars = 100))
        val tooLong = backupTooLargeToRestore(json, "x".repeat(101), encrypted = false, maxInputChars = 100)
        assertTrue(tooLong, tooLong!!.contains("Untick Monitoring history or Fleet history"))

        val envelope = { dataChars: Int -> JSONObject().put("data", "A".repeat(dataChars)).toString() }
        assertNull(backupTooLargeToRestore(json, envelope(16), encrypted = true, maxInputChars = 1_000, maxPlainBytes = 100, maxCiphertextBytes = 12))
        assertTrue(backupTooLargeToRestore("x".repeat(101), envelope(16), encrypted = true, maxInputChars = 1_000, maxPlainBytes = 100, maxCiphertextBytes = 12) != null)
        assertTrue(backupTooLargeToRestore(json, envelope(20), encrypted = true, maxInputChars = 1_000, maxPlainBytes = 100, maxCiphertextBytes = 12) != null)
    }

    @Test
    fun wrongPassphraseRestoreChangesNothing() = withModel { model, main, repo, db ->
        repo.insertServer(host("web"))
        SshHostKeyTrust.replaceEntries(mapOf("web.lan|ssh-ed25519" to "AAAAbefore"))
        val knownHostsBefore = SshHostKeyTrust.exportEntries()
        val backup = export(model, main, BackupSelection())
        val serversBefore = repo.getAllServers().map { it.name to it.host }

        val (ok, message) = restoreResult(model, main, backup, BackupSelection(), passphrase = "a-wrong-passphrase")
        assertFalse(message, ok)
        assertTrue(message, message.contains("Wrong passphrase"))
        assertEquals(serversBefore, repo.getAllServers().map { it.name to it.host })
        assertEquals(knownHostsBefore, SshHostKeyTrust.exportEntries())
    }

    @Test
    fun truncatedBackupIsRefused() = withModel { model, main, repo, db ->
        repo.insertServer(host("web"))
        val backup = export(model, main, BackupSelection())

        val (ok, message) = restoreResult(model, main, backup.dropLast(24), BackupSelection())
        assertFalse(message, ok)
        assertTrue(message, message.contains("incomplete"))
        assertEquals(listOf("web"), repo.getAllServers().map { it.name })
    }

    @Test
    fun newerSchemaIsRefused() = withModel { model, main, repo, db ->
        val backup = JSONObject()
            .put("format", "omniterm-backup")
            .put("schema", 6)
            .put("servers", JSONArray())
            .toString()

        val (ok, message) = restoreResult(model, main, backup, BackupSelection(), passphrase = "")
        assertFalse(message, ok)
        assertTrue(message, message.contains("newer"))
        assertTrue(repo.getAllServers().isEmpty())
    }

    /**
     * A restore that fails after importing pinned host keys (here: a script entry that is not
     * an object, failing in the scripts step that follows the host-key import) rolls the
     * database back and compensates the external trust store, so neither keeps half the restore.
     */
    @Test
    fun failedRestoreAfterKnownHostsImportCompensatesKnownHosts() = withModel { model, main, repo, db ->
        SshHostKeyTrust.replaceEntries(mapOf("other.lan|ssh-ed25519" to "AAAAbefore"))
        val knownHostsBefore = SshHostKeyTrust.exportEntries()
        val backup = JSONObject()
            .put("format", "omniterm-backup")
            .put("schema", 5)
            .put("servers", JSONArray().put(JSONObject()
                .put("id", 7).put("name", "web").put("host", "web.lan").put("port", 22)
                .put("username", "admin").put("authType", "password")))
            .put("knownHosts", JSONObject().put("web.lan|ssh-ed25519", "AAAAafter"))
            .put("quickScripts", JSONArray().put("bogus"))
            .toString()

        val (ok, message) = restoreResult(model, main, backup, BackupSelection(), passphrase = "")
        assertFalse(message, ok)
        assertEquals(emptyList<String>(), repo.getAllServers().map { it.name })
        assertEquals(knownHostsBefore, SshHostKeyTrust.exportEntries())
    }

    @Test
    fun keysForUnpickedHostsAreReportedSkipped() = withModel { model, main, repo, db ->
        val pickedProfile = repo.insertProfile(
            CredentialProfileEntity(profileName = "picked-profile", username = "admin", authType = "password", password = "pw-picked"),
        ).toInt()
        val unpickedProfile = repo.insertProfile(
            CredentialProfileEntity(profileName = "unpicked-profile", username = "admin", authType = "password", password = "pw-unpicked"),
        ).toInt()
        repo.insertKey(SshKeyEntity(alias = "picked-key", keyType = "ED25519", privateKey = "picked-private", publicKey = "picked-public", fingerprint = "SHA256:picked"))
        repo.insertKey(SshKeyEntity(alias = "unpicked-key", keyType = "ED25519", privateKey = "unpicked-private", publicKey = "unpicked-public", fingerprint = "SHA256:unpicked"))
        val picked = repo.insertServer(
            host("picked").copy(authType = "profile", authProfileId = pickedProfile, authKeyAlias = "picked-key"),
        ).toInt()
        repo.insertServer(
            host("unpicked").copy(authType = "profile", authProfileId = unpickedProfile, authKeyAlias = "unpicked-key"),
        )
        val backup = export(model, main, BackupSelection())

        withContext(Dispatchers.IO) { db.clearAllTables() }
        val (ok, message) = restoreResult(
            model, main, backup, BackupSelection(), selectedBackupServerIds = setOf(picked),
        )
        assertTrue(message, ok)
        assertEquals(listOf("picked"), repo.getAllServers().map { it.name })
        assertEquals(listOf("picked-key"), repo.getAllKeys().map { it.alias })
        assertEquals(listOf("picked-profile"), repo.getAllProfiles().map { it.profileName })
        assertTrue(message, message.contains("Skipped 1 key not used by any restored host or share (unpicked-key)"))
        assertTrue(message, message.contains("1 profile not used by any restored host or share (unpicked-profile)"))
    }

    @Test
    fun secondExportWhileRunningCallsBackWithFailure() = withModel { model, main, repo, db ->
        repo.insertServer(host("web"))
        val firstUri = Uri.parse("content://backup-fixture/second-export-first-${System.nanoTime()}.json")
        val secondUri = Uri.parse("content://backup-fixture/second-export-second-${System.nanoTime()}.json")
        shadowOf(application.contentResolver).registerOutputStream(firstUri, ByteArrayOutputStream())
        shadowOf(application.contentResolver).registerOutputStream(secondUri, ByteArrayOutputStream())
        val first = CompletableDeferred<Pair<Boolean, String>>()
        val second = CompletableDeferred<Pair<Boolean, String>>()
        // Both calls run back-to-back on the main dispatcher: the first sets the running
        // flag synchronously, and its coroutine cannot run until this block yields the
        // main thread — so the second call deterministically meets an export in flight.
        withContext(main) {
            model.exportBackup(firstUri, PASSPHRASE, application, BackupSelection()) { ok, message -> first.complete(ok to message) }
            model.exportBackup(secondUri, PASSPHRASE, application, BackupSelection()) { ok, message -> second.complete(ok to message) }
        }
        val (secondOk, secondMessage) = withTimeout(20_000) { second.await() }
        val (firstOk, firstMessage) = withTimeout(20_000) { first.await() }
        assertTrue(firstMessage, firstOk)
        assertFalse(secondMessage, secondOk)
        assertTrue(secondMessage, secondMessage.contains("already running"))
        waitWhileOnMain(main) { model.backupExportRunning }
    }

    /**
     * The stores outside the database apply only after the commit: a restore that throws inside
     * its transaction (here the bogus script row, after the host-key point) leaves both the
     * pinned host keys and the crash history untouched — no compensation run could have saved
     * them had the process died at that point — and the same backup without the fault applies both.
     */
    @Test
    fun externalStoresApplyOnlyAfterTheCommit() = withModel { model, main, repo, db ->
        CrashLog.clear(application)
        val beforeCrashAt = System.currentTimeMillis() - 2_000L
        val afterCrashAt = System.currentTimeMillis() - 1_000L
        CrashLog.replace(application, listOf(CrashLog.Entry(beforeCrashAt, "before crash")))
        SshHostKeyTrust.replaceEntries(mapOf("other.lan|ssh-ed25519" to "AAAAbefore"))
        val knownHostsBefore = SshHostKeyTrust.exportEntries()
        val crashLogsBefore = CrashLog.all(application).map { it.timeMs }
        val selection = BackupSelection(crashLogs = true)
        fun backup(scripts: JSONArray) = JSONObject()
            .put("format", "omniterm-backup").put("schema", 5)
            .put(
                "servers", JSONArray().put(
                    JSONObject().put("id", 7).put("name", "web").put("host", "web.lan").put("port", 22)
                        .put("username", "admin").put("authType", "password"),
                ),
            )
            .put("knownHosts", JSONObject().put("web.lan|ssh-ed25519", "AAAAafter"))
            .put("crashLogs", JSONArray().put(JSONObject().put("t", afterCrashAt).put("r", "after crash")))
            .put("quickScripts", scripts)
            .toString()

        val (ok, message) = restoreResult(model, main, backup(JSONArray().put("bogus")), selection, passphrase = "")
        assertFalse(message, ok)
        assertEquals(emptyList<String>(), repo.getAllServers().map { it.name })
        assertEquals(knownHostsBefore, SshHostKeyTrust.exportEntries())
        assertEquals(crashLogsBefore, CrashLog.all(application).map { it.timeMs })

        val (appliedOk, appliedMessage) = restoreResult(model, main, backup(JSONArray()), selection, passphrase = "")
        assertTrue(appliedMessage, appliedOk)
        assertTrue(appliedMessage, "1 crash log." in appliedMessage)
        assertEquals("AAAAafter", SshHostKeyTrust.exportEntries()["web.lan|ssh-ed25519"])
        assertEquals("AAAAbefore", SshHostKeyTrust.exportEntries()["other.lan|ssh-ed25519"])
        assertTrue(CrashLog.all(application).map { it.timeMs }.containsAll(listOf(beforeCrashAt, afterCrashAt)))
    }

    /**
     * A backup whose automation tokens this phone already holds still switches automation and
     * the AI assistant off (a live token keeps working under restored data otherwise), keeps the
     * existing token's scope and notification choice, and names what was deduped, what was
     * dropped, and the assistant hosts with no counterpart here.
     */
    @Test
    fun automationSwitchesOffEvenWhenEveryTokenWasAlreadyHere() = withModel { model, main, repo, db ->
        val web = repo.insertServer(host("web")).toInt()
        repo.insertScript(
            QuickScriptEntity(emoji = "", name = "Restart", command = "uptime", color = "cyan", category = "General"),
        )
        val scriptId = repo.getAllScripts().single { it.name == "Restart" }.id
        val tokenA = AutomationTokens.hash("omt_alpha-token-for-the-test")
        val tokenB = AutomationTokens.hash("omt_beta-token-for-the-test")
        val tokenC = AutomationTokens.hash("omt_gamma-token-for-the-test")
        val tokenD = AutomationTokens.hash("omt_delta-token-for-the-test")
        val assistantToken = AutomationTokens.hash("omt_assistant-token-for-the-test")
        repo.insertAutomationGrant(
            AutomationGrantEntity(
                scriptId = scriptId, serverIds = web.toString(), tokenHash = tokenA, label = "Alpha",
                createdAt = 1L, notify = "always",
            ),
        )
        repo.insertSetting(Automation.SETTING_ENABLED, "true")
        repo.insertSetting(McpSettings.ENABLED, "true")
        repo.insertSetting(McpSettings.TOKEN_HASH, "f".repeat(64))

        fun grant(label: String, hash: String, script: String, hosts: JSONArray, notify: String = "off") = JSONObject()
            .put("script", JSONObject().put("category", "General").put("name", script))
            .put("serverIds", hosts).put("tokenHash", hash).put("label", label)
            .put("createdAt", 1L).put("notify", notify)
        val backup = JSONObject()
            .put("format", "omniterm-backup").put("schema", 5)
            .put(
                "servers", JSONArray().put(
                    JSONObject().put("id", 7).put("name", "web").put("host", "web.lan").put("port", 22)
                        .put("username", "admin").put("authType", "password"),
                ),
            )
            .put(
                "quickScripts", JSONArray().put(
                    JSONObject().put("name", "Restart").put("command", "uptime").put("category", "General"),
                ),
            )
            .put(
                "automation", JSONObject()
                    .put(
                        "grants", JSONArray()
                            .put(grant("Alpha", tokenA, "Restart", JSONArray().put(7)))
                            .put(grant("Beta", tokenB, "Restart", JSONArray().put(7)))
                            .put(grant("GhostScript", tokenC, "No such script", JSONArray().put(7)))
                            .put(grant("GhostHost", tokenD, "Restart", JSONArray().put(999)))
                            .put(grant("BadHash", "not-a-token-hash", "Restart", JSONArray().put(7)))
                    )
                    .put(
                        "assistant", JSONObject().put("tokenHash", assistantToken)
                            .put("hosts", JSONArray().put(999)).put("anyCommand", false),
                    ),
            )
            .toString()

        val (ok, message) = restoreResult(model, main, backup, BackupSelection(), passphrase = "")
        assertTrue(message, ok)
        assertEquals("false", repo.getSetting(Automation.SETTING_ENABLED))
        assertEquals("false", repo.getSetting(McpSettings.ENABLED))
        assertTrue(message, "Automation and the AI assistant are off" in message)
        assertTrue(message, "1 automation token" in message)
        assertTrue(message, "Alpha" in message && "kept as it is" in message)
        assertTrue(message, "GhostScript" in message && "not restored" in message)
        assertTrue(message, "GhostHost" in message)
        assertTrue(message, "BadHash" in message)
        assertTrue(message, "AI assistant's token" in message && "was not restored" in message)

        val grants = repo.getAutomationGrants().associateBy { it.tokenHash }
        assertEquals(setOf(tokenA, tokenB), grants.keys)
        assertEquals("the token this phone held keeps its scope", web.toString(), grants.getValue(tokenA).serverIds)
        assertEquals("and its notification choice", "always", grants.getValue(tokenA).notify)
        assertEquals("the new token points at the restored host", web.toString(), grants.getValue(tokenB).serverIds)
    }

    /**
     * A key alias, script name or WoL MAC the backup brings with different material than the row
     * saved here is skipped and named in the completion message; an identical row is a silent skip.
     */
    @Test
    fun divergentDuplicateRowsAreNamedAndIdenticalOnesAreSilent() = withModel { model, main, repo, db ->
        repo.insertKey(
            SshKeyEntity(
                alias = "main", keyType = "ED25519", privateKey = "PRIVATE-OLD", publicKey = "PUBLIC-OLD",
                fingerprint = "SHA256:old",
            ),
        )
        repo.insertKey(
            SshKeyEntity(
                alias = "samekey", keyType = "ED25519", privateKey = "PRIVATE-SAME", publicKey = "PUBLIC-SAME",
                fingerprint = "SHA256:same",
            ),
        )
        repo.insertScript(
            QuickScriptEntity(emoji = "", name = "Backup check", command = "old-command", color = "cyan", category = "General"),
        )
        repo.insertScript(
            QuickScriptEntity(emoji = "", name = "Same script", command = "same-command", color = "cyan", category = "General"),
        )
        repo.insertWolTarget(
            WolTargetEntity(name = "NAS", macAddress = "AA:BB:CC:DD:EE:01", secureOnPassword = "aabbccddeeff"),
        )
        repo.insertWolTarget(
            WolTargetEntity(name = "Spare", macAddress = "AA:BB:CC:DD:EE:02", secureOnPassword = "112233445566"),
        )

        fun key(alias: String, priv: String, pub: String, fp: String) = JSONObject()
            .put("alias", alias).put("keyType", "ED25519").put("privateKey", priv)
            .put("publicKey", pub).put("fingerprint", fp)
        fun script(name: String, command: String) = JSONObject()
            .put("name", name).put("command", command).put("category", "General")
        fun wol(name: String, mac: String, secureOn: String) = JSONObject()
            .put("name", name).put("macAddress", mac).put("secureOnPassword", secureOn)
        val backup = JSONObject()
            .put("format", "omniterm-backup").put("schema", 5)
            .put(
                "sshKeys", JSONArray()
                    .put(key("main", "PRIVATE-NEW", "PUBLIC-NEW", "SHA256:new"))
                    .put(key("samekey", "PRIVATE-SAME", "PUBLIC-SAME", "SHA256:same")),
            )
            .put(
                "quickScripts", JSONArray()
                    .put(script("Backup check", "new-command"))
                    .put(script("Same script", "same-command")),
            )
            .put(
                "wolTargets", JSONArray()
                    .put(wol("NAS backup", "aa:bb:cc:dd:ee:01", "112233445566"))
                    .put(wol("Spare backup", "AA:BB:CC:DD:EE:02", "11:22:33:44:55:66")),
            )
            .toString()
        val selection = BackupSelection.NONE.copy(sshKeys = true, scripts = true, wolTargets = true)

        val (ok, message) = restoreResult(model, main, backup, selection, passphrase = "")
        assertTrue(message, ok)
        assertTrue(message, "Skipped key \"main\"" in message)
        assertTrue(message, "Skipped script \"Backup check\"" in message)
        assertTrue(message, "Skipped WoL \"NAS backup\"" in message)
        assertFalse(message, "Skipped key \"samekey\"" in message)
        assertFalse(message, "Skipped script \"Same script\"" in message)
        assertFalse(message, "Skipped WoL \"Spare backup\"" in message)

        assertEquals("PRIVATE-OLD", repo.getAllKeys().single { it.alias == "main" }.privateKey)
        assertEquals("old-command", repo.getAllScripts().single { it.name == "Backup check" }.command)
        assertEquals(
            "aabbccddeeff",
            repo.getAllWolTargets().single { it.macAddress.equals("AA:BB:CC:DD:EE:01", ignoreCase = true) }.secureOnPassword,
        )
    }

    /**
     * An export reads every section inside one transaction: a host (and its rule) deleted while
     * the export is gated between its first read and the rest still yields one consistent file —
     * host and rule together — never the host from before the delete with the rule from after it.
     * The counts are the written JSON's own, read back by the export itself.
     */
    @Test
    fun exportIsOneConsistentSnapshotWhenAHostIsDeletedMidRead() = withModel { model, main, repo, db ->
        val web = repo.insertServer(host("web")).toInt()
        repo.insertRule(
            AlertRuleEntity(
                serverId = web, metricName = "CPU Usage", thresholdValue = 87f, severity = "WARNING",
                notes = "export-tear-check",
            ),
        )
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        withContext(main) {
            model.backupExportSnapshotGate = {
                started.complete(Unit)
                release.await()
            }
        }
        try {
            val uri = Uri.parse("content://backup-fixture/tearing-${System.nanoTime()}.json")
            val bytes = ByteArrayOutputStream()
            shadowOf(application.contentResolver).registerOutputStream(uri, bytes)
            val exported = CompletableDeferred<Pair<Boolean, String>>()
            withContext(main) {
                model.exportBackup(uri, PASSPHRASE, application, BackupSelection()) { ok, message ->
                    exported.complete(ok to message)
                }
            }
            withTimeout(20_000) { started.await() }
            val deleted = CompletableDeferred<Unit>()
            kotlin.concurrent.thread(isDaemon = true, name = "backup-tear-delete") {
                try {
                    runBlocking { repo.deleteServerAndDependents(web) }
                    deleted.complete(Unit)
                } catch (t: Throwable) {
                    deleted.completeExceptionally(t)
                }
            }
            // Give the delete its chance to commit under the gate (it may instead be held by the
            // snapshot itself); either way releasing the gate must not tear the file.
            withTimeoutOrNull(3_000) { deleted.await() }
            release.complete(Unit)
            val (ok, message) = withTimeout(20_000) { exported.await() }
            assertTrue(message, ok)
            assertTrue(message, "1 servers" in message)
            assertTrue(message, "1 rules" in message)
            withTimeout(20_000) { deleted.await() }
            assertTrue(repo.getAllServers().isEmpty())
            waitWhileOnMain(main) { model.backupExportRunning }
        } finally {
            withContext(main) { model.backupExportSnapshotGate = {} }
            release.complete(Unit)
        }
    }

    /**
     * A restored App Lock engages at once — the screen is locked when the restore reports, not at
     * the next cold start — and a setting write still in flight from before the restore does not
     * land afterwards and overwrite the restored value.
     *
     * The start-up security read is held after its first read, so it has seen the settings from
     * before the restore. It used to be able to finish after the restore (a slow first read, as on
     * a busy CI runner), put that old App Lock state back and make the cold-start lock decision
     * from it, unlocking the screen the restore had just locked; the restore now waits for it.
     */
    @Test
    fun restoredAppLockEngagesNowAndPendingWritesDoNotOverwriteIt() {
        val securityReadHeld = CompletableDeferred<Unit>()
        val releaseSecurityRead = CompletableDeferred<Unit>()
        withModel(
            configure = { model ->
                model.securitySettingsLoadGate = {
                    securityReadHeld.complete(Unit)
                    releaseSecurityRead.await()
                }
                // The fixed restore waits for the security read: let it go then. On the old
                // ordering this never runs and the read is let go only after the restore reported.
                model.backupRestoreAwaitingSecurityLoad = { releaseSecurityRead.complete(Unit) }
            },
        ) { model, main, repo, _ -> restoredAppLockEngagesNow(model, main, repo, securityReadHeld, releaseSecurityRead) }
    }

    private suspend fun restoredAppLockEngagesNow(
        model: AppViewModel,
        main: CoroutineDispatcher,
        repo: AppRepository,
        securityReadHeld: CompletableDeferred<Unit>,
        releaseSecurityRead: CompletableDeferred<Unit>,
    ) {
        val pin = hashPinForStorage("2468")
        val backup = JSONObject()
            .put("format", "omniterm-backup").put("schema", 5)
            .put(
                "settings", JSONObject()
                    .put("app_pin", pin).put("app_lock_enabled", "true").put("app_lock_grace_ms", "60000")
                    .put("term_session_scope", "all")
                    // A value only the settings collector applies: seeing it means the collector
                    // has applied the restored rows, so no emission is left to correct the lock
                    // state after the security read ends below.
                    .put("telemetry_interval", "37"),
            )
            .toString()
        withTimeout(20_000) { securityReadHeld.await() }
        assertFalse(withContext(main) { model.isAppLocked })

        withContext(main) { model.updateTermSessionScope(TermSessionScope.ThisHost) }
        val (ok, message) = restoreResult(model, main, backup, BackupSelection(), passphrase = "")
        assertTrue(message, ok)
        assertTrue(message, "App Lock now asks for the backup's PIN." in message)
        assertEquals(pin, repo.getSetting("app_pin"))
        assertEquals("the pre-restore pending write did not overwrite the restored scope", "all", repo.getSetting("term_session_scope"))
        assertTrue("locked immediately at restore completion", withContext(main) { model.isAppLocked })

        // The enabled flag and the PIN are also the settings collector's to set, from whichever list
        // it holds; once it has the restored rows, nothing older can come after them.
        waitWhileOnMain(main) { model.telemetryIntervalMs != 37_000L }
        assertTrue(withContext(main) { model.isAppLockEnabled })
        assertEquals(pin, withContext(main) { model.savedPin })
        releaseSecurityRead.complete(Unit)
        waitWhileOnMain(main) { !model.securitySettingsLoaded }
        assertEquals(
            "the restored App Lock is still engaged (locked, enabled, PIN) after the start-up security read ends",
            Triple(true, true, pin),
            withContext(main) { Triple(model.isAppLocked, model.isAppLockEnabled, model.savedPin) },
        )
    }

    /** A backup host whose name differs only by case from a saved host's is skipped and named. */
    @Test
    fun caseVariantHostNameIsSkippedAndReportedOnRestore() = withModel { model, main, repo, db ->
        repo.insertServer(host("web"))
        val backup = JSONObject()
            .put("format", "omniterm-backup").put("schema", 5)
            .put(
                "servers", JSONArray().put(
                    JSONObject().put("id", 9).put("name", "WEB").put("host", "other.lan").put("port", 22)
                        .put("username", "admin").put("authType", "password"),
                ),
            )
            .toString()

        val (ok, message) = restoreResult(model, main, backup, BackupSelection(), passphrase = "")
        assertTrue(message, ok)
        assertEquals(listOf("web"), repo.getAllServers().map { it.name })
        assertTrue(message, "Skipped \"WEB\"" in message)
    }

    /** A host with an incomplete proxy is skipped and named on restore, never inserted broken. */
    @Test
    fun hostWithIncompleteProxyIsSkippedAndReportedOnRestore() = withModel { model, main, repo, db ->
        fun server(id: Int, name: String, proxyHost: String, proxyPort: Int) = JSONObject()
            .put("id", id).put("name", name).put("host", "$name.lan").put("port", 22)
            .put("username", "admin").put("authType", "password")
            .put("proxyType", "http").put("proxyHost", proxyHost).put("proxyPort", proxyPort)
        val backup = JSONObject()
            .put("format", "omniterm-backup").put("schema", 5)
            .put("servers", JSONArray().put(server(9, "brokenproxy", "", 0)).put(server(10, "good", "proxy.lan", 8080)))
            .toString()

        val (ok, message) = restoreResult(model, main, backup, BackupSelection(), passphrase = "")
        assertTrue(message, ok)
        assertEquals(listOf("good"), repo.getAllServers().map { it.name })
        assertTrue(message, "Skipped \"brokenproxy\"" in message)
        assertTrue(message, "proxy is incomplete" in message)
    }

    @Test
    fun aRestoreKeepsThisPhonesLongerHistoryLimitsWhenShorterOnesWouldDeleteHistory() = withModel { model, main, repo, db ->
        val backup = backupWithShortHistoryLimits(model, main, repo, db)
        val web = repo.insertServer(host("web")).toInt()
        repo.insertSetting("metrics_retention", "30")
        repo.insertSetting("alert_history_limit", "100")
        val old = System.currentTimeMillis() - 20 * 86_400_000L
        repo.insertMetric(sample(web, old, cpu = 10f))
        repeat(15) { repo.insertAlertHistory(incident(web, old + it)) }

        val message = restore(model, main, backup, BackupSelection())

        assertEquals("30", repo.getSetting("metrics_retention"))
        assertEquals("100", repo.getSetting("alert_history_limit"))
        assertEquals("no incident was pruned", 15, repo.getAlertHistory().size)
        assertTrue(message, "This phone still keeps 30 days of monitoring history, not the backup's 5" in message)
        assertTrue(message, "This phone still keeps 100 alert history entries per host, not the backup's 10" in message)
    }

    @Test
    fun aRestoreTakesShorterHistoryLimitsWhenNothingHereWouldBeDeleted() = withModel { model, main, repo, db ->
        val backup = backupWithShortHistoryLimits(model, main, repo, db)

        val message = restore(model, main, backup, BackupSelection())

        assertEquals("5", repo.getSetting("metrics_retention"))
        assertEquals("10", repo.getSetting("alert_history_limit"))
        assertFalse(message, "This phone still keeps" in message)
    }

    /** A backup from a phone that keeps 5 days and 10 incidents; the phone is left empty. */
    private suspend fun backupWithShortHistoryLimits(
        model: AppViewModel,
        main: CoroutineDispatcher,
        repo: AppRepository,
        db: AppDatabase,
    ): String {
        repo.insertServer(host("web"))
        repo.insertSetting("metrics_retention", "5")
        repo.insertSetting("alert_history_limit", "10")
        val backup = export(model, main, BackupSelection())
        withContext(Dispatchers.IO) { db.clearAllTables() }
        return backup
    }

    private fun incident(serverId: Int, time: Long) = AlertHistoryEntity(
        activeAlertId = time.toInt(), serverId = serverId, serverName = "web", metricName = "CPU Usage",
        currentValue = 95f, thresholdValue = 90f, severity = "Warning", triggeredTime = time, historyTime = time, status = "Resolved",
    )

    private suspend fun export(model: AppViewModel, main: CoroutineDispatcher, selection: BackupSelection): String {
        val uri = Uri.parse("content://backup-fixture/history-${System.nanoTime()}.json")
        val bytes = ByteArrayOutputStream()
        shadowOf(application.contentResolver).registerOutputStream(uri, bytes)
        val done = CompletableDeferred<Pair<Boolean, String>>()
        // Stands in for the authenticated UI: while App Lock is on an export asks first.
        withContext(main) { model.exportBackup(uri, PASSPHRASE, application, selection, sensitiveActionAuthenticated = true) { ok, message -> done.complete(ok to message) } }
        val (ok, message) = withTimeout(20_000) { done.await() }
        assertTrue(message, ok)
        waitWhileOnMain(main) { model.backupExportRunning }
        return bytes.toString(Charsets.UTF_8)
    }

    private suspend fun inspect(model: AppViewModel, main: CoroutineDispatcher, backup: String): BackupContents {
        val done = CompletableDeferred<BackupContents?>()
        withContext(main) { model.inspectBackupContents(backup, PASSPHRASE) { _, contents, _ -> done.complete(contents) } }
        return checkNotNull(withTimeout(20_000) { done.await() })
    }

    private suspend fun restore(model: AppViewModel, main: CoroutineDispatcher, backup: String, selection: BackupSelection): String {
        val (ok, message) = restoreResult(model, main, backup, selection)
        assertTrue(message, ok)
        return message
    }

    /** A restore's raw (success, message), for the refusals the success helper above cannot want. */
    private suspend fun restoreResult(
        model: AppViewModel,
        main: CoroutineDispatcher,
        backup: String,
        selection: BackupSelection,
        passphrase: String = PASSPHRASE,
        selectedBackupServerIds: Set<Int>? = null,
    ): Pair<Boolean, String> {
        val done = CompletableDeferred<Pair<Boolean, String>>()
        withContext(main) {
            model.restoreEncryptedBackup(backup, passphrase, selection, selectedBackupServerIds) { ok, message ->
                done.complete(ok to message)
            }
        }
        val result = withTimeout(20_000) { done.await() }
        waitWhileOnMain(main) { model.backupRestoreRunning }
        return result
    }

    /**
     * The restore's post-commit follow-ups: the restored App Lock engages FIRST, and a
     * throwing step (host-limit reconcile, ping-count reload, …) is collected as a note
     * instead of escaping — the caller always gets its result callback and the lock always
     * engages. (The unguarded sequence wedged the dialog with no callback on any throw.)
     */
    /**
     * Every section that dedups against a row already saved here names the row it skipped
     * when the saved row's settings differ (SNMP, Proxmox, shares, Kubernetes, Telnet,
     * Ansible, Terraform), and a divergent credential profile is now skipped and reported
     * too instead of aborting the whole restore. Saved rows stay unchanged; an SNMP alert
     * rule still remaps to the saved device, and its line says so.
     */
    @Test
    fun divergentRowsAreNamedForEverySectionAndAProfileNoLongerAbortsTheRestore() = withModel { model, main, repo, db ->
        val webId = repo.insertServer(host("web")).toInt()
        val profileId = repo.insertProfile(
            CredentialProfileEntity(profileName = "profile1", username = "admin", authType = "password", password = "old-pw"),
        ).toInt()
        val snmpId = repo.insertSnmpDevice(
            SnmpDeviceEntity(name = "switch", host = "10.0.0.9", port = 161, version = 2, community = "old-community"),
        ).toInt()
        val proxmoxId = repo.insertProxmoxServer(
            ProxmoxServerEntity(name = "prox", host = "pve.lan", port = 8006, tokenId = "root@pam!backup", tokenSecret = "old-secret"),
        ).toInt()
        repo.insertNetworkShare(
            NetworkShareEntity(name = "Files", protocol = "SMB", address = "nas.lan", port = 445, sharePath = "files", username = "old-user", password = "old-pw"),
        )
        repo.insertKubeCluster(KubeClusterEntity(name = "kube", server = "https://k8s.lan:6443", token = "old-token"))
        repo.insertTelnetHost(TelnetHostEntity(name = "old-name", host = "gear.lan", port = 23))
        repo.insertAnsiblePlaybook(AnsiblePlaybookEntity(name = "play", controlHostId = webId, rawYaml = "old: playbook"))
        repo.insertTerraformConfig(TerraformConfigEntity(name = "tf", controlHostId = webId, mainTf = "old-main"))

        fun row(vararg fields: Pair<String, Any>) = JSONObject().apply { fields.forEach { (k, v) -> put(k, v) } }
        val backup = JSONObject()
            .put("format", "omniterm-backup").put("schema", 5)
            .put(
                "servers", JSONArray().put(
                    JSONObject().put("id", 7).put("name", "web").put("host", "web.lan").put("port", 22)
                        .put("username", "admin").put("authType", "password").put("authPassword", "pw-web"),
                ),
            )
            .put(
                "credentialProfiles", JSONArray().put(
                    row(
                        "id" to 3, "profileName" to "profile1", "username" to "admin",
                        "authType" to "password", "password" to "new-pw",
                    ),
                ),
            )
            .put(
                "snmpDevices", JSONArray().put(
                    row(
                        "id" to 5, "name" to "switch", "host" to "10.0.0.9", "port" to 161,
                        "version" to 2, "community" to "new-community",
                    ),
                ),
            )
            .put(
                "proxmoxServers", JSONArray().put(
                    row(
                        "id" to 6, "name" to "prox", "host" to "pve.lan", "port" to 8006,
                        "tokenId" to "root@pam!backup", "tokenSecret" to "new-secret",
                    ),
                ),
            )
            .put(
                "networkShares", JSONArray().put(
                    row(
                        "id" to 8, "name" to "Files", "protocol" to "SMB", "address" to "nas.lan",
                        "port" to 445, "sharePath" to "files", "username" to "new-user", "password" to "new-pw",
                    ),
                ),
            )
            .put(
                "kubeClusters", JSONArray().put(
                    row("name" to "kube", "server" to "https://k8s.lan:6443", "token" to "new-token"),
                ),
            )
            .put("telnetHosts", JSONArray().put(row("name" to "new-name", "host" to "gear.lan", "port" to 23)))
            .put(
                "ansiblePlaybooks", JSONArray().put(
                    row("name" to "play", "controlHostId" to 7, "rawYaml" to "new: playbook"),
                ),
            )
            .put(
                "terraformConfigs", JSONArray().put(
                    row("name" to "tf", "controlHostId" to 7, "mainTf" to "new-main"),
                ),
            )
            .put(
                "alertRules", JSONArray().put(
                    row(
                        "id" to 31, "serverId" to AlertSubjects.snmp(5), "metricName" to "Uptime Days",
                        "thresholdValue" to 30.0, "severity" to "WARNING", "triggerWindow" to "5m",
                        "notes" to "snmp rule",
                    ),
                ),
            )
            .toString()

        val (ok, message) = restoreResult(model, main, backup, BackupSelection(), passphrase = "")
        assertTrue("a divergent profile no longer aborts the restore: $message", ok)
        for (named in listOf(
            "Skipped credential profile \"profile1\"",
            "Skipped SNMP device \"switch\"",
            "Skipped Proxmox server \"prox\"",
            "Skipped share \"Files\"",
            "Skipped Kubernetes cluster \"kube\"",
            "Skipped Telnet connection \"new-name\"",
            "Skipped Ansible playbook \"play\"",
            "Skipped Terraform config \"tf\"",
            "its alert rules now point at the saved device",
            "its alert rules now point at the saved server",
        )) {
            assertTrue(message, named in message)
        }

        assertEquals("old-pw", repo.getAllProfiles().single { it.id == profileId }.password)
        assertEquals("old-community", repo.getAllSnmpDevices().single { it.id == snmpId }.community)
        assertEquals("old-secret", repo.getAllProxmoxServers().single { it.id == proxmoxId }.tokenSecret)
        assertEquals("old-user", repo.getAllNetworkShares().single().username)
        assertEquals("old-token", repo.getAllKubeClusters().single().token)
        assertEquals("old-name", repo.getAllTelnetHosts().single().name)
        assertEquals("old: playbook", repo.getAllAnsiblePlaybooks().single().rawYaml)
        assertEquals("old-main", repo.getAllTerraformConfigs().single().mainTf)
        assertEquals(
            "the SNMP alert rule remaps to the saved device",
            AlertSubjects.snmp(snmpId),
            repo.getAllRules().single { it.notes == "snmp rule" }.serverId,
        )
    }

    /**
     * A Telnet connection and a Kubernetes cluster come back through the tunnel they were saved
     * with, under that tunnel's id on this phone (OB-1).
     */
    @Test
    fun telnetAndKubernetesComeBackThroughTheirTunnels() = withModel { model, main, repo, db ->
        val tunnel = repo.insertTunnel(TunnelEntity(name = "home-wg", kind = TunnelKinds.WIREGUARD, config = "conf-home"))
        repo.insertTelnetHost(TelnetHostEntity(name = "switch", host = "switch.lan", port = 23, tunnelId = tunnel))
        repo.insertKubeCluster(KubeClusterEntity(name = "lab", server = "https://k8s.lan:6443", token = "t", tunnelId = tunnel))
        val backup = export(model, main, BackupSelection())

        withContext(Dispatchers.IO) { db.clearAllTables() }
        restore(model, main, backup, BackupSelection())

        val restored = repo.getAllTunnels().single { it.name == "home-wg" }.id
        assertEquals(restored, repo.getAllTelnetHosts().single().tunnelId)
        assertEquals(restored, repo.getAllKubeClusters().single().tunnelId)
    }

    /**
     * A backup made before Telnet and Kubernetes had tunnels brings them back direct, as they were
     * saved; one whose tunnel the backup does not carry points at a missing tunnel, so it fails
     * closed instead of going direct.
     */
    @Test
    fun telnetAndKubernetesFromAnOlderBackupComeBackAsSaved() = withModel { model, main, repo, db ->
        val backup = JSONObject()
            .put("format", "omniterm-backup").put("schema", 5)
            .put(
                "kubeClusters", JSONArray()
                    .put(JSONObject().put("name", "old").put("server", "https://old.lan:6443").put("token", "t"))
                    .put(JSONObject().put("name", "gone").put("server", "https://gone.lan:6443").put("token", "t").put("tunnelId", 42)),
            )
            .put(
                "telnetHosts", JSONArray()
                    .put(JSONObject().put("name", "old").put("host", "old.lan").put("port", 23))
                    .put(JSONObject().put("name", "gone").put("host", "gone.lan").put("port", 23).put("tunnelId", 42)),
            )
            .toString()

        restore(model, main, backup, BackupSelection())

        assertEquals(mapOf("old" to null, "gone" to MISSING_TUNNEL_ID), repo.getAllTelnetHosts().associate { it.name to it.tunnelId })
        assertEquals(mapOf("old" to null, "gone" to MISSING_TUNNEL_ID), repo.getAllKubeClusters().associate { it.name to it.tunnelId })
    }

    /**
     * A pin verified while a restore runs survives that restore's failure: compensation
     * merges (undoing only the restore's own import, keeping concurrent pins) instead of
     * replacing the whole store with the pre-restore snapshot.
     */
    @Test
    fun aFailedRestoreKeepsPinsVerifiedWhileItRan() = withModel { model, main, repo, db ->
        SshHostKeyTrust.replaceEntries(mapOf("other.lan|ssh-ed25519" to "AAAAbefore"))
        model.backupRestoreKnownHostsGate = {
            SshHostKeyTrust.importEntries(mapOf("concurrent.lan|ssh-ed25519" to "AAAAconcurrent"))
        }
        try {
            val backup = JSONObject()
                .put("format", "omniterm-backup")
                .put("schema", 5)
                .put("servers", JSONArray().put(JSONObject()
                    .put("id", 7).put("name", "web").put("host", "web.lan").put("port", 22)
                    .put("username", "admin").put("authType", "password")))
                .put("knownHosts", JSONObject().put("web.lan|ssh-ed25519", "AAAAafter"))
                .put("quickScripts", JSONArray().put("bogus"))
                .toString()

            val (ok, message) = restoreResult(model, main, backup, BackupSelection(), passphrase = "")
            assertFalse(message, ok)
            val entries = SshHostKeyTrust.exportEntries()
            assertEquals("AAAAbefore", entries["other.lan|ssh-ed25519"])
            assertEquals("the pin verified during the failed restore survives", "AAAAconcurrent", entries["concurrent.lan|ssh-ed25519"])
            assertFalse("and the failed restore's own pin was never applied", entries.containsKey("web.lan|ssh-ed25519"))
        } finally {
            model.backupRestoreKnownHostsGate = {}
        }
    }

    /**
     * A crash entry recorded while a restore runs survives that restore's failure:
     * compensation is merge-not-replace (undoing only this restore's own merged entries,
     * keeping concurrent extras), in both restore paths' shared primitive.
     */
    @Test
    fun aFailedRestoreKeepsCrashEntriesRecordedWhileItRan() = withModel { model, main, repo, db ->
        CrashLog.clear(application)
        val now = System.currentTimeMillis()
        val beforeAt = now - 3_000L
        val concurrentAt = now - 2_000L
        val backupAt = now - 1_000L
        CrashLog.replace(application, listOf(CrashLog.Entry(beforeAt, "before crash")))
        model.backupRestoreKnownHostsGate = {
            CrashLog.merge(application, listOf(CrashLog.Entry(concurrentAt, "concurrent crash")))
        }
        try {
            val backup = JSONObject()
                .put("format", "omniterm-backup").put("schema", 5)
                .put("servers", JSONArray().put(JSONObject()
                    .put("id", 7).put("name", "web").put("host", "web.lan").put("port", 22)
                    .put("username", "admin").put("authType", "password")))
                .put("crashLogs", JSONArray().put(JSONObject().put("t", backupAt).put("r", "backup crash")))
                .put("quickScripts", JSONArray().put("bogus"))
                .toString()

            val (ok, message) = restoreResult(model, main, backup, BackupSelection(crashLogs = true), passphrase = "")
            assertFalse(message, ok)
            val times = CrashLog.all(application).map { it.timeMs }
            assertTrue("the pre-restore entry stays", beforeAt in times)
            assertTrue("the entry recorded mid-restore survives its failure", concurrentAt in times)
            assertFalse("and the failed restore's own crash entry was never applied", backupAt in times)

            // The deferred-apply path's primitive: a merge that landed is removed entry by
            // entry on failure, again keeping the concurrent extra.
            val backupEntry = CrashLog.Entry(backupAt, "backup crash")
            CrashLog.merge(application, listOf(backupEntry))
            CrashLog.removeMerged(
                application,
                before = listOf(CrashLog.Entry(beforeAt, "before crash")),
                merged = listOf(backupEntry),
            )
            val afterCompensation = CrashLog.all(application).map { it.timeMs }
            assertTrue(beforeAt in afterCompensation)
            assertTrue("the concurrent extra survives the compensation too", concurrentAt in afterCompensation)
            assertFalse("only this restore's merged entry is removed", backupAt in afterCompensation)
        } finally {
            model.backupRestoreKnownHostsGate = {}
            CrashLog.clear(application)
        }
    }

    /** "Hide details on widgets" goes into a backup and comes back, and the widgets are drawn again with it. */
    @Test
    fun hideDetailsOnWidgetsComesBackFromABackup() = withModel { model, main, repo, _ ->
        val settings = BackupSelection.NONE.copy(settings = true)
        repo.insertSetting("hide_widget_details", "true")
        val backup = export(model, main, settings)
        repo.insertSetting("hide_widget_details", "false")
        waitWhileOnMain(main) { model.hideWidgetDetails }
        val widgets = AppWidgetManager.getInstance(application)
        shadowOf(widgets).setAllowedToBindAppWidgets(true)
        assertTrue(widgets.bindAppWidgetIdIfAllowed(5, ComponentName(application, OmniTermWidgetReceiver::class.java)))

        val (ok, message) = restoreResult(model, main, backup, settings)

        assertTrue(message, ok)
        assertEquals("true", repo.getSetting("hide_widget_details"))
        waitWhileOnMain(main) { !model.hideWidgetDetails }
        withTimeout(10_000) { while (shadowOf(widgets).getViewFor(5) == null) delay(20) }
    }

    /** A backup from before the switch leaves it off, also when it turns "Hide sensitive info" on. */
    @Test
    fun aBackupFromBeforeHideDetailsOnWidgetsLeavesItOff() = withModel { model, main, repo, _ ->
        val backup = JSONObject()
            .put("format", "omniterm-backup").put("schema", 5)
            .put("settings", JSONObject().put("hide_sensitive_info", "true"))
            .toString()

        val (ok, message) = restoreResult(model, main, backup, BackupSelection.NONE.copy(settings = true), passphrase = "")

        assertTrue(message, ok)
        waitWhileOnMain(main) { !model.hideSensitiveInfo }
        assertFalse(withContext(main) { model.hideWidgetDetails })
        assertEquals(null, repo.getSetting("hide_widget_details"))
    }

    /**
     * A preset toggle started while a restore runs does not land over the restored state:
     * queued behind the restore's transaction (or drained at its start), the final setting
     * is the restore report's, and the toggle works again once the restore finishes.
     */
    @Test
    fun aPresetToggleDuringARestoreDoesNotLandOverTheRestoredSetting() = withModel { model, main, repo, db ->
        repo.insertSetting("fleet_presets", "true")
        model.backupRestoreKnownHostsGate = {
            withContext(main) { model.toggleFleetPresets(false) }
            delay(500)
        }
        try {
            val backup = JSONObject()
                .put("format", "omniterm-backup").put("schema", 5)
                .put("servers", JSONArray().put(JSONObject()
                    .put("id", 7).put("name", "web").put("host", "web.lan").put("port", 22)
                    .put("username", "admin").put("authType", "password")))
                .put("settings", JSONObject().put("fleet_presets", "true"))
                .toString()

            val (ok, message) = restoreResult(model, main, backup, BackupSelection(settings = true), passphrase = "")
            assertTrue(message, ok)
            assertEquals(
                "the restored setting stands; the mid-restore toggle never landed",
                "true",
                repo.getSetting("fleet_presets"),
            )

            withContext(main) { model.toggleFleetPresets(false) }
            withTimeout(10_000) {
                while (repo.getSetting("fleet_presets") != "false") delay(50)
            }
        } finally {
            model.backupRestoreKnownHostsGate = {}
        }
    }

    @Test
    fun restorePostCommitLockEngagesFirstAndThrowingStepsAreNoted() = withModel { model, _, _, _ ->
        val order = mutableListOf<String>()
        val message = model.finishBackupRestorePostCommit(
            success = true,
            message = "Restored.",
            lockSettingsPresent = true,
            engageRestoredLock = { order += "lock" },
            steps = listOf(
                "reconciling the host limit" to { order += "reconcile"; throw java.io.IOException("db boom") },
                "reloading the restored ping counts" to { order += "pings" },
            ),
        )
        assertEquals(listOf("lock", "reconcile", "pings"), order)
        assertTrue(message, message.contains("Restored."))
        assertTrue(message, message.contains("reconciling the host limit (db boom)"))

        // A lock engagement failure is noted the same way, and later steps still run.
        order.clear()
        val lockFailureMessage = model.finishBackupRestorePostCommit(
            success = true,
            message = "Restored.",
            lockSettingsPresent = true,
            engageRestoredLock = { order += "lock"; throw java.io.IOException("lock boom") },
            steps = listOf("reloading the restored sessions" to { order += "sessions" }),
        )
        assertEquals(listOf("lock", "sessions"), order)
        assertTrue(lockFailureMessage, lockFailureMessage.contains("engaging the restored App Lock (lock boom)"))

        // No lock settings / failed restore: no engagement, steps still attempted (the
        // caller's lambdas guard on success themselves).
        order.clear()
        val clean = model.finishBackupRestorePostCommit(
            success = false,
            message = "Nope.",
            lockSettingsPresent = true,
            engageRestoredLock = { order += "lock" },
            steps = listOf("reconciling the host limit" to { order += "reconcile" }),
        )
        assertEquals(listOf("reconcile"), order)
        assertEquals("Nope.", clean)
    }

    /** [configure] runs on main in the same task that builds the model, before any of its launched work resumes. */
    private fun withModel(
        configure: (AppViewModel) -> Unit = {},
        block: suspend (AppViewModel, CoroutineDispatcher, AppRepository, AppDatabase) -> Unit,
    ) = runBlocking {
        val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        Dispatchers.setMain(main)
        val store = ViewModelStore()
        val db = AppDatabase.getDatabase(application)
        try {
            withContext(Dispatchers.IO) { db.clearAllTables() }
            val model = withContext(main) { AppViewModel(application).also(configure) }
            store.put("backup", model)
            block(model, main, AppRepository(db), db)
        } finally {
            try {
                clearViewModelsAndAwaitTerminalJobs(store, main)
                withContext(Dispatchers.IO) { db.clearAllTables() }
            } finally {
                Dispatchers.resetMain()
                main.close()
            }
        }
    }

    private fun host(name: String) = ServerEntity(
        name = name, host = "$name.lan", port = 22, username = "admin", authType = "password", authPassword = "pw-$name",
    )

    private fun sample(serverId: Int, time: Long, cpu: Float) = MetricHistoryEntity(
        serverId = serverId, timestamp = time, cpuUsage = cpu, ramUsage = 40f, diskUsage = 50f,
        latency = 12, networkIn = 1f, networkOut = 2f,
    )

    private companion object {
        const val PASSPHRASE = "history-backup-passphrase"
    }
}
