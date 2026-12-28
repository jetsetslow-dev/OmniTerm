package com.jetsetslow.omniterm

import com.jetsetslow.omniterm.data.ssh.InteractiveAuth
import com.jetsetslow.omniterm.data.ssh.SshCredentials
import com.jetsetslow.omniterm.data.ssh.SshTransport
import com.jetsetslow.omniterm.data.ssh.TerminalSession
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Opens a shell for every request and says which credentials, and so which host and route, it was
 * for. Every command is answered with [reply], and every connection of any kind is kept in
 * [contacted], so a test can tell which hosts were reached at all.
 */
internal class RecordingShellTransport(
    private val reply: (SshCredentials, String) -> String = { _, _ -> "" },
) : SshTransport {
    val shells = Channel<Pair<SshCredentials, RecordedShell>>(Channel.UNLIMITED)
    val contacted = CopyOnWriteArrayList<SshCredentials>()
    val commands = CopyOnWriteArrayList<Pair<SshCredentials, String>>()

    override suspend fun exec(creds: SshCredentials, command: String, stdin: String?): String {
        contacted.add(creds)
        commands.add(creds to command)
        return reply(creds, command)
    }

    override suspend fun execStream(
        creds: SshCredentials,
        command: String,
        stdin: String?,
        onChunk: suspend (String) -> Unit,
    ): String = exec(creds, command, stdin)

    override suspend fun testConnection(creds: SshCredentials): String? {
        contacted.add(creds)
        return null
    }

    override suspend fun openShell(
        creds: SshCredentials,
        cols: Int,
        rows: Int,
        onPhaseChange: ((String) -> Unit)?,
    ): TerminalSession = openShell(creds, cols, rows, null, onPhaseChange)

    override suspend fun openShell(
        creds: SshCredentials,
        cols: Int,
        rows: Int,
        interactiveAuth: InteractiveAuth?,
        onPhaseChange: ((String) -> Unit)?,
    ): TerminalSession {
        contacted.add(creds)
        return RecordedShell().also { shells.send(creds to it) }
    }
}

/**
 * A shell that stays open until it is closed, or [drop]ped as a lost connection is. What the app
 * writes is kept in [writes]; [print] sends output to the app as the remote end would.
 */
internal class RecordedShell : TerminalSession {
    private val bytes = Channel<ByteArray>()
    val reading = CompletableDeferred<Unit>()
    val writes = CopyOnWriteArrayList<ByteArray>()
    override val output: Flow<ByteArray> = flow {
        reading.complete(Unit)
        for (chunk in bytes) emit(chunk)
    }
    override val closed = MutableStateFlow(false)
    override val exitStatus = MutableStateFlow<Int?>(null)
    override val remoteExited = MutableStateFlow(false)
    override suspend fun write(bytes: ByteArray) {
        writes += bytes.copyOf()
    }

    /** Everything written so far, as text. */
    fun writtenText(): String = writes.joinToString("") { it.decodeToString() }

    /** The remote end prints [text]. */
    suspend fun print(text: String) = bytes.send(text.encodeToByteArray())
    override suspend fun resize(cols: Int, rows: Int) = Unit
    override fun close() {
        closed.value = true
        bytes.close()
    }

    /** The connection breaks under it, as a socket that is reset does. */
    fun drop() {
        closed.value = true
        bytes.close(java.io.IOException("Connection reset"))
    }
}
