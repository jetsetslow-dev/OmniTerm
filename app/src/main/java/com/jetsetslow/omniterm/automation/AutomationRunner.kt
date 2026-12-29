package com.jetsetslow.omniterm.automation

import android.content.Context
import android.util.Log
import com.jetsetslow.omniterm.R
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.Automation
import com.jetsetslow.omniterm.data.AutomationGrantEntity
import com.jetsetslow.omniterm.data.AutomationTokens
import com.jetsetslow.omniterm.data.AutomationUseEntity
import com.jetsetslow.omniterm.data.FleetRunEntity
import com.jetsetslow.omniterm.data.FleetRunHistory
import com.jetsetslow.omniterm.data.FleetRunHostEntity
import com.jetsetslow.omniterm.data.HostCredentials
import com.jetsetslow.omniterm.data.QuickScriptEntity
import com.jetsetslow.omniterm.data.RemoteCommands
import com.jetsetslow.omniterm.data.RunNotify
import com.jetsetslow.omniterm.data.ScriptParams
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.data.UnattendedScripts
import com.jetsetslow.omniterm.data.UseOutcome
import com.jetsetslow.omniterm.data.build
import com.jetsetslow.omniterm.data.ssh.SSH_CONNECTION_LOST
import com.jetsetslow.omniterm.data.ssh.SshCredentials
import com.jetsetslow.omniterm.data.ssh.SshHostKeyTrust
import com.jetsetslow.omniterm.data.ssh.SshTransport
import com.jetsetslow.omniterm.data.ssh.sshCommandExit
import com.jetsetslow.omniterm.data.ssh.sshCommandOutput
import com.jetsetslow.omniterm.ui.BroadcastStatus
import com.jetsetslow.omniterm.ui.builtInPresetCommandFor
import com.jetsetslow.omniterm.data.commandDangerHits
import com.jetsetslow.omniterm.ui.fleetHosts
import com.jetsetslow.omniterm.ui.scriptSkippedOnWindows
import com.jetsetslow.omniterm.ui.scriptTargetLabel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap

/**
 * Whether a request may run: its token names a grant, and automation is on. A token OmniTerm does
 * not know gets no reply at all, so an app without one learns nothing, not even whether
 * automation is on.
 */
class AutomationGate(context: Context, private val repository: AppRepository) {
    private val context = context.applicationContext

    /** Whether the user has turned automation on. */
    suspend fun enabled(): Boolean = repository.getSetting(Automation.SETTING_ENABLED) == "true"

    /** The grant [token] opens, or null when OmniTerm does not know the token. */
    suspend fun grantFor(token: String?): AutomationGrantEntity? =
        token?.takeIf(Automation::looksLikeToken)?.let { repository.automationGrantByTokenHash(AutomationTokens.hash(it)) }

    /** Why the holder of a known token may not run it now, or null when it may. */
    suspend fun refusal(): String? = if (enabled()) null else context.getString(R.string.automation_is_off)
}

/**
 * Runs an automation grant's script on its hosts with nobody watching, as Fleet runs a saved script:
 * each host's OS is probed, a host the script is not for is skipped, `{{value}}` defaults are filled
 * for its shell, a built-in preset runs in the app's own form, and anything else in the login shell.
 * A host whose key is not yet trusted is refused, since there is nobody to approve it. The run is
 * in Fleet's history from the moment it starts, each host's result as it finishes, so it can be
 * watched there; its notification follows its token's [RunNotify] choice.
 */
