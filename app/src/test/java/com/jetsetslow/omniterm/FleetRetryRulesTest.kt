package com.jetsetslow.omniterm

import com.jetsetslow.omniterm.data.FleetRunEntity
import com.jetsetslow.omniterm.data.FleetRunHistory
import com.jetsetslow.omniterm.ui.BroadcastResultItem
import com.jetsetslow.omniterm.ui.BroadcastStatus
import com.jetsetslow.omniterm.ui.FleetRetry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/** Which saved Fleet runs a retry can run again as they ran, and which of their hosts it runs. */
class FleetRetryRulesTest {

    private fun run(command: String, source: String = FleetRunHistory.SOURCE_FLEET, pushedFile: String? = null) =
        FleetRunEntity(runKey = "k", startedAt = 1, finishedAt = 2, command = command, source = source, pushedFile = pushedFile)

    @Test
    fun aRunIsRetriedFromTheHistoryOnlyWhenItCanRunAsItRan() {
        assertNull("a plain command", FleetRetry.problem(run("uptime")))
        assertNull("Tasker's run filled its values with their defaults, as a retry does", FleetRetry.problem(run("systemctl restart {{svc=nginx}}", FleetRunHistory.SOURCE_AUTOMATION)))
        assertNull("so did a schedule's", FleetRetry.problem(run("df {{path=/}}", FleetRunHistory.SOURCE_SCHEDULE)))
        assertNull("an AI assistant's plain command", FleetRetry.problem(run("uptime", FleetRunHistory.SOURCE_MCP)))
        assertNotNull("values typed in Broadcast are not kept", FleetRetry.problem(run("ping {{target}}")))
        assertNotNull("an AI assistant gave its own values, or typed braces of its own", FleetRetry.problem(run("echo {{host.name}}", FleetRunHistory.SOURCE_MCP)))
        assertNotNull("a pushed file is not kept", FleetRetry.problem(run("~/conf/", pushedFile = "app.conf")))
    }

    @Test
    fun aRetryRunsTheHostsWhoseLastAttemptDidNotSucceed() {
        fun item(id: Int, status: BroadcastStatus, attempt: Int = 1) = BroadcastResultItem(serverId = id, serverName = "h$id", status = status, attempt = attempt)
        val results = listOf(
            item(1, BroadcastStatus.Failure), item(1, BroadcastStatus.Success, attempt = 2),
            item(2, BroadcastStatus.Failure), item(2, BroadcastStatus.Failure, attempt = 2),
            item(3, BroadcastStatus.NotRun),
            item(4, BroadcastStatus.Success),
        )
        assertEquals(listOf(2 to 2, 3 to 1), FleetRetry.retryable(results).map { it.serverId to it.attempt })
        assertEquals(false, FleetRetry.isLatest(results[2], results))
        assertEquals(true, FleetRetry.isLatest(results[3], results))
    }

    @Test
    fun eachAttemptInTmuxHasItsOwnSession() {
        assertEquals("abc123", FleetRetry.tmuxRunId("abc123", 1))
        assertEquals("abc123-2", FleetRetry.tmuxRunId("abc123", 2))
    }
}
