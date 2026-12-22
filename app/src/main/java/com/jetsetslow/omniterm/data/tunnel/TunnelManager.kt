package com.jetsetslow.omniterm.data.tunnel

import android.content.Context
import com.jetsetslow.omniterm.CrashGuard
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.TunnelEntity
import com.jetsetslow.omniterm.data.TunnelKinds
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/** What the Tunnels screen shows for a tunnel that is up. */
data class TunnelStatus(
    val connections: Int,
    val lastHandshake: Long,
    val bytesIn: Long,
    val bytesOut: Long,
    /** One of [TunnelStates]; a tunnel that is up but not running (signing in) carries nothing. */
    val state: String = TunnelStates.RUNNING,
    /** The page to sign the tunnel in at, while it needs that. */
    val authUrl: String = "",
    /** The phone's own addresses inside the tunnel. */
    val addresses: String = "",
    /** What the user should know about the tunnel now, or "". */
    val problem: String = "",
    /** What the user should know that does not stop the tunnel (an old Headscale), or "". */
    val advice: String = "",
)

/** What a connection through a tunnel carries. Every caller of [TunnelManager.dial] says which. */
enum class TunnelUse {
    /** The host's SSH session, with SFTP, port forwards and jump hosts inside it. */
    SSH,

    /** Anything else: a port or certificate check, a web API, a test of a port. */
    OTHER,
}

/**
 * Whose connection goes through a tunnel: a host's ([HOST]) or a network share's ([share]). A
 * tunnel that no longer exists is named as that one's, with where to pick another.
 */
class TunnelOwner private constructor(internal val gone: String) {
    override fun equals(other: Any?) = other is TunnelOwner && other.gone == gone
    override fun hashCode() = gone.hashCode()
    override fun toString() = gone

    companion object {
        val HOST = TunnelOwner("This host's tunnel no longer exists. Pick another in the host's settings.")

        fun share(name: String) =
            TunnelOwner("The VPN tunnel picked for share \"$name\" no longer exists. Pick another in the share's settings, or None.")

        /** Either message above, so a share or host behind a deleted tunnel is down because of it. */
        internal val GONE = Regex("""This host's tunnel no longer exists\.|The VPN tunnel picked for share ".*" no longer exists\.""")
    }
}

/** A tunnel that cannot carry a connection said so, in the user's words; nothing was dialled. */
class TunnelCannotCarry(message: String) : IOException(message)

/**
 * Runs the tunnels hosts go through. A tunnel starts when a connection first needs it and stops
 * once nothing has used it for [IDLE_STOP_MS]; while a terminal or a transfer is open through it,
 * it stays up. A tunnel whose configuration changed is restarted with the new one on its next use.
 */
object TunnelManager {
    @Volatile internal var engine: TunnelEngine = GoTunnelEngine
    @Volatile internal var clock: () -> Long = System::currentTimeMillis
    @Volatile private var source: (suspend (Int) -> TunnelEntity?) = { null }
    @Volatile private var nodes: NodeStates = NodeStates.NONE
    private var watcher: Job? = null

    /** Tunnels that are up, as a signal so [watcher] sleeps while there are none. */
    private val runningCount = MutableStateFlow(0)

    private class Running(
        val tunnel: RunningTunnel,
        val fingerprint: String,
        /** Its name when last read from its saved tunnel: on each start and dial, so a rename shows in its messages. */
        @Volatile var name: String,
        val kind: String,
        /** What makes it one node of its network ([TunnelEngine.node]), or "". */
        val node: String,
        /** A Cloudflare Access tunnel's hostnames, the only ones it is dialled at; empty for another kind ([TunnelRules.dialHost]). */
        val accessHosts: List<String>,
    ) {
        @Volatile var lastUsed: Long = 0
        /** When it started ([clock]). */
        @Volatile var startedAt: Long = 0
    }

    private val running = ConcurrentHashMap<Int, Running>()
    private val locks = ConcurrentHashMap<Int, Any>()

    /** Tunnel [id]'s lock, created atomically so two callers never hold different locks for one id. */
    private fun lockFor(id: Int): Any = locks.computeIfAbsent(id) { Any() }

    /** Dials in flight per tunnel: an idle stop must not take a tunnel down under one. */
    private val inFlight = ConcurrentHashMap<Int, java.util.concurrent.atomic.AtomicInteger>()

    private fun inFlightCount(id: Int): Int = inFlight[id]?.get() ?: 0