class AutomationRunner(
    context: Context,
    private val repository: AppRepository,
    private val transport: SshTransport,
    private val clock: () -> Long = System::currentTimeMillis,
    private val runTimeoutMs: Long = Automation.RUN_TIMEOUT_MS,
) {
    private val context = context.applicationContext
    private val gate = AutomationGate(context, repository)

    init {
        // Started by another app, the process may have no screen that has done this yet.
        SshHostKeyTrust.init(this.context)
    }

    /**
     * Runs grant [grantId], if it is still the grant whose token hashes to [tokenHash] and
     * automation is still on: a token revoked, or the switch turned off, after the request arrived
     * runs nothing. Every use of a token the grant still has is kept in its history, refused,
     * stopped and failed ones too.
     */
    suspend fun run(
        grantId: Int,
        tokenHash: String,
        snapshotScriptId: Int? = null,
        snapshotServerIds: String? = null,
    ): Automation.RunResult {
        val grant = repository.automationGrantById(grantId)?.takeIf { it.tokenHash == tokenHash }
            ?: return refused(context.getString(R.string.automation_unknown_token))
        val at = clock()
        val runKey = Automation.newRunKey()
        // The use is recorded RUNNING at the start (as schedules record their marker), so a
        // process that dies mid-run leaves a truthful "running" behind instead of nothing;
        // the finish below lands conditionally on that same row.
        val runningUseId = safely {
            repository.recordAutomationUse(
                AutomationUseEntity(
                    grantId = grant.id, at = at, outcome = UseOutcome.RUNNING,
                    detail = context.getString(R.string.automation_running), runKey = runKey,
                ),
            )
        }
        var use: Pair<String, Automation.RunResult>? = null
        try {
            val result = runGrant(grant, at, runKey, snapshotScriptId, snapshotServerIds)
            use = when {
                result.error != null && result.hosts.isEmpty() -> UseOutcome.REFUSED
                result.succeeded -> UseOutcome.OK
                else -> UseOutcome.FAILED
            } to result
            return result
        } finally {
            withContext(NonCancellable) {
                // Stopped part-way: the run, if it got as far as starting, says how far it got.
                val (outcome, result) = use ?: (
                    UseOutcome.FAILED to Automation.RunResult(
                        emptyList(), context.getString(R.string.automation_stopped),
                        runKey.takeIf { safely { repository.fleetRunByKey(it) } != null },
                    )
                )
                val finished = runningUseId?.let { id ->
                    safely {
                        repository.finishAutomationUseIfRunning(id, outcome, result.useDetail(), result.runKey)
                    } ?: 0
                } ?: 0
                if (finished == 0) {
                    // No RUNNING row to finish (its write failed, or it was pruned): record the
                    // finish as its own row, as before.
                    safely {
                        repository.recordAutomationUse(
                            AutomationUseEntity(grantId = grant.id, at = at, outcome = outcome, detail = result.useDetail(), runKey = result.runKey),
                        )
                    }
                }
            }
        }
    }

    private suspend fun runGrant(
        grant: AutomationGrantEntity,
        at: Long,
        runKey: String,
        snapshotScriptId: Int? = null,
        snapshotServerIds: String? = null,
    ): Automation.RunResult {
        gate.refusal()?.let { return refused(it) }
        // A queued job runs the scope it was queued with, never a wider one: widening the grant
        // after enqueue must not widen this run (and narrowing it still narrows the run, by
        // intersecting with the grant as it stands). The job still refuses outright when the
        // grant has been revoked or deleted, or automation turned off, above and per host below.
        if (snapshotScriptId != null && snapshotScriptId != grant.scriptId) {
            return refused(context.getString(R.string.automation_grant_changed_queued))
        }
        repository.markAutomationGrantUsed(grant.id, at)
        val script = repository.getAllScripts().find { it.id == grant.scriptId }
        UnattendedScripts.problem(script, script?.let { commandDangerHits(it.command) }.orEmpty(), UnattendedScripts.Runner.AUTOMATION)
            ?.let { return refused(it) }
        script!!
        val grantHostIds = Automation.parseServerIds(grant.serverIds)
        val effectiveHostIds = snapshotServerIds?.let { Automation.parseServerIds(it).intersect(grantHostIds.toSet()) } ?: grantHostIds
        val named = effectiveHostIds.mapNotNull { repository.getServerById(it) }
        if (named.isEmpty()) return refused(context.getString(R.string.automation_no_hosts))
        val (servers, skipped) = inFleetOnly(context, named)
        val revokedNote = context.getString(R.string.automation_revoked_mid_run)
        val narrowedNote = context.getString(R.string.automation_host_removed_mid_run)
        // The hosts this run may still reach: its snapshot hosts (or the grant's at start),
        // intersected with the grant as it stands now. Checked again before each host runs
        // (and again before its command, in attempt): a token revoked, automation switched
        // off, the script deleted or repointed, or the grant narrowed to drop this host after
        // the run started stops the hosts that have not run yet — widening mid-run can never
        // add a host either, because the snapshot side of the intersection is fixed here.
        val startedHostIds = effectiveHostIds.toSet()
        val shouldContinue: suspend (ServerEntity) -> String? = { srv ->
            val current = repository.automationGrantById(grant.id)
            when {
                current == null || current.tokenHash != grant.tokenHash -> revokedNote
                current.scriptId != script.id -> revokedNote
                gate.refusal() != null -> revokedNote
                repository.getAllScripts().none { it.id == script.id } -> revokedNote
                srv.id !in startedHostIds || srv.id !in Automation.parseServerIds(current.serverIds) -> narrowedNote
                else -> null
            }
        }
        return runScript(
            script, servers, emptyMap(), FleetRunHistory.SOURCE_AUTOMATION, RunNotify.of(grant.notify), grant.label, runKey,
            skipped = skipped, shouldContinue = shouldContinue,
        )
    }

    /**
     * Runs [script] on [servers] and keeps the run in Fleet's history under [source], saved when
     * it starts and as each host finishes. [values] fill its `{{values}}` (a value left out takes
     * its default); null runs the command exactly as written, for a command that was typed rather
     * than saved. [notify] ([RunNotify]) and [by], who asked for it, are for its notification, on
     * [channel]. The caller has already decided it may run.
     */
    internal suspend fun runScript(
        script: QuickScriptEntity,
        servers: List<ServerEntity>,
        values: Map<String, String>?,
        source: String,
        notify: String = RunNotify.OFF,
        by: String = "",
        runKey: String = Automation.newRunKey(),
        channel: RunNotifications.Channel = RunNotifications.Channel.EXTERNAL,
        // Hosts not run on, each with why (a schedule's hosts with auto refresh off): in the history and the result.
        skipped: List<Automation.HostResult> = emptyList(),
        // Asked before each host runs, and again before its command (see attempt): the note to
        // record for a host that must no longer run, or null while it still may. This is what
        // stops a run mid-flight when its grant is revoked, its hosts are unshared, or the like.
        shouldContinue: suspend (ServerEntity) -> String? = { null },
    ): Automation.RunResult {
        // Centralised for every unattended caller of this runner (a grant, a schedule, an alert
        // runbook, an approved MCP run): the host is re-read fresh before it runs and again after
        // its OS probe (see attempt), so a host deleted, edited, or switched to auto refresh off
        // while an earlier host was running is skipped here instead of being executed on the
        // strength of the partition taken at the start, and an edited one is dialled with its
        // current address and credentials. An approved MCP run is still automatic execution
        // on the host, so it obeys the same two rules; the user can always run the script
        // interactively from the terminal instead.
        val started = clock()
        val deadline = started + runTimeoutMs
        val run = FleetRunEntity(
            runKey = runKey,
            startedAt = started,
            finishedAt = started,
            command = script.command,
            scriptName = script.name,
            source = source,
            // Its limit, for a retry from the history: no sudo, no tmux, every host at once, as here.
            timeoutMs = runTimeoutMs,
        )
        val notice = RunNotifications(context, runKey, script.name, by, notify, channel)
        val done = ConcurrentHashMap<Int, Automation.HostResult>()
        safely {
            repository.endStaleLiveRuns(started, context.getString(R.string.external_run_cut_off))
            repository.recordFleetRun(
                run,
                servers.map { FleetRunHistory.host(it.id, it.name, BroadcastStatus.Running.name, null, "", truncated = false) } +
                    skipped.map(::row),
            )
        }
        notice.progress(0, servers.size)
        var hosts: List<Automation.HostResult>? = null
        try {
            val permits = Semaphore(Automation.PARALLEL_HOSTS)
            hosts = coroutineScope {
                servers.map { srv ->
                    async {
                        val result = permits.withPermit {
                            runOn(script, srv, values, deadline, shouldContinue)
                        }
                        result.also { hostResult ->
                            done[srv.id] = hostResult
                            notice.progress(done.size, servers.size)
                            safely { repository.recordFleetRun(run, listOf(row(hostResult))) }
                        }
                    }
                }.awaitAll()
            }
            return Automation.RunResult(hosts + skipped, runKey = runKey)
        } finally {
            withContext(NonCancellable) {
                val stopped = context.getString(R.string.automation_stopped)
                val all = (hosts ?: servers.map { srv ->
                    done[srv.id] ?: Automation.HostResult(srv.id, srv.name, Automation.STOPPED, "", stopped)
                }) + skipped
                safely { repository.recordFleetRun(run.copy(finishedAt = clock()), all.map(::row)) }
                notice.finished(Automation.RunResult(all, error = if (hosts == null) stopped else null, runKey = runKey))
            }
        }
    }

    private fun refused(reason: String) = Automation.RunResult(emptyList(), reason)

    /**
     * Why [fresh], a host re-read while this run is in progress, must not be run on unattended:
     * it was taken out of Fleet, or its auto refresh was switched off. Null while it still may.
     */
    private fun unattendedHostNote(fresh: ServerEntity): String? = when {
        !fresh.autoRefresh -> context.getString(R.string.check_skipped_auto_refresh_off)
        !fresh.inFleet -> context.getString(R.string.run_skipped_not_in_fleet)
        else -> null
    }

    companion object {
        /**
         * [servers] a Tasker or AI assistant run names, split: those in Fleet run, and each host left
         * out of Fleet (its server form) is skipped, saying so in the run and its history.
         */
        internal fun inFleetOnly(context: Context, servers: List<ServerEntity>) =
            inFleetOnly(servers, context.getString(R.string.run_skipped_not_in_fleet))

        /** [inFleetOnly], each skipped host saying [note]. */
        internal fun inFleetOnly(servers: List<ServerEntity>, note: String): Pair<List<ServerEntity>, List<Automation.HostResult>> {
            val inFleet = fleetHosts(servers)
            return inFleet to (servers - inFleet.toSet()).map { Automation.HostResult(it.id, it.name, exit = null, output = "", note = note, skipped = true) }
        }
    }

    private suspend fun runOn(
        script: QuickScriptEntity,
        srv: ServerEntity,
        values: Map<String, String>?,
        deadline: Long,
        shouldContinue: suspend (ServerEntity) -> String?,
    ): Automation.HostResult =
        withTimeoutOrNull((deadline - clock()).coerceAtLeast(1)) { attempt(script, srv, values, shouldContinue) }
            ?: Automation.HostResult(
                srv.id, srv.name, Automation.TIMED_OUT, "",
                context.getString(R.string.broadcast_timed_out, (runTimeoutMs / 60_000).toInt().coerceAtLeast(1)),
            )

    /** [freshHostOrSkip]'s answer: the host's current row, or the skipped result that ends its attempt. */
    private sealed interface FreshHost {
        class Row(val server: ServerEntity) : FreshHost
        class Skipped(val result: Automation.HostResult) : FreshHost
    }

    /**
     * [srv]'s row as it is now, or a skipped result when it was deleted, is no longer eligible
     * ([unattendedHostNote]) or [shouldContinue] refuses it.
     */
    private suspend fun freshHostOrSkip(
        srv: ServerEntity,
        shouldContinue: suspend (ServerEntity) -> String?,
    ): FreshHost {
        val fresh = repository.getServerById(srv.id) ?: return FreshHost.Skipped(
            Automation.HostResult(
                srv.id, srv.name, exit = null, output = "",
                note = context.getString(R.string.unattended_host_deleted_mid_run), skipped = true,
            ),
        )
        val note = unattendedHostNote(fresh) ?: shouldContinue(fresh)
        return if (note == null) {
            FreshHost.Row(fresh)
        } else {
            FreshHost.Skipped(Automation.HostResult(srv.id, srv.name, exit = null, output = "", note = note, skipped = true))
        }
    }

    private suspend fun attempt(
        script: QuickScriptEntity,
        srv: ServerEntity,
        values: Map<String, String>?,
        shouldContinue: suspend (ServerEntity) -> String?,
    ): Automation.HostResult {
        // A fresh read of the host row, not the snapshot the run started with: it may have been
        // deleted, taken out of Fleet, switched off, repointed or had its credentials rotated
        // while an earlier host ran. Before the probe, not only after it: the probe itself
        // reaches the host, so a host that changed since the run started is refused here first.
        var fresh = when (val row = freshHostOrSkip(srv, shouldContinue)) {
            is FreshHost.Skipped -> return row.result
            is FreshHost.Row -> row.server
        }
        val probe = exec(HostCredentials.build(repository, fresh, posixShell = false), RemoteCommands.OS_PROBE)
        if (sshCommandExit(probe) == null) return unreachable(srv, probe)
        val os = RemoteCommands.normaliseOs(probe)
        if (Automation.skipsOs(script, os) || scriptSkippedOnWindows(script, os)) {
            return Automation.HostResult(
                srv.id, srv.name, null, "",
                context.getString(R.string.broadcast_skipped_target, scriptTargetLabel(script, context.getString(R.string.script_target_unix_only)), srv.name),
            )
        }
        // Asked again here, after this host's probe and before its command goes out: hosts run
        // concurrently, so a change while this host was being probed (its probe may finish)
        // still keeps its command from ever being sent, and the command uses the row as it is now.
        fresh = when (val row = freshHostOrSkip(srv, shouldContinue)) {
            is FreshHost.Skipped -> return row.result
            is FreshHost.Row -> row.server
        }
        // A command an AI assistant typed (no values) is not a template: its braces are the shell's.
        val filled = if (values == null) script.command else try {
            ScriptParams.fill(script.command, values, ScriptParams.shellFor(os), ScriptParams.HostVars.of(fresh, os))
        } catch (e: ScriptParams.UnsafeValueException) {
            return Automation.HostResult(srv.id, srv.name, Automation.UNSAFE_VALUE, "", e.message ?: "unsafe value")
        }
        val preset = builtInPresetCommandFor(filled, os)
        val creds: SshCredentials = HostCredentials.build(repository, fresh, posixShell = preset != null && RemoteCommands.hasUnixShell(os))
        val raw = exec(creds, preset ?: filled)
        val exit = sshCommandExit(raw) ?: return unreachable(srv, raw)
        return Automation.HostResult(
            srv.id, srv.name, exit, sshCommandOutput(raw),
            if (exit == 0) null else context.getString(R.string.broadcast_exited_with, exit),
        )
    }

    private suspend fun exec(creds: SshCredentials, command: String): String =
        try {
            transport.exec(creds, command)
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            "SSH Error: ${e.message ?: "unknown error"}"
        }

    private fun unreachable(srv: ServerEntity, result: String) = Automation.HostResult(
        srv.id, srv.name, Automation.UNREACHABLE, "",
        if (result == "SSH Error: $SSH_CONNECTION_LOST") context.getString(R.string.broadcast_connection_lost)
        else result.removePrefix("SSH Error:").trim(),
    )

    private fun row(h: Automation.HostResult): FleetRunHostEntity {
        val status = when (h.exit) {
            null -> BroadcastStatus.NotRun
            0 -> BroadcastStatus.Success
            else -> BroadcastStatus.Failure
        }
        return FleetRunHistory.host(h.serverId, h.name, status.name, h.note, h.output, truncated = false)
    }

    /** Saving to the history never ends a run: a failed write is logged, and the run goes on. */
    private suspend fun <T> safely(write: suspend () -> T): T? =
        try {
            write()
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            Log.w("OmniTermAutomation", "Saving the run to the history failed", e)
            null
        }
}
