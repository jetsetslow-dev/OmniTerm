package com.jetsetslow.omniterm

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.net.Uri
import androidx.core.content.IntentCompat
import androidx.compose.ui.test.assertAll
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.ViewModelProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.BroadcastStatus
import com.jetsetslow.omniterm.ui.FleetTargetMode
import com.jetsetslow.omniterm.ui.Screen
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import java.util.UUID

/**
 * A rolling Fleet run over SSH to the repository's provisioned disposable host, listed twice: one
 * host at a time, the first fails, so the second is not run. The second card's own Retry runs it
 * alone, then "Retry all failed (1)" the first (owner, 2026-12-04: "retry individually as well as
 * retry all failed"): each is its host's second attempt in the same run, and the two, ending the
 * same way, share one card, in Broadcast and in History, and one section of the report that Share
 * hands to the share sheet as a file. A run saved as Tasker saves one is retried from History.
 * Allowing half the hosts to fail, the second runs after the first fails, and the cards can be
 * narrowed to the failed host or to a text. With both at once, the host that fails is retried while
 * the other still runs (owner, 2026-12-29): the other ends only once that retry has run.
 */
class E2eRollingFleetTest {
    @get:Rule val composeRule = createAndroidComposeRule<MainActivity>()

    @Test fun aRollingRunStopsAtAFailureRetryRunsTheRestAndShareAttachesTheRun() = runBlocking<Unit> {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("omniterm_e2e_rolling_fleet") == "yes")
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val repository = AppRepository(AppDatabase.getDatabase(context))
        val vm = ViewModelProvider(composeRule.activity)[AppViewModel::class.java]
        withTimeout(15_000) { while (vm.servers.value.none { it.name == "E2E Foreground Demo" }) delay(20) }
        val host = vm.servers.value.single { it.name == "E2E Foreground Demo" }
        assertEquals("Use the repository fixture endpoint", args.getString("host", "127.0.0.1"), host.host)
        assertEquals("Use the repository fixture port", (args.getString("port")?.toIntOrNull() ?: 2205), host.port)
        val originalScreen = vm.currentScreen
        val originalTab = vm.fleetTabIndex
        val originalDraft = vm.broadcastCommandText
        val originalPreset = vm.broadcastPreset
        val originalMode = vm.broadcastTargetMode
        val originalTargets = vm.broadcastTargetServerIds.toSet()
        val originalTmux = vm.broadcastInTmux
        val originalBatch = vm.broadcastBatchSize
        val originalStop = vm.broadcastStopOnFailure
        val originalPercent = vm.broadcastFailurePercent
        // The same fixture under a second name: two hosts for the batches, one machine to clean up.
        // A run cut off before its cleanup left its copy; it would join this run's hosts.
        repository.getAllServers().filter { it.name == COPY }.forEach { repository.deleteServerAndDependents(it.id) }
        val copyId = repository.insertServer(host.copy(id = 0, name = COPY)).toInt()
        val marker = "/tmp/omniterm-e2e-rolling-${UUID.randomUUID().toString().take(8)}"
        // Fails the first time anything runs it, succeeds every time after.
        val command = "f=$marker; if [ -f \"\$f\" ]; then echo again; else touch \"\$f\"; echo first; exit 3; fi"
        // Catches the share sheet's start, keeps its intent and stops it opening over the test.
        val shares = java.util.concurrent.CopyOnWriteArrayList<Intent>()
        val chooser = object : Instrumentation.ActivityMonitor() {
            override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? =
                if (intent.action == Intent.ACTION_CHOOSER) {
                    shares.add(intent)
                    Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null)
                } else {
                    null
                }
        }
        var monitoring = false
        val screenshotsBlocked = composeRule.allowE2eScreenshots(vm)
        try {
            withTimeout(15_000) { while (vm.servers.value.none { it.id == copyId }) delay(20) }
            val previousProbe = vm.lastTelemetryStartMs
            composeRule.runOnUiThread { vm.isAppLocked = false; vm.refreshAllServers() }
            withTimeout(10_000) { while (!vm.isRefreshing && vm.lastTelemetryStartMs <= previousProbe) delay(20) }
            withTimeout(30_000) { while (vm.isRefreshing) delay(20) }
            for (id in listOf(host.id, copyId)) {
                assertEquals("A real probe must reach the fixture: ${vm.manualRefreshError}", "online", vm.servers.value.single { it.id == id }.status)
            }
            composeRule.runOnUiThread {
                vm.updateBroadcastInTmux(false)
                vm.updateBroadcastBatchSize(0)
                vm.updateBroadcastFailurePercent(0)
                vm.broadcastCommandText = ""
                vm.broadcastPreset = null
                vm.broadcastTargetMode = FleetTargetMode.Servers
                vm.broadcastTargetServerIds.clear()
                vm.broadcastTargetServerIds.addAll(listOf(host.id, copyId))
                vm.broadcastResults.clear()
                vm.fleetTabIndex = 1
                vm.navigateTo(Screen.Fleet)
            }
            composeRule.waitForIdle()

            // Below Run with sudo the rolling controls start under the fold: scroll to them as a user would.
            composeRule.onNodeWithTag("fleet.broadcast.batch.1").performScrollTo().performClick()
            composeRule.waitForIdle()
            assertEquals(1, vm.broadcastBatchSize)
            if (!vm.broadcastStopOnFailure) composeRule.onNodeWithTag("fleet.broadcast.stop_on_failure").performScrollTo().performClick()
            composeRule.waitForIdle()
            assertTrue(vm.broadcastStopOnFailure)

            val field = composeRule.onNodeWithTag("fleet.broadcast.command")
            field.performTextClearance()
            field.performTextInput(command)
            composeRule.onNodeWithTag("fleet.broadcast.run").performClick()
            composeRule.onNodeWithText("Runs on 1 at a time, in this order, and stops after a batch with a failure.", substring = true)
                .assertIsDisplayed()
            composeRule.onNodeWithText("Run").performClick()
            withTimeout(60_000) { while (!vm.isBroadcastExecuting) delay(20) }
            withTimeout(90_000) { while (vm.isBroadcastExecuting) delay(50) }

            val first = vm.broadcastResults.toList()
            assertEquals(first.toString(), listOf(BroadcastStatus.Failure, BroadcastStatus.NotRun), first.map { it.status })
            assertTrue(first[0].output, first[0].output.contains("first"))
            assertEquals("Exited with status 3.", first[0].note)
            assertEquals("Not run: ${first[0].serverName} did not succeed, and the run stops on a failure.", first[1].note)
            composeRule.onNodeWithText("not run").assertIsDisplayed()
            composeRule.onNodeWithText("Retry all failed (2)").assertIsDisplayed()
            composeRule.onNodeWithTag("fleet.output.${first[0].serverId}.retry").assertIsDisplayed()
            composeRule.saveScreen("fleet-retry-1-each-failed-card-has-retry")

            // The host that was not run, on its own: the run's rolling choice says one at a time.
            composeRule.onNodeWithTag("fleet.output.${first[1].serverId}.retry").performScrollTo().performClick()
            composeRule.onNodeWithText("Run again on 1 host?").assertIsDisplayed()
            composeRule.saveScreen("fleet-retry-2-one-host-confirmation")
            composeRule.onNodeWithText("Run").performClick()
            withTimeout(60_000) { while (!vm.isBroadcastExecuting) delay(20) }
            withTimeout(90_000) { while (vm.isBroadcastExecuting) delay(50) }
            val one = vm.broadcastResults.toList()
            assertEquals(one.toString(), listOf(BroadcastStatus.Failure to 1, BroadcastStatus.Success to 2), one.map { it.status to it.attempt })
            composeRule.onNodeWithTag("fleet.output.${first[1].serverId}.attempt", useUnmergedTree = true).assertTextEquals("Attempt 2")
            composeRule.onNodeWithText("Retry all failed (1)").assertIsDisplayed()
            composeRule.saveScreen("fleet-retry-3-one-retried-attempt-2")

            composeRule.onNodeWithTag("fleet.broadcast.retry").performClick()
            composeRule.onNodeWithText("Run again on 1 host?").assertIsDisplayed()
            composeRule.onNodeWithText("Run").performClick()
            withTimeout(60_000) { while (!vm.isBroadcastExecuting) delay(20) }
            withTimeout(90_000) { while (vm.isBroadcastExecuting) delay(50) }
            val retried = vm.broadcastResults.toList()
            assertEquals("each is its host's second attempt", listOf(2, 2), retried.map { it.attempt })
            composeRule.saveScreen("fleet-retry-4-all-retried")
            assertEquals(retried.toString(), listOf(BroadcastStatus.Success, BroadcastStatus.Success), retried.map { it.status })
            assertEquals("The cards keep their order", first.map { it.serverId }, retried.map { it.serverId })
            retried.forEach { assertTrue(it.output, it.output.contains("again")) }
            // Both ended the same way, so they share one card that names them.
            val names = retried.joinToString(", ") { it.serverName }
            val shared = "fleet.output.${retried.first().serverId}.hosts"
            composeRule.onNodeWithText("2 hosts, same result").assertIsDisplayed()
            composeRule.onNodeWithTag(shared).assertTextEquals(names)
            composeRule.onAllNodesWithTag("fleet.output.${retried.last().serverId}").assertCountEquals(0)

            instrumentation.addMonitor(chooser)
            monitoring = true
            composeRule.onNodeWithTag("fleet.broadcast.share").performClick()
            withTimeout(10_000) { while (shares.isEmpty()) delay(50) }
            val send = checkNotNull(IntentCompat.getParcelableExtra(shares.single(), Intent.EXTRA_INTENT, Intent::class.java))
            assertEquals(Intent.ACTION_SEND, send.action)
            val report = checkNotNull(send.getStringExtra(Intent.EXTRA_TEXT)) { "A short run goes in the message too" }
            assertTrue(report, report.startsWith("$ $command\n"))
            assertTrue("The two hosts share one section", report.contains("== $names · Attempt 2 · complete\nagain"))
            val uri = checkNotNull(IntentCompat.getParcelableExtra(send, Intent.EXTRA_STREAM, Uri::class.java))
            assertTrue("The receiving app may read the file", send.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
            val attached = context.contentResolver.openInputStream(uri)!!.use { it.readBytes().toString(Charsets.UTF_8) }
            assertEquals("The attached file is the same run, through the app's provider", report, attached)

            // The retries are the run's, in History: one run, each host's two attempts, the
            // retried two sharing one card as on Broadcast.
            val runs = repository.fleetRunsFlow.first()
            val retry = runs.maxBy { it.run.startedAt }.run
            assertEquals("one run, not one for each retry", 2, repository.fleetRunHosts(retry.id).count { it.attempt == 2 })
            assertEquals(2, runs.single { it.run.id == retry.id }.succeeded)
            composeRule.runOnUiThread { vm.openFleetRun(retry.runKey) }
            composeRule.waitUntil(10_000) { runCatching { composeRule.onNodeWithTag("fleet.history.details").assertExists() }.isSuccess }
            // The live card and the history's: the same tag, in two windows.
            composeRule.onAllNodesWithTag(shared).assertCountEquals(2).assertAll(hasText(names))
            composeRule.saveScreen("fleet-retry-5-history-keeps-both-attempts")
            composeRule.onNodeWithText("Back").performClick()
            composeRule.onNodeWithText("Close").performClick()
            composeRule.waitForIdle()

            // A run Tasker started that failed on the host, saved as the automation runner saves one,
            // is retried from History: the run comes onto the cards and the host's second attempt
            // is added to it (owner: "offered for Tasker/MCP-started runs in History too").
            val tasker = "e2e-tasker-${UUID.randomUUID().toString().take(8)}"
            // Asked for before History's list has it, as a link to a run saved a moment ago is:
            // the list opens first, and the run opens once it arrives (it opened the list instead).
            composeRule.runOnUiThread { vm.openFleetRun(tasker) }
            composeRule.waitUntil(10_000) { runCatching { composeRule.onNodeWithTag("fleet.history.list").assertExists() }.isSuccess }
            repository.recordFleetRun(
                com.jetsetslow.omniterm.data.FleetRunEntity(
                    runKey = tasker, startedAt = System.currentTimeMillis(), finishedAt = System.currentTimeMillis(),
                    command = "echo tasker-retry-ok", source = com.jetsetslow.omniterm.data.FleetRunHistory.SOURCE_AUTOMATION,
                    timeoutMs = com.jetsetslow.omniterm.data.Automation.RUN_TIMEOUT_MS,
                ),
                listOf(com.jetsetslow.omniterm.data.FleetRunHistory.host(host.id, host.name, BroadcastStatus.Failure.name, "Exited with status 1.", "", truncated = false)),
            )
            val taskerRun = repository.fleetRunsFlow.first { runs -> runs.any { it.run.runKey == tasker } }.single { it.run.runKey == tasker }.run
            // One failed host is one card, so the retry is that card's own, not a run-wide one.
            val cardRetry = "fleet.history.output.${host.id}.retry"
            composeRule.waitUntil(10_000) { runCatching { composeRule.onNodeWithTag(cardRetry).assertExists() }.isSuccess }
            composeRule.onNodeWithTag(cardRetry).assertTextEquals("Retry")
            composeRule.saveScreen("fleet-retry-6-history-tasker-run")
            composeRule.onNodeWithTag(cardRetry).performClick()
            composeRule.onNodeWithText("Run again on 1 host?").assertIsDisplayed()
            composeRule.saveScreen("fleet-retry-7-history-retry-confirmation")
            composeRule.onNodeWithText("Run").performClick()
            withTimeout(60_000) { while (!vm.isBroadcastExecuting) delay(20) }
            withTimeout(90_000) { while (vm.isBroadcastExecuting) delay(50) }
            assertEquals(listOf(Triple(host.id, BroadcastStatus.Success, 2)), vm.broadcastResults.map { Triple(it.serverId, it.status, it.attempt) })
            // The attempt is in the history from its start, running; its result is saved just after the run ends.
            withTimeout(10_000) {
                while (repository.fleetRunHosts(taskerRun.id).let { rows -> rows.size < 2 || rows.any { it.status == BroadcastStatus.Running.name } }) delay(50)
            }
            assertEquals(
                "Tasker's run, with the host's second attempt",
                listOf("Failure" to 1, "Success" to 2),
                repository.fleetRunHosts(taskerRun.id).map { it.status to it.attempt },
            )
            assertEquals(com.jetsetslow.omniterm.data.FleetRunHistory.SOURCE_AUTOMATION, repository.fleetRunsFlow.first().single { it.run.runKey == tasker }.run.source)
            composeRule.saveScreen("fleet-retry-8-history-retry-done")

            // Allowing half the hosts to fail, the second runs after the first fails. Coming back to
            // Broadcast with no cards shows its controls again, and closes the history.
            composeRule.runOnUiThread { vm.clearBroadcastOutputs(); vm.fleetTabIndex = 0 }
            composeRule.waitForIdle()
            composeRule.runOnUiThread { vm.fleetTabIndex = 1 }
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("fleet.broadcast.failures.50").performScrollTo().performClick()
            composeRule.waitForIdle()
            assertEquals(50, vm.broadcastFailurePercent)
            val again = composeRule.onNodeWithTag("fleet.broadcast.command")
            again.performTextClearance()
            again.performTextInput(command.replace(marker, "$marker-share"))
            composeRule.onNodeWithTag("fleet.broadcast.run").performClick()
            composeRule.onNodeWithText("Runs on 1 at a time, in this order, and stops once more than 50% of the hosts have failed.", substring = true)
                .assertIsDisplayed()
            composeRule.onNodeWithText("Run").performClick()
            withTimeout(60_000) { while (!vm.isBroadcastExecuting) delay(20) }
            withTimeout(90_000) { while (vm.isBroadcastExecuting) delay(50) }
            val allowed = vm.broadcastResults.toList()
            assertEquals(allowed.toString(), listOf(BroadcastStatus.Failure, BroadcastStatus.Success), allowed.map { it.status })

            // One failed and one did not: "Failed only" leaves the first, a text from the other's
            // output leaves that one, and nothing is hidden once both are off again.
            val failedCard = "fleet.output.${allowed[0].serverId}"
            val doneCard = "fleet.output.${allowed[1].serverId}"
            composeRule.onAllNodesWithTag(failedCard).assertCountEquals(1)
            composeRule.onAllNodesWithTag(doneCard).assertCountEquals(1)
            composeRule.onNodeWithTag("fleet.outputs.failed").performClick()
            composeRule.waitForIdle()
            composeRule.onAllNodesWithTag(failedCard).assertCountEquals(1)
            composeRule.onAllNodesWithTag(doneCard).assertCountEquals(0)
            composeRule.onNodeWithTag("fleet.outputs.showing").assertTextEquals("Showing 1 of 2 hosts")
            composeRule.onNodeWithTag("fleet.outputs.failed").performClick()
            composeRule.onNodeWithTag("fleet.outputs.search").performTextInput("AGAIN")
            composeRule.waitForIdle()
            composeRule.onAllNodesWithTag(failedCard).assertCountEquals(0)
            composeRule.onAllNodesWithTag(doneCard).assertCountEquals(1)
            composeRule.onNodeWithTag("fleet.outputs.search").performTextClearance()
            composeRule.waitForIdle()
            composeRule.onAllNodesWithTag(failedCard).assertCountEquals(1)
            composeRule.onAllNodesWithTag(doneCard).assertCountEquals(1)

            // Both at once: the first to run fails, the second waits for a third run, the retry, which
            // the run's card starts, and then the run opened in History.
            for ((index, fromHistory) in listOf(false, true).withIndex()) {
                val beside = "d=$marker-beside-$index; mkdir -p \"\$d\"; if mkdir \"\$d/1\" 2>/dev/null; then echo first; exit 3; " +
                    "elif mkdir \"\$d/2\" 2>/dev/null; then i=0; while [ ! -d \"\$d/3\" ] && [ \$i -lt 60 ]; do sleep 1; i=\$((i+1)); done; " +
                    "[ -d \"\$d/3\" ] && echo waited; else mkdir \"\$d/3\"; echo retried; fi"
                composeRule.runOnUiThread {
                    vm.updateBroadcastBatchSize(0)
                    vm.runFleetBroadcast(beside, listOf(host.id, copyId))
                }
                withTimeout(30_000) { while (vm.broadcastResults.none { it.status == BroadcastStatus.Failure }) delay(50) }
                val failedId = vm.broadcastResults.single { it.status == BroadcastStatus.Failure }.serverId
                fun otherStatus() = vm.broadcastResults.single { it.serverId != failedId }.status
                assertEquals("the other host still runs", BroadcastStatus.Running, otherStatus())
                val retryTag = if (fromHistory) "fleet.history.output.$failedId.retry" else "fleet.output.$failedId.retry"
                if (fromHistory) {
                    val saved = repository.fleetRunsFlow.first { runs -> runs.any { "$marker-beside-$index" in it.run.command } }
                    val shown = saved.single { "$marker-beside-$index" in it.run.command }.run
                    composeRule.runOnUiThread { vm.openFleetRun(shown.runKey) }
                }
                composeRule.waitUntil(10_000) { runCatching { composeRule.onNodeWithTag(retryTag).assertExists() }.isSuccess }
                composeRule.onNodeWithTag(retryTag).performScrollTo().assertIsDisplayed()
                composeRule.saveScreen(if (fromHistory) "fleet-retry-11-history-while-another-runs" else "fleet-retry-9-while-another-runs")
                assertEquals("the other host still runs at the retry", BroadcastStatus.Running, otherStatus())
                composeRule.onNodeWithTag(retryTag).performClick()
                composeRule.onNodeWithText("Run again on 1 host?").assertIsDisplayed()
                // Fleet's history gives way to the cards, where the retry runs on.
                if (fromHistory) composeRule.onNodeWithTag("fleet.history.details").assertDoesNotExist()
                composeRule.onNodeWithText("Run").performClick()
                withTimeout(90_000) { while (vm.isBroadcastExecuting) delay(50) }
                val besides = vm.broadcastResults.associateBy { it.serverId }
                assertEquals(besides.toString(), listOf(BroadcastStatus.Success, BroadcastStatus.Success), besides.values.map { it.status })
                assertEquals("the failed host's second attempt", 2, besides.getValue(failedId).attempt)
                assertTrue(besides.toString(), besides.getValue(failedId).output.contains("retried"))
                assertTrue(besides.toString(), besides.values.single { it.serverId != failedId }.output.contains("waited"))
                composeRule.saveScreen(if (fromHistory) "fleet-retry-12-history-both-done" else "fleet-retry-10-both-done")
            }
        } finally {
            // Android's monitor list is null until one is added: removing first would hide the failure.
            if (monitoring) instrumentation.removeMonitor(chooser)
            composeRule.runOnUiThread {
                if (vm.isBroadcastExecuting) vm.stopFleetBroadcast()
            }
            withTimeout(30_000) { while (vm.isBroadcastExecuting) delay(50) }
            // Removes the marker from the fixture with one more plain run on the original host.
            composeRule.runOnUiThread {
                vm.updateBroadcastBatchSize(0)
                vm.runFleetBroadcast("rm -rf $marker $marker-share $marker-beside-0 $marker-beside-1", listOf(host.id))
            }
            withTimeout(60_000) { while (vm.isBroadcastExecuting) delay(50) }
            composeRule.runOnUiThread {
                vm.updateBroadcastInTmux(originalTmux)
                vm.updateBroadcastBatchSize(originalBatch)
                vm.updateBroadcastStopOnFailure(originalStop)
                vm.updateBroadcastFailurePercent(originalPercent)
                vm.broadcastResults.clear()
                vm.broadcastCommandText = originalDraft
                vm.broadcastPreset = originalPreset
                vm.broadcastTargetMode = originalMode
                vm.broadcastTargetServerIds.clear()
                vm.broadcastTargetServerIds.addAll(originalTargets)
                vm.fleetTabIndex = originalTab
                vm.navigateTo(originalScreen)
            }
            repository.deleteServerAndDependents(copyId)
            runCatching { composeRule.blockE2eScreenshots(vm, screenshotsBlocked) }
        }
    }

    private companion object {
        const val COPY = "E2E Rolling Copy"
    }
}
