package com.jetsetslow.omniterm.mcp

import android.content.Context
import com.jetsetslow.omniterm.R
import com.jetsetslow.omniterm.automation.AutomationRunner
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.Automation
import com.jetsetslow.omniterm.data.FleetRunHistory
import com.jetsetslow.omniterm.data.HostCredentials
import com.jetsetslow.omniterm.data.MetricHistoryEntity
import com.jetsetslow.omniterm.data.OpenAlerts
import com.jetsetslow.omniterm.data.PartialReads
import com.jetsetslow.omniterm.data.QuickScriptEntity
import com.jetsetslow.omniterm.data.RemoteCommands
import com.jetsetslow.omniterm.data.RemoteParsers
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.data.build
import com.jetsetslow.omniterm.data.mcp.McpAlert
import com.jetsetslow.omniterm.data.mcp.McpApprovalRequest
import com.jetsetslow.omniterm.data.mcp.McpBackend
import com.jetsetslow.omniterm.data.mcp.McpContainers
import com.jetsetslow.omniterm.data.mcp.McpSettings
import com.jetsetslow.omniterm.data.ssh.SshTransport
import com.jetsetslow.omniterm.data.ssh.sshCommandExit
import com.jetsetslow.omniterm.data.commandDangerHits
import kotlinx.coroutines.CancellationException

/**
 * The MCP tools' view of the app: only the hosts the user shares with assistants, from the
 * database; runs go through automation's runner into Fleet's history; approvals go to the phone.
 *
 * Authorization is re-read from the settings table on every call ([freshConfig]), never taken
 * from [config]'s cached copy: that cache follows the settings collector, which can lag a
 * rotation, revocation or unshare landing in the database — and a run waiting on approval must
 * be refused on the strength of the database row, not of when the collector got to it. [config]
 * remains only for the server's bind/port/tunnel lifecycle in McpService (and as the fallback
 * for a database with no MCP rows at all, which production never has once the server was saved
 * on: [McpSettings.ENABLED] is written before the service starts).
 */