    /** The saved tunnel that is running, or starting, as a node of its network. */
    private class Holder(val id: Int, val name: String)

    /**
     * Which tunnel holds each node ([TunnelEngine.node]), taken before it starts and given back
     * when it stops, so two saved tunnels with one Nebula address never run at once.
     */
    private val holders = ConcurrentHashMap<String, Holder>()
    private val _statuses = MutableStateFlow<Map<Int, TunnelStatus>>(emptyMap())
    private val _problems = MutableStateFlow<Map<Int, String>>(emptyMap())

    /** The tunnels that are up, by id. */
    val statuses: StateFlow<Map<Int, TunnelStatus>> = _statuses.asStateFlow()

    /** Why each tunnel that last failed to start did, by id, until it starts or is stopped. */
    val problems: StateFlow<Map<Int, String>> = _problems.asStateFlow()

    private val _names = MutableStateFlow<Map<Int, String>>(emptyMap())

    /**
     * The saved tunnels' names by id, as they are now. Everything that names a tunnel a connection
     * goes through ([LiveRoutes.route]) looks its name up here by id when it shows, so a tunnel
     * renamed while it runs shows its new name at once; the running tunnel keeps no name of its own
     * for that (it kept the one it started with, owner's report of 2026-12-01).
     */
    val names: StateFlow<Map<Int, String>> = _names.asStateFlow()

    /** Follows the repository's saved tunnels into [names]; the one it follows. */
    private var namesJob: Job? = null
    private var namesFrom: AppRepository? = null

    /** Where a tunnel's node state is read and kept: the database, or a test's own. */
    internal class NodeStates(
        val load: suspend (Int) -> String,
        val save: suspend (Int, String) -> Unit,
        val scratch: (Int) -> File = TailscaleNetwork::scratch,
    ) {
        companion object {
            val NONE = NodeStates({ "" }, { _, _ -> })
        }
    }

    /**
     * Follows what tunnels depend on as the phone moves between networks: the Wi-Fi it is on
     * ([CurrentWifi]) and the interface its connections go over ([TailscaleNetwork]). Called from
     * every way into the app.
     */
    fun follow(context: Context) {
        CurrentWifi.start(context)
        TailscaleNetwork.start(context)
    }

    private val scope = CrashGuard.scope("VPN tunnels", Dispatchers.IO)

    /**
     * Reads tunnels from [repository], and from then on refreshes their status and stops idle ones.
     * Every connection to a host is built from the repository (HostCredentials.build), which calls
     * this, so terminals, background checks, automation and the MCP server all find their tunnel.
     */
    @Synchronized
    fun attach(repository: AppRepository) {
        source = { repository.getTunnel(it) }
        nodes = NodeStates(repository::tunnelNodeState, repository::saveTunnelNodeState)
        if (namesFrom !== repository || namesJob?.isActive != true) {
            namesJob?.cancel()
            namesFrom = repository
            namesJob = scope.launch {
                repository.tunnelsFlow.collect { tunnels -> _names.value = tunnels.associate { it.id to it.name } }
            }
        }
        if (watcher?.isActive == true) return
        watcher = scope.launch {
            while (isActive) {
                // Nothing is up: no timer at all until a tunnel starts.
                runningCount.first { tunnelWatcherHasWork(it) }
                delay(STATUS_EVERY_MS)
                stopIdle() // ends with refresh()
            }
        }
    }

    @Synchronized
    internal fun attachSource(lookup: suspend (Int) -> TunnelEntity?, states: NodeStates = NodeStates.NONE) {
        source = lookup
        nodes = states
        // A test's own tunnels: their names come from [lookup] as each starts, not a database.
        namesJob?.cancel()
        namesJob = null
        namesFrom = null
        _names.value = emptyMap()
    }

    /** Tunnel [id]'s [name], as it is saved now, for everything that names it by id ([names]). */
    private fun named(id: Int, name: String) {
        if (_names.value[id] != name) _names.value = _names.value + (id to name)
    }

    /** What is wrong with [config], or null when it can be used. */
    fun check(kind: String, config: String): String? = engine.check(kind, config)

