package com.jetsetslow.omniterm

import com.jcraft.jsch.HostKeyRepository
import com.jetsetslow.omniterm.data.RemoteCommands
import com.jetsetslow.omniterm.data.ssh.InteractiveAuth
import com.jetsetslow.omniterm.data.ssh.SshCredentials
import com.jetsetslow.omniterm.data.ssh.SshHostKeyTrust
import com.jetsetslow.omniterm.data.ssh.SshTransport
import com.jetsetslow.omniterm.data.ssh.TerminalSession
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.ConnectException
import java.util.Collections

/**
 * Hosts with tmux, for ViewModel tests of the Term screen: tmux is installed, every saved session
 * still runs, and a shell stays open answering nothing. Every other command (the background
 * checks) answers nothing at once; one left waiting would hold up the terminal's own commands.
 *
 * With [hostKey], signing in checks that key against the app's real trust store, as JSch does: a
 * first key asks the user, a key unlike the pinned one is "changed", a key the user turned down
 * fails. A test then sees the same prompts and failures a phone would; changing [hostKey] is the
 * host getting a new key.
 */
internal class TmuxFixtureHost(
    @Volatile var hostKey: ByteArray? = null,
    /** Hosts nothing answers on, as a machine that is down: their checks fail, so they show offline. */
    private val unreachable: Set<String> = emptySet(),
) : SshTransport {
    /** Each sign-in's host, in order. */
    val signIns: MutableList<String> = Collections.synchronizedList(mutableListOf())

    override suspend fun signIn(creds: SshCredentials, interactiveAuth: InteractiveAuth): String? {
        signIns += creds.host
        if (creds.host in unreachable) return UNREACHABLE
        val key = hostKey ?: return null
        return when (withContext(Dispatchers.IO) { SshHostKeyTrust.repository().check(creds.host, key) }) {
            HostKeyRepository.OK -> null
            HostKeyRepository.CHANGED -> "HostKey has been changed: ${creds.host}"
            else -> "reject HostKey: ${creds.host}"
        }
    }

    override suspend fun exec(creds: SshCredentials, command: String, stdin: String?): String = when {
        creds.host in unreachable -> throw ConnectException(UNREACHABLE)
        command == RemoteCommands.TMUX_CHECK -> "yes"
        command.endsWith("&& echo yes || echo no") && "tmux list-sessions" in command -> "yes"
        else -> ""
    }

    override suspend fun execStream(
        creds: SshCredentials,
        command: String,
        stdin: String?,
        onChunk: suspend (String) -> Unit,
    ): String = ""

    override suspend fun testConnection(creds: SshCredentials): String? = UNREACHABLE.takeIf { creds.host in unreachable }

    override suspend fun openShell(
        creds: SshCredentials,
        cols: Int,
        rows: Int,
        onPhaseChange: ((String) -> Unit)?,
    ): TerminalSession = if (creds.host in unreachable) throw ConnectException(UNREACHABLE) else IdleShell()
}

/** SSH host keys for tests of the trust prompts. */
internal object HostKeyFixture {
    /** An ssh-ed25519 public key blob: the type name, then a 32-byte key; [seed] varies the key. */
    fun ed25519(seed: Int = 0): ByteArray {
        val type = "ssh-ed25519".toByteArray()
        fun length(n: Int) = byteArrayOf(0, 0, 0, n.toByte())
        return length(type.size) + type + length(32) + ByteArray(32) { (it + seed).toByte() }
    }

    /** An ssh-rsa public key blob of the right shape: the type name, the exponent, a short modulus. */
    fun rsa(): ByteArray {
        fun field(bytes: ByteArray) = byteArrayOf(0, 0, 0, bytes.size.toByte()) + bytes
        return field("ssh-rsa".toByteArray()) + field(byteArrayOf(1, 0, 1)) + field(ByteArray(64) { (it + 1).toByte() })
    }
}

private const val UNREACHABLE = "Connection refused"
