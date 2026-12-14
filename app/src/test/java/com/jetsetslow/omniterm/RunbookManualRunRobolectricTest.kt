package com.jetsetslow.omniterm

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.data.AlertRuleEntity
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.FleetRunHistory
import com.jetsetslow.omniterm.data.HostChecks
import com.jetsetslow.omniterm.data.QuickScriptEntity
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.data.ssh.SshCredentials
import com.jetsetslow.omniterm.data.ssh.SshTransport
import com.jetsetslow.omniterm.data.ssh.TerminalSession
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.FleetBroadcastView
import com.jetsetslow.omniterm.ui.theme.MyApplicationTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import org.junit.Assume.assumeFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

/**
 * U4-11: the runbook popup's manual Run must carry the runbook source, so a host left out of
 * Fleet still runs. Only the popup's automatic confirm passed SOURCE_RUNBOOK; once that was
 * skipped (host offline at open) or cancelled, the Run button ran as a Fleet run, the host
 * was filtered out, and its card read "This host was removed."
 *
 * Renders the popup's own view ([FleetBroadcastView]) with the popup's host lists directly:
 * the popup itself is a Dialog, whose window lifecycle Robolectric cannot host here.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
@OptIn(ExperimentalCoroutinesApi::class)
class RunbookManualRunRobolectricTest {

    @get:Rule val composeTestRule = createComposeRule()

    @Test
    fun manualRunFromTheRunbookPopupReachesAHostLeftOutOfFleet() {
        assumeFalse("Robolectric native runtime is not available on Linux aarch64 hosts.", isLinuxAarch64())
        val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        Dispatchers.setMain(main)
        val store = ViewModelStore()
        val repo = AppRepository(AppDatabase.getDatabase(ApplicationProvider.getApplicationContext<Application>()))
        val transport = AnsweringHost()
        var hostId = 0
        var scriptId = 0
        var ruleId = 0
        try {
            val application = ApplicationProvider.getApplicationContext<Application>()
            val model = runBlocking {
                hostId = repo.insertServer(
                    ServerEntity(
                        name = "Runbook fixture", host = "runbook.invalid", username = "fixture",
                        status = "online", inFleet = false,
                    ),
                ).toInt()
                repo.insertSetting("broadcast_in_tmux", "false")
                repo.insertScript(
                    QuickScriptEntity(emoji = "LIN", name = "Runbook fixture script", command = "uptime", color = "cyan"),
                )
                scriptId = repo.getAllScripts().single { it.name == "Runbook fixture script" }.id
                repo.insertRule(
                    AlertRuleEntity(
                        serverId = hostId, metricName = HostChecks.FAILED_SERVICES,
                        thresholdValue = 0f, severity = "WARNING", runbookScriptId = scriptId,
                    ),
                )
                ruleId = repo.getAllRules().single { it.runbookScriptId == scriptId }.id
                val model = withContext(main) { AppViewModel(application, transport) }
                store.put("test", model)
                waitWhileOnMain(main, 10_000) { model.servers.value.none { it.id == hostId } }
                withContext(main) {
                    model.updateBroadcastInTmux(false)
                    model.openRunbook(ruleId, hostId)
                }
                waitWhileOnMain(main, 10_000) { !model.pendingRunbookConfirm }
                // The automatic confirm was skipped/cancelled: the manual Run button is next.
                withContext(main) { model.pendingRunbookConfirm = false }
                model
            }

            // The view model's own probe may have marked the fixture host offline by now;
            // the popup opens on its row as saved, so refresh the snapshot as online.
            runBlocking { repo.updateReachability(hostId, "online", 5) }
            val host = checkNotNull(runBlocking { repo.getServerById(hostId) })
            composeTestRule.setContent {
                MyApplicationTheme {
                    CompositionLocalProvider(LocalLifecycleOwner provides AnyThreadLifecycle) {
                        FleetBroadcastView(
                            model,
                            listOf(host).filter(model::isFleetPickable),
                            allHosts = listOf(host),
                            runSource = FleetRunHistory.SOURCE_RUNBOOK,
                        )
                    }
                }
            }
            composeTestRule.waitUntil(10_000) {
                composeTestRule.onAllNodesWithTag("fleet.broadcast.run").fetchSemanticsNodes().isNotEmpty()
            }
            composeTestRule.onNodeWithTag("fleet.broadcast.run").performSemanticsAction(SemanticsActions.OnClick)
            composeTestRule.waitUntil(10_000) {
                composeTestRule.onAllNodesWithText("Run").fetchSemanticsNodes().isNotEmpty()
            }
            composeTestRule.onNodeWithText("Run").performSemanticsAction(SemanticsActions.OnClick)

            // The command reaches the out-of-Fleet host instead of a "host was removed" card.
            composeTestRule.waitUntil(10_000) {
                transport.commands.any { it.second == "uptime" }
            }
        } finally {
            runBlocking {
                try {
                    clearViewModelsAndAwaitTerminalJobs(store, main)
                    if (ruleId != 0) repo.getAllRules().find { it.id == ruleId }?.let { repo.deleteRule(it) }
                    if (scriptId != 0) repo.getAllScripts().find { it.id == scriptId }?.let { repo.deleteScript(it) }
                    if (hostId != 0) repo.getServerById(hostId)?.let { repo.deleteServer(it) }
                } finally {
                    Dispatchers.resetMain()
                    main.close()
                }
            }
        }
    }

    private fun isLinuxAarch64(): Boolean =
        System.getProperty("os.name").equals("Linux", ignoreCase = true) &&
            System.getProperty("os.arch").equals("aarch64", ignoreCase = true)

    /** Records streamed commands; "uptime" answers with fixture output. */
    private class AnsweringHost : SshTransport {
        val commands = CopyOnWriteArrayList<Pair<String, String>>()

        override suspend fun exec(creds: SshCredentials, command: String, stdin: String?): String = ""

        override suspend fun execStream(
            creds: SshCredentials,
            command: String,
            stdin: String?,
            onChunk: suspend (String) -> Unit,
        ): String {
            commands.add(creds.host to command)
            if (command != "uptime") return ""
            onChunk("up 3 days, load 0.42\n")
            return "up 3 days, load 0.42\n"
        }

        override suspend fun testConnection(creds: SshCredentials): String? = null

        override suspend fun openShell(
            creds: SshCredentials,
            cols: Int,
            rows: Int,
            onPhaseChange: ((String) -> Unit)?,
        ): TerminalSession = IdleShell()
    }
}