    /**
     * Connects to [host]:[port] through tunnel [tunnelId] for [use], starting it first if it is not
     * up. Blocks; call it from the thread that dials. Throws [TunnelCannotCarry] for a use the
     * tunnel cannot carry, decided here for every caller ([TunnelRules]). [host] is dialled where
     * [address] says the host's own name goes inside this tunnel ([TunnelRules.dialHost]); by
     * default it is the host's own name with no tunnel address; [jumpHost] says it is a linked jump
     * host's. A tunnel that no longer exists is
     * named as [owner]'s.
     */
    fun dial(
        tunnelId: Int,
        host: String,
        port: Int,
        timeoutMs: Int,
        use: TunnelUse,
        owner: TunnelOwner = TunnelOwner.HOST,
        address: TunnelAddress = TunnelAddress(host, ""),
        jumpHost: Boolean = false,
    ): TunnelLink {
        val run = runningFor(tunnelId, owner, claimFlight = true)
        val flight = inFlight.computeIfAbsent(tunnelId) { java.util.concurrent.atomic.AtomicInteger() }
        try {
            // Cloudflare Access opens a WebSocket to the one SSH service its hostname publishes, whatever
            // port is asked for: a port check through it would find "open" because the WebSocket opened.
            TunnelRules.cannotCarry(run.kind, use, run.name, "this connection")?.let { throw TunnelCannotCarry(it) }
            val target = TunnelRules.dialHost(run.kind, host, address.own, address.through, run.accessHosts, run.name, jumpHost)
            // A tunnel that is up but not signed in fails closed here, whatever its kind.
            notRunning(run)?.let { throw IOException(it) }
            return try {
                dialUntilFirstHandshake(run, target, port, timeoutMs)
            } catch (e: IOException) {
                throw silentPeer(run, e) ?: e
            }
        } finally {
            flight.decrementAndGet()
            run.lastUsed = clock()
            refresh()
        }
    }

    /**
     * Brings tunnel [id] up without a connection, so a Tailscale tunnel can be signed in before a
     * host needs it. Blocks; throws what a dial would. Returns its status.
     */
    fun start(id: Int): TunnelStatus {
        val run = runningFor(id)
        run.lastUsed = clock()
        refresh()
        return status(run)
    }

    /**
     * The id of the running tunnel that is already [config] of [kind], so a test of [config] goes
     * through it instead of starting a second node with its identity; null when none runs it.
     * Throws when a running tunnel is the same [node] of its network with other settings: a second
     * node with that Nebula address would take its place at its peers and drop its connections.
     * Starting a second saved tunnel as that node is refused by the same rule ([claim]).
     */
    internal fun runningAs(kind: String, config: String, node: String): Int? {
        val fingerprint = fingerprint(kind, config)
        running.entries.firstOrNull { it.value.fingerprint == fingerprint }?.let { return it.key }
        if (node.isEmpty()) return null
        holders[node]?.let {
            throw IOException("Tunnel \"${_names.value[it.id] ?: it.name}\" is running with this certificate's Nebula address. Testing these settings as well would drop that tunnel's connections: stop it under Tools, VPN tunnels, first, or save them and use the tunnel.")
        }
        return null
    }

    /**
     * Takes [node] for tunnel [id] before it starts. Returns the other tunnel that holds it, which
     * keeps it, or null when [id] now holds it (or [node] is "": such tunnels run side by side).
     */
    private fun claim(node: String, id: Int, name: String): Holder? {
        if (node.isEmpty()) return null
        val mine = Holder(id, name)
        val held = holders.compute(node) { _, current -> if (current == null || current.id == id) mine else current }
        return held.takeIf { it !== mine }
    }

    /** Gives [node] back, if tunnel [id] holds it. */
    private fun release(node: String, id: Int) {
        if (node.isNotEmpty()) holders.computeIfPresent(node) { _, current -> current.takeIf { it.id != id } }
    }

    /**
     * Dials [host]:[port] through [run], letting a tunnel that just started finish its first
     * handshake. WireGuard sends nothing until a connection is dialled, so the first one starts the
     * handshake, and the peer can answer it late: a tailnet's subnet router answers once its control
     * server has told it about this new node (10 to 20 s against the repository's Headscale), past a
     * share check's or an SSH connect's 15 s. So, through a kind that reports its handshakes, a dial
     * that timed out before the tunnel's first handshake, within [FIRST_HANDSHAKE_WINDOW_MS] of its
     * start, is made again, at most [FIRST_HANDSHAKE_REDIALS] times. After a handshake, or later, a
     * timeout is the answer, so a peer that never answers costs one timeout per dial again. Nebula
     * and Cloudflare Access report no handshakes and dial once.
     */
    private fun dialUntilFirstHandshake(run: Running, host: String, port: Int, timeoutMs: Int): TunnelLink {
        var redials = if (run.kind in REPORTS_HANDSHAKES) FIRST_HANDSHAKE_REDIALS else 0
        while (true) {
            val beforeFirstHandshake = run.tunnel.lastHandshake <= 0
            try {
                return run.tunnel.dial(host, port, timeoutMs)
            } catch (e: IOException) {
                val justStarted = clock() - run.startedAt < FIRST_HANDSHAKE_WINDOW_MS
                if (!beforeFirstHandshake || !justStarted || !timedOut(e) || redials-- <= 0) throw e
            }
        }
    }