class AppMcpBackend(
    context: Context,
    private val repository: AppRepository,
    private val transport: SshTransport,
    private val config: () -> McpConfig,
) : McpBackend {
    private val context = context.applicationContext

    /**
     * The assistant settings as the database holds them now. Keys present in the database win
     * over the cache; a key absent from a database that holds any MCP row reads as unset (a
     * deleted token row is a revoked token, so [McpConfig.tokenHash] never falls back to the
     * cache's copy) — except that a switch/hosts/any-command row nobody wrote yet keeps the
     * cache's value, matching how those rows come into being. Port and tunnel stay the cache's:
     * they are lifecycle, not authorization, and a mid-run re-read must not rebind anything.
     */
    private suspend fun freshConfig(): McpConfig {
        val rows = repository.getAllSettings().associate { it.key to it.value }
        val cached = config()
        if (rows.keys.none { it in McpSettings.ALL }) return cached
        val fresh = McpConfig.from(rows)
        return cached.copy(
            enabled = if (McpSettings.ENABLED in rows) fresh.enabled else cached.enabled,
            tokenHash = fresh.tokenHash,
            hostIds = if (McpSettings.HOSTS in rows) fresh.hostIds else cached.hostIds,
            anyCommand = if (McpSettings.ANY_COMMAND in rows) fresh.anyCommand else cached.anyCommand,
            notify = if (McpSettings.NOTIFY in rows) fresh.notify else cached.notify,
        )
    }

    override suspend fun exposedHosts(): List<ServerEntity> {
        val ids = freshConfig().hostIds
        return repository.getAllServers().filter { it.id in ids }
    }

    override suspend fun latestMetric(serverId: Int): MetricHistoryEntity? = repository.latestMetric(serverId)

    override suspend fun activeAlerts(serverId: Int): List<McpAlert> {
        val rules = repository.getAllRules().associateBy { it.id }
        // A paused alert (its host's auto refresh is off) is no problem to report (OpenAlerts).
        return repository.getActiveAlerts().filter { it.serverId == serverId && !OpenAlerts.isPaused(it) }.map { a ->
            val rule = rules[a.ruleId]
            McpAlert(
                metric = a.metricName,
                mount = rule?.mountPoint?.takeIf { a.metricName == "Disk Usage" },
                value = a.currentValue,
                threshold = a.thresholdValue,
                severity = a.severity,
                since = a.triggeredTime,
                acknowledged = a.acknowledged,
            )
        }
    }

    override suspend fun scripts(): List<QuickScriptEntity> = repository.getAllScripts()

    override suspend fun anyCommandAllowed(): Boolean = freshConfig().anyCommand

    override suspend fun currentTokenHash(): String? = freshConfig().let { if (it.enabled) it.tokenHash else null }

    override suspend fun containers(server: ServerEntity): Result<McpContainers> {
        val raw = try {
            transport.exec(HostCredentials.build(repository, server, posixShell = true), RemoteCommands.DOCKER_PS)
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            "SSH Error: ${e.message.orEmpty()}"
        }
        if (sshCommandExit(raw) == null) {
            return Result.failure(IllegalStateException(context.getString(R.string.mcp_host_unreachable, server.name)))
        }
        if (RemoteCommands.NO_CONTAINER_RUNTIME in raw) return Result.failure(IllegalStateException(RemoteCommands.NO_CONTAINER_RUNTIME))
        return Result.success(McpContainers(RemoteParsers.parseDockerPs(raw).map { it.copy(serverId = server.id) }, PartialReads.reason(raw)))
    }

    override suspend fun approve(request: McpApprovalRequest): Boolean =
        McpApprovals.ask(context, request, McpSettings.APPROVAL_TIMEOUT_MS)

    override fun dangerHits(command: String): List<String> = commandDangerHits(command)

    override suspend fun run(
        script: QuickScriptEntity,
        servers: List<ServerEntity>,
        values: Map<String, String>?,
        by: String,
        notRun: List<Automation.HostResult>,
    ): Automation.RunResult {
        // Defense in depth behind the tools' post-approval re-checks: a saved script deleted or
        // edited since the approval preview refuses the whole run here too (the row is re-read
        // by id, never trusted from the caller's copy — as AutomationRunner.runGrant re-reads).
        val scriptToRun = if (script.id > 0) {
            val current = repository.getAllScripts().find { it.id == script.id }
            if (current == null || current.command != script.command) {
                return Automation.RunResult(emptyList(), context.getString(R.string.mcp_script_changed_while_waiting))
            }
            current
        } else {
            script
        }
        // Defense in depth behind the tools' post-approval re-check: a host no longer shared with
        // assistants is left out here too, each saying so in the run and its history. That is
        // re-evaluated per host while the run goes (shouldContinue below), not only once here:
        // unsharing a host after the first host ran keeps its command from ever being sent.
        val sharedIds = freshConfig().hostIds
        val (scoped, unshared) = servers.partition { it.id in sharedIds }
        val (inFleet, fleetSkipped) = AutomationRunner.inFleetOnly(context, scoped)
        val notSharedNote = context.getString(R.string.mcp_run_skipped_not_shared)
        val skipped = fleetSkipped + unshared.map {
            Automation.HostResult(it.id, it.name, exit = null, output = "", note = notSharedNote, skipped = true)
        } + notRun
        // Per host, a fresh database read: unsharing a host, or turning AI access off, after
        // the first host ran keeps the remaining hosts' commands from ever being sent.
        val shouldContinue: suspend (ServerEntity) -> String? = { srv ->
            val fresh = freshConfig()
            if (fresh.enabled && srv.id in fresh.hostIds) null else notSharedNote
        }
        return AutomationRunner(context, repository, transport, runTimeoutMs = McpSettings.RUN_TIMEOUT_MS)
            .runScript(
                scriptToRun, inFleet, values, FleetRunHistory.SOURCE_MCP, freshConfig().notify, by,
                skipped = skipped, shouldContinue = shouldContinue,
            )
    }
}
