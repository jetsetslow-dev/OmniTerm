package com.jetsetslow.omniterm.ui

import com.jetsetslow.omniterm.R
import com.jetsetslow.omniterm.data.*

/**
 * Asks before a Fleet run, a file push or a retry, naming exactly what will run where, and starts
 * it on confirm. Shared by Broadcast and by a runbook's run opened over the alerts, through the
 * [confirm] whose dialog that screen shows. [activePreset] is the script Broadcast has picked and
 * [offlinePicks] its picked hosts that are offline; a retry needs neither.
 */
internal class FleetRunConfirm(
    private val viewModel: AppViewModel,
    private val confirm: ConfirmController,
    private val allHosts: List<ServerEntity>,
    private val profiles: List<CredentialProfileEntity>,
    private val quickScripts: List<QuickScriptEntity>,
    private val activePreset: QuickScriptEntity? = null,
    private val offlinePicks: List<ServerEntity> = emptyList(),
) {
    // The hosts a run goes to, as its confirmation lists them: each host, what a retry keeps, how a
    // rolling run takes them, and the picked hosts left out while offline. A retry ([retry], not
    // null) runs as its run did, whatever the switches say now.
    private fun StringBuilder.appendRunTargets(targets: List<ServerEntity>, retry: FleetRunOptions?) {
        val skipped = if (retry != null) emptyList() else offlinePicks
        val stopOnFailure = retry?.stopOnFailure ?: viewModel.broadcastStopOnFailure
        val failurePercent = retry?.failurePercent ?: viewModel.broadcastFailurePercent
        val batchSize = (retry?.batchSize ?: viewModel.broadcastBatchSize).takeIf { it in 1 until targets.size }
        appendLine()
        targets.forEach { appendLine("• ${HostDisplay.name(it)} (${HostDisplay.userAtHost(it, profiles)})") }
        if (retry != null) {
            appendLine()
            appendLine(confirm.str(R.string.broadcast_retry_keeps_others))
        }
        if (batchSize != null) {
            appendLine()
            appendLine(
                when {
                    !stopOnFailure -> confirm.str(R.string.broadcast_rolling_confirm, batchSize)
                    failurePercent == 0 -> confirm.str(R.string.broadcast_rolling_stop_confirm, batchSize)
                    else -> confirm.str(R.string.broadcast_rolling_threshold_confirm, batchSize, failurePercent)
                },
            )
        }
        if (skipped.isNotEmpty()) {
            appendLine()
            appendLine(confirm.str(R.string.broadcast_skipped_offline, skipped.joinToString(", ") { HostDisplay.name(it) }))
        }
    }

    // Shows exactly what will run where, and runs that exact list on confirm. A retry ([retry]: how
    // its run ran) runs the command again on hosts that did not succeed and keeps the other cards;
    // [onRetry] starts it, the cards' run's retry unless given (a run from the history).
    fun confirmBroadcast(
        cmd: String,
        targets: List<ServerEntity>,
        mismatched: List<ServerEntity>,
        values: Map<String, String>,
        retry: FleetRunOptions? = null,
        source: String = FleetRunHistory.SOURCE_FLEET,
        mismatchedScript: QuickScriptEntity? = activePreset,
        onRetry: (List<Int>) -> Unit = { viewModel.retryFailedBroadcastHosts(it) },
    ) {
        val shown = if (values.isEmpty()) cmd else ScriptParams.preview(cmd, values)
        val danger = fleetCommandDangerWarning(shown)
        val plural = if (targets.size == 1) "" else "s"
        // A restricted script keeps hosts it has not probed yet (ScriptFilters), unchecked
        // against its target: name them here, as offline picks are named, so the user sees
        // the risk before confirming. Execution is unchanged: they were picked by hand.
        val unprobed = if (mismatchedScript != null && !scriptTargetsAnyHost(mismatchedScript)) {
            targets.filter { viewModel.knownOs(it).isBlank() }
        } else {
            emptyList()
        }
        // A retry runs as its run did, whatever the switches say now.
        val sudo = retry?.sudo ?: viewModel.broadcastSudo
        val inTmux = retry?.inTmux ?: (viewModel.broadcastInTmux && !sudo)
        confirm.ask(
            title = confirm.str(if (retry != null) R.string.broadcast_retry_title else R.string.run_on_host, targets.size, plural),
            message = buildString {
                appendLine(viewModel.fleetPrompt(sudo) + shown)
                if (ScriptParams.usesHostVars(cmd)) appendLine(confirm.str(R.string.broadcast_host_vars))
                appendRunTargets(targets, retry)
                if (mismatched.isNotEmpty() && mismatchedScript != null) {
                    appendLine()
                    appendLine(
                        confirm.str(
                            R.string.broadcast_skipped_target,
                            scriptTargetLabel(mismatchedScript, confirm.str(R.string.script_target_unix_only)),
                            mismatched.joinToString(", ") { HostDisplay.name(it) },
                        ),
                    )
                }
                if (unprobed.isNotEmpty() && mismatchedScript != null) {
                    appendLine()
                    appendLine(
                        confirm.str(
                            R.string.broadcast_unchecked_hosts,
                            scriptTargetLabel(mismatchedScript, confirm.str(R.string.script_target_unix_only)),
                            unprobed.joinToString(", ") { HostDisplay.name(it) },
                        ),
                    )
                }
                appendLine()
                if (sudo) {
                    appendLine(confirm.str(R.string.broadcast_sudo_confirm))
                    appendLine()
                }
                appendLine(confirm.str(if (inTmux) R.string.broadcast_tmux_confirm else R.string.broadcast_drop_warning))
                if (danger != null) {
                    appendLine()
                    append("⚠ $danger")
                }
            }.trimEnd(),
            confirmLabel = confirm.str(R.string.run),
            destructive = danger != null,
        ) {
            if (retry != null) onRetry(targets.map { it.id })
            else viewModel.runFleetBroadcast(cmd, targets.map { it.id }, values, source = source, sudo = sudo, frozenNames = targets.associate { it.id to HostDisplay.name(it) })
        }
    }

    // The file [push] goes to [targets]; a retry ([retry]: how its run ran) pushes the run's file
    // again to the hosts it failed on.
    fun confirmPush(push: FleetPush, targets: List<ServerEntity>, retry: FleetRunOptions? = null) {
        val plural = if (targets.size == 1) "" else "s"
        confirm.ask(
            title = confirm.str(if (retry != null) R.string.fleet_push_retry_title else R.string.fleet_push_confirm_title, targets.size, plural),
            message = buildString {
                appendLine(confirm.str(R.string.fleet_push_confirm, push.fileName, formatBytes(push.size), push.destination))
                appendRunTargets(targets, retry)
                if (retry?.sudo ?: viewModel.broadcastSudo) {
                    appendLine()
                    appendLine(confirm.str(R.string.fleet_push_sudo_confirm))
                }
                appendLine()
                append(confirm.str(R.string.fleet_push_replaces))
            }.trimEnd(),
            confirmLabel = confirm.str(R.string.fleet_push_run),
            destructive = false,
        ) {
            if (retry != null) {
                viewModel.retryFailedBroadcastHosts(targets.map { it.id })
            } else {
                viewModel.runFleetPush(targets.map { it.id }, targets.associate { it.id to HostDisplay.name(it) })
                viewModel.closeFleetPushDialog()
                viewModel.clearFleetPushPick()
            }
        }
    }

    // Retries [ids] of the cards' run (one card's hosts, or every host that did not succeed) after
    // the confirmation, as the run ran. The run's other hosts may still be going.
    fun confirmRetryFailed(ids: List<Int> = viewModel.broadcastRetryableIds) {
        if (!viewModel.canRetryBroadcastHosts) return
        // Every host named, offline now or not: a retry is asked for by host, and shows what it met.
        val byId = allHosts.associateBy { it.id }
        val targets = ids.mapNotNull(byId::get)
        if (targets.isEmpty() || viewModel.lastBroadcastCommand.isBlank()) return
        val push = viewModel.lastBroadcastPush
        val options = viewModel.lastBroadcastOptions
        if (push != null) confirmPush(push, targets, retry = options)
        else confirmBroadcast(viewModel.lastBroadcastCommand, targets, emptyList(), viewModel.lastBroadcastParams, retry = options)
    }

    // Retries [ids] of [run] from the history after the confirmation, as it ran: on the cards' run,
    // as there; otherwise the run takes the cards. A saved script's hosts of another system are
    // left out and named, as a run leaves them out.
    fun confirmHistoryRetry(run: FleetRunEntity, ids: List<Int>) {
        if (viewModel.isOnBroadcastCards(run.runKey)) {
            confirmRetryFailed(ids)
            return
        }
        if (viewModel.isBroadcastExecuting) return
        val byId = allHosts.associateBy { it.id }
        val picked = ids.mapNotNull(byId::get)
        val script = run.scriptName?.let { name -> quickScripts.firstOrNull { it.name == name && it.command.trim() == run.command } }
        val mismatched = fleetHostsScriptSkips(script, picked, viewModel.hostMetricsById)
        val targets = picked - mismatched.toSet()
        if (targets.isEmpty()) return
        confirmBroadcast(
            run.command, targets, mismatched, emptyMap(), retry = FleetRunOptions.of(run), mismatchedScript = script,
            onRetry = { viewModel.retryFleetRunHosts(run, it) },
        )
    }
}
