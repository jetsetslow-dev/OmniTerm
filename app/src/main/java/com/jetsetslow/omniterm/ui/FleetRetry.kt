package com.jetsetslow.omniterm.ui

import androidx.annotation.StringRes
import com.jetsetslow.omniterm.R
import com.jetsetslow.omniterm.data.FleetRunEntity
import com.jetsetslow.omniterm.data.FleetRunHistory
import com.jetsetslow.omniterm.data.ScriptParams

/**
 * How a Fleet run ran, kept with it ([FleetRunEntity]) so a retry of its failed hosts runs the same
 * way whatever Broadcast's switches say by then (owner, 2026-12-04: "re-runs same command with same
 * options"): as root or not, in tmux or not, how many hosts at a time and when a failure stops the
 * rest, and how long a batch may take ([timeoutMs] 0: Broadcast's own limit).
 */
data class FleetRunOptions(
    val sudo: Boolean = false,
    val inTmux: Boolean = false,
    val batchSize: Int = 0,
    val stopOnFailure: Boolean = false,
    val failurePercent: Int = 0,
    val timeoutMs: Long = 0,
) {
    companion object {
        fun of(run: FleetRunEntity) = FleetRunOptions(run.sudo, run.inTmux, run.batchSize, run.stopOnFailure, run.failurePercent, run.timeoutMs)
    }
}

/**
 * Retrying the hosts of a Fleet run that did not succeed, on the Broadcast cards and from the run
 * history: each retry is the run's next attempt on those hosts, in the same run.
 */
object FleetRetry {
    /** Each host's last attempt in [results] (a run's saved results, every attempt of each host). */
    fun latest(results: List<BroadcastResultItem>): List<BroadcastResultItem> =
        results.groupBy { it.serverId }.values.map { attempts -> attempts.maxBy { it.attempt } }

    /** The hosts a retry of [results] runs again: those whose last attempt failed or did not run. */
    fun retryable(results: List<BroadcastResultItem>): List<BroadcastResultItem> = latest(results).filter { it.didNotSucceed }

    /** Whether [item] is its host's last attempt in [results]: only that one can be retried. */
    fun isLatest(item: BroadcastResultItem, results: List<BroadcastResultItem>): Boolean =
        results.none { it.serverId == item.serverId && it.attempt > item.attempt }

    /**
     * Why [run], from the history and no longer on the cards, cannot be run again as it ran, or
     * null when it can: a push's file is not kept, nor are the values typed or given for a
     * command's `{{placeholders}}`. Runs from Tasker, a schedule or an alert filled every
     * placeholder with its default, as a retry does; an AI assistant's typed command is run as
     * written, so the app filling its braces would change it.
     */
    @StringRes
    fun problem(run: FleetRunEntity): Int? = when {
        run.pushedFile != null -> R.string.fleet_retry_push_not_kept
        run.source == FleetRunHistory.SOURCE_MCP && ScriptParams.needsFill(run.command) -> R.string.fleet_retry_values_not_kept
        run.source !in DEFAULT_VALUES && ScriptParams.hasParams(run.command) -> R.string.fleet_retry_values_not_kept
        else -> null
    }

    /** The sources whose runs filled each `{{placeholder}}` with its default. */
    private val DEFAULT_VALUES = setOf(FleetRunHistory.SOURCE_AUTOMATION, FleetRunHistory.SOURCE_SCHEDULE, FleetRunHistory.SOURCE_ALERT)

    /**
     * The tmux run of [attempt] on a host of run [runKey]: its own session and files on the host,
     * so a retry never meets what the attempt before it left behind.
     */
    fun tmuxRunId(runKey: String, attempt: Int): String = if (attempt <= 1) runKey else "$runKey-$attempt"
}
