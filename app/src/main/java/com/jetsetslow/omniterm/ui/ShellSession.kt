package com.jetsetslow.omniterm.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.data.term.TerminalEmulator
import com.jetsetslow.omniterm.data.term.TerminalSnapshot
import com.jetsetslow.omniterm.data.ssh.SshCredentials
import com.jetsetslow.omniterm.data.ssh.TerminalSession as SshSession
import com.jetsetslow.omniterm.data.tunnel.LiveRoutes
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlin.random.Random
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

private val TmuxNameAdjectives = listOf(
    "bouncy", "brisk", "cheery", "cozy", "curious", "dapper", "fizzy", "jolly",
    "mellow", "peppy", "plucky", "quirky", "snappy", "sparkly", "sunny", "zippy",
)

private val TmuxNameNouns = listOf(
    "bagel", "banjo", "biscuit", "bubble", "button", "cactus", "cupcake", "doorknob",
    "fountain", "gadget", "lantern", "muffin", "noodle", "pancake", "pickle", "teacup",
)

private val TmuxNameEndings = listOf(
    "orbit", "parade", "signal", "sprinkle", "sunrise", "tango", "waffle", "whistle",
    "wiggle", "window", "wizard", "zipper", "marshmallow", "moonbeam", "popcorn", "rainbow",
)

internal fun generateTmuxSessionName(random: Random? = null): String {
    val wordsRandom = random ?: Random.Default
    val tokenBytes = ByteArray(16).also { bytes ->
        if (random == null) UUID.randomUUID().let { uuid ->
            for (index in 0 until 8) bytes[index] = (uuid.mostSignificantBits ushr (index * 8)).toByte()
            for (index in 0 until 8) bytes[index + 8] = (uuid.leastSignificantBits ushr (index * 8)).toByte()
        } else {
            random.nextBytes(bytes)
        }
    }
    // Encode each nibble as a-p: shell-safe letters only while retaining 128 bits of entropy.
    val token = buildString(32) {
        tokenBytes.forEach { byte ->
            append('a' + ((byte.toInt() ushr 4) and 0x0f))
            append('a' + (byte.toInt() and 0x0f))
        }
    }
    return "omniterm-" + listOf(
        TmuxNameAdjectives[wordsRandom.nextInt(TmuxNameAdjectives.size)],
        TmuxNameNouns[wordsRandom.nextInt(TmuxNameNouns.size)],
        TmuxNameEndings[wordsRandom.nextInt(TmuxNameEndings.size)],
        token,
    ).joinToString("-")
}

internal fun generateUniqueTmuxSessionName(
    existingNames: Set<String>,
    random: Random = Random.Default,
): String {
    repeat(128) {
        val candidate = generateTmuxSessionName(random)
        if (candidate !in existingNames) return candidate
    }
    // The phrase space is intentionally friendly and finite. This fallback remains number-free and
    // shell-safe while making an in-practice collision impossible if a host has many saved sessions.
    val letters = UUID.randomUUID().toString().filter { it in 'a'..'f' }.take(16).ifBlank { "fallback" }
    return "omniterm-session-$letters"
}

internal fun displayTmuxSessionName(tmuxName: String): String =
    tmuxName.removePrefix("omniterm-")
        .replace(Regex("-[a-p]{32}$"), "")
        .replace('-', ' ')

/** The rows a terminal pane shows: where it starts, how many, and whether it follows new output. */
data class TerminalViewport(val firstRow: Int = 0, val rowCount: Int = 24, val followTail: Boolean = true)

/**
 * Start the single newest-wins PTY resize consumer.
 *
 * Kept outside Android/ViewModel code so the ordering guarantee can be exercised by a plain JVM
 * test on every development host, including Linux ARM64 machines where Robolectric cannot load its
 * native runtime.
 */
internal fun CoroutineScope.launchTerminalResizeConsumer(
    channel: Channel<Pair<Int, Int>>,
    dispatcher: CoroutineDispatcher = Dispatchers.IO,
    resize: suspend (cols: Int, rows: Int) -> Unit,
): Job = launch(dispatcher) {
    for ((cols, rows) in channel) {
        try {
            resize(cols, rows)
        } catch (_: Exception) {
            // A failed resize must not kill the consumer; a later layout update can still recover.
        }
    }
}

