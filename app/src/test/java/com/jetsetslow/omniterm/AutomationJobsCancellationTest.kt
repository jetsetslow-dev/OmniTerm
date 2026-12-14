package com.jetsetslow.omniterm

import com.jetsetslow.omniterm.automation.runAutomationAndDeliver
import com.jetsetslow.omniterm.data.Automation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test

/**
 * A stopped automation job still tells its waiter how it ended: the stopped result is
 * delivered under NonCancellable (a suspending delivery completes despite the cancel) and
 * the CancellationException is then rethrown rather than swallowed into a normal finish.
 * Real time on purpose (runBlocking), like CodeEditorTest's bounded-worker tests.
 */
class AutomationJobsCancellationTest {

    private val stopped = Automation.RunResult(emptyList(), "stopped")

    @Test
    fun cancelledRunDeliversItsStoppedResultThenRethrows() = runBlocking {
        var delivered: Automation.RunResult? = null
        var shutdowns = 0
        val job = async {
            runAutomationAndDeliver(
                run = {
                    delay(60_000)
                    Automation.RunResult(emptyList(), "unreachable")
                },
                stopped = { stopped },
                failed = { Automation.RunResult(emptyList(), it.message) },
                shutdown = { shutdowns++ },
                deliver = { result ->
                    delay(50)
                    delivered = result
                },
            )
        }
        delay(100)
        job.cancel()
        try {
            job.await()
            fail("a cancelled run must rethrow, not finish normally")
        } catch (expected: CancellationException) {
            // expected
        }
        assertEquals(stopped, delivered)
        assertEquals(1, shutdowns)
    }

    @Test
    fun successfulRunDeliversAndDoesNotThrow() = runBlocking {
        val ok = Automation.RunResult(emptyList(), null)
        var delivered: Automation.RunResult? = null
        runAutomationAndDeliver(
            run = { ok },
            stopped = { stopped },
            failed = { error("unreachable") },
            shutdown = {},
            deliver = { delivered = it },
        )
        assertEquals(ok, delivered)
    }

    @Test
    fun failedRunDeliversTheFailureResult() = runBlocking {
        var delivered: Automation.RunResult? = null
        runAutomationAndDeliver(
            run = { throw IllegalStateException("boom") },
            stopped = { stopped },
            failed = { Automation.RunResult(emptyList(), it.message) },
            shutdown = {},
            deliver = { delivered = it },
        )
        assertEquals(Automation.RunResult(emptyList(), "boom"), delivered)
    }
}
