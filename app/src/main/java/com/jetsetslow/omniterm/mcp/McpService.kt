package com.jetsetslow.omniterm.mcp

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.jetsetslow.omniterm.BuildConfig
import com.jetsetslow.omniterm.CrashGuard
import com.jetsetslow.omniterm.MainActivity
import com.jetsetslow.omniterm.R
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.Automation
import com.jetsetslow.omniterm.data.HostCredentials
import com.jetsetslow.omniterm.data.McpCallEntity
import com.jetsetslow.omniterm.data.RunNotify
import com.jetsetslow.omniterm.data.UseOutcome
import com.jetsetslow.omniterm.data.mcp.McpHandler
import com.jetsetslow.omniterm.data.mcp.McpHttpServer
import com.jetsetslow.omniterm.data.mcp.McpSettings
import com.jetsetslow.omniterm.data.mcp.McpTools
import com.jetsetslow.omniterm.data.ssh.JschSshTransport
import com.jetsetslow.omniterm.data.ssh.SshHostKeyTrust
import com.jetsetslow.omniterm.data.ssh.SshTransport
import com.jetsetslow.omniterm.data.ssh.SshTunnelManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** What the server is doing, for the AI assistants screen and the notification. */
data class McpServerState(
    val running: Boolean = false,
    val port: Int? = null,
    /** The host a computer reaches it through, by name, when one is set. */
    val tunnelHost: String? = null,
    val tunnelPort: Int? = null,
    val tunnelUp: Boolean = false,
    /** Why the server or the tunnel is not up, in the user's words. */
    val problem: String? = null,
)

/** The settings the server reads, from the settings table. */
data class McpConfig(
    val enabled: Boolean = false,
    val tokenHash: String? = null,
    val hostIds: Set<Int> = emptySet(),
    val anyCommand: Boolean = false,
    val port: Int = McpSettings.DEFAULT_PORT,
    val tunnelHostId: Int? = null,
    val tunnelPort: Int = McpSettings.DEFAULT_PORT,
    /** Whether a run an assistant starts shows a notification ([RunNotify]). */
    val notify: String = RunNotify.FAILURES,
) {
    companion object {
        fun from(settings: Map<String, String>) = McpConfig(
            enabled = settings[McpSettings.ENABLED] == "true",
            tokenHash = settings[McpSettings.TOKEN_HASH]?.takeIf { it.length == 64 },
            hostIds = Automation.parseServerIds(settings[McpSettings.HOSTS].orEmpty()).toSet(),
            anyCommand = settings[McpSettings.ANY_COMMAND] == "true",
            port = McpSettings.port(settings[McpSettings.PORT]) ?: McpSettings.DEFAULT_PORT,
            tunnelHostId = settings[McpSettings.TUNNEL_HOST]?.toIntOrNull()?.takeIf { it > 0 },
            tunnelPort = McpSettings.port(settings[McpSettings.TUNNEL_PORT]) ?: McpSettings.DEFAULT_PORT,
            notify = RunNotify.of(settings[McpSettings.NOTIFY]),
        )
    }
}

/**
 * The MCP server, while the user has it on: listening on this phone's loopback address, and, when
 * the user picked a host, reachable from that host's own loopback address through a reverse SSH
 * tunnel OmniTerm keeps open. The ongoing notification says it is on and turns it off.
 */
