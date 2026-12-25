package com.jetsetslow.omniterm.ui

import com.jetsetslow.omniterm.data.ssh.HostKeyApprovalRequest
import com.jetsetslow.omniterm.data.ssh.SshHostKeyTrust
import com.jetsetslow.omniterm.data.ssh.askingHostKeysAsCaller
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Host-key questions are shown one at a time, each with its own full time limit, and every way a
 * question can end without the user's answer to it refuses the key.
 */
class HostKeyApprovalQueueTest {
    private var shown: HostKeyApprovalRequest? = null
    private val queue = HostKeyApprovalQueue { shown = it }

    private fun question(host: String) =
        HostKeyApprovalRequest(host, "ssh-ed25519", "SHA256:$host", CompletableDeferred())

    private fun ask(host: String) = question(host).also(queue::ask)

    private fun HostKeyApprovalRequest.assertRefused() {
        assertTrue("$host is still open", deferred.isCompleted)
        assertFalse("$host was trusted", runBlocking { deferred.await() })
    }

    /** A connect waiting on [question] with a time limit of [limitMs], as JSch's thread does. */
    private fun kotlinx.coroutines.CoroutineScope.connect(
        question: HostKeyApprovalRequest,
        limitMs: Long,
        onAsking: () -> Unit = {},
    ): Deferred<Boolean> =
        async(Dispatchers.IO) {
            askingHostKeysAsCaller { SshHostKeyTrust.awaitApproval({ onAsking() }, question, limitMs) }
        }

    @Test
    fun `questions are shown one at a time in the order asked`() {
        val (a, b, c) = listOf(ask("a"), ask("b"), ask("c"))
        assertSame(a, shown)
        assertTrue(queue.answer(a, true))
        assertSame(b, shown)
        assertTrue(queue.answer(b, false))
        assertSame(c, shown)
        assertTrue(queue.answer(c, true))
        assertNull(shown)
        assertEquals(listOf(true, false, true), runBlocking { listOf(a, b, c).map { it.deferred.await() } })
    }

    @Test
    fun `the time limit starts when the question is shown, not while it waits`() = runBlocking {
        val a = ask("a")
        val b = ask("b")
        val connection = connect(b, LIMIT_MS)

        delay(LIMIT_MS * 3)
        assertFalse("refused while nobody could see it", b.deferred.isCompleted)

        val shownAt = System.nanoTime()
        queue.answer(a, true)
        assertSame(b, shown)
        assertFalse("an unanswered question is refused", withTimeout(10_000) { connection.await() })
        val openMs = (System.nanoTime() - shownAt) / 1_000_000
        assertTrue("shown for $openMs ms of its $LIMIT_MS ms", openMs >= LIMIT_MS)
        b.assertRefused()
    }

    @Test
    fun `a question no queue ever takes is refused at the limit`() = runBlocking {
        val lost = question("lost")
        assertFalse(withTimeout(10_000) { connect(lost, LIMIT_MS).await() })
        lost.assertRefused()
    }

    @Test
    fun `cancelling a connection refuses its question whether shown or waiting`() = runBlocking {
        val (a, b, c) = listOf(ask("a"), ask("b"), ask("c"))
        val connections = listOf(a, b).map { question ->
            val asking = CompletableDeferred<Unit>()
            // Cancelled before it has started, a connection asks nothing and has no question to refuse.
            connect(question, 60_000) { asking.complete(Unit) }.also { withTimeout(10_000) { asking.await() } }
        }

        // The waiting one goes without disturbing the one on screen.
        withTimeout(10_000) { connections[1].cancelAndJoin() }
        b.assertRefused()
        queue.withdraw(b)
        assertSame(a, shown)

        // The shown one goes, and the next that is still wanted takes its place.
        withTimeout(10_000) { connections[0].cancelAndJoin() }
        a.assertRefused()
        queue.withdraw(a)
        assertSame(c, shown)
        assertFalse(c.deferred.isCompleted)
    }

    @Test
    fun `a connection cancelled before it asks never asks`() = runBlocking {
        val late = question("late")
        var asked = false
        val connection = async(Dispatchers.IO) {
            coroutineContext[kotlinx.coroutines.Job]!!.cancel()
            assertFalse(askingHostKeysAsCaller { SshHostKeyTrust.awaitApproval({ asked = true }, late, 60_000) })
        }
        withTimeout(10_000) { connection.join() }
        assertFalse(asked)
        late.assertRefused()
    }

    @Test
    fun `a late tap on a withdrawn question does not answer the next one`() {
        val a = ask("a")
        val b = ask("b")
        queue.withdraw(a)
        assertSame(b, shown)

        assertFalse(queue.answer(a, true))
        assertSame(b, shown)
        assertFalse(b.deferred.isCompleted)
        a.assertRefused()
    }

    @Test
    fun `a tap on a question that just ended trusts nothing`() {
        val a = ask("a")
        // Refused by its time limit; the main thread has not taken it off the screen yet.
        a.deferred.complete(false)
        assertFalse(queue.answer(a, true))
        a.assertRefused()
        assertNull(shown)
    }

    @Test
    fun `a removed host's questions are refused and the next one is shown`() {
        val (shownFirst, other, waiting) = listOf(ask("removed"), ask("kept"), ask("removed"))
        queue.withdrawAll { it.host == "removed" }
        shownFirst.assertRefused()
        waiting.assertRefused()
        assertSame(other, shown)
        assertFalse(other.deferred.isCompleted)
    }

    @Test
    fun `closing refuses every question and any asked later`() {
        val open = listOf(ask("a"), ask("b"))
        queue.close()
        open.forEach { it.assertRefused() }
        assertNull(shown)
        ask("late").assertRefused()
        assertNull(shown)
    }

    @Test
    fun `two connections to one host with the same key are two questions`() {
        val first = ask("same")
        val second = ask("same")
        queue.answer(first, true)
        assertSame(second, shown)
        assertFalse("the first answer is not reused", second.deferred.isCompleted)
    }

    private companion object {
        const val LIMIT_MS = 300L
    }
}
