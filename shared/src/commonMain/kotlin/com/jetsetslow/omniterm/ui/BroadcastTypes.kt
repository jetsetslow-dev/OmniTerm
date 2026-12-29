package com.jetsetslow.omniterm.ui

/**
 * A broadcast host's state, with the word its card shows. Reconnecting and Detached are tmux runs
 * whose connection dropped (still trying, and stopped trying); NeedsTmux is a host without tmux,
 * waiting for the user. Waiting is a rolling run's host whose batch has not started; NotRun is one
 * that never started because an earlier host failed, or the run was stopped or timed out.
 */
enum class BroadcastStatus {
    Running,
    Success,
    Failure,
    Reconnecting,
    Detached,
    NeedsTmux,
    Waiting,
    NotRun,
}

data class BroadcastResultItem(
    val serverId: Int,
    val serverName: String,
    val output: String = "",
    val status: BroadcastStatus = BroadcastStatus.Running,
    val truncated: Boolean = false,
    /** Why the host ended as it did, or what it is waiting for, shown under its output. */
    val note: String? = null,
    /** The tmux run this host's command is in, when Broadcast ran it in tmux. */
    val tmuxRunId: String? = null,
    /** Which of the run's attempts on this host this is: a retry is the next one ([FleetRetry]). */
    val attempt: Int = 1,
)
