package com.jetsetslow.omniterm.ui

import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.util.Log
import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.jetsetslow.omniterm.CrashGuard
import com.jetsetslow.omniterm.R
import com.jetsetslow.omniterm.SessionService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * A singleton that holds active [ShellSession] objects to ensure they survive
 * activity destruction as long as the app process is alive.
 */
object TerminalSessionManager {
    val scope = CrashGuard.scope("Terminal sessions", Dispatchers.Default)

    private val appInForegroundState = MutableStateFlow(false)

    /**
     * Whether OmniTerm is on screen (MainActivity started and not stopped). Process-wide, like
     * the session jobs that read it: a persistent session's dead-pane watch polls only while it
     * is true (AppViewModel.shouldPollTmuxPaneDead) and checks at once when it turns true again.
     */
    val appInForeground: StateFlow<Boolean> = appInForegroundState.asStateFlow()

    /** Called from MainActivity's onStart (true) and from every real onStop (false). */
    fun noteAppInForeground(inForeground: Boolean) {
        appInForegroundState.value = inForeground
    }
    private var app: Application? = null
    var isBackgroundKeepAlive = true

    fun init(application: Application) {
        app = application
    }

    // ── OSC 52 host clipboard writes (process-scoped, never composition-scoped) ──
    /**
     * The one writer a host-initiated OSC 52 set lands through. It runs in this manager's
     * process [scope] against the application context, so a background session's set
     * still writes to the phone clipboard while the Shell screen (and its composition
     * scope) is gone — the previous responder captured the composition-scoped copy
     * helper, whose scope died with the screen and silently swallowed the write.
     * Tests substitute a fake writer (internal seam) and restore this default.
     */
    @Volatile
    internal var hostClipboardWriter: (String) -> Boolean = { text ->
        writeHostClipboardWithApplication(text)
    }

    /**
     * The emulator responder for OSC 52 sets under the user's clipboard-sync gate: null
     * when the gate is off (sets are dropped whole by the emulator), else a responder
     * that launches the process-scoped [hostClipboardWriter]. The lambda holds only this
     * manager, so installing it on an emulator outlives any composition that installed it.
     */
    fun osc52Responder(enabled: Boolean): ((String) -> Unit)? =
        if (!enabled) {
            null
        } else {
            { text -> scope.launch(Dispatchers.Main) { hostClipboardWriter(text) } }
        }

    /** Applies the clipboard-sync gate to every live session's emulator at once. */
    fun applyClipboardSyncGate(enabled: Boolean) {
        val responder = osc52Responder(enabled)
        activeSessions.forEach { it.emulator.clipboardSetResponder = responder }
    }

