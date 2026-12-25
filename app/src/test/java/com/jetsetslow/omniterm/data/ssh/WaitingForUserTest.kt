package com.jetsetslow.omniterm.data.ssh

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

/** A connection's limit stands still while the user is asked, and its questions go when it does. */
@OptIn(ExperimentalCoroutinesApi::class)
class WaitingForUserTest {
    private suspend fun TestScope.timed(connect: suspend (WaitingForUser) -> String): Pair<String?, Long> {
        val start = currentTime
        return withTimeOutsideQuestions(LIMIT_MS) { connect(it) } to currentTime - start
    }

    @Test
    fun `a connection has its limit and no more`() = runTest {
        assertEquals("done" to 19_000L, timed { delay(19_000); "done" })
        assertEquals(null to LIMIT_MS, timed { awaitCancellation() })
    }

    @Test
    fun `time for a question is not counted but the time around it is`() = runTest {
        assertEquals(
            "done" to 129_000L,
            timed { user -> delay(10_000); user.during { delay(110_000) }; delay(9_000); "done" },
        )
        assertEquals(
            null to 110_000L + LIMIT_MS,
            timed { user -> delay(10_000); user.during { delay(110_000) }; awaitCancellation() },
        )
    }

    @Test
    fun `the limit stands still until the last of two questions ends`() = runTest {
        val (result, took) = timed { user ->
            user.during { delay(30_000); user.during { delay(30_000) }; delay(30_000) }
            awaitCancellation()
        }
        assertNull(result)
        assertEquals(90_000L + LIMIT_MS, took)
    }

    @Test
    fun `a time limit inside the connection is its result and not the caller's end`() = runTest {
        assertEquals(null to 5_000L, timed { withTimeout(5_000) { awaitCancellation() } })
    }

    @Test
    fun `a failure reaches the caller`() = runTest {
        val failure = runCatching { timed { throw IOException("refused") } }.exceptionOrNull()
        assertTrue("$failure", failure is IOException)
    }

    @Test
    fun `a host key question stops the limit and says how it ended`() = runBlocking {
        for (trusted in listOf(true, false)) {
            val open = CompletableDeferred<Boolean>()
            val user = WaitingForUser()
            val request = HostKeyApprovalRequest("$trusted.invalid", "ssh-ed25519", "SHA256:fixture", CompletableDeferred())
            val answer = async(user) {
                askingHostKeysAsCaller {
                    SshHostKeyTrust.approveFirstKey({
                        open.complete(runBlocking { user.waiting.first() })
                        it.deferred.complete(trusted)
                    }, request)
                }
            }
            assertEquals(trusted, answer.await())
            assertTrue("the limit ran on", open.await())
            assertFalse(user.waiting.first())
            assertEquals(!trusted, user.hostKeyNotConfirmed)
        }
    }

    @Test
    fun `a sign-in question stops the limit and returns the answer`() = runTest {
        val user = WaitingForUser()
        val auth = InteractiveAuth {
            assertTrue("the limit ran on", user.waiting.first())
            listOf("123456")
        }
        assertEquals(listOf("123456"), auth.askingFor(user, Job()).answer(QUESTION))
        assertFalse(user.waiting.first())
    }

    @Test
    fun `cancelling the connection withdraws its sign-in question`() = runTest {
        val connection = Job()
        var withdrawn = false
        val auth = InteractiveAuth {
            connection.cancel()
            try {
                awaitCancellation()
            } finally {
                withdrawn = true
            }
        }
        assertNull(auth.askingFor(WaitingForUser(), connection).answer(QUESTION))
        assertTrue(withdrawn)
    }

    @Test
    fun `a sign-in question that fails does not cancel the connection`() = runTest {
        val connection = Job()
        val broken = IOException("no key")
        val failure = runCatching { InteractiveAuth { throw broken }.askingFor(WaitingForUser(), connection).answer(QUESTION) }
        assertSame(broken, failure.exceptionOrNull())
        assertTrue(connection.isActive)
    }

    /** JSch blocks its thread in the question, so only the withdrawn question lets the connection end. */
    @Test
    fun `cancelling a connect that JSch blocks ends its question at once`() = runBlocking {
        val asked = CompletableDeferred<Unit>()
        var withdrawn = false
        val auth = InteractiveAuth {
            asked.complete(Unit)
            try {
                awaitCancellation()
            } finally {
                withdrawn = true
            }
        }
        val connect = launch(Dispatchers.IO) {
            KeyboardInteractiveUserInfo("pw", auth.askingForCaller())
                .promptKeyboardInteractive("me@host.invalid", "", "", arrayOf("Code: "), booleanArrayOf(false))
        }
        asked.await()
        withTimeout(30_000) { connect.cancelAndJoin() }
        assertTrue(withdrawn)
    }

    @Test
    fun `a forwarded security key request is answered after the connection was made`() = runTest {
        val touched = SecurityKeyAssertion(ByteArray(5), ByteArray(64))
        val auth = object : InteractiveAuth {
            override suspend fun answer(request: InteractiveAuthRequest): List<String>? = null
            override suspend fun signWithSecurityKey(request: SecurityKeySignRequest) = touched
        }
        val made = Job().apply { complete() }
        val key = SkKey(SkKeyType.Ed25519, ByteArray(32), SkKey.DEFAULT_APPLICATION, 1, byteArrayOf(1))
        suspend fun sign(forwarded: Boolean) = auth.askingFor(WaitingForUser(), made)
            .signWithSecurityKey(SecurityKeySignRequest("me@host.invalid", key, ByteArray(32), forwarded))
        assertSame(touched, sign(forwarded = true))
        assertNull("a sign-in's own request goes with its connection", sign(forwarded = false))
    }

    private companion object {
        const val LIMIT_MS = 20_000L
        val QUESTION = InteractiveAuthRequest("host.invalid", "", "", listOf(AuthPrompt("Code: ", echo = false)))
    }
}
