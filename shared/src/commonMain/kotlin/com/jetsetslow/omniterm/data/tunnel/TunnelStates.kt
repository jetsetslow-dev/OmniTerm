package com.jetsetslow.omniterm.data.tunnel

/** The states a tunnel reports; only a running one carries connections. */
object TunnelStates {
    const val RUNNING = "running"
    const val STARTING = "starting"
    const val NEEDS_LOGIN = "needs-login"
    const val NEEDS_APPROVAL = "needs-approval"
    const val FAILED = "failed"
}
