package com.jetsetslow.omniterm

import com.jetsetslow.omniterm.data.ssh.SshCredentials
import com.jetsetslow.omniterm.data.ssh.SshTransport
import com.jetsetslow.omniterm.data.ssh.TerminalSession
import kotlinx.coroutines.CompletableDeferred

/** Hosts that answer nothing: for ViewModel tests whose hosts only need to exist. */
internal class QuietHosts : SshTransport {
    /** Every one-shot command it was asked to run, in order. */
    val commands = java.util.concurrent.CopyOnWriteArrayList<String>()
    /** What `pwd` answers (a control host's home dir); blank, as an unreachable host's is. */
    @Volatile var pwdReply = ""

    /** Optional per-command reply override (tests driving a specific exec outcome); null = default. */
    @Volatile var execHook: ((String) -> String?)? = null
    /** Optional per-command failure (tests driving a read's exception path); null = no failure. */
    @Volatile var execFailure: ((String) -> Throwable?)? = null
    /** Optional per-command wait before answering (tests holding a read open); null = no wait. */
    @Volatile var execGate: ((String) -> CompletableDeferred<Unit>?)? = null
    /** Optional wait before a stream answers (tests holding a stream open); null = no wait. */
    @Volatile var streamGate: CompletableDeferred<Unit>? = null

    /** Optional stream: gets the command and where to send its output, returns the whole of it; null = "". */
    @Volatile var streamHook: (suspend (String, suspend (String) -> Unit) -> String)? = null

    override suspend fun exec(creds: SshCredentials, command: String, stdin: String?): String {
        commands.add(command)
        execGate?.invoke(command)?.await()
        execFailure?.invoke(command)?.let { throw it }
        execHook?.invoke(command)?.let { return it }
        return if (command == "pwd") pwdReply else ""
    }

    override suspend fun execStream(
        creds: SshCredentials,
        command: String,
        stdin: String?,
        onChunk: suspend (String) -> Unit,
    ): String {
        streamGate?.await()
        return streamHook?.invoke(command, onChunk) ?: ""
    }

    override suspend fun testConnection(creds: SshCredentials): String? = null

    override suspend fun openShell(
        creds: SshCredentials,
        cols: Int,
        rows: Int,
        onPhaseChange: ((String) -> Unit)?,
    ): TerminalSession = error("No shell is opened in these tests")
}