    /** Whether [failure] is a dial that nothing answered in time, as the Go library and Java report it. */
    private fun timedOut(failure: IOException): Boolean = failure.message?.contains("timeout", ignoreCase = true) == true

    /**
     * A WireGuard tunnel starts without its peer (WireGuard has no connection to fail), so a peer
     * that does not answer showed as each host behind it timing out. A dial that timed out while
     * the peer has sent no handshake for [PEER_SILENT_AFTER_S] is the tunnel down, in its name;
     * with a recent handshake it is the host that did not answer. Null when it is not that.
     */
    private fun silentPeer(run: Running, failure: IOException): IOException? {
        if (run.kind != TunnelKinds.WIREGUARD || !timedOut(failure)) return null
        val last = run.tunnel.lastHandshake
        val silentFor = clock() / 1000 - last
        if (last > 0 && silentFor <= PEER_SILENT_AFTER_S) return null
        val since = if (last <= 0) "has not replied since the tunnel started" else "last replied ${silentFor / 60} min ago"
        return IOException(
            "Tunnel \"${run.name}\" is not answering: its WireGuard peer $since. Check the peer's Endpoint and that WireGuard runs there.",
            failure,
        )
    }

    /** Why [run] carries no connection now, or null when it does. */
    private fun notRunning(run: Running): String? = when (run.tunnel.state) {
        TunnelStates.RUNNING -> null
        TunnelStates.NEEDS_LOGIN -> "Tunnel \"${run.name}\" is not signed in. Sign it in under Tools, VPN tunnels."
        TunnelStates.NEEDS_APPROVAL -> "Tunnel \"${run.name}\" is waiting for its tailnet's admin to approve this device."
        else -> "Tunnel \"${run.name}\" is not connected yet."
    }

    private fun runningFor(id: Int, owner: TunnelOwner = TunnelOwner.HOST, claimFlight: Boolean = false): Running = synchronized(lockFor(id)) {
        val entity = runBlocking(Dispatchers.IO) { source(id) }
            ?: throw IOException(owner.gone)
        named(id, entity.name)
        val fingerprint = fingerprint(entity.kind, entity.config)
        running[id]?.let { current ->
            if (current.fingerprint == fingerprint) {
                // Renamed while running: its messages from now on use the name it has now.
                current.name = entity.name
                if (claimFlight) {
                    // Marked used and claimed in flight under this lock, so an idle stop
                    // re-reading under it cannot close the tunnel ahead of this dial.
                    current.lastUsed = clock()
                    inFlight.computeIfAbsent(id) { java.util.concurrent.atomic.AtomicInteger() }.incrementAndGet()
                }
                return current
            }
            running.remove(id)
            release(current.node, id)
            current.tunnel.close()
        }
        // Two nodes with one Nebula address would take each other's place at their peers.
        val identity = try {
            engine.node(entity.kind, entity.config)
        } catch (e: Throwable) {
            // Any failure to even name the node is a start failure with a reason to show, not a bare throw.
            val message = "Tunnel \"${entity.name}\" could not start: ${e.message}"
            _problems.value = _problems.value + (id to message)
            throw IOException(message, e)
        }
        claim(identity, id, entity.name)?.let { holder ->
            val held = _names.value[holder.id] ?: holder.name
            val message = "Tunnel \"${entity.name}\" could not start: tunnel \"$held\" is running with this certificate's Nebula address. Running both would drop each other's connections: stop \"$held\" under Tools, VPN tunnels, first."
            _problems.value = _problems.value + (id to message)
            throw IOException(message)
        }
        val states = nodes
        val node = object : TunnelNode {
            override val scratch: File get() = states.scratch(id)
            override fun load(): String = runBlocking(Dispatchers.IO) { states.load(id) }
            override fun save(state: String) = runBlocking(Dispatchers.IO) { states.save(id, state) }
        }
        val tunnel = try {
            engine.start(entity.kind, entity.config, ::systemResolve, node)
        } catch (e: Throwable) {
            release(identity, id)
            val message = "Tunnel \"${entity.name}\" could not start: ${e.message}"
            _problems.value = _problems.value + (id to message)
            throw IOException(message, e)
        }
        _problems.value = _problems.value - id
        val accessHosts = if (TunnelRules.sshOnly(entity.kind)) CloudflareAccessSettings.parse(entity.config)?.hostnames.orEmpty() else emptyList()
        Running(tunnel, fingerprint, entity.name, entity.kind, identity, accessHosts).also {
            it.lastUsed = clock()
            it.startedAt = it.lastUsed
            running[id] = it
            if (claimFlight) {
                inFlight.computeIfAbsent(id) { java.util.concurrent.atomic.AtomicInteger() }.incrementAndGet()
            }
            refresh()
        }
    }

