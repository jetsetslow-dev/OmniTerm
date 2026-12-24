package com.jetsetslow.omniterm

import android.app.Application
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.RemoteCommands
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.data.ssh.SshCredentials
import com.jetsetslow.omniterm.data.ssh.SshTransport
import com.jetsetslow.omniterm.data.ssh.TerminalSession
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.ProcessesTab
import com.jetsetslow.omniterm.ui.theme.MyApplicationTheme
import java.util.concurrent.Executors
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Processes shows its sort chips only once the first read lands. Before then nobody knows whether
 * the host reports disk and GPU use, and showing the chips anyway showed CPU and MEM alone, then
 * added DISK and GPU a moment later. The Flutter app keeps the same rule.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
@OptIn(ExperimentalCoroutinesApi::class)
class ProcessesFirstReadRobolectricTest {

    @get:Rule val composeTestRule = createComposeRule()

    /** Opens Processes on a stored host whose process read waits for [GatedProcesses.answer]; cleans up after [check]. */
    private fun withProcesses(check: (AppRepository, GatedProcesses) -> Unit) {
        assumeFalse("Robolectric native runtime is not available on Linux aarch64 hosts.", isLinuxAarch64())
        val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        Dispatchers.setMain(main)
        val store = ViewModelStore()
        val transport = GatedProcesses()
        var repository: AppRepository? = null
        var serverId: Int? = null
        try {
            val application = ApplicationProvider.getApplicationContext<Application>()
            val repo = AppRepository(AppDatabase.getDatabase(application))
            repository = repo
            val (model, server) = runBlocking {
                val id = repo.insertServer(ServerEntity(name = "Processes fixture", host = "fixture.invalid", username = "fixture")).toInt()
                serverId = id
                val model = withContext(main) { AppViewModel(application, transport) }
                store.put("test", model)
                waitWhileOnMain(main, 10_000) { model.servers.value.none { it.id == id } }
                withContext(main) { model.selectedServerId = id }
                model to withContext(main) { model.servers.value.single { it.id == id } }
            }

            composeTestRule.setContent { MyApplicationTheme { ProcessesTab(model, server) } }
            check(repo, transport)
        } finally {
            runBlocking {
                try {
                    clearViewModelsAndAwaitTerminalJobs(store, main)
                    repository?.let { repo -> serverId?.let { repo.getServerById(it)?.let { row -> repo.deleteServer(row) } } }
                } finally {
                    Dispatchers.resetMain()
                    main.close()
                }
            }
        }
    }

