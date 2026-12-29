package com.jetsetslow.omniterm.ui

import androidx.annotation.StringRes
import com.jetsetslow.omniterm.R

@get:StringRes
internal val BroadcastStatus.label: Int
    get() = when (this) {
        BroadcastStatus.Running -> R.string.broadcast_status_running
        BroadcastStatus.Success -> R.string.broadcast_status_success
        BroadcastStatus.Failure -> R.string.broadcast_status_failure
        BroadcastStatus.Reconnecting -> R.string.broadcast_status_reconnecting
        BroadcastStatus.Detached -> R.string.broadcast_status_detached
        BroadcastStatus.NeedsTmux -> R.string.broadcast_status_needs_tmux
        BroadcastStatus.Waiting -> R.string.broadcast_status_waiting
        BroadcastStatus.NotRun -> R.string.broadcast_status_not_run
    }