    /** Takes tunnel [id] down, ending every connection through it. */
    fun stop(id: Int) {
        synchronized(lockFor(id)) {
            running.remove(id)?.let {
                release(it.node, id)
                it.tunnel.close()
            }
        }
        _problems.value = _problems.value - id
        refresh()
    }

    fun stopAll() {
        running.keys.toList().forEach(::stop)
    }

    internal fun stopIdle() {
        val now = clock()
        running.entries.toList().forEach { (id, run) ->
            if (run.tunnel.connections == 0 && inFlightCount(id) == 0 && now - run.lastUsed >= IDLE_STOP_MS) {
                synchronized(lockFor(id)) {
                    // Re-read under the lock: a dial may have used (or be using) the tunnel since
                    // the check above, and stopping it then would drop that connection.
                    if (
                        running[id] === run && run.tunnel.connections == 0 && inFlightCount(id) == 0 &&
                        clock() - run.lastUsed >= IDLE_STOP_MS
                    ) {
                        running.remove(id)
                        release(run.node, id)
                        run.tunnel.close()
                    }
                }
            }
        }
        refresh()
    }

    internal fun refresh() {
        _statuses.value = running.mapValues { (_, run) -> status(run) }
        runningCount.value = running.size
    }

    private fun status(run: Running): TunnelStatus {
        val t = run.tunnel
        return TunnelStatus(t.connections, t.lastHandshake, t.bytesIn, t.bytesOut, t.state, t.authUrl, t.addresses, t.problem, t.advice)
    }

    private fun fingerprint(kind: String, config: String): String =
        MessageDigest.getInstance("SHA-256").digest("$kind\n$config".toByteArray())
            .joinToString("") { "%02x".format(it) }

    /**
     * Whether [message] is this manager saying a host's tunnel carries nothing now: it could not
     * start, is not signed in or approved, is not connected yet, its WireGuard peer is not
     * answering ([silentPeer]), or it no longer exists ([TunnelOwner]). A host or share behind
     * such a tunnel is offline because of the tunnel, whatever the host itself is doing.
     */
    fun isTunnelDown(message: String): Boolean = TUNNEL_DOWN.containsMatchIn(message) || TunnelOwner.GONE.containsMatchIn(message)
    private val TUNNEL_DOWN = Regex("""Tunnel "[^"]*" (could not start|is not signed in|is waiting for|is not connected yet|is not answering)""")

    /** WireGuard's REJECT_AFTER_TIME: a peer silent this long has no session left. */
    const val PEER_SILENT_AFTER_S = 180L

    /** How many more times a dial that timed out before a tunnel's first handshake is made ([dialUntilFirstHandshake]). */
    const val FIRST_HANDSHAKE_REDIALS = 2

    /** How long after a tunnel starts its first handshake is waited for ([dialUntilFirstHandshake]). */
    const val FIRST_HANDSHAKE_WINDOW_MS = 60_000L

    /** Kinds whose engine reports when a handshake completed; the others report 0 throughout. */
    private val REPORTS_HANDSHAKES = setOf(TunnelKinds.WIREGUARD, TunnelKinds.TAILSCALE)

    /** A tunnel nothing has used for this long is taken down. */
    const val IDLE_STOP_MS = 5 * 60_000L
    private const val STATUS_EVERY_MS = 5_000L
}

/** Whether the status/idle watcher has anything to watch: only while a tunnel is up. */
internal fun tunnelWatcherHasWork(runningTunnels: Int): Boolean = runningTunnels > 0