    @Test
    fun theSortChipsAppearOnceAndAllTogether() {
        withProcesses { repo, transport ->
            composeTestRule.waitUntil(10_000) {
                composeTestRule.onAllNodesWithText("Reading the process list…").fetchSemanticsNodes().isNotEmpty()
            }
            // The chips are tagged by field (and direction, on the one in use); a process row
            // also says CPU and MEM, so they are found by tag.
            fun chips() = composeTestRule.onAllNodes(
                SemanticsMatcher("a sort chip") { it.config.getOrNull(SemanticsProperties.TestTag)?.startsWith("processes.sort.") == true },
                useUnmergedTree = true,
            ).fetchSemanticsNodes().map { it.config[SemanticsProperties.TestTag] }
            assertEquals(emptyList<String>(), chips())

            transport.answer.complete(PROCESSES_WITH_DISK_USE)
            composeTestRule.waitUntil(10_000) {
                composeTestRule.onAllNodesWithText("DISK").fetchSemanticsNodes().isNotEmpty()
            }
            assertEquals(listOf("processes.sort.cpu.down", "processes.sort.mem", "processes.sort.disk"), chips())
            composeTestRule.onNodeWithText("Reading the process list…").assertDoesNotExist()

            // The sort runs either way (owner, 2026-12-08: an arrow, not words): CPU, busiest
            // first, has the down arrow; a second tap turns it round, and the choice is saved.
            composeTestRule.onNodeWithTag("processes.sort.cpu.down", useUnmergedTree = true).assertExists()
            composeTestRule.onNodeWithTag("processes.sort.cpu.down", useUnmergedTree = true).performClick()
            composeTestRule.waitUntil(5_000) {
                composeTestRule.onAllNodes(hasTestTag("processes.sort.cpu.up"), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
            }
            runBlocking { withTimeout(5_000) { while (repo.getSetting("process_sort_direction") != "reversed") delay(20) } }
            assertEquals("cpu", runBlocking { repo.getSetting("process_sort") })
            // Another reading starts its own way: busiest first.
            composeTestRule.onNodeWithTag("processes.sort.disk", useUnmergedTree = true).performClick()
            composeTestRule.waitUntil(5_000) {
                composeTestRule.onAllNodes(hasTestTag("processes.sort.disk.down"), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
            }
        }
    }

    @Test
    fun anIdleProcessLeavesOutTheCoresPartAndBusyBoxShowsNoCpuReading() {
        withProcesses { _, transport ->
            transport.answer.complete(PROCESSES_WITHOUT_CPU_USE)
            composeTestRule.waitUntil(10_000) {
                composeTestRule.onAllNodesWithText("idle").fetchSemanticsNodes().isNotEmpty()
            }

            // No cores' worth to name: the label is "CPU", not "CPU · 0 core".
            composeTestRule.onAllNodesWithText("CPU · 0 core").assertCountEquals(0)

            // Each card's text in composition order: the CPU figure sits right before its label.
            fun cpuOf(name: String): Pair<String, String> {
                val texts = composeTestRule.onNode(hasText(name)).fetchSemanticsNode().config[SemanticsProperties.Text].map { it.text }
                val label = texts.indexOfFirst { it.startsWith("CPU") }
                return texts[label - 1] to texts[label]
            }
            // An idle process still shows its real 0%; a small use keeps its cores; BusyBox's missing reading is a dash.
            assertEquals("0%" to "CPU", cpuOf("idle"))
            assertEquals("7.5%" to "CPU · 0.3 core", cpuOf("light"))
            assertEquals("—" to "CPU", cpuOf("busybox-ps"))
        }
    }

    /** A BusyBox row has no state: it must not draw the empty badge pill beside its name. */
    @Test
    fun aProcessWithoutAStateDrawsNoBadge() {
        withProcesses { _, transport ->
            transport.answer.complete(PROCESSES_WITHOUT_CPU_USE)
            composeTestRule.waitUntil(10_000) {
                composeTestRule.onAllNodesWithText("busybox-ps").fetchSemanticsNodes().isNotEmpty()
            }

            // The idle row has a state and draws its badge; the BusyBox row has none, so no
            // badge is drawn for it: no empty text is laid out for a badge beside its name.
            composeTestRule.onAllNodesWithText("S").assertCountEquals(2)
            assertEquals(
                "an empty badge was drawn for the stateless process",
                0,
                composeTestRule.onAllNodes(hasText(""), useUnmergedTree = true).fetchSemanticsNodes().size,
            )
        }
    }

    private fun isLinuxAarch64(): Boolean =
        System.getProperty("os.name").equals("Linux", ignoreCase = true) &&
            System.getProperty("os.arch").equals("aarch64", ignoreCase = true)

    private companion object {
        val PROCESSES_WITHOUT_CPU_USE = """
            PID USER %CPU %MEM VSZ ELAPSED STAT COMMAND
            101 root 0.0 1.5 2048 01:00 S idle
            102 root 30.0 1.5 2048 01:00 S light
            103 root 00:00:05 busybox-ps
            ${RemoteCommands.PROCESS_CORES_MARKER}
            4
        """.trimIndent()

        val PROCESSES_WITH_DISK_USE = """
            PID USER %CPU %MEM VSZ ELAPSED STAT COMMAND
            101 root 12.0 1.5 2048 01:00 S rsync
            ${RemoteCommands.PROCESS_SAMPLE_MARKER} 1000000000
            /proc/101/io:read_bytes: 1000
            /proc/101/io:write_bytes: 500
            ${RemoteCommands.PROCESS_SAMPLE_MARKER} 2000000000
            /proc/101/io:read_bytes: 2000
            /proc/101/io:write_bytes: 500
        """.trimIndent()
    }

    /** Holds the process read until the test lets it land; every other command answers nothing. */
    private class GatedProcesses : SshTransport {
        val answer = CompletableDeferred<String>()

        override suspend fun exec(creds: SshCredentials, command: String, stdin: String?): String =
            if (command == RemoteCommands.PROCESSES) answer.await() else ""

        override suspend fun execStream(
            creds: SshCredentials,
            command: String,
            stdin: String?,
            onChunk: suspend (String) -> Unit,
        ): String = ""

        override suspend fun testConnection(creds: SshCredentials): String? = null

        override suspend fun openShell(
            creds: SshCredentials,
            cols: Int,
            rows: Int,
            onPhaseChange: ((String) -> Unit)?,
        ): TerminalSession = IdleShell()
    }
}