/** Which range the copy dialog is showing (in place of comparing translated title strings). */
enum class CopyDialogKind { Visible, Full }

/** What a terminal session runs over, as its header names it. */
enum class TerminalTransport(val label: String) { Ssh("SSH"), Telnet("Telnet"), Serial("USB serial"), Kubernetes("Kubernetes") }

/**
 * Represents an active, background-capable SSH terminal session in the app.
 * Each session has its own emulator, IO channels, and coroutine jobs.
 */
class ShellSession(
    val serverId: Int,
    serverName: String,
    session: SshSession,
    val emulator: TerminalEmulator,
    val id: String = UUID.randomUUID().toString(),
) {
    /** The host's name as shown on this session's tab and picker card; follows a rename. */
    var serverName by mutableStateOf(serverName)
    // The live SSH channel. Swapped out by auto-reconnect, so it's a var (not val).
    var session: SshSession = session
    /** Coordinates reconnect ownership transfer with user/lifecycle cleanup. */
    val sessionOwnershipLock = Any()
    var terminalScreen by mutableStateOf(TerminalSnapshot.EMPTY)
    val snapshotGeneration = AtomicLong(0)
    var publishedSnapshotGeneration: Long = 0
    /**
     * The rows the pane shows. The screen writes it on Main and every publish reads it on a
     * background thread, so it is replaced whole and read once: a publish never pairs a new first
     * row with an old row count or follow flag, which scrambled the rows shown while scrolling.
     */
    val viewport = AtomicReference(TerminalViewport())
    val viewportFirstRow: Int get() = viewport.get().firstRow
    val viewportRowCount: Int get() = viewport.get().rowCount
    val followTail: Boolean get() = viewport.get().followTail
    /**
     * PTY grid this session is currently rendered at. Tracked per-session (not globally) so split
     * panes can each own their own dimensions — a side-by-side pane is narrower than a full-screen
     * one, and each must resize its remote PTY independently. Seeded to the connect-time size.
     */
    var termCols: Int = 80
    var termRows: Int = 24
    /** Invalidates a side-channel history capture whenever either local grid dimension changes. */
    val terminalGeometryGeneration = AtomicLong(0)
    /**
     * True when THIS session (running in tmux) has been scrolled up into copy-mode, so its pane
     * should show a jump-to-bottom control. Per-session so one split pane scrolling back doesn't
     * arm the control on the other. Mirrors the old global terminalTmuxScrolledBack flag.
     */
    var tmuxScrolledBack by mutableStateOf(false)
    /**
     * Key-bar Ctrl/Alt/Shift state and the input lock on this terminal. Kept per session: armed on
     * one host and carried to another, the next key there would become, say, Ctrl+C on a machine
     * the user never
     * meant it for. Switching back finds them as they were left.
     */
    var inputLocked by mutableStateOf(false)
    /**
     * Key-bar Ctrl/Alt/Shift state on this terminal: each modifier is off, armed for the next
     * keypress, or latched across keypresses (double-tapped). One immutable value replaced
     * wholesale so the key bar recomposes on any change.
     */
    var keyModifiers by mutableStateOf(TerminalKeyModifiers())
    /** Incremented by terminal chrome to ask this pane to open its session options. */
    var terminalOptionsRequestGeneration by mutableStateOf(0L)
    /** The find bar's text while it is open on this terminal; null while it is closed. */
    var findQuery by mutableStateOf<String?>(null)
    /**
     * Copy-dialog state, held here rather than in the pane's composition so rotation (or the
     * Activity being recreated) does not vanish a dialog the user has open — the session object
     * outlives the composition in TerminalSessionManager. Null kind = dialog closed.
     */
    var copyOptionsOpen by mutableStateOf(false)
    var copyDialogKind by mutableStateOf<CopyDialogKind?>(null)
    var copyDialogText by mutableStateOf("")
    var copyCaptureBusy by mutableStateOf(false)
    /** The in-flight full-buffer capture, session-scoped (round-2 N11): survives pane recreation. */
    var copyCaptureJob: Job? = null
    /** Why the last full-buffer capture failed, shown where the capture was asked for. */
    var copyCaptureError by mutableStateOf<String?>(null)
    /** A tmux-buffer / host-clipboard fetch or send is in flight for this session. */
    var remoteClipboardBusy by mutableStateOf(false)
    /** The in-flight remote-clipboard job, session-scoped like [copyCaptureJob]. */
    var remoteClipboardJob: Job? = null
    /** Why the last tmux-buffer / host-clipboard action failed, shown in the terminal options. */
    var remoteClipboardError by mutableStateOf<String?>(null)
    /** What [findQuery] found here, and which match is current. */
    val find = TerminalFindState()
    /**
     * True when output has arrived since the last tmux history re-sync, meaning local scrollback
     * may be missing rows the user never had on screen (tmux collapses fast output into a repaint
     * for attached clients instead of streaming every line). Checked when the user scrolls off the
     * tail; cleared by the re-sync. Only meaningful for persistent (tmux) sessions.
     */
    @Volatile var scrollbackDirty: Boolean = false
    /** Atomically excludes overlapping capture-pane re-syncs for this session. */
    val scrollbackSyncMutex = Mutex()
    /**
     * Short-lived cache of the pane's `#{alternate_on}` state (a full-screen TUI owns the pane),
     * so touch-scroll routing doesn't need a side-channel round trip on every gesture. Only used
     * for regular-attach persistent sessions — control mode and raw PTYs read the emulator's own
     * alternate-screen state, which is authoritative there.
     */
    @Volatile var paneAltActive: Boolean = false
    @Volatile var paneAltCheckedAtMs: Long = 0L
    /**
     * From the same answer: the pane's foreground program is itself a multiplexer (GNU screen,
     * tmux, zellij). A drag there pages nothing: PageUp/PageDown reached the shell inside it,
     * where bash recalled history (OmniTerm's own tmux bootstrap line showed up at the prompt).
     */
    @Volatile var paneNestedMultiplexer: Boolean = false

    /**
     * Net wheel-up ticks OmniTerm's own drags sent this tmux pane (with tmux's `mouse on`, the
     * first one puts the pane in copy-mode, where typed letters are copy-mode commands). The
     * next typed input first sends as many wheel-down ticks, at [tmuxWheelCol]/[tmuxWheelRow] in
     * the same encoding, which scroll tmux's `copy-mode -e` back to the bottom and out of it.
     * Zero for copy-mode the user entered themselves (prefix [), which is left alone.
     */
    @Volatile var tmuxWheelUpNet: Int = 0
    @Volatile var tmuxWheelCol: Int = 1
    @Volatile var tmuxWheelRow: Int = 1
    @Volatile var tmuxWheelSgr: Boolean = true
    /** Initial large tmux-history hydration; session-owned so closing never leaves parser work behind. */
    var historyHydrationJob: Job? = null

    // ── tmux control mode (experimental) ──
    /**
     * True when this persistent session attached with `tmux -C`: the channel carries the tmux
     * control protocol instead of rendered ANSI. Output is routed through a TmuxControlParser,
     * input is encoded as `send-keys -H` commands, and the client must paint the initial screen
     * itself (control mode never repaints). Decided at connect time from the app setting.
     */
    var controlMode: Boolean = false
    /** Active pane id ("%0") that %output events are routed from and input is sent to. */
    @Volatile var activePaneId: String? = null
    /** Input stays queued until initial history/screen seeding has completed. */
    @Volatile var controlReady: Boolean = false
    @Volatile var controlInitFailed: Boolean = false
    /** Input typed before the pane id was resolved; flushed by the control-mode init. */
    val pendingControlInput = ArrayList<ByteArray>()
    var pendingControlInputBytes: Int = 0
    var controlInputOverflowWarned: Boolean = false
    /** The init-failure red line was re-posted for typed input in this failure episode. */
    var controlInitFailureWarned: Boolean = false
    /** The ready-but-no-pane red line was posted for typed input in this episode. */
    var controlNoPaneWarned: Boolean = false
    /** Initialisation is session-owned so reconnect/close can cancel an obsolete generation. */
    var controlInitJob: Job? = null
    var controlPaneRefreshJob: Job? = null
    var controlAttached: CompletableDeferred<Unit> = CompletableDeferred()
    val controlReplyLock = Any()
    var controlRepliesSeen: Long = 0
    var controlReplyBaseline: Long = 0
    var controlCommandsEnqueued: Long = 0
    var controlReplySignal: Channel<Unit> = Channel(Channel.CONFLATED)
    val controlReplyErrors = HashMap<Long, String>()
    val controlAwaitedOrdinals = HashSet<Long>()
    val controlPaneChangeRevision = AtomicLong(0)
    @Volatile var controlExitSeen: Boolean = false
    @Volatile var controlExitReason: String? = null
    var terminalInputQueue: TerminalInputQueue? = null
    var pasteFeedback by mutableStateOf<TerminalPasteFeedback?>(null)
    var terminalInputOverflowWarned: Boolean = false
    var terminalInputJob: Job? = null
    var terminalOutputJob: Job? = null
    /** Periodic dead-pane watch for a persistent session; see AppViewModel.endTmuxSessionIfPaneDead. */
    var tmuxDeadPaneWatchJob: Job? = null
    /**
     * Latest desired remote PTY size, conflated to newest-wins. A split-layout flip or IME
     * show/hide fires several resizes in one burst; sending each from its own coroutine let the
     * window-change packets land on the wire OUT OF ORDER, leaving the remote (and tmux's repaint)
     * at a stale size that no longer matches the local grid — the "garbled text after
     * stacking/rotating" failure. One consumer draining a conflated channel guarantees the last
     * size sent is the last size requested.
     */
    val resizeChannel = Channel<Pair<Int, Int>>(Channel.CONFLATED)
    /** Single consumer of [resizeChannel]; lazily started, cancelled with the session. */
    var resizeJob: Job? = null
    private val connectedState = mutableStateOf(true)
    var isConnected: Boolean
        get() = connectedState.value
        set(value) {
            connectedState.value = value
            publishRoute()
        }

    /** The one keep-alive rule: connected or reconnecting sessions keep the service alive. */
    val keepAliveEligible: Boolean get() = isConnected || reconnecting

    private val routeState = mutableStateOf<Int?>(null)

    /**
     * The VPN tunnel this session's connection went through when it was made, or null: directly.
     * Set once a connection is up (a reconnect sets it again, as its route may differ on another
     * network); [LiveRoutes] holds it while the session is connected, for the tunnel badge.
     */
    var routeTunnelId: Int?
        get() = routeState.value
        set(value) {
            routeState.value = value
            publishRoute()
        }

    private fun publishRoute() {
        val use = LiveRoutes.terminal(id)
        val host = LiveRoutes.host(serverId)
        if (connectedState.value) LiveRoutes.record(host, use, routeState.value) else LiveRoutes.drop(host, use)
    }
    var disconnectError by mutableStateOf<String?>(null)
    /**
     * The status the remote shell exited with, once it has. The session then stays listed with its
     * scrollback until the user dismisses it; nothing reconnects it.
     */
    var endedExitStatus by mutableStateOf<Int?>(null)

    /**
     * When this shell was first opened, for the session-age shown in the switcher. Survives
     * reconnects (the shell is the same one), and for a resumed tmux session it is back-dated to
     * the persisted [com.jetsetslow.omniterm.data.PersistentSessionEntity.createdAt] so the age
     * reflects the tmux session's real lifetime, not the moment we re-attached to it.
     */
    var startedAtMs: Long = System.currentTimeMillis()

    /**
     * When this shell was last sent to the background, or null while it is the foreground session.
     * Reset on every background/attach cycle, so it answers "how long has this been sitting idle
     * since I last looked at it?" rather than [startedAtMs]'s "how old is this session?".
     */
    var backgroundedAtMs by mutableStateOf<Long?>(null)

    /** What this session runs over. Only SSH sessions have credentials, files, tmux and reconnection. */
    var transport: TerminalTransport = TerminalTransport.Ssh

    /**
     * The connection as the header shows it when it is not a saved host: a Quick connect, Telnet
     * or USB serial session. Null for a saved host, which the header finds by [serverId].
     */
    var unsavedHost: ServerEntity? = null

    /** Why a Telnet or serial session ended, shown in place of an exit status. */
    var endedBecause by mutableStateOf<String?>(null)

    // ── Auto-reconnect / persistent-session state ──
    // Credentials + last known PTY size are kept so a dropped session can be reopened without the UI.
    var creds: SshCredentials? = null
    // Written on Main by a resize, read by the reconnect loop on IO.
    @Volatile var lastCols: Int = 80
    @Volatile var lastRows: Int = 24

    // ── Endpoint this shell actually connected to (round-2 N1) ──
    // Stamped when a channel is adopted. An address edit or a reconnect that would point this
    // shell at a different host:port than the one it established on must not silently reuse the
    // shell (its tmux name, scrollback and credentials) against the new machine.
    @Volatile var connectedEndpointHost: String? = null
    @Volatile var connectedEndpointPort: Int? = null

    fun noteConnectedEndpoint(creds: SshCredentials) {
        connectedEndpointHost = creds.host
        connectedEndpointPort = creds.port
    }

    // ── Pointer/mouse drag state (round-2 N6–N8) ──
    // Owned here, not in the pane's composition, so a lock, a reconnect adoption
    // (wireSessionIo) or a cleanup can release/reset it even when no gesture is in flight.
    // [mouseHeldButton] is the SGR button code (0 left, 1 middle, 2 right) of the press that
    // is down; [mouseLastCol]/[mouseLastRow] remember where it went down so a lock engaged
    // with no further pointer event can still release it at that cell.
    @Volatile var mouseButtonDown: Boolean = false
    @Volatile var mouseHeldButton: Int = 0
    @Volatile var mouseLastCol: Int = 1
    @Volatile var mouseLastRow: Int = 1
    /** Pack of the last motion actually dispatched, for same-cell dedup; MIN_VALUE = none. */
    @Volatile var mouseLastMotionKey: Long = Long.MIN_VALUE
    /** Latest undispatched motion awaiting the coalesced dispatch (see terminalMouseMotionFor). */
    @Volatile internal var mousePendingMotion: MouseMotionDispatch? = null
    @Volatile var mouseMotionScheduled: Boolean = false
    /**
     * Transport generation for mouse dispatch (piecemeal N4): incremented by [resetMouseState]
     * on every adoption/cleanup, and stamped onto pending motions. A flush whose generation
     * no longer matches belongs to the previous channel and is dropped — never sent on the new
     * transport. Guarded, with all other mouse state, by `synchronized(session)` discipline:
     * every read-modify-write of this cluster happens under that lock (tracker reads of the
     * @Volatile scalars are snapshots the VM rechecks under the lock before acting).
     */
    @Volatile internal var mouseGeneration: Long = 0

    /** Forget button/dedup state without sending anything (reconnect adoption, cleanup). */
    fun resetMouseState() {
        synchronized(this) {
            mouseButtonDown = false
            mouseHeldButton = 0
            mouseLastMotionKey = Long.MIN_VALUE
            mousePendingMotion = null
            mouseMotionScheduled = false
            mouseGeneration++
        }
    }

    /**
     * Takes [emulator]'s grid as this session's own size, the one its channel was opened with. The
     * screen's size can change while a connection is being made, so the size it has now is not
     * necessarily the size the emulator and the remote got.
     */
    fun matchGridTo(emulator: TerminalEmulator) {
        termCols = emulator.cols
        termRows = emulator.rows
        lastCols = emulator.cols
        lastRows = emulator.rows
    }
    /** True ⇒ relaunch inside tmux on connect so the session survives drops (re-attached on reconnect). */
    var persistent: Boolean = false
    /**
     * Unique tmux session name for THIS shell, so multiple persistent sessions to the same host each
     * re-attach their own session rather than colliding on one shared name. Observable, like
     * [serverName]: the header and picker read it during composition, so a host-side rename must
     * repaint them rather than leaving a stale label until the next output.
     */
    var tmuxName: String by mutableStateOf(generateTmuxSessionName())
    /**
     * The tmux session was already running on the host and the user attached to it by its own
     * name; its options are left alone (see [com.jetsetslow.omniterm.data.PersistentSessionEntity.adopted]).
     */
    var adopted: Boolean = false
    /** Reconnect coroutine in flight (backoff retry loop); cancelled on manual disconnect. */
    var reconnectJob: Job? = null
    /** True while the auto-reconnect backoff loop is running (drives the "Reconnecting…" UI). */
    var reconnecting by mutableStateOf(false)
    /** A confirmed missing remote tmux must not be re-created by reconnect bookkeeping. */
    var tmuxSessionMissing by mutableStateOf(false)
    /** Set true by a user-initiated disconnect so the drop handler doesn't try to auto-reconnect. */
    var userClosed: Boolean = false
}

