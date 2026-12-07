package com.jetsetslow.omniterm.data.tunnel

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * A live connection's way through a tunnel: the tunnel's id, and its name as it is saved when the
 * route is shown ([LiveRoutes.route] looks it up by id, so a renamed tunnel shows its new name).
 */
data class LiveRoute(val tunnelId: Int, val tunnelName: String)

/**
 * The route each host's live connections took: the one record every screen's "through a tunnel"
 * badge reads. A connection's route is decided when it is made ([HostRoute.tunnelNow]): on a Wi-Fi
 * the tunnel is not needed on the host goes direct, on any other network through the tunnel. So
 * this keeps what each connection did, never what the host is set to do, and a terminal opened
 * through the tunnel keeps saying so until it reconnects.
 *
 * Only connections through a tunnel are kept, and a route counts only while its tunnel is up and
 * running ([route]): a tunnel that stops ends every connection through it. It is written where the
 * host is known (the screens' model and each terminal), not in an SSH engine, so a new engine does
 * not change it.
 */
object LiveRoutes {
    /** What a saved host's connections are kept under. */
    fun host(serverId: Int): String = "host:$serverId"

    /** What a Proxmox VE server's connections are kept under: its ids are not hosts' ids. */
    fun proxmox(serverId: Int): String = "proxmox:$serverId"

    /** What a saved network share's connections are kept under: its ids are not hosts' ids either. */
    fun share(shareId: Int): String = "share:$shareId"

    /** A share's last availability check (or Test), which reached it. */
    const val CHECK = "check"

    /** The open share's browsing connection in Files. */
    const val BROWSER = "browser"

    /** The shared session for the app's own commands and files (Monitor, Containers, Files, checks, Fleet), or an API's client. */
    const val COMMANDS = "commands"

    /** One terminal's own connection. */
    fun terminal(sessionId: String): String = "terminal:$sessionId"

    /** One SSH port forward's own connection. */
    fun forward(forwardId: Int): String = "forward:$forwardId"

    private val _through = MutableStateFlow<Map<String, Map<String, Int>>>(emptyMap())

    /** For each [host], [proxmox] server or [share], its live connections that went through a tunnel, and that tunnel's id. */
    val through: StateFlow<Map<String, Map<String, Int>>> = _through.asStateFlow()

    /** Connection [use] to [subject] is up, through tunnel [tunnelId], or directly when null. */
    fun record(subject: String, use: String, tunnelId: Int?) {
        if (tunnelId == null) return drop(subject, use)
        _through.update { all ->
            val mine = all[subject].orEmpty()
            if (mine[use] == tunnelId) all else all + (subject to mine + (use to tunnelId))
        }
    }

    /** Connection [use] to [subject] has ended, or no longer proves anything. */
    fun drop(subject: String, use: String) {
        _through.update { all ->
            val mine = all[subject] ?: return@update all
            if (use !in mine) return@update all
            val rest = mine - use
            if (rest.isEmpty()) all - subject else all + (subject to rest)
        }
    }

    /** Connection [use] has ended, to whichever subject it went to. */
    fun end(use: String) {
        _through.update { all ->
            if (all.values.none { use in it }) return@update all
            all.mapValues { (_, mine) -> mine - use }.filterValues { it.isNotEmpty() }
        }
    }

    /** Every connection to [subject] has ended (it was deleted, say). */
    fun forget(subject: String) {
        _through.update { it - subject }
    }

    /** For tests: no connection anywhere. */
    internal fun clear() {
        _through.value = emptyMap()
    }

    /**
     * The tunnel [subject]'s connection [use] goes through now; with no [use], the tunnel any of
     * its connections goes through. Null when they go direct, when there are none, and when their
     * tunnel is not up and running in [tunnels] (signing in, stopped, or never started). Named by
     * [names], the saved tunnels' names now ([TunnelManager.names]).
     */
    fun route(
        through: Map<String, Map<String, Int>>,
        tunnels: Map<Int, TunnelStatus>,
        names: Map<Int, String>,
        subject: String,
        use: String? = null,
    ): LiveRoute? {
        val mine = through[subject] ?: return null
        val ids = if (use != null) listOfNotNull(mine[use]) else mine.values.distinct().sorted()
        return ids.firstNotNullOfOrNull { id ->
            tunnels[id]?.takeIf { it.state == TunnelStates.RUNNING }?.let { LiveRoute(id, names[id] ?: "#$id") }
        }
    }
}
