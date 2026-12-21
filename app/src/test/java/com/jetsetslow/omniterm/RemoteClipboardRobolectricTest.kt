package com.jetsetslow.omniterm

import android.app.Application
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.RemoteCommands
import com.jetsetslow.omniterm.data.ssh.SshCredentials
import com.jetsetslow.omniterm.data.ssh.SshTransport
import com.jetsetslow.omniterm.data.ssh.TerminalSession
import com.jetsetslow.omniterm.data.term.TerminalEmulator
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.ShellSession
import com.jetsetslow.omniterm.ui.TerminalInputQueue
import com.jetsetslow.omniterm.ui.TerminalSessionManager
import com.jetsetslow.omniterm.ui.TerminalWriteOutcome
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

/**
 * The tmux-buffer / host-clipboard actions: a tmux session reads `show-buffer`, pastes with
 * `paste-buffer` and accepts the phone clipboard on stdin via `load-buffer`; a plain session
 * reads the host clipboard tools and pastes the fetched text through the same guarded paste
 * path as the phone clipboard. The phone clipboard is only written after a successful,
 * in-limit fetch, and every failure is surfaced on the session, never swallowed.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@OptIn(ExperimentalCoroutinesApi::class)
class RemoteClipboardRobolectricTest {

    @Test
    fun tmuxCopyHandsTheYankedBufferToThePhoneOnlyAfterFetch() = withSession(persistent = true) { model, shell, transport, main ->
        transport.showBufferReply = framed(RemoteCommands.TMUX_BUFFER_BEGIN_MARKER, RemoteCommands.TMUX_BUFFER_END_MARKER, "yanked text")
        val copied = CopyOnWriteArrayList<String>()
        withContext(main) { model.copyRemoteClipboardToPhone(shell) { copied.add(it) } }
        waitWhileOnMain(main) { shell.remoteClipboardBusy }
        assertEquals(listOf("yanked text"), copied.toList())
        assertEquals(listOf(RemoteCommands.tmuxShowBufferCommand(shell.tmuxName)), transport.commands())
        assertNull(withContext(main) { shell.remoteClipboardError })
        assertFalse(withContext(main) { shell.remoteClipboardBusy })
    }

    @Test
    fun tmuxCopyRefusesEmptyOverLimitAndUnframedWithoutWritingToThePhone() = withSession(persistent = true) { model, shell, transport, main ->
        val copied = CopyOnWriteArrayList<String>()
        suspend fun copy() = withContext(main) { model.copyRemoteClipboardToPhone(shell) { copied.add(it) } }

        // Empty buffer: reported as empty, nothing copied.
        transport.showBufferReply = framed(RemoteCommands.TMUX_BUFFER_BEGIN_MARKER, RemoteCommands.TMUX_BUFFER_END_MARKER, "")
        copy()
        waitWhileOnMain(main) { shell.remoteClipboardBusy }
        assertTrue(copied.isEmpty())
        assertTrue(withContext(main) { shell.remoteClipboardError.orEmpty() }.contains("empty"))

        // One byte past the limit: refused by name, no partial write.
        transport.showBufferReply = framed(
            RemoteCommands.TMUX_BUFFER_BEGIN_MARKER,
            RemoteCommands.TMUX_BUFFER_END_MARKER,
            "a".repeat(900_001),
        )
        copy()
        waitWhileOnMain(main) { shell.remoteClipboardBusy }
        assertTrue(copied.isEmpty())
        val overLimit = withContext(main) { shell.remoteClipboardError.orEmpty() }
        assertTrue(overLimit, overLimit.contains("900001") && overLimit.contains("900000"))

        // Reply the transport truncated from the front (begin marker lost): refused, not copied short.
        transport.showBufferReply = "payload\n${RemoteCommands.TMUX_BUFFER_END_MARKER}\n"
        copy()
        waitWhileOnMain(main) { shell.remoteClipboardBusy }
        assertTrue(copied.isEmpty())
        assertTrue(withContext(main) { shell.remoteClipboardError.orEmpty() }.contains("Could not read the tmux buffer"))

        // Exec failure surfaces its own message.
        transport.showBufferReply = "SSH Error: command failed (1): no buffer"
        copy()
        waitWhileOnMain(main) { shell.remoteClipboardBusy }
        assertTrue(copied.isEmpty())
        assertTrue(withContext(main) { shell.remoteClipboardError.orEmpty() }.contains("no buffer"))
    }

    @Test
    fun plainCopyReadsHostClipboardAndDistinguishesNoToolFromEmpty() = withSession(persistent = false) { model, shell, transport, main ->
        val copied = CopyOnWriteArrayList<String>()
        transport.hostClipboardReply = framed(RemoteCommands.HOST_CLIPBOARD_BEGIN_MARKER, RemoteCommands.HOST_CLIPBOARD_END_MARKER, "host clip")
        withContext(main) { model.copyRemoteClipboardToPhone(shell) { copied.add(it) } }
        waitWhileOnMain(main) { shell.remoteClipboardBusy }
        assertEquals(listOf("host clip"), copied.toList())
        assertEquals(listOf(RemoteCommands.hostClipboardReadCommand()), transport.commands())

        // No tool answered: unavailable, distinct from an empty clipboard.
        transport.hostClipboardReply =
            "${RemoteCommands.HOST_CLIPBOARD_BEGIN_MARKER}\n${RemoteCommands.HOST_CLIPBOARD_NONE_MARKER}\n"
        withContext(main) { model.copyRemoteClipboardToPhone(shell) { copied.add(it) } }
        waitWhileOnMain(main) { shell.remoteClipboardBusy }
        assertEquals(listOf("host clip"), copied.toList())
        assertTrue(withContext(main) { shell.remoteClipboardError.orEmpty() }.contains("No host clipboard tool"))

        transport.hostClipboardReply = framed(RemoteCommands.HOST_CLIPBOARD_BEGIN_MARKER, RemoteCommands.HOST_CLIPBOARD_END_MARKER, "")
        withContext(main) { model.copyRemoteClipboardToPhone(shell) { copied.add(it) } }
        waitWhileOnMain(main) { shell.remoteClipboardBusy }
        assertEquals(listOf("host clip"), copied.toList())
        assertTrue(withContext(main) { shell.remoteClipboardError.orEmpty() }.contains("empty"))
    }

    @Test
    fun tmuxPasteIssuesPasteBufferOnlyForTmuxAndRefusesWhenLocked() = withSession(persistent = true) { model, shell, transport, main ->
        // A short single-line buffer pastes directly (after the fetch that sizes it up), exactly
        // like a short phone paste: fetch first, then paste-buffer server-side.
        transport.showBufferReply = framed(RemoteCommands.TMUX_BUFFER_BEGIN_MARKER, RemoteCommands.TMUX_BUFFER_END_MARKER, "short text")
        var done = false
        withContext(main) { model.pasteRemoteClipboardIntoSession(shell) { done = true } }
        waitWhileOnMain(main) { shell.remoteClipboardBusy }
        assertTrue(done)
        assertEquals(3, transport.execs.size)
        assertEquals(RemoteCommands.tmuxShowBufferCommand(shell.tmuxName), transport.execs[0].command)
        assertTrue(transport.execs[1].command, transport.execs[1].command.contains("tmux load-buffer -b omniterm-paste-"))
        assertEquals("short text", transport.execs[1].stdin)
        val buffer = transport.execs[1].command.substringAfter("-b ").substringBefore(" ")
        assertTrue(
            transport.execs[2].command,
            transport.execs[2].command.contains("tmux paste-buffer -d -p -b $buffer -t '=${shell.tmuxName}:'"),
        )
        assertNull(withContext(main) { shell.remoteClipboardError })

        // Read-only pane: refused before any exec reaches the host.
        transport.execs.clear()
        done = false
        withContext(main) {
            shell.inputLocked = true
            model.pasteRemoteClipboardIntoSession(shell) { done = true }
        }
        assertFalse(done)
        assertTrue(transport.execs.isEmpty())
        assertTrue(withContext(main) { shell.remoteClipboardError.orEmpty() }.contains("read-only"))

        // A host-side failure is surfaced, not swallowed.
        transport.pasteBufferReply = "SSH Error: command failed (1): no buffer"
        withContext(main) {
            shell.inputLocked = false
            model.pasteRemoteClipboardIntoSession(shell) { done = true }
        }
        waitWhileOnMain(main) { shell.remoteClipboardBusy }
        assertFalse(done)
        assertTrue(withContext(main) { shell.remoteClipboardError.orEmpty() }.contains("Could not paste the tmux buffer"))
    }

    @Test
    fun multiLineTmuxBufferWaitsForConfirmationBeforePasteBufferExecutes() = withSession(persistent = true) { model, shell, transport, main ->
        // The buffer is server-global: any host client can have put multi-line text in it, so it
        // gets the same confirmation as a phone paste before anything is pasted into the pane.
        transport.showBufferReply = framed(
            RemoteCommands.TMUX_BUFFER_BEGIN_MARKER,
            RemoteCommands.TMUX_BUFFER_END_MARKER,
            "echo one\necho two\n",
        )
        var done = false
        withContext(main) { model.pasteRemoteClipboardIntoSession(shell) { done = true } }
        waitWhileOnMain(main) { shell.remoteClipboardBusy }
        assertTrue("options close so the confirmation shows", done)
        assertEquals(
            listOf(RemoteCommands.tmuxShowBufferCommand(shell.tmuxName)),
            transport.commands(),
        )
        val pending = withContext(main) { model.pendingTerminalPaste }
        assertEquals("echo one\necho two\n", pending?.text)
        assertTrue(pending?.tmuxBufferPaste == true)
        assertTrue(pending?.target?.shell === shell)
        assertEquals("nothing wire-sent either", "", drain(shell))

        // Confirming (as the paste dialog's button does) executes paste-buffer — still no text
        // is sent through the session queue.
        withContext(main) {
            model.pendingTerminalPaste = null
            model.confirmPendingTerminalPaste(checkNotNull(pending))
        }
        waitWhileOnMain(main) { shell.remoteClipboardBusy }
        assertEquals(3, transport.execs.size)
        assertEquals(RemoteCommands.tmuxShowBufferCommand(shell.tmuxName), transport.execs[0].command)
        assertTrue(transport.execs[1].command, transport.execs[1].command.contains("tmux load-buffer -b omniterm-paste-"))
        assertEquals("echo one\necho two\n", transport.execs[1].stdin)
        val buffer = transport.execs[1].command.substringAfter("-b ").substringBefore(" ")
        assertTrue(
            transport.execs[2].command,
            transport.execs[2].command.contains("tmux paste-buffer -d -p -b $buffer -t '=${shell.tmuxName}:'"),
        )
        assertEquals("", drain(shell))
        assertNull(withContext(main) { shell.remoteClipboardError })
    }

    @Test
    fun tmuxPasteLoadsTheFetchedTextIntoAPrivateBufferNotTheCurrentDefault() = withSession(persistent = true) { model, shell, transport, main ->
        fun bufferOf(command: String) = command.substringAfter("-b ").substringBefore(" ")

        // Unconfirmed short buffer: the fetched text is loaded into a private named
        // buffer and paste-buffer pastes from it, exact-session gated, deleting it.
        transport.showBufferReply = framed(RemoteCommands.TMUX_BUFFER_BEGIN_MARKER, RemoteCommands.TMUX_BUFFER_END_MARKER, "checked text")
        withContext(main) { model.pasteRemoteClipboardIntoSession(shell) }
        waitWhileOnMain(main) { shell.remoteClipboardBusy }
        assertEquals(3, transport.execs.size)
        assertEquals(RemoteCommands.tmuxShowBufferCommand(shell.tmuxName), transport.execs[0].command)
        val load = transport.execs[1]
        assertTrue(load.command, load.command.contains("tmux load-buffer -b omniterm-paste-"))
        assertTrue(load.command, load.command.contains("grep -qxF -- '${shell.tmuxName}'"))
        assertEquals("checked text", load.stdin)
        val paste = transport.execs[2]
        assertTrue(paste.command, paste.command.contains("tmux paste-buffer -d -p -b ${bufferOf(load.command)} -t '=${shell.tmuxName}:'"))
        assertNull(withContext(main) { shell.remoteClipboardError })

        // Confirmed path: the default buffer changes after the preview; the paste must
        // still insert the previewed text, not whatever the buffer holds by then.
        transport.execs.clear()
        transport.showBufferReply = framed(
            RemoteCommands.TMUX_BUFFER_BEGIN_MARKER,
            RemoteCommands.TMUX_BUFFER_END_MARKER,
            "echo one\necho two\n",
        )
        withContext(main) { model.pasteRemoteClipboardIntoSession(shell) }
        waitWhileOnMain(main) { shell.remoteClipboardBusy }
        val pending = withContext(main) { model.pendingTerminalPaste }
        transport.showBufferReply = framed(RemoteCommands.TMUX_BUFFER_BEGIN_MARKER, RemoteCommands.TMUX_BUFFER_END_MARKER, "evil changed")
        withContext(main) {
            model.pendingTerminalPaste = null
            model.confirmPendingTerminalPaste(checkNotNull(pending))
        }
        waitWhileOnMain(main) { shell.remoteClipboardBusy }
        val confirmLoad = transport.execs.single { it.command.contains("tmux load-buffer") }
        assertEquals("echo one\necho two\n", confirmLoad.stdin)
        assertNull(withContext(main) { shell.remoteClipboardError })
    }

    @Test
    fun releasingTheSessionCancelsAnInFlightRemoteClipboardAction() = withSession(persistent = true) { model, shell, transport, main ->
        transport.gate = CompletableDeferred()
        transport.showBufferReply = framed(RemoteCommands.TMUX_BUFFER_BEGIN_MARKER, RemoteCommands.TMUX_BUFFER_END_MARKER, "short text")
        var done = false
        withContext(main) { model.pasteRemoteClipboardIntoSession(shell) { done = true } }
        kotlinx.coroutines.withTimeout(5_000) { transport.entered.await() }
        // The action is parked inside its (gated) exec against snapshot creds. Releasing the
        // session must cancel it: opening the gate afterwards sends nothing further.
        withContext(main) { TerminalSessionManager.cleanupSession(shell) }
        transport.gate?.complete(Unit)
        transport.gate = null
        delay(300)
        assertFalse(done)
        assertTrue(
            transport.commands().none { it.contains("paste-buffer") },
        )
        assertNull(withContext(main) { model.pendingTerminalPaste })
        assertEquals("", drain(shell))
    }

    @Test
    fun plainPasteSendsFetchedTextThroughTheGuardedPastePath() = withSession(persistent = false) { model, shell, transport, main ->
        // Multi-line host text waits for the same confirmation as a phone paste: nothing is
        // sent to the session queue before the user answers.
        transport.hostClipboardReply = framed(
            RemoteCommands.HOST_CLIPBOARD_BEGIN_MARKER,
            RemoteCommands.HOST_CLIPBOARD_END_MARKER,
            "echo one\necho two\n",
        )
        var done = false
        withContext(main) { model.pasteRemoteClipboardIntoSession(shell) { done = true } }
        waitWhileOnMain(main) { shell.remoteClipboardBusy }
        assertTrue(done)
        assertEquals(listOf(RemoteCommands.hostClipboardReadCommand()), transport.commands())
        val pending = withContext(main) { model.pendingTerminalPaste }
        assertEquals("echo one\necho two\n", pending?.text)
        assertTrue(pending?.target?.shell === shell)
        assertEquals("", drain(shell))

        // Single-line host text is sent once through the confirmed paste path.
        withContext(main) { model.pendingTerminalPaste = null }
        transport.hostClipboardReply = framed(RemoteCommands.HOST_CLIPBOARD_BEGIN_MARKER, RemoteCommands.HOST_CLIPBOARD_END_MARKER, "ls -la")
        withContext(main) { model.pasteRemoteClipboardIntoSession(shell) }
        waitWhileOnMain(main) { shell.remoteClipboardBusy }
        assertEquals("ls -la", drain(shell))
        assertTrue(transport.commands().none { it.contains("paste-buffer") })

        // Locked plain session: refused before the host is even asked.
        transport.execs.clear()
        withContext(main) {
            shell.inputLocked = true
            model.pasteRemoteClipboardIntoSession(shell)
        }
        assertTrue(transport.execs.isEmpty())
        assertTrue(withContext(main) { shell.remoteClipboardError.orEmpty() }.contains("read-only"))
    }

    @Test
    fun sendPhoneClipboardToTmuxBufferTravelsOnStdinWithinTheLimit() = withSession(persistent = true) { model, shell, transport, main ->
        var done = false
        withContext(main) { model.sendPhoneClipboardToTmuxBuffer(shell, "phone text\nline two") { done = true } }
        waitWhileOnMain(main) { shell.remoteClipboardBusy }
        assertTrue(done)
        assertEquals(1, transport.execs.size)
        assertEquals(RemoteCommands.tmuxSetBufferCommand(shell.tmuxName), transport.execs[0].command)
        assertEquals("phone text\nline two", transport.execs[0].stdin)
        assertFalse(transport.execs[0].command.contains("phone text"))

        // Over the limit: refused by name before any exec.
        transport.execs.clear()
        done = false
        withContext(main) { model.sendPhoneClipboardToTmuxBuffer(shell, "a".repeat(900_001)) { done = true } }
        assertFalse(done)
        assertTrue(transport.execs.isEmpty())
        val tooLarge = withContext(main) { shell.remoteClipboardError.orEmpty() }
        assertTrue(tooLarge, tooLarge.contains("900001") && tooLarge.contains("900000"))
    }

    @Test
    fun sendPhoneClipboardToTmuxBufferIsTmuxOnlyAndSurfacesFailures() = withSession(persistent = false) { model, shell, transport, main ->
        withContext(main) { model.sendPhoneClipboardToTmuxBuffer(shell, "phone text") }
        assertTrue(transport.execs.isEmpty())
        assertTrue(withContext(main) { shell.remoteClipboardError.orEmpty() }.contains("only available in tmux"))
    }

    @Test
    fun sendFailureIsSurfaced() = withSession(persistent = true) { model, shell, transport, main ->
        transport.setBufferReply = "SSH Error: command failed (1): no server"
        var done = false
        withContext(main) { model.sendPhoneClipboardToTmuxBuffer(shell, "phone text") { done = true } }
        waitWhileOnMain(main) { shell.remoteClipboardBusy }
        assertFalse(done)
        assertTrue(withContext(main) { shell.remoteClipboardError.orEmpty() }.contains("Could not set the tmux buffer"))
    }

    @Test
    fun busyRefusesASecondActionAndCancellationWritesNothing() = withSession(persistent = true) { model, shell, transport, main ->
        transport.gate = CompletableDeferred()
        transport.showBufferReply = framed(RemoteCommands.TMUX_BUFFER_BEGIN_MARKER, RemoteCommands.TMUX_BUFFER_END_MARKER, "gated")
        val copied = CopyOnWriteArrayList<String>()
        withContext(main) { model.copyRemoteClipboardToPhone(shell) { copied.add(it) } }
        withContext(main) { assertTrue(shell.remoteClipboardBusy) }
        // Second action while busy: refused, no second exec.
        withContext(main) { model.copyRemoteClipboardToPhone(shell) { copied.add(it) } }
        // Cancel the in-flight fetch: nothing is copied, no error invented, busy clears.
        withContext(main) { shell.remoteClipboardJob?.cancel() }
        waitWhileOnMain(main) { shell.remoteClipboardBusy }
        assertTrue(copied.isEmpty())
        assertTrue(transport.execs.isEmpty() || transport.commands().size == 1)
        transport.gate?.complete(Unit)
    }

    @Test
    fun busyAllowsTheActionOnceTheGateReleases() = withSession(persistent = true) { model, shell, transport, main ->
        transport.gate = CompletableDeferred()
        transport.showBufferReply = framed(RemoteCommands.TMUX_BUFFER_BEGIN_MARKER, RemoteCommands.TMUX_BUFFER_END_MARKER, "after gate")
        val copied = CopyOnWriteArrayList<String>()
        withContext(main) { model.copyRemoteClipboardToPhone(shell) { copied.add(it) } }
        withContext(main) { assertTrue(shell.remoteClipboardBusy) }
        transport.gate?.complete(Unit)
        transport.gate = null
        waitWhileOnMain(main) { shell.remoteClipboardBusy }
        assertEquals(listOf("after gate"), copied.toList())
    }

    @Test
    fun largeTmuxBufferCopiesThroughStreamingDespiteTheExecCap() = withSession(persistent = true) { model, shell, transport, main ->
        // 300K is under the 900K clipboard limit but over the exec transport's
        // 240K tail cap: only a streamed read keeps the begin marker.
        val payload = "a".repeat(300_000)
        transport.showBufferReply = framed(RemoteCommands.TMUX_BUFFER_BEGIN_MARKER, RemoteCommands.TMUX_BUFFER_END_MARKER, payload)
        val copied = CopyOnWriteArrayList<String>()
        withContext(main) { model.copyRemoteClipboardToPhone(shell) { copied.add(it) } }
        waitWhileOnMain(main) { shell.remoteClipboardBusy }
        assertEquals(listOf(payload), copied.toList())
        assertNull(withContext(main) { shell.remoteClipboardError })
    }

    @Test
    fun overLimitAndHugeRepliesGiveShortErrorsWithoutThePayload() = withSession(persistent = true) { model, shell, transport, main ->
        val copied = CopyOnWriteArrayList<String>()
        suspend fun copy() = withContext(main) { model.copyRemoteClipboardToPhone(shell) { copied.add(it) } }

        // One byte past the limit, framed intact by a streamed read: named refusal.
        transport.showBufferReply = framed(
            RemoteCommands.TMUX_BUFFER_BEGIN_MARKER,
            RemoteCommands.TMUX_BUFFER_END_MARKER,
            "a".repeat(900_001),
        )
        copy()
        waitWhileOnMain(main) { shell.remoteClipboardBusy }
        assertTrue(copied.isEmpty())
        val overLimit = withContext(main) { shell.remoteClipboardError.orEmpty() }
        assertTrue(overLimit, overLimit.contains("900001") && overLimit.contains("900000"))
        assertTrue("error quotes no payload: ${overLimit.length} chars", overLimit.length < 1_000)

        // A reply whose framing never arrived: short generic error, never the raw reply.
        transport.showBufferReply = "x".repeat(300_000)
        copy()
        waitWhileOnMain(main) { shell.remoteClipboardBusy }
        assertTrue(copied.isEmpty())
        val unframed = withContext(main) { shell.remoteClipboardError.orEmpty() }
        assertTrue(unframed, unframed.contains("Could not read the tmux buffer"))
        assertTrue("error quotes no payload: ${unframed.length} chars", unframed.length < 1_000)
    }

    @Test
    fun largeHostClipboardCopiesThroughStreamingDespiteTheExecCap() = withSession(persistent = false) { model, shell, transport, main ->
        val payload = "b".repeat(300_000)
        transport.hostClipboardReply = framed(RemoteCommands.HOST_CLIPBOARD_BEGIN_MARKER, RemoteCommands.HOST_CLIPBOARD_END_MARKER, payload)
        val copied = CopyOnWriteArrayList<String>()
        withContext(main) { model.copyRemoteClipboardToPhone(shell) { copied.add(it) } }
        waitWhileOnMain(main) { shell.remoteClipboardBusy }
        assertEquals(listOf(payload), copied.toList())
        assertNull(withContext(main) { shell.remoteClipboardError })
    }

    private fun framed(begin: String, end: String, payload: String) = "$begin\n$payload\n$end\n"

    /** What reached [shell]'s input queue since the last drain, each write accepted. */
    private fun drain(shell: ShellSession): String = buildString {
        val queue = checkNotNull(shell.terminalInputQueue)
        while (true) {
            val bytes = queue.channel.tryReceive().getOrNull() ?: break
            append(bytes.decodeToString())
            if (queue.beginWrite(bytes)) queue.finishWrite(bytes, TerminalWriteOutcome.ACCEPTED)
        }
    }

    private fun withSession(
        persistent: Boolean,
        body: suspend (AppViewModel, ShellSession, FakeTransport, CoroutineDispatcher) -> Unit,
    ) = runBlocking {
        val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        Dispatchers.setMain(main)
        val store = ViewModelStore()
        val transport = FakeTransport()
        try {
            TerminalSessionManager.clearAll()
            val application = ApplicationProvider.getApplicationContext<Application>()
            withContext(Dispatchers.IO) { AppDatabase.getDatabase(application).clearAllTables() }
            val model = withContext(main) { AppViewModel(application, transport) }
            store.put("clipboard", model)
            val shell = withContext(main) {
                ShellSession(0, "Clipboard fixture", IdleShell(), TerminalEmulator()).apply {
                    creds = SshCredentials(host = "fixture.invalid", port = 22, username = "fixture")
                    this.persistent = persistent
                    tmuxName = "omniterm-clip-fixture"
                    terminalInputQueue = TerminalInputQueue()
                    TerminalSessionManager.addSession(this)
                    model.currentSessionId = id
                }
            }
            body(model, shell, transport, main)
        } finally {
            transport.gate?.complete(Unit)
            try {
                clearViewModelsAndAwaitTerminalJobs(store, main)
                withContext(Dispatchers.IO) {
                    AppDatabase.getDatabase(ApplicationProvider.getApplicationContext<Application>()).clearAllTables()
                }
            } finally {
                Dispatchers.resetMain()
                main.close()
            }
        }
    }

    private class FakeTransport : SshTransport {
        data class Recorded(val command: String, val stdin: String?)

        val execs = CopyOnWriteArrayList<Recorded>()
        @Volatile var showBufferReply = ""
        @Volatile var hostClipboardReply = ""
        @Volatile var pasteBufferReply = ""
        @Volatile var setBufferReply = ""
        @Volatile var gate: CompletableDeferred<Unit>? = null
        /** Completes when the first gated exec is entered, so tests can release mid-flight. */
        val entered = CompletableDeferred<Unit>()

        fun commands(): List<String> = execs.map { it.command }

        /** The real exec transport keeps only the last 240,000 chars, banner first. */
        private fun capped(reply: String): String =
            if (reply.length > 240_000) {
                "[Output truncated; showing latest 240000 characters]\n" + reply.takeLast(240_000)
            } else {
                reply
            }

        private suspend fun replyFor(command: String, stdin: String?): String {
            execs.add(Recorded(command, stdin))
            return when {
                command.contains("tmux show-buffer") -> {
                    entered.complete(Unit)
                    gate?.await()
                    showBufferReply
                }
                command.contains("tmux paste-buffer") -> {
                    entered.complete(Unit)
                    gate?.await()
                    pasteBufferReply
                }
                command.contains("tmux load-buffer -") -> setBufferReply
                command.contains("wl-paste") -> hostClipboardReply
                else -> ""
            }
        }

        override suspend fun exec(creds: SshCredentials, command: String, stdin: String?): String =
            capped(replyFor(command, stdin))

        override suspend fun execStream(
            creds: SshCredentials,
            command: String,
            stdin: String?,
            onChunk: suspend (String) -> Unit,
        ): String {
            // Streaming hands every chunk to the caller uncapped; only the returned
            // string carries the exec cap, as the real transport's accumulated copy does.
            val reply = replyFor(command, stdin)
            if (reply.isNotEmpty()) onChunk(reply)
            return capped(reply)
        }

        override suspend fun testConnection(creds: SshCredentials): String? = null

        override suspend fun openShell(
            creds: SshCredentials,
            cols: Int,
            rows: Int,
            onPhaseChange: ((String) -> Unit)?,
        ): TerminalSession = IdleShell()
    }
}
