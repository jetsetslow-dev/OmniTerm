package com.jetsetslow.omniterm

import com.jcraft.jsch.ChannelExec
import com.jcraft.jsch.JSchException
import com.jcraft.jsch.Session
import com.jetsetslow.omniterm.data.ssh.JschSshTransport
import com.jetsetslow.omniterm.data.ssh.JumpedSession
import com.jetsetslow.omniterm.data.ssh.KeyboardInteractiveUserInfo
import com.jetsetslow.omniterm.data.ssh.SshCredentials
import com.jetsetslow.omniterm.data.ssh.buildJschSession
import com.jetsetslow.omniterm.data.ssh.buildJumpedJschSession
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class SshCommandCancellationTest {
    private val creds = SshCredentials(host = "fixture.invalid", port = 22, username = "fixture")

    @Before
    fun mockFactory() {
        mockkStatic("com.jetsetslow.omniterm.data.ssh.JschSessionKt")
    }

    @After
    fun restoreFactory() {
        unmockkStatic("com.jetsetslow.omniterm.data.ssh.JschSessionKt")
    }

    private fun session(): Session = mockk<Session>(relaxed = true).also {
        every { it.isConnected } returns true
        every { buildJschSession(creds) } returns it
    }

    private fun channel(output: String, closed: Boolean): ChannelExec = mockk<ChannelExec>(relaxed = true).also {
        every { it.inputStream } returns output.byteInputStream()
        every { it.errStream } returns "".byteInputStream()
        every { it.isClosed } returns closed
        every { it.exitStatus } returns 0
    }

    @Test(timeout = 30_000)
    fun stoppingAnOpenStreamKeepsTheHealthyPooledConnection() = runBlocking {
        val session = session()
        val stream = channel("ready\n", false)
        val following = channel("followup-ok", true)
        every { session.openChannel("exec") } returnsMany listOf(stream, following)
        val transport = JschSshTransport()
        val ready = CompletableDeferred<Unit>()
        val job = launch {
            transport.execStream(creds, "fixture-stream", null) {
                ready.complete(Unit)
                awaitCancellation()
            }
        }
        try {
            withTimeout(5_000) { ready.await() }
            withTimeout(5_000) { job.cancelAndJoin() }
            assertEquals("followup-ok", transport.exec(creds, "fixture-followup"))
            verify(exactly = 1) { stream.disconnect() }
            verify(exactly = 1) { buildJschSession(creds) }
            verify(exactly = 0) { session.disconnect() }
        } finally {
            job.cancelAndJoin()
            transport.shutdown()
        }
    }

    /** What JSch does when the host refuses the channel: no command was sent, the reason is the status. */
    private fun refused(reason: Int = 1): ChannelExec = channel("", true).also {
        every { it.connect(any<Int>()) } throws JSchException("channel is not opened.")
        every { it.exitStatus } returns reason
    }

    /** A host runs only so many commands on one connection (MaxSessions); a hung one keeps its place. */
    @Test(timeout = 30_000)
    fun aCommandTheFullConnectionRefusedRunsOnAnother() = runBlocking {
        for (streaming in listOf(false, true)) {
            val full = mockk<Session>(relaxed = true).also { every { it.isConnected } returns true }
            val next = mockk<Session>(relaxed = true).also { every { it.isConnected } returns true }
            every { buildJschSession(creds) } returnsMany listOf(full, next)
            every { full.openChannel("exec") } returnsMany listOf(channel("first", true), refused())
            every { next.openChannel("exec") } returns channel("second", true)
            val transport = JschSshTransport()
            try {
                assertEquals("first", transport.exec(creds, "fixture-first"))
                val answer = if (streaming) transport.execStream(creds, "fixture-second", null) {}
                else transport.exec(creds, "fixture-second")
                assertEquals("second", answer)
            } finally {
                transport.shutdown()
            }
        }
    }

    @Test(timeout = 30_000)
    fun aRefusedCommandKeepsAConnectionOnlyTheUserCanSignInTo() = runBlocking {
        val session = session()
        val user = mockk<KeyboardInteractiveUserInfo>(relaxed = true).also { every { it.answeredByUser } returns true }
        every { session.userInfo } returns user
        every { session.openChannel("exec") } returnsMany listOf(channel("first", true), refused(), channel("second", true))
        val transport = JschSshTransport()
        try {
            assertEquals("first", transport.exec(creds, "fixture-first"))
            assertEquals("second", transport.exec(creds, "fixture-second"))
            verify(exactly = 1) { buildJschSession(creds) }
            verify(exactly = 0) { session.disconnect() }
        } finally {
            transport.shutdown()
        }
    }

    /** A host that allows no command at all is not connected to over and over. */
    @Test(timeout = 30_000)
    fun aNewConnectionThatRefusesCommandsIsTheHostsAnswer() = runBlocking {
        val session = session()
        every { session.openChannel("exec") } returns refused()
        val transport = JschSshTransport()
        try {
            val answer = transport.exec(creds, "fixture-first")
            assertTrue(answer, answer.startsWith("SSH Error: the host refused"))
            verify(exactly = 1) { buildJschSession(creds) }
        } finally {
            transport.shutdown()
        }
    }

    /** No answer is no refusal: the command may have reached the host, so it is never sent twice. */
    @Test(timeout = 30_000)
    fun aCommandWithoutAnAnswerIsNotSentAgain() = runBlocking {
        val session = session()
        every { session.openChannel("exec") } returnsMany listOf(channel("first", true), refused(-1), channel("again", true))
        val transport = JschSshTransport()
        try {
            assertEquals("first", transport.exec(creds, "fixture-first"))
            assertEquals("SSH Error: channel is not opened.", transport.exec(creds, "fixture-second"))
            verify(exactly = 2) { session.openChannel("exec") }
        } finally {
            transport.shutdown()
        }
    }

    @Test(timeout = 30_000)
    fun cancellationDuringBlockingConnectNeverOpensAnExecChannel() = runBlocking {
        for (streaming in listOf(false, true)) {
            val session = session()
            val entered = CompletableDeferred<Unit>()
            val release = CountDownLatch(1)
            every { session.connect(any<Int>()) } answers {
                entered.complete(Unit)
                check(release.await(5, TimeUnit.SECONDS)) { "fixture connection was not released" }
            }
            every { session.openChannel("exec") } returns channel("must-not-run", true)
            val transport = JschSshTransport()
            val job = launch {
                if (streaming) transport.execStream(creds, "must-not-run", null) {}
                else transport.exec(creds, "must-not-run")
            }
            try {
                withTimeout(5_000) { entered.await() }
                job.cancel()
                release.countDown()
                withTimeout(5_000) { job.join() }
                verify(exactly = 0) { session.openChannel("exec") }
            } finally {
                release.countDown()
                job.cancelAndJoin()
                transport.shutdown()
            }
        }
    }

    @Test(timeout = 30_000)
    fun failedJumpTargetAuthenticationClosesBothOwnedSessions() = runBlocking {
        val target = mockk<Session>(relaxed = true)
        val bastion = mockk<Session>(relaxed = true)
        val jumpedCreds = creds.copy(proxyType = "ssh", proxyHost = "bastion.invalid", proxyPort = 22)
        every { buildJumpedJschSession(jumpedCreds, any()) } returns JumpedSession(target, bastion)
        every { target.connect(any<Int>()) } throws IllegalStateException("fixture auth rejected")
        val transport = JschSshTransport()
        try {
            val result = transport.execStream(jumpedCreds, "must-not-run", null) {}
            assertTrue(result.contains("fixture auth rejected"))
            verify(exactly = 1) { target.disconnect() }
            verify(exactly = 1) { bastion.disconnect() }
        } finally {
            transport.shutdown()
        }
    }
}