class McpService : Service() {
    companion object {
        private const val TAG = "OmniTermMcp"
        private const val CHANNEL = "mcp_server"
        private const val NOTIFICATION_ID = 7_101
        const val ACTION_STOP = "com.jetsetslow.omniterm.action.MCP_STOP"
        /** The tunnel's id in [SshTunnelManager]: negative, so no saved port forward can share it. */
        const val TUNNEL_ID = -47_821
        private const val TUNNEL_RETRY_MS = 30_000L
        private const val LISTEN_RETRY_MIN_MS = 1_000L
        private const val LISTEN_RETRY_MAX_MS = 30_000L
        /** At most one refused request is recorded per this, so a flood cannot churn the record. */
        private const val REFUSED_RECORD_GAP_MS = 5_000L

        private val _state = MutableStateFlow(McpServerState())
        val state: StateFlow<McpServerState> = _state

        fun start(context: Context) {
            ContextCompat.startForegroundService(context, Intent(context, McpService::class.java))
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, McpService::class.java))
        }
    }

    private val scope = CrashGuard.scope("MCP server", Dispatchers.IO)
    private lateinit var repository: AppRepository
    private val transport: SshTransport = JschSshTransport()
    @Volatile private var config = McpConfig()
    private var server: McpHttpServer? = null

    /**
     * Every server created and not yet closed. [listen] creates a fresh server per bind and
     * only the newest was retained, so its predecessors' connection scopes leaked (one per
     * retry/port change) and a call awaiting approval on an old server could still execute
     * after a rebind or turn-off. Rebinding now closes the previous server fully (see
     * [listen]) and drops it here; this set is what remains to close in [onDestroy].
     */
    private val liveServers = mutableSetOf<McpHttpServer>()

    /** How many created servers are still live; internal so lifecycle tests can count them. */
    internal val liveServerCount: Int get() = synchronized(liveServers) { liveServers.size }

    private var watching: Job? = null
    private var tunnelJob: Job? = null

    /** The bind-retry loop's job, if it was started; internal so a test can await its end. */
    internal var listenRetryJob: Job? = null

    /**
     * Test seam: awaited in the listen-retry loop after each backoff wait, before its
     * recheck. A test holds it there to prove the recheck runs while a connection to the
     * healthy server is held open.
     */
    internal var listenRetryGate: suspend () -> Unit = {}

    /**
     * Test seam: awaited by the settings collector after a bind returns, before its result
     * is recorded in [listenFailed]. A test holds it there to prove the retry loop cannot
     * rebind the server that bind just made healthy while the result is still unrecorded.
     */
    internal var listenSettledGate: suspend () -> Unit = {}

    /**
     * Serialises [listen]: the settings collector and the bind-retry loop both bind, and two
     * binds racing (a settings change landing while a backoff retry fires) could each close the
     * other's predecessor, register two live servers, and publish whichever state landed last.
     */
    private val listenMutex = Mutex()

    /** Whether the last bind failed (port in use); the retry loop below keeps trying. */
    @Volatile private var listenFailed = false

    /**
     * Set first in [onDestroy]: a bind still completing cannot publish a running state (or
     * leave a live server registered) after the service is gone.
     */
    @Volatile private var destroyed = false
    @Volatile private var lastRefusedRecord = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        repository = AppRepository(AppDatabase.getDatabase(applicationContext))
        com.jetsetslow.omniterm.data.tunnel.TunnelManager.follow(applicationContext)
        SshHostKeyTrust.init(applicationContext)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // A sticky restart after process death comes from the background, where Android may refuse
        // a foreground start: the server then stays off until the app is opened, never a crash loop.
        try {
            startInForeground(McpServerState())
        } catch (refused: Exception) {
            android.util.Log.w(TAG, "MCP server could not enter the foreground", refused)
            stopSelf()
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_STOP) {
            scope.launch {
                repository.insertSetting(McpSettings.ENABLED, "false")
                stopSelf()
            }
            return START_NOT_STICKY
        }
        if (watching == null) watching = watchSettings()
        // Sticky: after process death the settings are read again (the watcher stops the
        // service when MCP is off), so an enabled server comes back and a disabled one
        // never turns on by the restart alone.
        return START_STICKY
    }

    /** Follows the settings: a new token or host list applies at once, a new port or tunnel restarts. */
    private fun watchSettings(): Job = scope.launch {
        var applied: McpConfig? = null
        repository.settingsFlow
            .map { rows -> McpConfig.from(rows.associate { it.key to it.value }) }
            .distinctUntilChanged()
            .collect { next ->
                config = next
                if (!next.enabled) {
                    stopSelf()
                    return@collect
                }
                val previous = applied
                applied = next
                // A failed bind (the port was in use) is retried on a backoff loop below (and on
                // the next settings change), when the port may have freed, instead of waiting
                // for a port change or a restart: distinctUntilChanged alone meant a freed port
                // was never retried while the settings stood still.
                if (previous == null || next.port != previous.port || listenFailed) {
                    val bound = listen(next)
                    listenSettledGate()
                    listenFailed = !bound
                }
                if (listenFailed) scheduleListenRetry()
                if (previous == null || next.port != previous.port ||
                    next.tunnelHostId != previous.tunnelHostId || next.tunnelPort != previous.tunnelPort
                ) {
                    keepTunnel(next)
                }
            }
    }

    /**
     * Retries a failed bind with exponential backoff (1s doubling to 30s) while the server is
     * enabled, so a port freed by whatever held it is picked up without any settings change.
     * Stops when a bind succeeds, when the settings turn the server off (the collector then
     * stops the service), or with the service scope. One loop at a time, however often the
     * collector notices the failure.
     */
    private fun scheduleListenRetry() {
        if (listenRetryJob?.isActive == true) return
        listenRetryJob = scope.launch {
            var backoffMs = LISTEN_RETRY_MIN_MS
            while (isActive && listenFailed) {
                delay(backoffMs)
                backoffMs = (backoffMs * 2).coerceAtMost(LISTEN_RETRY_MAX_MS)
                if (!config.enabled) break
                listenRetryGate()
                // Rechecked after the wait, not only at the loop top: a settings change during
                // the backoff may already have bound successfully (the collector clears
                // listenFailed), and listening again would close that healthy server.
                if (!listenFailed) break
                listenFailed = !listen(config)
            }
        }
    }

    /**
     * Listens on [next]'s port; true when it bound, false when the port stayed in use.
     *
     * The previous server is closed in full, not merely stopped: stop() leaves its
     * connection scope alive, so a call awaiting approval on the old port would still
     * execute when answered after the port changed, the server was retried, or it was
     * turned off — and each such rebind leaked that scope. Closing cancels the old
     * scope: in-flight calls on the replaced server die with it, approvals pending on
     * it included. That is the intent of changing the port or toggling the server off;
     * (token/host revalidation at execution stays as the backstop for calls that
     * somehow outlive it). Same-instance restart keeps stop()-only semantics in
     * [McpHttpServer.start] for callers that reuse one server.
     */
    private suspend fun listen(next: McpConfig): Boolean = listenMutex.withLock {
        if (destroyed) return@withLock false
        // A live server already on this port (a settings change landed while the retry loop
        // was waking, or the reverse) is kept: rebinding would drop its connections for nothing.
        if (server?.port == next.port) return@withLock true
        server?.let { previous ->
            previous.close()
            synchronized(liveServers) { liveServers.remove(previous) }
        }
        server = null
        val fresh = McpHttpServer(
            // Fresh from the database for every request (AppMcpBackend re-reads the settings
            // table), not this service's cached config: a token rotated or revoked in the
            // database must refuse at dispatch — reads included — before the settings
            // collector happens to advance the cache.
            tokenHash = { backend.currentTokenHash() },
            handler = { body, headers -> handler.handle(body, headers) },
            onRefused = ::recordRefused,
            onError = { Log.w(TAG, "An MCP request failed inside OmniTerm", it) },
        )
        synchronized(liveServers) { liveServers.add(fresh) }
        server = fresh
        try {
            val port = fresh.start(next.port)
            if (destroyed) {
                // Destroyed while this bind was completing: nothing live, nothing published.
                runCatching { fresh.close() }
                synchronized(liveServers) { liveServers.remove(fresh) }
                if (server === fresh) server = null
                return@withLock false
            }
            publish(_state.value.copy(running = true, port = port, problem = null))
            true
        } catch (e: CancellationException) {
            // Cancelled mid-bind: this instance is not live whatever it half-bound.
            runCatching { fresh.close() }
            synchronized(liveServers) { liveServers.remove(fresh) }
            if (server === fresh) server = null
            throw e
        } catch (e: Exception) {
            // A failed bind's instance is closed and deregistered at once, not left in
            // liveServers for the next bind (or onDestroy) to trip over: while the retry
            // backs off, no server is live and none is claimed to be.
            runCatching { fresh.close() }
            synchronized(liveServers) { liveServers.remove(fresh) }
            if (server === fresh) server = null
            publish(_state.value.copy(running = false, port = null, problem = getString(R.string.mcp_port_busy, next.port)))
            false
        }
    }

    /** Keeps the reverse tunnel up while a host is picked, retrying when it drops. */
    private fun keepTunnel(next: McpConfig) {
        tunnelJob?.cancel()
        SshTunnelManager.stop(TUNNEL_ID)
        val hostId = next.tunnelHostId
        if (hostId == null) {
            tunnelJob = null
            publish(_state.value.copy(tunnelHost = null, tunnelPort = null, tunnelUp = false))
            return
        }
        tunnelJob = scope.launch {
            while (true) {
                val srv = repository.getServerById(hostId)
                if (srv == null) {
                    publish(_state.value.copy(tunnelHost = null, tunnelUp = false, problem = getString(R.string.mcp_tunnel_host_gone)))
                    return@launch
                }
                if (!SshTunnelManager.isActive(TUNNEL_ID)) {
                    publish(_state.value.copy(tunnelHost = srv.name, tunnelPort = next.tunnelPort, tunnelUp = false))
                    try {
                        val creds = HostCredentials.build(repository, srv, posixShell = false)
                        SshTunnelManager.start(TUNNEL_ID, creds, "remote", "127.0.0.1", next.tunnelPort, "127.0.0.1", next.port)
                        publish(_state.value.copy(tunnelHost = srv.name, tunnelPort = next.tunnelPort, tunnelUp = true, problem = null))
                    } catch (e: Exception) {
                        if (e is CancellationException) throw e
                        publish(
                            _state.value.copy(
                                tunnelHost = srv.name, tunnelUp = false,
                                problem = getString(R.string.mcp_tunnel_failed, srv.name, e.message.orEmpty().take(160)),
                            ),
                        )
                    }
                }
                delay(TUNNEL_RETRY_MS)
            }
        }
    }

    private val handler by lazy {
        McpHandler(
            serverName = "omniterm",
            serverTitle = "OmniTerm",
            serverVersion = BuildConfig.VERSION_NAME,
            instructions = getString(R.string.mcp_server_instructions),
            tools = { McpTools(backend).all() },
            onCall = { caller, tool, result ->
                repository.recordMcpCall(
                    McpCallEntity(
                        at = System.currentTimeMillis(),
                        client = caller.clientName,
                        tool = tool,
                        outcome = when {
                            result.refused -> UseOutcome.REFUSED
                            result.isError -> UseOutcome.FAILED
                            else -> UseOutcome.OK
                        },
                        detail = (result.detail ?: result.text.lineSequence().firstOrNull().orEmpty()).take(Automation.USE_DETAIL_CHARS),
                        runKey = result.runKey,
                    ),
                )
            },
        )
    }

    private fun recordRefused(status: Int) {
        val now = System.currentTimeMillis()
        if (now - lastRefusedRecord < REFUSED_RECORD_GAP_MS) return
        lastRefusedRecord = now
        scope.launch {
            repository.recordMcpCall(
                McpCallEntity(
                    at = now, client = "", tool = "", outcome = UseOutcome.REFUSED,
                    detail = getString(if (status == 401) R.string.mcp_refused_token else R.string.mcp_refused_origin),
                ),
            )
        }
    }

    private val backend by lazy { AppMcpBackend(applicationContext, repository, transport) { config } }

    private fun publish(next: McpServerState) {
        // Never resurrect a state after destroy: a bind or tunnel result landing late must
        // not bring the shared state (or its notification) back to life.
        if (destroyed) return
        _state.value = next
        if (next.running || next.problem != null) {
            runCatching { getSystemService(NotificationManager::class.java)?.notify(NOTIFICATION_ID, notification(next)) }
        }
    }

    private fun startInForeground(state: McpServerState) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(CHANNEL, getString(R.string.mcp_server_channel), NotificationManager.IMPORTANCE_LOW),
            )
        }
        val n = notification(state)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        } else {
            startForeground(NOTIFICATION_ID, n)
        }
    }

    private fun notification(state: McpServerState): Notification {
        val open = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val stop = PendingIntent.getService(
            this, 1, Intent(this, McpService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val text = when {
            state.problem != null -> state.problem
            state.tunnelHost != null && state.tunnelUp -> getString(R.string.mcp_notification_via, state.tunnelHost, state.tunnelPort ?: 0)
            state.port != null -> getString(R.string.mcp_notification_local, state.port)
            else -> getString(R.string.mcp_notification_starting)
        }
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_omniterm)
            .setContentTitle(getString(R.string.mcp_notification_title))
            .setContentText(text)
            .setContentIntent(open)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setOngoing(true)
            .addAction(0, getString(R.string.mcp_turn_off), stop)
            .build()
    }

    override fun onDestroy() {
        destroyed = true
        McpApprovals.denyAll()
        listenRetryJob?.cancel()
        listenRetryJob = null
        // The scope goes first, so a bind still completing is cancelled (and [listen]'s
        // destroyed check keeps it from publishing) before the servers are closed; the
        // close below still runs in full, so no accepted connection outlives the service.
        scope.cancel()
        synchronized(liveServers) {
            liveServers.forEach { runCatching { it.close() } }
            liveServers.clear()
        }
        server = null
        SshTunnelManager.stop(TUNNEL_ID)
        _state.value = McpServerState()
        super.onDestroy()
    }
}
