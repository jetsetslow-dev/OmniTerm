package com.jetsetslow.omniterm

import com.jcraft.jsch.JSchException
import com.jcraft.jsch.Session
import com.jetsetslow.omniterm.data.ssh.HostKeyApprovalRequest
import com.jetsetslow.omniterm.data.ssh.JschSftp
import com.jetsetslow.omniterm.data.ssh.JschSshTransport
import com.jetsetslow.omniterm.data.ssh.JumpedSession
import com.jetsetslow.omniterm.data.ssh.SshCredentials
import com.jetsetslow.omniterm.data.ssh.SshHostKeyTrust
import com.jetsetslow.omniterm.data.ssh.SshTunnelManager
import com.jetsetslow.omniterm.data.ssh.buildJschSession
import com.jetsetslow.omniterm.data.ssh.buildJumpedJschSession
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Before
import org.junit.Test

/**
 * Every way the app connects refuses its host-key question when that connection is cancelled, for
 * the host itself and for its jump host. JSch asks on the thread that connects, which the fake
 * sessions here do too.
 */
class HostKeyQuestionCancellationTest {
    private val direct = SshCredentials(host = "fixture.invalid", port = 22, username = "fixture")
    private val jumped = direct.copy(proxyType = "ssh", proxyHost = "bastion.invalid", proxyPort = 22)
    private var asked = CompletableDeferred<HostKeyApprovalRequest>()

    @Before
    fun mockFactory() {
        mockkStatic("com.jetsetslow.omniterm.data.ssh.JschSessionKt")
        every { buildJschSession(direct, any()) } answers { askingSession() }
    }

    @After
    fun restoreFactory() {
        unmockkStatic("com.jetsetslow.omniterm.data.ssh.JschSessionKt")
    }

    private fun ask() {
        val question = HostKeyApprovalRequest("fixture.invalid", "ssh-ed25519", "SHA256:test", CompletableDeferred())
        if (!SshHostKeyTrust.awaitApproval({ asked.complete(it) }, question, ANSWER_LIMIT_MS)) throw JSchException("reject HostKey")
    }

    private fun askingSession(): Session = mockk<Session>(relaxed = true).also {
        every { it.isConnected } returns false
        every { it.connect(any<Int>()) } answers { ask() }
    }

    @Test(timeout = 120_000)
    fun cancellingAConnectionToTheHostRefusesItsQuestion() = everyConnection(direct)

    @Test(timeout = 120_000)
    fun cancellingAConnectionThroughAJumpHostRefusesTheTargetsQuestion() {
        every { buildJumpedJschSession(jumped, any(), any()) } answers { JumpedSession(askingSession(), mockk(relaxed = true)) }
        everyConnection(jumped)
    }

    @Test(timeout = 120_000)
    fun cancellingAConnectionRefusesItsJumpHostsQuestion() {
        every { buildJumpedJschSession(jumped, any(), any()) } answers {
            ask()
            error("the jump host's key was refused")
        }
        everyConnection(jumped)
    }

    private fun everyConnection(creds: SshCredentials) = runBlocking {
        val transport = JschSshTransport()
        val connections = mapOf<String, suspend () -> Unit>(
            "command" to { transport.exec(creds, "true") },
            "streamed command" to { transport.execStream(creds, "true", null) {} },
            "Test connection" to { transport.testConnection(creds) },
            "terminal" to { transport.openShell(creds, 80, 24, null, null) },
            "files" to { JschSftp(creds).home() },
            "tunnel" to { SshTunnelManager.start(TUNNEL_ID, creds, "local", "127.0.0.1", 0, "127.0.0.1", 80) },
        )
        try {
            for ((name, connect) in connections) {
                asked = CompletableDeferred()
                val connection = launch(Dispatchers.IO) { runCatching { connect() } }
                val question = withTimeoutOrNull(5_000) { asked.await() }
                assertNotNull("$name never asked", question)
                assertNotNull("$name: its question outlives it", withTimeoutOrNull(5_000) { connection.cancelAndJoin() })
                assertFalse("$name: trusted without an answer", question!!.deferred.await())
            }
        } finally {
            transport.shutdown()
        }
    }

    private companion object {
        /** Longer than the wait for a cancelled connection to end, so only the cancel can end it. */
        const val ANSWER_LIMIT_MS = 15_000L
        const val TUNNEL_ID = 987_654
    }
}
