package com.jetsetslow.omniterm

import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.automation.AutomationGate
import com.jetsetslow.omniterm.automation.AutomationRequest
import com.jetsetslow.omniterm.automation.AutomationRunner
import com.jetsetslow.omniterm.automation.RunNotifications
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.Automation
import com.jetsetslow.omniterm.data.AutomationTokens
import com.jetsetslow.omniterm.data.AutomationGrantEntity
import com.jetsetslow.omniterm.data.AutomationUseEntity
import com.jetsetslow.omniterm.data.FleetRunEntity
import com.jetsetslow.omniterm.data.FleetRunHistory
import com.jetsetslow.omniterm.data.FleetRunSummary
import com.jetsetslow.omniterm.data.QuickScriptEntity
import com.jetsetslow.omniterm.data.RemoteCommands
import com.jetsetslow.omniterm.data.RunNotify
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.data.UseOutcome
import com.jetsetslow.omniterm.data.ssh.SshCredentials
import com.jetsetslow.omniterm.data.ssh.SshTransport
import com.jetsetslow.omniterm.data.ssh.TerminalSession
import com.jetsetslow.omniterm.ui.BroadcastStatus
import com.jetsetslow.omniterm.ui.HOMELAB_UPDATES_COMMAND
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/**
 * An automation run, as the job runs it: only with the switch on and the grant still there, only a
 * script Script Check would accept, on each host as Fleet runs a saved script, and kept in Fleet's
 * history from the moment it starts. Each use goes in its token's history, and its notification
 * follows the token's choice.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AutomationRunnerRobolectricTest {

    @Test
    fun itRunsTheScriptOnEachHostAndKeepsTheRun() = withLab { transport ->
        transport.os[PI] = "Linux\n/bin/bash"
        transport.replies[NAS] = "up 3 days\n"
        transport.replies[PI] = "SSH Error: command failed (3): disk full\n"
        val (grant, hash) = grant(script("uptime"), listOf(nasId, piId))

        val result = runner(transport).run(grant, hash)

        assertFalse(result.succeeded)
        assertEquals(3, result.exit)
        val hosts = result.hosts.associateBy { it.name }
        assertEquals(0, hosts.getValue("nas").exit)
        assertEquals("up 3 days\n", hosts.getValue("nas").output)
        assertEquals(3, hosts.getValue("pi").exit)
        assertEquals("disk full\n", hosts.getValue("pi").output)
        assertEquals("Exited with status 3.", hosts.getValue("pi").note)
        assertEquals("pi: Exited with status 3.", result.errorMessage)

        val run = repository.fleetRunsFlow.first().single()
        assertEquals(FleetRunHistory.SOURCE_AUTOMATION, run.run.source)
        assertEquals("uptime", run.run.command)
        assertEquals(SCRIPT_NAME, run.run.scriptName)
        assertEquals(2, run.hosts)
        assertEquals(1, run.succeeded)
        val kept = repository.fleetRunHosts(run.run.id).associateBy { it.serverName }
        assertEquals(BroadcastStatus.Success.name, kept.getValue("nas").status)
        assertEquals(BroadcastStatus.Failure.name, kept.getValue("pi").status)
        assertNotNull("the grant says when it was last used", repository.automationGrantById(grant)?.lastUsedAt)
    }

    @Test
    fun nothingRunsWhileAutomationIsOff() = withLab { transport ->
        val (grant, hash) = grant(script("uptime"), listOf(nasId))
        repository.insertSetting(Automation.SETTING_ENABLED, "false")

        val result = runner(transport).run(grant, hash)

        assertEquals("Automation is off in OmniTerm. Turn it on in Tools → Tasker & intents.", result.error)
        assertTrue("no host was contacted", transport.commands.isEmpty())
        assertTrue(repository.fleetRunsFlow.first().isEmpty())
    }

    @Test
    fun aRevokedOrWrongTokenRunsNothing() = withLab { transport ->
        val (grant, hash) = grant(script("uptime"), listOf(nasId))
        assertEquals(
            "OmniTerm does not know this token. It may have been revoked.",
            runner(transport).run(grant, AutomationTokens.hash("omt_" + "b".repeat(22))).error,
        )
        repository.deleteAutomationGrant(grant)
        assertNotNull(runner(transport).run(grant, hash).error)
        assertTrue(transport.commands.isEmpty())
    }

    @Test
    fun onlyAScriptThatCouldBeACheckRuns() = withLab { transport ->
        val (destructive, hash) = grant(script("rm -rf /srv/data"), listOf(nasId))
        assertTrue(runner(transport).run(destructive, hash).error!!.startsWith("Automation runs it without asking, so it must only read"))
        val (asks, hash2) = grant(script("echo {{name}}"), listOf(nasId))
        assertEquals(
            "Give every {{value}} in the script a default ({{name=value}}): an automation has nobody to ask.",
            runner(transport).run(asks, hash2).error,
        )
        assertTrue(transport.commands.isEmpty())
    }

    @Test
    fun defaultsAreFilledForTheHostsShellAndUserScriptsGoToTheLoginShell() = withLab { transport ->
        transport.os[PI] = "Windows"
        val (grant, hash) = grant(script("echo {{name=a b}}"), listOf(nasId, piId))
        runner(transport).run(grant, hash)
        val byHost = transport.commands.filter { it.second != RemoteCommands.OS_PROBE }.associateBy { it.first.host }
        assertEquals("echo 'a b'", byHost.getValue(NAS).second)
        assertEquals("echo \"a b\"", byHost.getValue(PI).second)
        assertFalse("a user's script runs in the login shell", byHost.getValue(NAS).first.posixShell)
    }

    @Test
    fun eachHostFillsInItsOwnDetails() = withLab { transport ->
        transport.os[PI] = "Windows"
        val (grant, hash) = grant(script("echo {{host.name}} {{host.address}} {{host.os}}"), listOf(nasId, piId))
        assertTrue(runner(transport).run(grant, hash).succeeded)
        val byHost = transport.commands.filter { it.second != RemoteCommands.OS_PROBE }.associateBy { it.first.host }
        assertEquals("echo nas $NAS linux", byHost.getValue(NAS).second)
        assertEquals("echo pi $PI windows", byHost.getValue(PI).second)
    }

    @Test
    fun aBuiltInPresetRunsInTheAppsOwnFormForTheHost() = withLab { transport ->
        transport.os[PI] = "Windows"
        val kernel = "uname -sr 2>/dev/null || powershell -NoProfile -Command \"[Environment]::OSVersion.VersionString\""
        val (grant, hash) = grant(script(kernel), listOf(nasId, piId))
        runner(transport).run(grant, hash)
        val byHost = transport.commands.filter { it.second != RemoteCommands.OS_PROBE }.associateBy { it.first.host }
        assertEquals(kernel, byHost.getValue(NAS).second)
        assertTrue("sh on a Unix host", byHost.getValue(NAS).first.posixShell)
        assertTrue("encoded PowerShell on Windows", byHost.getValue(PI).second.startsWith("powershell"))
        assertFalse(byHost.getValue(PI).second.contains("uname"))
    }

    @Test
    fun aHostTheScriptIsNotForIsSkippedNotFailed() = withLab { transport ->
        transport.os[PI] = "Windows"
        val (grant, hash) = grant(script("uptime", targetOs = "Linux"), listOf(nasId, piId))
        val result = runner(transport).run(grant, hash)
        assertTrue(result.succeeded)
        val pi = result.hosts.single { it.name == "pi" }
        assertNull(pi.exit)
        assertEquals("Skipped, not Linux: pi", pi.note)
        assertEquals("only the probe ran there", listOf(RemoteCommands.OS_PROBE), transport.commands.filter { it.first.host == PI }.map { it.second })
        val kept = repository.fleetRunHosts(repository.fleetRunsFlow.first().single().run.id).single { it.serverName == "pi" }
        assertEquals(BroadcastStatus.NotRun.name, kept.status)
    }

    @Test
    fun thePosixUpdatesPresetIsSkippedNotFailedOnWindows() = withLab { transport ->
        transport.os[PI] = "Windows"
        repository.insertScript(
            QuickScriptEntity(
                emoji = "UPD", name = SCRIPT_NAME, command = HOMELAB_UPDATES_COMMAND,
                color = "amber", presetKey = "homelab.updates",
            ),
        )
        val scriptId = repository.getAllScripts().last { it.name == SCRIPT_NAME }.id
        val (grant, hash) = grant(scriptId, listOf(nasId, piId))
        val result = runner(transport).run(grant, hash)
        assertTrue(result.succeeded)
        val pi = result.hosts.single { it.name == "pi" }
        assertNull(pi.exit)
        assertEquals("Skipped, not Linux, macOS or BSD: pi", pi.note)
        assertEquals("only the probe ran there", listOf(RemoteCommands.OS_PROBE), transport.commands.filter { it.first.host == PI }.map { it.second })
        assertTrue("the preset ran on the Linux host", transport.commands.any { it.first.host == NAS && it.second == HOMELAB_UPDATES_COMMAND })
    }

    @Test
    fun anUnreachableHostFailsWithSshsOwnStatus() = withLab { transport ->
        transport.unreachable += PI
        val (grant, hash) = grant(script("uptime"), listOf(nasId, piId))
        val result = runner(transport).run(grant, hash)
        val pi = result.hosts.single { it.name == "pi" }
        assertEquals(Automation.UNREACHABLE, pi.exit)
        assertEquals("Connection refused", pi.note)
        assertEquals(Automation.UNREACHABLE, result.exit)
    }

    @Test
    fun aHostThatHasNotFinishedInTimeFailsAsTimedOut() = withLab { transport ->
        transport.hangs += PI
        val (grant, hash) = grant(script("uptime"), listOf(nasId, piId))
        // Without the run's own limit this would never end; the test's limit makes that a failure.
        val result = withTimeout(30_000) { runner(transport, timeoutMs = 1_500).run(grant, hash) }
        assertEquals(0, result.hosts.single { it.name == "nas" }.exit)
        assertEquals(Automation.TIMED_OUT, result.hosts.single { it.name == "pi" }.exit)
    }

    @Test
    fun aRunIsInTheHistoryWhileItRunsAndItsNotificationShowsHowFarItIs() = withLab { transport ->
        transport.held[PI] = CompletableDeferred()
        val (grant, hash) = grant(script("uptime"), listOf(nasId, piId))

        val running = async { runner(transport).run(grant, hash) }
        val midway = waitFor { it.hosts == 2 && it.running == 1 && it.succeeded == 1 }
        val kept = repository.fleetRunHosts(midway.run.id).associateBy { it.serverName }
        assertEquals(BroadcastStatus.Success.name, kept.getValue("nas").status)
        assertEquals("the host still going shows as running", BroadcastStatus.Running.name, kept.getValue("pi").status)
        val progress = notification(midway.run.runKey)!!
        assertEquals("Tasker is running $SCRIPT_NAME", progress.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
        assertEquals("1 of 2 hosts done", progress.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
        assertTrue("progress stays while it runs", progress.flags and Notification.FLAG_ONGOING_EVENT != 0)

        transport.held.getValue(PI).complete(Unit)
        val result = running.await()
        assertTrue(result.succeeded)
        assertEquals(midway.run.runKey, result.runKey)
        val done = repository.fleetRunsFlow.first().single()
        assertEquals("one run, updated as it went", midway.run.id, done.run.id)
        assertEquals(0, done.running)
        assertEquals(2, done.succeeded)
        assertTrue(done.run.finishedAt >= done.run.startedAt)
        assertNull("a run that succeeded everywhere leaves no notification by default", notification(done.run.runKey))
    }

    @Test
    fun aStoppedRunSaysHowFarItGotInTheHistoryAndTheTokensUses() = withLab { transport ->
        transport.hangs += PI
        val (grant, hash) = grant(script("uptime"), listOf(nasId, piId))

        val running = async { runner(transport).run(grant, hash) }
        val midway = waitFor { it.running == 1 && it.succeeded == 1 }
        running.cancel()
        runCatching { running.await() }

        val kept = repository.fleetRunHosts(midway.run.id).associateBy { it.serverName }
        assertEquals(BroadcastStatus.Success.name, kept.getValue("nas").status)
        assertEquals("a host cut off counts as failed", BroadcastStatus.Failure.name, kept.getValue("pi").status)
        assertEquals("Android stopped the run before it finished.", kept.getValue("pi").note)
        val use = repository.automationUsesFlow(grant).first().single()
        assertEquals(UseOutcome.FAILED, use.outcome)
        assertEquals("Android stopped the run before it finished.", use.detail)
        assertEquals("the use opens the run it got as far as", midway.run.runKey, use.runKey)
        val result = notification(midway.run.runKey)!!
        assertEquals("Tasker ran $SCRIPT_NAME", result.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
        assertEquals("Android stopped the run before it finished.", result.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
    }

    @Test
    fun everyUseIsKeptWithWhatCameOfIt() = withLab { transport ->
        val (grant, hash) = grant(script("uptime"), listOf(nasId, piId))
        val run = runner(transport)
        run.run(grant, hash)
        transport.replies[PI] = "SSH Error: command failed (3): disk full\n"
        run.run(grant, hash)
        repository.insertSetting(Automation.SETTING_ENABLED, "false")
        run.run(grant, hash)
        val (destructive, hash2) = grant(script("rm -rf /srv/data"), listOf(nasId))
        repository.insertSetting(Automation.SETTING_ENABLED, "true")
        run.run(destructive, hash2)

        val uses = repository.automationUsesFlow(grant).first()
        assertEquals(listOf(UseOutcome.REFUSED, UseOutcome.FAILED, UseOutcome.OK), uses.map { it.outcome })
        assertEquals("Automation is off in OmniTerm. Turn it on in Tools → Tasker & intents.", uses[0].detail)
        assertNull("nothing ran, so there is no run to open", uses[0].runKey)
        assertEquals("pi: Exited with status 3.", uses[1].detail)
        assertEquals("nas, pi", uses[2].detail)
        val runs = repository.fleetRunsFlow.first().map { it.run.runKey }.toSet()
        assertTrue("each use that ran opens its own run", uses[1].runKey in runs && uses[2].runKey in runs && uses[1].runKey != uses[2].runKey)
        val refused = repository.automationUsesFlow(destructive).first().single()
        assertEquals(UseOutcome.REFUSED, refused.outcome)
        assertTrue(refused.detail.startsWith("Automation runs it without asking"))
        assertEquals("another token's uses stay its own", 3, uses.size)
    }

    @Test
    fun aTokensUsesKeepTheNewestAndGoWithIt() = withLab { _ ->
        val (grant, _) = grant(script("uptime"), listOf(nasId))
        (1..5).forEach {
            repository.recordAutomationUse(AutomationUseEntity(grantId = grant, at = it.toLong(), outcome = UseOutcome.OK, detail = "use $it"), keep = 3)
        }
        assertEquals(listOf("use 5", "use 4", "use 3"), repository.automationUsesFlow(grant).first().map { it.detail })
        repository.deleteAutomationGrant(grant)
        assertTrue("revoking a token deletes its history", repository.automationUsesFlow(grant).first().isEmpty())
    }

    @Test
    fun theNotificationFollowsTheTokensChoice() = withLab { transport ->
        transport.replies[PI] = "SSH Error: command failed (3): disk full\n"
        val (failing, hash) = grant(script("uptime"), listOf(nasId, piId))
        val failed = runner(transport).run(failing, hash)
        val kept = notification(failed.runKey!!)!!
        assertEquals("a failure stays, naming the host", "Failed on pi.", kept.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
        assertEquals("a tap opens the run", "omniterm://notification/fleet-run/${failed.runKey}", shadowOf(kept.contentIntent).savedIntent.dataString)

        transport.replies.remove(PI)
        val (always, hash2) = grant(script("uptime"), listOf(nasId, piId), notify = RunNotify.ALWAYS)
        val succeeded = runner(transport).run(always, hash2)
        assertEquals("Succeeded on all 2 hosts.", notification(succeeded.runKey!!)!!.extras.getCharSequence(Notification.EXTRA_TEXT).toString())

        transport.replies[PI] = "SSH Error: command failed (3): disk full\n"
        val (quiet, hash3) = grant(script("uptime"), listOf(nasId, piId), notify = RunNotify.OFF)
        val silent = runner(transport).run(quiet, hash3)
        assertFalse(silent.succeeded)
        assertNull("off means no notification, even for a failure", notification(silent.runKey!!))
    }

    @Test
    fun aRunCutOffWithItsProcessIsEndedLater() = withLab { _ ->
        val now = 10 * FleetRunHistory.STALE_RUNNING_MS
        suspend fun saved(key: String, source: String, startedAt: Long) = repository.recordFleetRun(
            FleetRunEntity(runKey = key, startedAt = startedAt, finishedAt = startedAt, command = "uptime", source = source),
            listOf(FleetRunHistory.host(nasId, "nas", BroadcastStatus.Running.name, null, "", truncated = false)),
        )
        saved("automation-old", FleetRunHistory.SOURCE_AUTOMATION, now - FleetRunHistory.STALE_RUNNING_MS - 1)
        saved("automation-new", FleetRunHistory.SOURCE_AUTOMATION, now - 60_000)
        saved("fleet-old", FleetRunHistory.SOURCE_FLEET, now - FleetRunHistory.STALE_RUNNING_MS - 1)

        assertEquals(1, repository.endStaleLiveRuns(now, "cut off"))
        val byKey = repository.fleetRunsFlow.first().associateBy { it.run.runKey }
        val old = repository.fleetRunHosts(byKey.getValue("automation-old").run.id).single()
        assertEquals(BroadcastStatus.Failure.name, old.status)
        assertEquals("cut off", old.note)
        assertEquals("a run still within its limit keeps running", 1, byKey.getValue("automation-new").running)
        assertEquals("Broadcast's own runs are never touched", 1, byKey.getValue("fleet-old").running)
    }

    @Test
    fun theGateKnowsOnlyTokensItMade() = withLab { _ ->
        val (grant, _) = grant(script("uptime"), listOf(nasId))
        val gate = AutomationGate(application, repository)
        assertEquals(grant, gate.grantFor(lastToken)?.id)
        assertNull(gate.grantFor("omt_" + "c".repeat(22)))
        assertNull(gate.grantFor("not a token"))
        assertNull(gate.grantFor(null))
        assertNull(gate.refusal())
        repository.insertSetting(Automation.SETTING_ENABLED, "false")
        assertNotNull(gate.refusal())
    }

    private val application: Application get() = ApplicationProvider.getApplicationContext()
    private lateinit var repository: AppRepository
    private var nasId = 0
    private var piId = 0
    private var lastToken = ""

    private fun runner(transport: SshTransport, timeoutMs: Long = Automation.RUN_TIMEOUT_MS) =
        AutomationRunner(application, repository, transport, runTimeoutMs = timeoutMs)

    private suspend fun script(command: String, targetOs: String = "Any"): Int {
        repository.insertScript(QuickScriptEntity(emoji = "", name = SCRIPT_NAME, command = command, color = "cyan", targetOs = targetOs))
        return repository.getAllScripts().last { it.name == SCRIPT_NAME && it.command == command }.id
    }

    /** A grant for [scriptId] on [hosts], and its token's hash. */
    private suspend fun grant(scriptId: Int, hosts: List<Int>, notify: String = RunNotify.FAILURES): Pair<Int, String> {
        lastToken = AutomationTokens.newToken()
        val hash = AutomationTokens.hash(lastToken)
        val id = repository.insertAutomationGrant(
            AutomationGrantEntity(
                scriptId = scriptId, serverIds = Automation.joinServerIds(hosts), tokenHash = hash, label = "Tasker", createdAt = 1L,
                notify = notify,
            ),
        )
        return id to hash
    }

    /** The one run in the history, once [ready] says it has got that far. */
    private suspend fun waitFor(ready: (FleetRunSummary) -> Boolean): FleetRunSummary = withTimeout(20_000) {
        var found: FleetRunSummary? = null
        while (found == null) {
            found = repository.fleetRunsFlow.first().singleOrNull()?.takeIf(ready)
            if (found == null) delay(20)
        }
        checkNotNull(found)
    }

    private fun notification(runKey: String): Notification? =
        shadowOf(application.getSystemService(NotificationManager::class.java)).getNotification(RunNotifications.idFor(runKey))

    private fun withLab(block: suspend CoroutineScope.(FakeHosts) -> Unit) = runBlocking {
        repository = AppRepository(AppDatabase.getDatabase(application))
        // The history's Clear keeps live runs on purpose; these tests mean a clean history.
        AppDatabase.getDatabase(application).fleetRunDao().apply {
            clearHostsExcept(emptyList())
            clearRunsExcept(emptyList())
        }
        repository.getAllScripts().filter { it.name == SCRIPT_NAME }.forEach { repository.deleteScript(it) }
        repository.insertSetting(Automation.SETTING_ENABLED, "true")
        nasId = repository.insertServer(ServerEntity(name = "nas", host = NAS, username = "fixture")).toInt()
        piId = repository.insertServer(ServerEntity(name = "pi", host = PI, username = "fixture")).toInt()
        try {
            block(FakeHosts())
        } finally {
            repository.deleteServer(repository.getServerById(nasId)!!)
            repository.deleteServer(repository.getServerById(piId)!!)
            repository.insertSetting(Automation.SETTING_ENABLED, "false")
        }
    }

    /** Hosts that answer the OS probe with [os] (Linux unless set) and each command with [replies]. */
    private class FakeHosts : SshTransport {
        val os = ConcurrentHashMap<String, String>()
        val replies = ConcurrentHashMap<String, String>()
        val unreachable = CopyOnWriteArrayList<String>()
        val hangs = CopyOnWriteArrayList<String>()
        /** Hosts whose command waits until the test completes theirs. */
        val held = ConcurrentHashMap<String, CompletableDeferred<Unit>>()
        /** Hosts whose OS probe waits until the test completes theirs. */
        val heldOsProbes = ConcurrentHashMap<String, CompletableDeferred<Unit>>()
        val commands = CopyOnWriteArrayList<Pair<SshCredentials, String>>()

        override suspend fun exec(creds: SshCredentials, command: String, stdin: String?): String {
            commands.add(creds to command)
            if (creds.host in unreachable) return "SSH Error: Connection refused"
            if (command == RemoteCommands.OS_PROBE) {
                heldOsProbes[creds.host]?.await()
                return os[creds.host] ?: "Linux\n/bin/bash"
            }
            if (creds.host in hangs) awaitCancellation()
            held[creds.host]?.await()
            return replies[creds.host] ?: ""
        }

        override suspend fun execStream(creds: SshCredentials, command: String, stdin: String?, onChunk: suspend (String) -> Unit): String =
            error("automation reads whole results")

        override suspend fun testConnection(creds: SshCredentials): String? = null

        override suspend fun openShell(creds: SshCredentials, cols: Int, rows: Int, onPhaseChange: ((String) -> Unit)?): TerminalSession =
            error("automation opens no shell")
    }

    /**
     * Revoking the grant after the first host ran stops the hosts still being probed: their
     * commands are never sent, each says why in the result (and so in the history). Unchanged,
     * the same run reaches every host.
     */
    @Test
    fun revokingTheGrantMidRunKeepsLaterHostsCommandsFromBeingSent() = withLab { transport ->
        val thirdId = repository.insertServer(ServerEntity(name = "third", host = THIRD, username = "fixture")).toInt()
        try {
            transport.heldOsProbes[PI] = CompletableDeferred()
            transport.heldOsProbes[THIRD] = CompletableDeferred()
            val (grant, hash) = grant(script("uptime"), listOf(nasId, piId, thirdId))

            val running = async { runner(transport).run(grant, hash) }
            withTimeout(15_000) {
                while (transport.commands.none { it.first.host == NAS && it.second == "uptime" }) delay(20)
            }
            // Both later hosts provably in flight (their probes entered, so the pre-probe
            // guard has passed): the revocation below can only be caught by the recheck.
            withTimeout(15_000) {
                while (transport.commands.none { it.first.host == PI && it.second == RemoteCommands.OS_PROBE } ||
                    transport.commands.none { it.first.host == THIRD && it.second == RemoteCommands.OS_PROBE }
                ) delay(20)
            }
            repository.deleteAutomationGrant(grant)
            transport.heldOsProbes.values.forEach { it.complete(Unit) }
            val result = withTimeout(15_000) { running.await() }

            val revoked = application.getString(R.string.automation_revoked_mid_run)
            val hosts = result.hosts.associateBy { it.name }
            assertEquals(0, hosts.getValue("nas").exit)
            for (name in listOf("pi", "third")) {
                assertTrue("$name was revoked mid-run", hosts.getValue(name).skipped)
                assertEquals(revoked, hosts.getValue(name).note)
            }
            assertTrue(
                "no later host was sent the command",
                transport.commands.none { it.second == "uptime" && it.first.host != NAS },
            )

            // Unchanged, the same three-host run reaches every host.
            val (controlGrant, controlHash) = grant(script("uptime"), listOf(nasId, piId, thirdId))
            transport.commands.clear()
            val control = runner(transport).run(controlGrant, controlHash)
            assertTrue(control.hosts.all { it.exit == 0 })
            assertEquals(3, transport.commands.count { it.second == "uptime" })
        } finally {
            repository.getServerById(thirdId)?.let { repository.deleteServer(it) }
        }
    }

    /**
     * A queued job runs the scope snapshotted at enqueue, intersected with the grant as it
     * stands: widening the grant afterwards does not widen the queued run, and a snapshot
     * naming another script than the grant's refuses outright (a revoked grant already refuses
     * in run(), as aRevokedOrWrongTokenRunsNothing pins). The snapshot survives the job extras.
     */
    @Test
    fun aQueuedRunUsesItsSnapshotScopeNotAWidenedOne() = withLab { transport ->
        val scriptId = script("uptime")
        val (grant, hash) = grant(scriptId, listOf(nasId))
        val snapshotServers = nasId.toString()

        val request = AutomationRequest(grant, hash, snapshotScriptId = scriptId, snapshotServerIds = snapshotServers)
        val restored = AutomationRequest.from(request.toExtras())!!
        assertEquals(scriptId, restored.snapshotScriptId)
        assertEquals(snapshotServers, restored.snapshotServerIds)

        // The grant widens after enqueue (an authenticated scope save): the queued run still
        // reaches only its snapshot host.
        val savedScope = repository.saveAutomationGrantScope(
            grant, listOf(nasId, piId), "Tasker", authenticatedForStoredServerIds = listOf(nasId),
        )
        assertEquals(com.jetsetslow.omniterm.data.AutomationGrantScopeSave.Applied, savedScope)
        val result = runner(transport).run(grant, hash, snapshotScriptId = scriptId, snapshotServerIds = snapshotServers)
        assertEquals(listOf("nas"), result.hosts.map { it.name })
        assertTrue("the widened-in host was never contacted", transport.commands.none { it.first.host == PI })

        val mismatched = runner(transport).run(grant, hash, snapshotScriptId = scriptId + 999, snapshotServerIds = snapshotServers)
        assertEquals(application.getString(R.string.automation_grant_changed_queued), mismatched.error)
    }

    /**
     * An EMPTY snapshot (the grant named no hosts at enqueue) is not an absent one: it
     * survives the job extras distinctly, and the queued run refuses for no hosts instead of
     * falling back to the grant's (meanwhile widened) hosts.
     */
    @Test
    fun anEmptySnapshotSurvivesTheExtrasAndRefusesTheQueuedRun() = withLab { transport ->
        val scriptId = script("uptime")
        val (grant, hash) = grant(scriptId, listOf(nasId))

        val request = AutomationRequest(grant, hash, snapshotScriptId = scriptId, snapshotServerIds = "")
        val restored = AutomationRequest.from(request.toExtras())!!
        assertEquals("", restored.snapshotServerIds)
        // And absent stays absent (the legacy no-snapshot path, unaffected).
        assertEquals(null, AutomationRequest.from(AutomationRequest(grant, hash).toExtras())!!.snapshotServerIds)

        val result = runner(transport).run(grant, hash, snapshotScriptId = scriptId, snapshotServerIds = restored.snapshotServerIds)
        assertEquals(application.getString(R.string.automation_no_hosts), result.error)
        assertTrue("no host was contacted", transport.commands.isEmpty())
    }

    /**
     * Narrowing the grant mid-run: hosts still queued behind the parallel limit (more hosts
     * than Automation.PARALLEL_HOSTS, their probes gated) are skipped when their turn comes —
     * they are outside the grant as it now stands — and nothing is sent to them, not even a probe.
     */
    @Test
    fun narrowingTheGrantMidRunSkipsQueuedHostsWithoutContactingThem() = withLab { transport ->
        val extraIds = mutableListOf<Int>()
        val extraHosts = (1..8).map { "10.0.1.$it" }
        extraHosts.forEachIndexed { index, host ->
            extraIds += repository.insertServer(
                ServerEntity(name = "extra$index", host = host, username = "fixture"),
            ).toInt()
        }
        try {
            val allIds = listOf(nasId, piId) + extraIds
            val firstEight = allIds.take(Automation.PARALLEL_HOSTS)
            val queuedHosts = extraHosts.takeLast(2)
            (listOf(NAS, PI) + extraHosts).forEach { transport.heldOsProbes[it] = CompletableDeferred() }
            val (grant, hash) = grant(script("uptime"), allIds)

            val running = async { runner(transport).run(grant, hash) }
            withTimeout(15_000) {
                while (transport.commands.count { it.second == RemoteCommands.OS_PROBE } < Automation.PARALLEL_HOSTS) delay(20)
            }
            delay(300)
            val saved = repository.saveAutomationGrantScope(grant, firstEight, "Tasker")
            assertEquals(com.jetsetslow.omniterm.data.AutomationGrantScopeSave.Applied, saved)
            transport.heldOsProbes.values.forEach { it.complete(Unit) }
            val result = withTimeout(15_000) { running.await() }

            val narrowed = application.getString(R.string.automation_host_removed_mid_run)
            val byName = result.hosts.associateBy { it.name }
            for (name in listOf("extra6", "extra7")) {
                assertTrue("$name was skipped when narrowed out", byName.getValue(name).skipped)
                assertEquals(narrowed, byName.getValue(name).note)
            }
            assertTrue(
                "nothing was sent to the narrowed-out hosts, not even a probe",
                transport.commands.none { it.first.host in queuedHosts },
            )
            assertEquals(
                Automation.PARALLEL_HOSTS,
                result.hosts.count { it.exit == 0 },
            )
        } finally {
            extraIds.forEach { id -> repository.getServerById(id)?.let { repository.deleteServer(it) } }
        }
    }

    /** The use is recorded RUNNING at the start and finished in place when the run ends. */
    @Test
    fun theUseIsRunningFromTheStartAndFinishedInPlace() = withLab { transport ->
        transport.held[PI] = CompletableDeferred()
        val (grant, hash) = grant(script("uptime"), listOf(nasId, piId))

        val running = async { runner(transport).run(grant, hash) }
        val runningUse = withTimeout(15_000) {
            var found: AutomationUseEntity? = null
            while (found == null) {
                found = repository.automationUsesFlow(grant).first().singleOrNull()
                    ?.takeIf { it.outcome == UseOutcome.RUNNING }
                if (found == null) delay(20)
            }
            found
        }
        assertNotNull("the running use carries the run's key", runningUse.runKey)

        transport.held.getValue(PI).complete(Unit)
        val result = withTimeout(15_000) { running.await() }
        val uses = repository.automationUsesFlow(grant).first()
        assertEquals("the finish lands on the same row, not a second one", 1, uses.size)
        assertEquals(runningUse.id, uses.single().id)
        assertEquals(UseOutcome.OK, uses.single().outcome)
        assertEquals(result.runKey, uses.single().runKey)
        assertEquals(runningUse.runKey, result.runKey)
    }

    /**
     * Auto refresh switched off mid-run: the host still being probed when its first host
     * finished is skipped at the post-probe recheck, saying so, and its command is never
     * sent — the run does not execute on the partition taken at its start. Unchanged, the
     * same run reaches it.
     */
    @Test
    fun turningAutoRefreshOffMidRunKeepsLaterHostsCommandsFromBeingSent() = withLab { transport ->
        transport.heldOsProbes[PI] = CompletableDeferred()
        val (grant, hash) = grant(script("uptime"), listOf(nasId, piId))

        val running = async { runner(transport).run(grant, hash) }
        withTimeout(15_000) {
            while (transport.commands.none { it.first.host == NAS && it.second == "uptime" }) delay(20)
        }
        withTimeout(15_000) {
            while (transport.commands.none { it.first.host == PI && it.second == RemoteCommands.OS_PROBE }) delay(20)
        }
        val pi = repository.getServerById(piId)!!
        repository.updateServer(pi.copy(autoRefresh = false))
        transport.heldOsProbes.values.forEach { it.complete(Unit) }
        val result = withTimeout(15_000) { running.await() }

        val byName = result.hosts.associateBy { it.name }
        assertEquals(0, byName.getValue("nas").exit)
        val skippedPi = byName.getValue("pi")
        assertTrue("pi was skipped when its auto refresh went off mid-run", skippedPi.skipped)
        assertEquals(application.getString(R.string.check_skipped_auto_refresh_off), skippedPi.note)
        assertTrue(
            "no command was sent to pi",
            transport.commands.none { it.first.host == PI && it.second == "uptime" },
        )

        // Unchanged (auto refresh back on), the same two-host run reaches every host.
        repository.updateServer(pi.copy(autoRefresh = true))
        transport.commands.clear()
        val (controlGrant, controlHash) = grant(script("uptime"), listOf(nasId, piId))
        val control = runner(transport).run(controlGrant, controlHash)
        assertTrue(control.hosts.all { it.exit == 0 })
        assertEquals(2, transport.commands.count { it.second == "uptime" })
    }

    /**
     * The host deleted mid-run variant: fresh existence recheck skips it at the post-probe
     * point, saying so, and nothing is sent. Unchanged, the same run reaches the host.
     */
    @Test
    fun deletingAHostMidRunSkipsItWithoutSendingItsCommand() = withLab { transport ->
        transport.heldOsProbes[PI] = CompletableDeferred()
        val (grant, hash) = grant(script("uptime"), listOf(nasId, piId))

        val running = async { runner(transport).run(grant, hash) }
        withTimeout(15_000) {
            while (transport.commands.none { it.first.host == NAS && it.second == "uptime" }) delay(20)
        }
        withTimeout(15_000) {
            while (transport.commands.none { it.first.host == PI && it.second == RemoteCommands.OS_PROBE }) delay(20)
        }
        repository.deleteServer(repository.getServerById(piId)!!)
        transport.heldOsProbes.values.forEach { it.complete(Unit) }
        val result = withTimeout(15_000) { running.await() }

        val byName = result.hosts.associateBy { it.name }
        assertEquals(0, byName.getValue("nas").exit)
        val skippedPi = byName.getValue("pi")
        assertTrue("pi was skipped when it was deleted mid-run", skippedPi.skipped)
        assertEquals(application.getString(R.string.unattended_host_deleted_mid_run), skippedPi.note)
        assertTrue(
            "no command was sent to the deleted pi",
            transport.commands.none { it.first.host == PI && it.second == "uptime" },
        )

        // Unchanged, the same run reaches pi (restored under its id for the lab cleanup).
        repository.insertServer(ServerEntity(id = piId, name = "pi", host = PI, username = "fixture"))
        transport.commands.clear()
        val (controlGrant, controlHash) = grant(script("uptime"), listOf(nasId, piId))
        val control = runner(transport).run(controlGrant, controlHash)
        assertTrue(control.hosts.all { it.exit == 0 })
        assertEquals(2, transport.commands.count { it.second == "uptime" })
    }

    /**
     * A host deleted while queued behind the parallel limit is refused by the central
     * existence guard before its probe: skipped with the deleted note, and nothing — not
     * even a probe — is sent to it. Its queued neighbour still runs.
     */
    @Test
    fun deletingAQueuedHostMidRunSendsItNothingNotEvenAProbe() = withLab { transport ->
        val extraIds = mutableListOf<Int>()
        val extraHosts = (1..8).map { "10.0.1.$it" }
        extraHosts.forEachIndexed { index, host ->
            extraIds += repository.insertServer(
                ServerEntity(name = "extra$index", host = host, username = "fixture"),
            ).toInt()
        }
        try {
            val allIds = listOf(nasId, piId) + extraIds
            (listOf(NAS, PI) + extraHosts).forEach { transport.heldOsProbes[it] = CompletableDeferred() }
            val (grant, hash) = grant(script("uptime"), allIds)

            val running = async { runner(transport).run(grant, hash) }
            withTimeout(15_000) {
                while (transport.commands.count { it.second == RemoteCommands.OS_PROBE } < Automation.PARALLEL_HOSTS) delay(20)
            }
            delay(300)
            // The last host is queued behind the permits: delete it before its turn comes.
            repository.deleteServer(checkNotNull(repository.getServerById(extraIds.last())))
            transport.heldOsProbes.values.forEach { it.complete(Unit) }
            val result = withTimeout(15_000) { running.await() }

            val deleted = result.hosts.single { it.name == "extra7" }
            assertTrue("the deleted queued host was skipped", deleted.skipped)
            assertEquals(application.getString(R.string.unattended_host_deleted_mid_run), deleted.note)
            assertTrue(
                "nothing was sent to the deleted host, not even a probe",
                transport.commands.none { it.first.host == extraHosts.last() },
            )
            assertEquals("its queued neighbour still ran", 0, result.hosts.single { it.name == "extra6" }.exit)
        } finally {
            extraIds.forEach { id -> repository.getServerById(id)?.let { repository.deleteServer(it) } }
        }
    }

    /**
     * A host repointed while it waits behind the parallel limit is probed, filled and run at
     * its new address: the fresh row is used, not the one the run started with.
     */
    @Test
    fun aQueuedHostRepointedMidRunIsDialledAtItsNewAddress() = withLab { transport ->
        val extraIds = mutableListOf<Int>()
        val extraHosts = (1..8).map { "10.0.2.$it" }
        extraHosts.forEachIndexed { index, host ->
            extraIds += repository.insertServer(
                ServerEntity(name = "extra$index", host = host, username = "fixture"),
            ).toInt()
        }
        // Inserted last, so its id sorts after every other host and it waits behind the permits.
        val targetId = repository.insertServer(ServerEntity(name = "target", host = TARGET, username = "fixture")).toInt()
        try {
            (extraHosts + NAS + PI + TARGET).forEach { transport.heldOsProbes[it] = CompletableDeferred() }
            val (grant, hash) = grant(script("echo {{host.address}}"), extraIds + listOf(nasId, piId, targetId))

            val running = async { runner(transport).run(grant, hash) }
            withTimeout(15_000) {
                while (transport.commands.count { it.second == RemoteCommands.OS_PROBE } < Automation.PARALLEL_HOSTS) delay(20)
            }
            delay(300)
            repository.updateServer(checkNotNull(repository.getServerById(targetId)).copy(host = REPOINTED))
            transport.heldOsProbes.values.forEach { it.complete(Unit) }
            val result = withTimeout(30_000) { running.await() }

            assertEquals(0, result.hosts.single { it.name == "target" }.exit)
            assertTrue(
                "the target's probe went to its new address",
                transport.commands.any { it.first.host == REPOINTED && it.second == RemoteCommands.OS_PROBE },
            )
            assertTrue(
                "the target's script was filled and sent to its new address",
                transport.commands.any { it.first.host == REPOINTED && it.second == "echo $REPOINTED" },
            )
            assertTrue(
                "nothing was sent to the target's old address",
                transport.commands.none { it.first.host == TARGET },
            )
        } finally {
            extraIds.forEach { id -> repository.getServerById(id)?.let { repository.deleteServer(it) } }
            repository.getServerById(targetId)?.let { repository.deleteServer(it) }
        }
    }

    /**
     * A host taken out of Fleet while it is being probed is skipped at the post-probe recheck,
     * saying so, as one left out at the start would be. Unchanged, the same run reaches it.
     */
    @Test
    fun takingAHostOutOfFleetMidRunSkipsIt() = withLab { transport ->
        transport.heldOsProbes[PI] = CompletableDeferred()
        val (grant, hash) = grant(script("uptime"), listOf(nasId, piId))

        val running = async { runner(transport).run(grant, hash) }
        withTimeout(15_000) {
            while (transport.commands.none { it.first.host == NAS && it.second == "uptime" }) delay(20)
        }
        delay(300)
        repository.updateServer(checkNotNull(repository.getServerById(piId)).copy(inFleet = false))
        transport.heldOsProbes.values.forEach { it.complete(Unit) }
        val result = withTimeout(15_000) { running.await() }

        val pi = result.hosts.single { it.name == "pi" }
        assertTrue("pi was skipped when it left Fleet mid-run", pi.skipped)
        assertEquals(application.getString(R.string.run_skipped_not_in_fleet), pi.note)
        assertTrue(
            "no command was sent to pi",
            transport.commands.none { it.first.host == PI && it.second == "uptime" },
        )

        // Unchanged (back in Fleet), the same two-host run reaches every host.
        repository.updateServer(checkNotNull(repository.getServerById(piId)).copy(inFleet = true))
        transport.commands.clear()
        val (controlGrant, controlHash) = grant(script("uptime"), listOf(nasId, piId))
        val control = runner(transport).run(controlGrant, controlHash)
        assertTrue(control.hosts.all { it.exit == 0 })
        assertEquals(2, transport.commands.count { it.second == "uptime" })
    }

    /** The startup sweep ends only stale RUNNING uses, conditional on the row still running. */
    @Test
    fun theStaleRunningUsesSweepFinishesOnlyOldRows() = withLab { _ ->
        val (grant, _) = grant(script("uptime"), listOf(nasId))
        val now = 2_000_000_000L
        val oldId = repository.recordAutomationUse(
            AutomationUseEntity(
                grantId = grant, at = now - Automation.RUN_TIMEOUT_MS - 300_000,
                outcome = UseOutcome.RUNNING, detail = "Running…", runKey = "old-run",
            ),
        ).toInt()
        val liveId = repository.recordAutomationUse(
            AutomationUseEntity(
                grantId = grant, at = now,
                outcome = UseOutcome.RUNNING, detail = "Running…", runKey = "live-run",
            ),
        ).toInt()

        val updated = repository.finishStaleRunningAutomationUses(
            now - (Automation.RUN_TIMEOUT_MS + 2 * 60_000L), UseOutcome.FAILED, "stopped",
        )

        assertEquals(1, updated)
        val uses = repository.automationUsesFlow(grant).first().associateBy { it.id }
        assertEquals(UseOutcome.FAILED, uses.getValue(oldId).outcome)
        assertEquals("stopped", uses.getValue(oldId).detail)
        assertEquals("the live row is untouched", UseOutcome.RUNNING, uses.getValue(liveId).outcome)
    }

    private companion object {
        const val NAS = "10.0.0.10"
        const val PI = "10.0.0.11"
        const val THIRD = "10.0.0.12"
        const val TARGET = "10.0.0.13"
        const val REPOINTED = "10.0.0.99"
        const val SCRIPT_NAME = "automation fixture"
    }
}