    /**
     * Writes [text] with the application-context ClipboardManager and toasts only after
     * the write lands. It runs on Main (the responder launches it there), because Toast
     * needs a Looper thread. Since Android 10 only clipboard reads are focus-gated, so a
     * backgrounded session's set still lands; a refusal is logged here, never swallowed
     * silently, and the attempt itself never depends on a composition being alive.
     * The application-context toast may likewise be suppressed without a foreground
     * activity; that failure is logged separately and does not undo a landed write.
     */
    private fun writeHostClipboardWithApplication(text: String): Boolean {
        val context = app ?: run {
            Log.w("TerminalSessions", "OSC 52 clipboard write dropped: no application context")
            return false
        }
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        if (clipboard == null) {
            Log.w("TerminalSessions", "OSC 52 clipboard write dropped: no ClipboardManager")
            return false
        }
        try {
            clipboard.setPrimaryClip(ClipData.newPlainText("OmniTerm", text))
        } catch (e: Exception) {
            Log.w(
                "TerminalSessions",
                "OSC 52 clipboard write failed (background clipboard restrictions may apply)",
                e,
            )
            return false
        }
        try {
            Toast.makeText(context, context.getString(R.string.copied_to_clipboard), Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            Log.w("TerminalSessions", "OSC 52 clipboard toast unavailable; the write landed", e)
        }
        return true
    }

    /** The list of all active, background-capable SSH terminal sessions. */
    val activeSessions = mutableStateListOf<ShellSession>()
    internal val terminalTyping = TerminalTyping()

    /**
     * Process-scoped terminal attachment state. A Recents swipe destroys the Activity/ViewModel
     * while the foreground service deliberately keeps SSH sessions alive; keeping pane ownership
     * here lets the next Activity restore the same single/split arrangement instead of presenting
     * two live sessions as unrelated background terminals.
     */
    var currentSessionId by mutableStateOf<String?>(null)
    var activeSshTab by mutableStateOf(0)
    var multiSshSessionId1 by mutableStateOf<String?>(null)
    var multiSshSessionId2 by mutableStateOf<String?>(null)
    var multiSshLayout by mutableStateOf(MultiSshLayout.SideBySide)
    var multiSshFocusedPane by mutableStateOf(1)

    /** The count of currently connected sessions, used for keep-alive service logic. */
    var activeKeepaliveSessionsCount by mutableStateOf(0)

    /**
     * Android refused the keep-alive foreground service: the sessions stay open, but nothing
     * protects them from being stopped in the background. The terminal screen says so until it is
     * dismissed, the service runs after all, or it is no longer wanted.
     */
    var keepAliveServiceFailed by mutableStateOf(false)
        private set

    /** The service is asked for again on every session change, so a dismissal outlasts the next refusal. */
    private var keepAliveFailureDismissed = false

    fun noteKeepAliveServiceFailure() {
        // A refused start that only stops the service leaves no session unprotected.
        if (activeSessions.none { it.keepAliveEligible }) return
        keepAliveServiceFailed = !keepAliveFailureDismissed
    }

    fun dismissKeepAliveServiceFailure() {
        keepAliveFailureDismissed = true
        keepAliveServiceFailed = false
    }

    /** The service runs, or is not wanted any more: nothing to say, and a later refusal is news again. */
    fun clearKeepAliveServiceFailure() {
        keepAliveFailureDismissed = false
        keepAliveServiceFailed = false
    }

    /**
     * Only counts: a drop that is about to reconnect passes through zero here, and stopping the
     * service then would leave the reconnect to restart it from the background, which Android
     * refuses. A path that settles a session's state calls [refreshKeepAlive] instead.
     */
    fun updateKeepaliveCount() {
        activeKeepaliveSessionsCount = activeSessions.count { it.keepAliveEligible }
    }

    fun startKeepAliveService() {
        val context = app ?: return
        val eligible = activeSessions.filter { it.keepAliveEligible }
        if (!isBackgroundKeepAlive || eligible.isEmpty()) return
        val sessionData = encodeSessionNotificationPayload(eligible)
        if (sessionData.isEmpty()) return
        try {
            // Only asked for here: the service itself reports whether it could go into the foreground.
            SessionService.update(context, sessionData)
        } catch (e: Exception) {
            noteKeepAliveServiceFailure()
            android.util.Log.w("TerminalSessions", "Unable to start keep-alive session service", e)
        }
    }

    fun stopKeepAliveService() {
        clearKeepAliveServiceFailure()
        SessionService.stop(app ?: return)
    }

    fun cleanupSession(s: ShellSession) {
        release(s)
        activeSessions.remove(s)
        clearUiReferences(s.id)
        refreshKeepAlive()
    }

    /**
     * A shell that exited on the server keeps its terminal and scrollback on screen, saying how it
     * ended, until the user dismisses it (through [cleanupSession]). Its connection and everything
     * else live about it end here, so it no longer counts toward the keep-alive service.
     */
    fun endSessionKeepingScrollback(s: ShellSession, exitStatus: Int) {
        s.endedExitStatus = exitStatus
        release(s)
        refreshKeepAlive()
    }

    private fun release(s: ShellSession) {
        terminalTyping.remove(s.id)
        val closing = synchronized(s.sessionOwnershipLock) {
            s.isConnected = false
            s.userClosed = true
            s.reconnectJob?.cancel()
            s.session
        }
        s.controlInitJob?.cancel()
        s.controlPaneRefreshJob?.cancel()
        s.historyHydrationJob?.cancel()
        s.copyCaptureJob?.cancel()
        s.copyCaptureJob = null
        // An in-flight tmux-buffer / host-clipboard action must not exec (paste-buffer,
        // load-buffer) against its snapshot creds after this session is gone.
        s.remoteClipboardJob?.cancel()
        s.remoteClipboardJob = null
        s.resetMouseState()
        s.controlReplySignal.close()
        // close() is idempotent; doing it here guarantees the transport reader thread and the
        // SSH connection die with the session even if a caller forgot to close first. Run it off any
        // caller thread (this is often invoked from Main): JSch's disconnect can block on network I/O,
        // which on a dead/changed network would freeze the UI and trap the user in a stuck session.
        scope.launch(Dispatchers.IO) { try { closing.close() } catch (_: Exception) {} }
        s.terminalOutputJob?.cancel()
        s.tmuxDeadPaneWatchJob?.cancel()
        s.terminalInputJob?.cancel()
        s.terminalInputQueue?.close()
        s.resizeJob?.cancel()
        s.resizeChannel.close()
    }

    /**
     * Brings the service in line with the sessions once their state is settled: with nothing
     * connected or reconnecting it ends, and its wake lock with it; otherwise its rows are updated.
     */
    fun refreshKeepAlive() {
        updateKeepaliveCount()
        if (activeKeepaliveSessionsCount == 0) stopKeepAliveService()
        else startKeepAliveService() // Update remaining notifications
    }

    /**
     * The terminate path a notification Disconnect must take, registered by the ViewModel while
     * it lives: the manager's own [cleanupSession] only closes the local socket, which for a
     * persistent (tmux) session leaves the remote session running and resumable — the opposite
     * of what the button promises. The ViewModel's disconnect kills the remote tmux session and
     * forgets the recovery entry. Null (no ViewModel, e.g. after process death) falls back to
     * the local cleanup, the only thing left that can be done honestly.
     */
    @Volatile
    var notificationDisconnectHandler: ((String) -> Unit)? = null

    /** Same contract as [notificationDisconnectHandler], for Disconnect-all. */
    @Volatile
    var notificationDisconnectAllHandler: (() -> Unit)? = null

    // ── Remote tmux kills that outlive a ViewModel (round-2 N3) ──
    /**
     * Disconnect's remote tmux kills, keyed by the session they would end, launched in this
     * process [scope] with a credentials snapshot — never in a ViewModel scope, whose clearing
     * used to cancel a kill mid-flight and lose it silently (the local copy was already gone,
     * the remote session kept running, and the recovery entry stayed with no explanation).
     * The registry lives here too, so a resume in a *recreated* ViewModel still joins the kill
     * its predecessor started instead of racing it. A kill that cannot confirm the session gone
     * records a [pendingKillNotice]; the next ViewModel consumes it into its connect-error path
     * (see AppViewModel init), so an unconfirmed kill is never silent across recreation.
     */
    internal val inFlightTmuxKills = mutableMapOf<HostTmuxSession, kotlinx.coroutines.Job>()

    internal data class PendingTmuxKillNotice(val serverId: Int, val message: String)

    @Volatile
    private var pendingKillNotice: PendingTmuxKillNotice? = null

    internal fun recordPendingTmuxKillNotice(serverId: Int, message: String) {
        pendingKillNotice = PendingTmuxKillNotice(serverId, message)
    }

    /** Takes (and clears) the pending unconfirmed-kill notice, if one was recorded. */
    internal fun consumePendingTmuxKillNotice(): PendingTmuxKillNotice? =
        synchronized(this) { pendingKillNotice.also { pendingKillNotice = null } }

    fun disconnectFromNotification(sessionId: String) {
        val session = activeSessions.find { it.id == sessionId } ?: return
        val handler = notificationDisconnectHandler
        if (handler != null) {
            handler(sessionId)
        } else {
            cleanupSession(session)
        }
    }

    fun disconnectAllFromNotification() {
        val handler = notificationDisconnectAllHandler
        if (handler != null) {
            handler()
            return
        }
        clearAll()
        updateKeepaliveCount()
        stopKeepAliveService()
    }

    fun publishTerminalSnapshot(session: ShellSession) {
        SessionService.noteSessionOutput()
        val (generation, snap) = synchronized(session.emulator) {
            val generation = session.snapshotGeneration.incrementAndGet()
            val total = session.emulator.rowCount()
            val view = session.viewport.get()
            val count = view.rowCount.coerceIn(1, 300)
            val maxFirst = (total - count).coerceAtLeast(0)
            val first = if (view.followTail) maxFirst else view.firstRow.coerceIn(0, maxFirst)
            // Only if the screen has not moved the viewport since: its own publish follows.
            if (first != view.firstRow) session.viewport.compareAndSet(view, view.copy(firstRow = first))
            // One row past the visible window (first stays anchored on it): during a
            // fractional drag the canvas translates rows, and the exposed edge then
            // draws this adjacent row instead of a background strip.
            // And the row above it, for a drag toward older rows (the top edge then shows).
            val above = if (first > 0) session.emulator.snapshotRange(first - 1, 1).rows.firstOrNull() else null
            generation to session.emulator.snapshotRange(first, count + 1).copy(rowAbove = above)
        }
        // Mutation of SnapshotState must happen on Main thread.
        scope.launch(Dispatchers.Main.immediate) {
            if (generation > session.publishedSnapshotGeneration) {
                session.publishedSnapshotGeneration = generation
                session.terminalScreen = snap
            }
        }
    }

    /**
     * Finds a session by its unique ID.
     */
    fun findSession(id: String): ShellSession? {
        return activeSessions.find { it.id == id }
    }

    /**
     * Adds a new session to the manager.
     */
    fun addSession(session: ShellSession) {
        activeSessions.add(session)
    }

    /**
     * Removes a session from the manager.
     */
    fun removeSession(session: ShellSession) {
        activeSessions.remove(session)
        clearUiReferences(session.id)
    }

    private fun clearUiReferences(sessionId: String) {
        terminalTyping.remove(sessionId)
        if (currentSessionId == sessionId) currentSessionId = null
        if (multiSshSessionId1 == sessionId) multiSshSessionId1 = null
        if (multiSshSessionId2 == sessionId) multiSshSessionId2 = null
        if (activeSessions.isEmpty()) resetUiAttachment()
    }

    private fun resetUiAttachment() {
        currentSessionId = null
        activeSshTab = 0
        multiSshSessionId1 = null
        multiSshSessionId2 = null
        multiSshLayout = MultiSshLayout.SideBySide
        multiSshFocusedPane = 1
    }

    /**
     * Clears all sessions and ensures their underlying SSH connections are closed.
     * Note: the caller should usually call s.session.close() before removing.
     */
    fun clearAll() {
        terminalTyping.stop()
        activeSessions.forEach {
            val closing = synchronized(it.sessionOwnershipLock) {
                it.isConnected = false
                it.userClosed = true
                it.reconnectJob?.cancel()
                it.session
            }
            it.controlInitJob?.cancel()
            it.controlPaneRefreshJob?.cancel()
            it.historyHydrationJob?.cancel()
            it.copyCaptureJob?.cancel()
            it.copyCaptureJob = null
            it.remoteClipboardJob?.cancel()
            it.remoteClipboardJob = null
            it.resetMouseState()
            it.controlReplySignal.close()
            // Close off-thread: a synchronous JSch disconnect can block on network I/O and freeze
            // whatever thread (often Main) called clearAll().
            scope.launch(Dispatchers.IO) { try { closing.close() } catch (_: Exception) {} }
            it.terminalOutputJob?.cancel()
            it.terminalInputJob?.cancel()
            it.terminalInputQueue?.close()
            it.resizeJob?.cancel()
            it.resizeChannel.close()
        }
        activeSessions.clear()
        resetUiAttachment()
        updateKeepaliveCount()
        stopKeepAliveService()
    }
}