enum class TerminalWriteOutcome { ACCEPTED, UNCERTAIN }

/** One pointer-motion dispatch awaiting coalescing (round-2 N8): where, which button, held or hover. */
internal data class MouseMotionDispatch(
    val col: Int,
    val row: Int,
    val button: Int,
    val pressed: Boolean,
    val sgrEncoding: Boolean,
    /** Transport generation the motion was coalesced under; stale on adoption (piecemeal N4). */
    val generation: Long = 0,
)

/** Packs a mouse dispatch identity for dedup: same (cell, button, pressed, motion) = same key. */
internal fun mouseDispatchKey(col: Int, row: Int, button: Int, pressed: Boolean, motion: Boolean): Long =
    (if (motion) 1L shl 62 else 0L) or
        (if (pressed) 1L shl 61 else 0L) or
        ((button.coerceIn(0, 127).toLong()) shl 54) or
        ((col.coerceIn(0, 8191).toLong()) shl 41) or
        row.coerceIn(0, 8191).toLong()

/**
 * Non-blocking, byte-budgeted wire queue. The channel itself is unlimited so a UI caller never
 * blocks on SSH, while [queuedBytes] provides the real memory bound.
 */
class TerminalInputQueue {
    val channel = Channel<ByteArray>(Channel.UNLIMITED)
    var queuedBytes: Int = 0
        private set
    var closed: Boolean = false
        private set
    private val receipts = java.util.IdentityHashMap<ByteArray, CompletableDeferred<TerminalWriteOutcome>>()
    private var inFlight: ByteArray? = null

