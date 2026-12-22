package com.jetsetslow.omniterm

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.jetsetslow.omniterm.data.Automation
import com.jetsetslow.omniterm.data.MetricHistoryEntity
import com.jetsetslow.omniterm.data.QuickScriptEntity
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.data.SimContainer
import com.jetsetslow.omniterm.data.mcp.McpAlert
import com.jetsetslow.omniterm.data.mcp.McpApprovalRequest
import com.jetsetslow.omniterm.data.mcp.McpBackend
import com.jetsetslow.omniterm.data.mcp.McpCaller
import com.jetsetslow.omniterm.data.mcp.McpToolError
import com.jetsetslow.omniterm.data.mcp.McpToolResult
import com.jetsetslow.omniterm.data.mcp.McpTools
import com.jetsetslow.omniterm.mcp.McpApprovals
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Waiting for the user's answer on the phone: a timeout is a no, denying everything answers every
 * waiter, and an answer arriving after its request timed out changes nothing. The existing seam
 * is [McpApprovals.ask]'s timeoutMs (the app passes McpSettings.APPROVAL_TIMEOUT_MS); these tests
 * pass a short one instead of waiting out the production two minutes.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class McpApprovalsRobolectricTest {
    private val app: Application = ApplicationProvider.getApplicationContext()

    private fun request() = McpApprovalRequest(
        clientName = "Claude Code",
        action = "Uptime",
        hosts = listOf("nas"),
        command = "uptime",
        dangerHits = emptyList(),
    )

    @After
    fun clearPending() = runBlocking {
        McpApprovals.denyAll()
        withTimeout(5_000) {
            while (McpApprovals.pending.value.isNotEmpty()) delay(10)
        }
    }

    private suspend fun awaitPending(count: Int) {
        withTimeout(5_000) {
            while (McpApprovals.pending.value.size < count) delay(10)
        }
    }

    /** The answer [asking] settles with, failing the test instead of hanging a broken waiter. */
    private suspend fun Deferred<Boolean>.answered(): Boolean = withTimeout(5_000) { await() }

    @Test
    fun askTimesOutToDeniedAndClearsPending() = runBlocking {
        val asking = async { McpApprovals.ask(app, request(), timeoutMs = SHORT_TIMEOUT_MS) }
        awaitPending(1)
        assertThat(asking.answered()).isFalse()
        assertWithMessage("a timed-out request does not stay waiting").that(McpApprovals.pending.value).isEmpty()
    }

    @Test
    fun denyAllAnswersEveryWaiter() = runBlocking {
        val first = async { McpApprovals.ask(app, request(), timeoutMs = LONG_TIMEOUT_MS) }
        val second = async { McpApprovals.ask(app, request(), timeoutMs = LONG_TIMEOUT_MS) }
        awaitPending(2)
        McpApprovals.denyAll()
        assertThat(first.answered()).isFalse()
        assertThat(second.answered()).isFalse()
        assertThat(McpApprovals.pending.value).isEmpty()
        Unit
    }

    @Test
    fun answerAfterTimeoutIsIgnored() = runBlocking {
        val asking = async { McpApprovals.ask(app, request(), timeoutMs = SHORT_TIMEOUT_MS) }
        awaitPending(1)
        val timedOutId = McpApprovals.pending.value.single().id
        assertThat(asking.answered()).isFalse()

        // A late answer for the dead request: nothing is pending, nothing is resurrected.
        McpApprovals.answer(timedOutId, approved = true)
        assertThat(McpApprovals.pending.value).isEmpty()

        // And it is not delivered to the next waiter either.
        val next = async { McpApprovals.ask(app, request(), timeoutMs = LONG_TIMEOUT_MS) }
        awaitPending(1)
        val nextId = McpApprovals.pending.value.single().id
        assertThat(nextId).isNotEqualTo(timedOutId)
        McpApprovals.answer(timedOutId, approved = true)
        assertWithMessage("the late answer leaves the new waiter waiting").that(McpApprovals.pending.value.map { it.id }).containsExactly(nextId)
        McpApprovals.denyAll()
        assertThat(next.answered()).isFalse()
        Unit
    }

    @Test
    fun aWaiterCancelledWhileWaitingIsNotApprovedByALateAnswer() = runBlocking {
        // The server closing cancels the call awaiting approval: answering it afterwards
        // must not approve anything (the waiter is cancelled, never handed the answer).
        val asking = async { McpApprovals.ask(app, request(), LONG_TIMEOUT_MS) }
        awaitPending(1)
        val id = McpApprovals.pending.value.single().id
        asking.cancel()
        McpApprovals.answer(id, approved = true)
        val failure = try {
            withTimeout(5_000) { asking.await() }
            null
        } catch (e: CancellationException) {
            e
        }
        assertThat(failure).isInstanceOf(CancellationException::class.java)
        assertThat(failure).isNotInstanceOf(TimeoutCancellationException::class.java)
        assertThat(McpApprovals.pending.value).isEmpty()
        Unit
    }

    /** McpTools over a backend whose approval is the real phone ask, so settings changing mid-wait meet the re-check. */
    private inner class WaitingBackend : McpBackend {
        var tokenHash: String? = null
        val runs = mutableListOf<List<Int>>()
        private val host = ServerEntity(id = 1, name = "nas", host = "10.0.0.1", username = "u")

        /** The saved script as the database now holds it; tests edit or delete it mid-wait. */
        var scriptRow: QuickScriptEntity? =
            QuickScriptEntity(id = 11, emoji = "", name = "Uptime", command = "uptime", color = "cyan")

        override suspend fun approve(request: McpApprovalRequest): Boolean =
            McpApprovals.ask(app, request, LONG_TIMEOUT_MS)
        override suspend fun exposedHosts(): List<ServerEntity> = listOf(host)
        override suspend fun currentTokenHash(): String? = tokenHash
        override suspend fun anyCommandAllowed(): Boolean = false
        override suspend fun scripts(): List<QuickScriptEntity> = listOfNotNull(scriptRow)
        override suspend fun run(
            script: QuickScriptEntity,
            servers: List<ServerEntity>,
            values: Map<String, String>?,
            by: String,
            notRun: List<Automation.HostResult>,
        ): Automation.RunResult {
            runs += servers.map { it.id }
            return Automation.RunResult(servers.map { Automation.HostResult(it.id, it.name, 0, "ok") }, runKey = "run-1")
        }
        override suspend fun latestMetric(serverId: Int): MetricHistoryEntity? = null
        override suspend fun activeAlerts(serverId: Int): List<McpAlert> = emptyList()
        override suspend fun containers(server: ServerEntity): Result<List<SimContainer>> =
            Result.failure(IllegalStateException("containers are not under test here"))
        override fun dangerHits(command: String): List<String> = emptyList()
    }

    private suspend fun runUptime(backend: WaitingBackend, tokenHash: String?): McpToolResult {
        val tool = McpTools(backend).all().single { it.name == "run_script" }
        val args = Json.parseToJsonElement("""{"script_id":11,"host_ids":[1]}""").jsonObject
        return try {
            tool.call(args, McpCaller("Claude Code", tokenHash = tokenHash))
        } catch (e: McpToolError) {
            McpToolResult(e.message.orEmpty(), isError = true, refused = e.refused)
        }
    }

    @Test
    fun tokenRotatedDuringTheRealApprovalWaitStopsTheRun() = runBlocking {
        val backend = WaitingBackend()
        val authenticated = "a".repeat(64)
        backend.tokenHash = authenticated
        val calling = async { runUptime(backend, authenticated) }
        awaitPending(1)
        backend.tokenHash = "b".repeat(64)
        McpApprovals.answer(McpApprovals.pending.value.single().id, approved = true)
        val refused = withTimeout(5_000) { calling.await() }
        assertWithMessage("rotating the token while the user decides still stops the run").that(refused.refused).isTrue()
        assertThat(refused.text).contains("AI access changed while this run waited for approval")
        assertThat(backend.runs).isEmpty()

        backend.tokenHash = authenticated
        val approving = async { runUptime(backend, authenticated) }
        awaitPending(1)
        McpApprovals.answer(McpApprovals.pending.value.single().id, approved = true)
        val ran = withTimeout(5_000) { approving.await() }
        assertThat(ran.refused).isFalse()
        assertThat(ran.isError).isFalse()
        assertWithMessage("the same token lets the granted run execute").that(backend.runs.single()).containsExactly(1)
        Unit
    }

    @Test
    fun aScriptDeletedOrEditedWhileWaitingForApprovalNeverRuns() = runBlocking {
        // Deleted during the wait: the approved preview is gone, so nothing runs.
        val deleted = WaitingBackend()
        val deleting = async { runUptime(deleted, tokenHash = null) }
        awaitPending(1)
        deleted.scriptRow = null
        McpApprovals.answer(McpApprovals.pending.value.single().id, approved = true)
        val deletedResult = withTimeout(5_000) { deleting.await() }
        assertThat(deletedResult.refused).isTrue()
        assertThat(deletedResult.text).contains("deleted while this run waited for approval")
        assertThat(deleted.runs).isEmpty()

        // Edited during the wait: a different command than the one previewed never runs either.
        val edited = WaitingBackend()
        val editing = async { runUptime(edited, tokenHash = null) }
        awaitPending(1)
        edited.scriptRow = edited.scriptRow!!.copy(command = "rm -rf /")
        McpApprovals.answer(McpApprovals.pending.value.single().id, approved = true)
        val editedResult = withTimeout(5_000) { editing.await() }
        assertThat(editedResult.refused).isTrue()
        assertThat(editedResult.text).contains("changed while this run waited for approval")
        assertThat(edited.runs).isEmpty()
        Unit
    }

    private companion object {
        const val SHORT_TIMEOUT_MS = 300L
        const val LONG_TIMEOUT_MS = 60_000L
    }
}
