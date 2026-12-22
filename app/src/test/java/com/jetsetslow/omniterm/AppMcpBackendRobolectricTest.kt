package com.jetsetslow.omniterm

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.jetsetslow.omniterm.data.ActiveAlertEntity
import com.jetsetslow.omniterm.data.AlertRuleEntity
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.Automation
import com.jetsetslow.omniterm.data.McpCallEntity
import com.jetsetslow.omniterm.data.QuickScriptEntity
import com.jetsetslow.omniterm.data.RunNotify
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.data.mcp.McpCaller
import com.jetsetslow.omniterm.data.mcp.McpHttpServer
import com.jetsetslow.omniterm.data.mcp.McpReply
import com.jetsetslow.omniterm.data.mcp.McpSettings
import com.jetsetslow.omniterm.data.mcp.McpToolError
import com.jetsetslow.omniterm.data.mcp.McpTools
import com.jetsetslow.omniterm.data.ssh.SshCredentials
import com.jetsetslow.omniterm.data.ssh.SshTransport
import com.jetsetslow.omniterm.data.ssh.TerminalSession
import com.jetsetslow.omniterm.mcp.AppMcpBackend
import com.jetsetslow.omniterm.mcp.McpConfig
import com.jetsetslow.omniterm.ui.BroadcastStatus
import com.jetsetslow.omniterm.ui.DEVICE_LOCAL_SETTINGS
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import java.net.Socket
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** What the MCP tools get from the app's own data: only the hosts the user shared. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AppMcpBackendRobolectricTest {
    @get:Rule val keyStore = TestAndroidKeyStore()
    private val app: Application = ApplicationProvider.getApplicationContext()

    private class NoSsh : SshTransport {
        val commands = mutableListOf<String>()
        override suspend fun exec(creds: SshCredentials, command: String, stdin: String?): String {
            commands += command
            return "SSH Error: connection refused"
        }
        override suspend fun execStream(creds: SshCredentials, command: String, stdin: String?, onChunk: suspend (String) -> Unit) = ""
        override suspend fun testConnection(creds: SshCredentials): String? = "refused"
        override suspend fun openShell(creds: SshCredentials, cols: Int, rows: Int, onPhaseChange: ((String) -> Unit)?): TerminalSession =
            error("no shells here")
    }

    /** The lambda-cache tests below run with no MCP rows in the database (the backend's fallback); keep it so. */
    private suspend fun AppRepository.clearMcpSettings() {
        McpSettings.ALL.forEach { deleteSetting(it) }
    }

    @Test
    fun onlyTheSharedHostsAreSeenAndAlertsNameTheirMount() = runBlocking {
        val repository = AppRepository(AppDatabase.getDatabase(app))
        repository.clearMcpSettings()
        val a = repository.insertServer(ServerEntity(name = "a", host = "10.0.0.1", username = "u")).toInt()
        val b = repository.insertServer(ServerEntity(name = "b", host = "10.0.0.2", username = "u")).toInt()
        repository.insertServer(ServerEntity(name = "c", host = "10.0.0.3", username = "u"))
        repository.insertRule(AlertRuleEntity(id = 77, serverId = a, metricName = "Disk Usage", mountPoint = "/srv", thresholdValue = 80f, severity = "WARNING"))
        val rule = 77
        repository.insertAlert(ActiveAlertEntity(ruleId = rule, serverId = a, metricName = "Disk Usage", currentValue = 91f, thresholdValue = 80f, severity = "WARNING", triggeredTime = 1))
        var config = McpConfig(enabled = true, hostIds = setOf(a, b))
        val ssh = NoSsh()
        val backend = AppMcpBackend(app, repository, ssh) { config }

        assertThat(backend.exposedHosts().map { it.name }).containsExactly("a", "b")
        config = config.copy(hostIds = setOf(b))
        assertWithMessage("a change applies to the next call").that(backend.exposedHosts().map { it.name }).containsExactly("b")
        config = config.copy(hostIds = emptySet())
        assertThat(backend.exposedHosts()).isEmpty()

        val alert = backend.activeAlerts(a).single()
        assertThat(alert.mount).isEqualTo("/srv")
        assertThat(alert.value).isEqualTo(91f)
        assertThat(backend.activeAlerts(b)).isEmpty()

        assertThat(backend.anyCommandAllowed()).isFalse()
        config = config.copy(anyCommand = true)
        assertThat(backend.anyCommandAllowed()).isTrue()

        val srv = repository.getServerById(a)!!
        val containers = backend.containers(srv)
        assertThat(containers.isFailure).isTrue()
        assertWithMessage("the reason names the host, not its address or the SSH error")
            .that(containers.exceptionOrNull()!!.message).isEqualTo("Could not reach a.")
        assertThat(ssh.commands).hasSize(1)
        assertThat(backend.dangerHits("rm -rf /")).isNotEmpty()
    }

    @Test
    fun theSettingsAreReadStrictlyAndNeverBackedUp() {
        val config = McpConfig.from(
            mapOf(
                McpSettings.ENABLED to "true",
                McpSettings.TOKEN_HASH to "a".repeat(64),
                McpSettings.HOSTS to "3,1,x,-2,3",
                McpSettings.ANY_COMMAND to "true",
                McpSettings.PORT to "80",
                McpSettings.TUNNEL_HOST to "4",
                McpSettings.TUNNEL_PORT to "50000",
                McpSettings.NOTIFY to RunNotify.ALWAYS,
            ),
        )
        assertThat(config.enabled).isTrue()
        assertThat(config.hostIds).containsExactly(1, 3)
        assertWithMessage("a port a phone app cannot use falls back").that(config.port).isEqualTo(McpSettings.DEFAULT_PORT)
        assertThat(config.tunnelHostId).isEqualTo(4)
        assertThat(config.tunnelPort).isEqualTo(50_000)
        assertThat(config.anyCommand).isTrue()
        assertThat(config.notify).isEqualTo(RunNotify.ALWAYS)

        val off = McpConfig.from(mapOf(McpSettings.TOKEN_HASH to "short", McpSettings.TUNNEL_HOST to ""))
        assertThat(off.enabled).isFalse()
        assertWithMessage("a malformed hash lets nothing in").that(off.tokenHash).isNull()
        assertThat(off.tunnelHostId).isNull()
        assertThat(off.hostIds).isEmpty()
        assertThat(off.anyCommand).isFalse()
        assertWithMessage("runs show progress and failures until the user picks").that(off.notify).isEqualTo(RunNotify.FAILURES)
        assertWithMessage("an unknown choice is the default").that(McpConfig.from(mapOf(McpSettings.NOTIFY to "loud")).notify).isEqualTo(RunNotify.FAILURES)

        assertWithMessage("restoring a backup never turns AI access on").that(DEVICE_LOCAL_SETTINGS).containsAtLeastElementsIn(McpSettings.ALL)
    }

    @Test
    fun theRecordOfCallsKeepsTheNewest() = runBlocking {
        val repository = AppRepository(AppDatabase.getDatabase(app))
        repository.clearMcpCalls()
        (1..5).forEach { repository.recordMcpCall(McpCallEntity(at = it.toLong(), client = "c", tool = "t$it", outcome = "ok", detail = ""), keep = 3) }
        assertThat(repository.mcpCallsFlow.first().map { it.tool }).containsExactly("t5", "t4", "t3").inOrder()
        repository.clearMcpCalls()
        assertThat(repository.mcpCallsFlow.first()).isEmpty()
    }

    @Test
    fun theCurrentTokenHashFollowsTheSettingsAndUnsharedHostsNeverRun() = runBlocking {
        val repository = AppRepository(AppDatabase.getDatabase(app))
        repository.clearMcpSettings()
        val a = repository.insertServer(ServerEntity(name = "a", host = "10.0.0.1", username = "u")).toInt()
        val b = repository.insertServer(ServerEntity(name = "b", host = "10.0.0.2", username = "u")).toInt()
        var config = McpConfig(enabled = true, tokenHash = "a".repeat(64), hostIds = setOf(a))
        val ssh = NoSsh()
        val backend = AppMcpBackend(app, repository, ssh) { config }

        assertThat(backend.currentTokenHash()).isEqualTo("a".repeat(64))
        config = config.copy(enabled = false)
        assertWithMessage("turning AI access off revokes a run waiting for approval").that(backend.currentTokenHash()).isNull()
        config = config.copy(enabled = true, tokenHash = null)
        assertThat(backend.currentTokenHash()).isNull()
        config = config.copy(tokenHash = "b".repeat(64))

        val script = QuickScriptEntity(id = 5, emoji = "", name = "Uptime", command = "uptime", color = "cyan")
        repository.insertScript(script)
        val result = backend.run(script, listOf(repository.getServerById(a)!!, repository.getServerById(b)!!), null, "test")
        val unshared = result.hosts.single { it.serverId == b }
        assertWithMessage("a host no longer shared is skipped at execution too, saying so").that(unshared.skipped).isTrue()
        assertThat(unshared.note).isEqualTo(app.getString(R.string.mcp_run_skipped_not_shared))
        assertThat(result.hosts.single { it.serverId == a }.skipped).isFalse()
        assertWithMessage("only the shared host is contacted (its OS probe, which NoSsh refuses)").that(ssh.commands).hasSize(1)
    }

    /** Hosts whose OS probe answers at once, and script commands that are recorded per host. */
    private class GatedHosts : SshTransport {
        val commands = CopyOnWriteArrayList<Pair<String, String>>()
        val heldOsProbes = ConcurrentHashMap<String, CompletableDeferred<Unit>>()
        override suspend fun exec(creds: SshCredentials, command: String, stdin: String?): String {
            commands.add(creds.host to command)
            if (command == com.jetsetslow.omniterm.data.RemoteCommands.OS_PROBE) {
                heldOsProbes[creds.host]?.await()
                return "Linux\n/bin/bash"
            }
            return ""
        }
        override suspend fun execStream(creds: SshCredentials, command: String, stdin: String?, onChunk: suspend (String) -> Unit) = ""
        override suspend fun testConnection(creds: SshCredentials): String? = null
        override suspend fun openShell(creds: SshCredentials, cols: Int, rows: Int, onPhaseChange: ((String) -> Unit)?): TerminalSession =
            error("no shells here")
    }

    /**
     * A host approved but no longer shared when execution starts is still a row of the run's
     * history, as the hosts unshared after the run started are: it must not vanish from it.
     */
    @Test
    fun aHostDroppedBeforeTheRunIsASkippedRowOfItsHistory() = runBlocking {
        val repository = AppRepository(AppDatabase.getDatabase(app))
        repository.clearMcpSettings()
        val a = repository.insertServer(ServerEntity(name = "a", host = "10.0.0.1", username = "u")).toInt()
        val b = repository.insertServer(ServerEntity(name = "b", host = "10.0.0.2", username = "u")).toInt()
        val script = QuickScriptEntity(emoji = "", name = "Uptime", command = "uptime", color = "cyan")
        repository.insertScript(script)
        val saved = repository.getAllScripts().filter { it.name == "Uptime" }.maxBy { it.id }
        val config = McpConfig(enabled = true, hostIds = setOf(a, b))
        val backend = AppMcpBackend(app, repository, GatedHosts()) { config }
        val bRow = repository.getServerById(b)!!
        val note = "Not run: no longer shared with AI assistants"

        val result = backend.run(
            saved, listOf(repository.getServerById(a)!!), null, "test",
            notRun = listOf(Automation.HostResult(bRow.id, bRow.name, exit = null, output = "", note = note, skipped = true)),
        )

        val summary = repository.fleetRunsFlow.first { runs -> runs.any { it.run.runKey == result.runKey } }
            .single { it.run.runKey == result.runKey }
        val rows = repository.fleetRunHosts(summary.run.id).associateBy { it.serverName }
        assertThat(rows.keys).containsExactly("a", "b")
        assertThat(rows.getValue("b").status).isEqualTo(BroadcastStatus.NotRun.name)
        assertThat(rows.getValue("b").note).isEqualTo(note)
    }

    @Test
    fun unsharingHostsMidRunKeepsTheirCommandsFromBeingSent() = runBlocking {
        val repository = AppRepository(AppDatabase.getDatabase(app))
        repository.clearMcpSettings()
        val a = repository.insertServer(ServerEntity(name = "a", host = "10.0.0.1", username = "u")).toInt()
        val b = repository.insertServer(ServerEntity(name = "b", host = "10.0.0.2", username = "u")).toInt()
        val c = repository.insertServer(ServerEntity(name = "c", host = "10.0.0.3", username = "u")).toInt()
        val script = QuickScriptEntity(emoji = "", name = "Uptime", command = "uptime", color = "cyan")
        repository.insertScript(script)
        val saved = repository.getAllScripts().filter { it.name == "Uptime" }.maxBy { it.id }
        var config = McpConfig(enabled = true, hostIds = setOf(a, b, c))
        val ssh = GatedHosts()
        // b and c are held at their OS probes while a runs to completion.
        ssh.heldOsProbes["10.0.0.2"] = CompletableDeferred()
        ssh.heldOsProbes["10.0.0.3"] = CompletableDeferred()
        val backend = AppMcpBackend(app, repository, ssh) { config }

        val running = async {
            backend.run(saved, listOf(a, b, c).map { repository.getServerById(it)!! }, null, "test")
        }
        withTimeout(10_000) {
            while (ssh.commands.none { it.first == "10.0.0.1" && it.second == "uptime" }) delay(20)
        }
        delay(300)
        config = config.copy(hostIds = setOf(a))
        ssh.heldOsProbes.values.forEach { it.complete(Unit) }
        val result = withTimeout(15_000) { running.await() }

        val note = app.getString(R.string.mcp_run_skipped_not_shared)
        assertThat(result.hosts.single { it.serverId == a }.exit).isEqualTo(0)
        for (id in listOf(b, c)) {
            val skipped = result.hosts.single { it.serverId == id }
            assertWithMessage("host $id was unshared mid-run").that(skipped.skipped).isTrue()
            assertThat(skipped.note).isEqualTo(note)
        }
        assertThat(ssh.commands.filter { it.second == "uptime" }.map { it.first }).containsExactly("10.0.0.1")

        // Unchanged sharing, the same run reaches every host.
        config = config.copy(hostIds = setOf(a, b, c))
        ssh.commands.clear()
        val control = backend.run(saved, listOf(a, b, c).map { repository.getServerById(it)!! }, null, "test")
        assertThat(control.hosts.map { it.exit }).containsExactly(0, 0, 0)
        assertThat(ssh.commands.filter { it.second == "uptime" }.map { it.first }).containsExactly("10.0.0.1", "10.0.0.2", "10.0.0.3")
        Unit
    }

    /**
     * An approved MCP run is still automatic execution on the host: auto refresh switched
     * off (or the host deleted) after the first host ran keeps the remaining hosts'
     * commands from ever being sent, exactly as for a grant or a schedule — the user can
     * still run the script interactively from the terminal.
     */
    @Test
    fun turningAutoRefreshOffMidRunKeepsApprovedRunsFromLaterHosts() = runBlocking {
        val repository = AppRepository(AppDatabase.getDatabase(app))
        repository.clearMcpSettings()
        val a = repository.insertServer(ServerEntity(name = "a", host = "10.0.0.1", username = "u")).toInt()
        val b = repository.insertServer(ServerEntity(name = "b", host = "10.0.0.2", username = "u")).toInt()
        val script = QuickScriptEntity(emoji = "", name = "Uptime", command = "uptime", color = "cyan")
        repository.insertScript(script)
        val saved = repository.getAllScripts().filter { it.name == "Uptime" }.maxBy { it.id }
        val config = McpConfig(enabled = true, hostIds = setOf(a, b))
        val ssh = GatedHosts()
        ssh.heldOsProbes["10.0.0.2"] = CompletableDeferred()
        val backend = AppMcpBackend(app, repository, ssh) { config }

        val running = async {
            backend.run(saved, listOf(a, b).map { repository.getServerById(it)!! }, null, "test")
        }
        withTimeout(10_000) {
            while (ssh.commands.none { it.first == "10.0.0.1" && it.second == "uptime" }) delay(20)
        }
        delay(300)
        val bRow = repository.getServerById(b)!!
        repository.updateServer(bRow.copy(autoRefresh = false))
        ssh.heldOsProbes.values.forEach { it.complete(Unit) }
        val result = withTimeout(15_000) { running.await() }

        val skippedB = result.hosts.single { it.serverId == b }
        assertWithMessage("b was switched to auto refresh off mid-run").that(skippedB.skipped).isTrue()
        assertThat(skippedB.note).isEqualTo(app.getString(R.string.check_skipped_auto_refresh_off))
        assertThat(result.hosts.single { it.serverId == a }.exit).isEqualTo(0)
        assertThat(ssh.commands.filter { it.second == "uptime" }.map { it.first }).containsExactly("10.0.0.1")

        // Unchanged, the same approved run reaches every host.
        repository.updateServer(bRow.copy(autoRefresh = true))
        ssh.commands.clear()
        val control = backend.run(saved, listOf(a, b).map { repository.getServerById(it)!! }, null, "test")
        assertThat(control.hosts.map { it.exit }).containsExactly(0, 0)
        assertThat(ssh.commands.filter { it.second == "uptime" }.map { it.first }).containsExactly("10.0.0.1", "10.0.0.2")
        Unit
    }

    @Test
    fun aScriptEditedOrDeletedSinceApprovalRefusesAtExecution() = runBlocking {
        val repository = AppRepository(AppDatabase.getDatabase(app))
        val a = repository.insertServer(ServerEntity(name = "a", host = "10.0.0.1", username = "u")).toInt()
        var config = McpConfig(enabled = true, hostIds = setOf(a))
        val ssh = GatedHosts()
        val backend = AppMcpBackend(app, repository, ssh) { config }
        val script = QuickScriptEntity(emoji = "", name = "Uptime", command = "uptime", color = "cyan")
        repository.insertScript(script)
        val saved = repository.getAllScripts().filter { it.name == "Uptime" }.maxBy { it.id }

        repository.deleteScript(saved)
        val deleted = backend.run(saved, listOf(repository.getServerById(a)!!), null, "test")
        assertThat(deleted.hosts).isEmpty()
        assertThat(deleted.error).isEqualTo(app.getString(R.string.mcp_script_changed_while_waiting))
        assertThat(ssh.commands).isEmpty()

        repository.insertScript(saved)
        val edited = backend.run(saved.copy(command = "uptime --approved-preview"), listOf(repository.getServerById(a)!!), null, "test")
        assertThat(edited.error).isEqualTo(app.getString(R.string.mcp_script_changed_while_waiting))
        assertThat(ssh.commands).isEmpty()
        Unit
    }

    /**
     * Authorization is re-read from the database on every call: rotating the token in the
     * settings table while the cached config still holds the old hash (the settings collector
     * has not advanced) refuses an approved run that authenticated with the old token, and
     * nothing reaches a host.
     */
    @Test
    fun aTokenRotatedInTheDatabaseRefusesAnApprovedRunWithoutTheCollectorAdvancing() = runBlocking {
        val repository = AppRepository(AppDatabase.getDatabase(app))
        val a = repository.insertServer(ServerEntity(name = "a", host = "10.0.0.1", username = "u")).toInt()
        val script = QuickScriptEntity(emoji = "", name = "Uptime", command = "uptime", color = "cyan")
        repository.insertScript(script)
        val saved = repository.getAllScripts().filter { it.name == "Uptime" }.maxBy { it.id }
        val oldHash = "a".repeat(64)
        val newHash = "b".repeat(64)
        repository.insertSetting(McpSettings.ENABLED, "true")
        repository.insertSetting(McpSettings.TOKEN_HASH, oldHash)
        repository.insertSetting(McpSettings.HOSTS, a.toString())
        repository.insertSetting(McpSettings.ANY_COMMAND, "false")
        // The service's cached config: still the old token, and never advanced again below.
        val cached = McpConfig(enabled = true, tokenHash = oldHash, hostIds = setOf(a))
        val ssh = GatedHosts()
        val backend = AppMcpBackend(app, repository, ssh) { cached }
        assertThat(backend.currentTokenHash()).isEqualTo(oldHash)
        assertThat(backend.exposedHosts().map { it.id }).containsExactly(a)

        val calling = async {
            runCatching {
                val tool = McpTools(backend).all().single { it.name == "run_script" }
                val args = Json.parseToJsonElement("""{"script_id":${saved.id},"host_ids":[$a]}""").jsonObject
                tool.call(args, McpCaller("test client", tokenHash = oldHash))
            }.exceptionOrNull()
        }
        withTimeout(10_000) {
            while (com.jetsetslow.omniterm.mcp.McpApprovals.pending.value.isEmpty()) delay(20)
        }
        // Rotate in the database only; the cached config is untouched.
        repository.insertSetting(McpSettings.TOKEN_HASH, newHash)
        assertThat(backend.currentTokenHash()).isEqualTo(newHash)
        val approvalId = com.jetsetslow.omniterm.mcp.McpApprovals.pending.value.single().id
        com.jetsetslow.omniterm.mcp.McpApprovals.answer(approvalId, approved = true)
        val failure = withTimeout(15_000) { calling.await() }
        assertThat(failure).isInstanceOf(McpToolError::class.java)
        assertThat(failure!!.message).contains("AI access changed while this run waited for approval")
        assertWithMessage("nothing ran on the rotated token").that(ssh.commands).isEmpty()

        // anyCommandAllowed follows the database too, not the cache.
        assertThat(backend.anyCommandAllowed()).isFalse()
        repository.insertSetting(McpSettings.ANY_COMMAND, "true")
        assertThat(backend.anyCommandAllowed()).isTrue()
        repository.clearMcpSettings()
        Unit
    }

    /**
     * Unsharing a host in the database mid-run (cached config untouched) skips that host:
     * the gated second host's command is never sent once its probe returns.
     */
    @Test
    fun aHostUnsharedInTheDatabaseMidRunIsSkippedWithoutTheCollectorAdvancing() = runBlocking {
        val repository = AppRepository(AppDatabase.getDatabase(app))
        val a = repository.insertServer(ServerEntity(name = "a", host = "10.0.0.1", username = "u")).toInt()
        val b = repository.insertServer(ServerEntity(name = "b", host = "10.0.0.2", username = "u")).toInt()
        val script = QuickScriptEntity(emoji = "", name = "Uptime", command = "uptime", color = "cyan")
        repository.insertScript(script)
        val saved = repository.getAllScripts().filter { it.name == "Uptime" }.maxBy { it.id }
        repository.insertSetting(McpSettings.ENABLED, "true")
        repository.insertSetting(McpSettings.TOKEN_HASH, "a".repeat(64))
        repository.insertSetting(McpSettings.HOSTS, "$a,$b")
        val cached = McpConfig(enabled = true, tokenHash = "a".repeat(64), hostIds = setOf(a, b))
        val ssh = GatedHosts()
        ssh.heldOsProbes["10.0.0.2"] = CompletableDeferred()
        val backend = AppMcpBackend(app, repository, ssh) { cached }

        val running = async {
            backend.run(saved, listOf(a, b).map { repository.getServerById(it)!! }, null, "test")
        }
        withTimeout(10_000) {
            while (ssh.commands.none { it.first == "10.0.0.1" && it.second == "uptime" }) delay(20)
        }
        delay(300)
        repository.insertSetting(McpSettings.HOSTS, a.toString())
        assertThat(backend.exposedHosts().map { it.id }).containsExactly(a)
        ssh.heldOsProbes.values.forEach { it.complete(Unit) }
        val result = withTimeout(15_000) { running.await() }

        val skippedB = result.hosts.single { it.serverId == b }
        assertWithMessage("b was unshared in the database mid-run").that(skippedB.skipped).isTrue()
        assertThat(skippedB.note).isEqualTo(app.getString(R.string.mcp_run_skipped_not_shared))
        assertThat(result.hosts.single { it.serverId == a }.exit).isEqualTo(0)
        assertThat(ssh.commands.filter { it.second == "uptime" }.map { it.first }).containsExactly("10.0.0.1")
        repository.clearMcpSettings()
        Unit
    }

    /**
     * HTTP dispatch checks the presented token against the DATABASE hash for every
     * request — a read included — not the service's cached config supplier value: with
     * the cache still holding the old hash (the wiring McpService binds is
     * `{ backend.currentTokenHash() }`), rotating the token in the database refuses the
     * old token at dispatch and accepts the new one, before any handler runs for the old.
     */
    @Test
    fun httpDispatchChecksThePresentedTokenAgainstTheDatabaseNotTheCache() = runBlocking {
        val repository = AppRepository(AppDatabase.getDatabase(app))
        repository.clearMcpSettings()
        val a = repository.insertServer(ServerEntity(name = "a", host = "10.0.0.1", username = "u")).toInt()
        fun hash(token: String): String =
            MessageDigest.getInstance("SHA-256").digest(token.toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }
        val oldToken = "omt_old-token-for-the-test"
        val newToken = "omt_new-token-for-the-test"
        repository.insertSetting(McpSettings.ENABLED, "true")
        repository.insertSetting(McpSettings.TOKEN_HASH, hash(oldToken))
        repository.insertSetting(McpSettings.HOSTS, a.toString())
        // The cache the service's collector would still hold: never advanced below.
        val cached = McpConfig(enabled = true, tokenHash = hash(oldToken), hostIds = setOf(a))
        val backend = AppMcpBackend(app, repository, NoSsh()) { cached }
        val handled = AtomicInteger(0)
        val server = McpHttpServer(
            tokenHash = { backend.currentTokenHash() },
            handler = { _, _ ->
                handled.incrementAndGet()
                McpReply(200, """{"jsonrpc":"2.0","id":1,"result":{}}""")
            },
        )
        val port = server.start(0)
        fun request(token: String): Int = Socket("127.0.0.1", port).use { socket ->
            socket.soTimeout = 10_000
            val body = """{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"list_hosts","arguments":{}}}"""
            val head = "POST /mcp HTTP/1.1\r\nHost: 127.0.0.1:$port\r\nAuthorization: Bearer $token\r\n" +
                "Content-Type: application/json\r\nContent-Length: ${body.length}\r\nConnection: close\r\n\r\n"
            socket.getOutputStream().write((head + body).toByteArray(Charsets.ISO_8859_1))
            socket.getOutputStream().flush()
            val text = socket.getInputStream().readBytes().toString(Charsets.ISO_8859_1)
            text.lineSequence().first().split(" ")[1].toInt()
        }
        try {
            assertThat(request(oldToken)).isEqualTo(200)
            assertThat(handled.get()).isEqualTo(1)

            repository.insertSetting(McpSettings.TOKEN_HASH, hash(newToken))
            assertWithMessage("the old token is refused at dispatch after a database-only rotation")
                .that(request(oldToken)).isEqualTo(401)
            assertWithMessage("the handler never ran for the refused token").that(handled.get()).isEqualTo(1)
            assertWithMessage("the new token is accepted at dispatch").that(request(newToken)).isEqualTo(200)
            assertThat(handled.get()).isEqualTo(2)
        } finally {
            server.close()
            repository.clearMcpSettings()
        }
        Unit
    }
}