    /** Reserve a whole logical input and register its final-chunk receipt under one monitor. */
    fun enqueueBatch(
        chunks: List<ByteArray>,
        maxBytes: Int,
        receipt: CompletableDeferred<TerminalWriteOutcome>? = null,
    ): Boolean = synchronized(this) {
        val total = chunks.sumOf { it.size.toLong() }
        if (closed || total > Int.MAX_VALUE || queuedBytes.toLong() + total > maxBytes) return false
        if (chunks.isEmpty()) {
            receipt?.complete(TerminalWriteOutcome.ACCEPTED)
            return true
        }
        // Channels are unlimited and closed only under this monitor: reserve all, or send none.
        queuedBytes += total.toInt()
        if (receipt != null) receipts[chunks.last()] = receipt
        for (chunk in chunks) check(channel.trySend(chunk).isSuccess)
        true
    }

    /** A close between dequeue and this boundary must prevent a new old-channel write. */
    fun beginWrite(bytes: ByteArray): Boolean = synchronized(this) {
        if (closed) return false
        check(inFlight == null) { "Terminal input has more than one wire consumer" }
        queuedBytes = (queuedBytes - bytes.size).coerceAtLeast(0)
        inFlight = bytes
        true
    }

    /** Called immediately after the actual transport result; never inspect later EOF here. */
    fun finishWrite(bytes: ByteArray, outcome: TerminalWriteOutcome) {
        val receipt = synchronized(this) {
            check(inFlight === bytes) { "Terminal write completed a different chunk" }
            inFlight = null
            receipts.remove(bytes)
        }
        receipt?.complete(outcome)
    }

    /** Reject buffered work while allowing an already-started write to report its real result. */
    fun close() {
        val rejected = synchronized(this) {
            closed = true
            channel.cancel()
            queuedBytes = 0
            val pending = receipts.keys.filter { it !== inFlight }
            pending.mapNotNull { receipts.remove(it) }
        }
        rejected.forEach { it.complete(TerminalWriteOutcome.UNCERTAIN) }
    }

    /** Worker finally: cancellation, failure and cleanup must never strand a receipt waiter. */
    fun workerFinished() {
        val interrupted = synchronized(this) {
            closed = true
            channel.cancel()
            queuedBytes = 0
            inFlight = null
            receipts.values.toList().also { receipts.clear() }
        }
        interrupted.forEach { it.complete(TerminalWriteOutcome.UNCERTAIN) }
    }
}
