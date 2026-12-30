package com.jetsetslow.omniterm.data.tunnel

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** The tunnels as they are now, for the screens. Each app's tunnel engine writes it. */
object TunnelsNow {
    private val _statuses = MutableStateFlow<Map<Int, TunnelStatus>>(emptyMap())
    private val _names = MutableStateFlow<Map<Int, String>>(emptyMap())

    /** The tunnels that are up, by id. */
    val statuses: StateFlow<Map<Int, TunnelStatus>> = _statuses.asStateFlow()

    /**
     * The saved tunnels' names by id, as they are now. Everything that names a tunnel a connection
     * goes through ([LiveRoutes.route]) looks its name up here by id when it shows, so a tunnel
     * renamed while it runs shows its new name at once; the running tunnel keeps no name of its own
     * for that (it kept the one it started with, owner's report of 2026-12-01).
     */
    val names: StateFlow<Map<Int, String>> = _names.asStateFlow()

    /** [all] the tunnels that are up. */
    fun running(all: Map<Int, TunnelStatus>) {
        _statuses.value = all
    }

    /** [all] the saved tunnels' names. */
    fun saved(all: Map<Int, String>) {
        _names.value = all
    }

    /** Tunnel [id]'s [name], as it is saved now. */
    fun named(id: Int, name: String) = _names.update { if (it[id] == name) it else it + (id to name) }
}
