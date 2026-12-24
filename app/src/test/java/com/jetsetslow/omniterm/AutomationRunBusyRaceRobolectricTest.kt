package com.jetsetslow.omniterm

import android.app.Application
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.data.AnsiblePlaybookEntity
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.data.ssh.SshCredentials
import com.jetsetslow.omniterm.data.ssh.SshTransport
import com.jetsetslow.omniterm.data.ssh.TerminalSession
import com.jetsetslow.omniterm.ui.AppViewModel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

/**
 * A second automation run started while one is streaming must not touch the winner's
 * shared busy/output state: the loser used to clear `automationBusy` and the output
 * (and append its refusal), blanking the dialog of a run still going. The winner here
 * is a playbook whose stream is held open; both a direct suspend call and the
 * view-model `…Now` entry point try to start a rival run against it. Also pinned:
 * the stale-run-dir sweep runs on the control host before the new run dir is synced.
 *
 * Robolectric like `FleetDiagnosticStreamingRobolectricTest`: the runs go through the
 * real view model, which needs an Android application, and instrumentation would only
 * run behind an opt-in here.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class AutomationRunBusyRaceRobolectricTest {

    @Test
    fun loserRunLeavesTheWinnersBusyAndOutputAlone() = runBlocking {
        // Real time: AppViewModel deliberately does database work on Dispatchers.IO.
        val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        Dispatchers.setMain(main)
        val store = ViewModelStore()
        val transport = HeldPlaybookTransport()
        try {
            val application = ApplicationProvider.getApplicationContext<Application>()
            val database = AppDatabase.getDatabase(application)
            // The run targets every saved host: one an earlier test left would add its own line to the output.
            withContext(Dispatchers.IO) { database.clearAllTables() }
            val repository = AppRepository(database)
            val hostId = repository.insertServer(
                ServerEntity(name = "Race control", host = "fixture.invalid", username = "fixture"),
            ).toInt()
            val playbookId = repository.insertAnsiblePlaybook(
                AnsiblePlaybookEntity(
                    name = "Race Playbook",
                    controlHostId = hostId,
                    rawYaml = "- hosts: all\n  tasks: []\n",
                ),
            ).toInt()
            val model = withContext(main) { AppViewModel(application, transport) }
            store.put("test", model)
            waitWhileOnMain(main, 10_000) { model.servers.value.none { it.id == hostId } }

            withContext(main) { model.runAnsiblePlaybookNow(playbookId, checkMode = false) }
            waitWhileOnMain(main, 10_000) {
                !model.automationBusy || !model.automationOutput.contains("first chunk")
            }
            withContext(main) {
                assertTrue(model.automationOutputVisible)
                assertEquals("Ansible: Race Playbook", model.automationRunTitle)
            }
            val events = transport.events.toList()
            val sweepAt = events.indexOfFirst { "find '/home/fixture/.omniterm-ansible'" in it }
            val syncAt = events.indexOfFirst { "mkdir -p" in it }
            assertTrue("the stale-run sweep ran on the control host: $events", sweepAt >= 0)
            assertTrue("…before this run's dir was synced: $events", syncAt > sweepAt)

            // A direct rival call refuses without a trace on the shared state.
            val refusal = runCatching { model.runAnsiblePlaybook(playbookId, checkMode = false) }.exceptionOrNull()
            assertTrue("refused: $refusal", refusal is IllegalStateException)
            assertEquals("An automation run is already in progress.", refusal?.message)

            // And so does the entry point the buttons use — with the winner's dialog
            // closed (its banner showing), a refused second attempt must not reopen
            // it or touch the winner's stream: it says so on its own notice instead.
            withContext(main) {
                model.hideAutomationOutput()
                assertFalse(model.automationOutputVisible)
            }
            withContext(main) { model.runTerraformPlanNow(playbookId) }
            withContext(main) { } // flush main's queue past the rival launch task

            withContext(main) {
                assertTrue("the winner is still busy", model.automationBusy)
                assertEquals("the winner's stream is untouched", "first chunk\n", model.automationOutput)
                assertFalse("the loser must not reopen the winner's dialog", model.automationOutputVisible)
                assertEquals(
                    "the refused attempt is said, not swallowed",
                    application.getString(R.string.automation_run_already_running),
                    model.automationAlreadyRunningNotice,
                )
            }

            // Deleting the running playbook is refused the same way, by id.
            val deleteRefusal = runCatching {
                model.deleteAnsiblePlaybook(
                    AnsiblePlaybookEntity(id = playbookId, name = "Race Playbook", controlHostId = hostId, rawYaml = ""),
                )
            }.exceptionOrNull()
            assertTrue("delete refused: $deleteRefusal", deleteRefusal is IllegalStateException)
            assertEquals(
                "'Race Playbook' is running. Wait for the run to finish, then delete it.",
                deleteRefusal?.message,
            )
            withContext(main) {
                assertEquals(playbookId, model.runningAnsiblePlaybookId)
            }

            transport.release.complete(Unit)
            waitWhileOnMain(main, 10_000) { model.automationBusy }
            withContext(main) {
                assertFalse(model.automationBusy)
                assertNull(model.runningAnsiblePlaybookId)
                assertFalse("finishing does not reopen a dialog the user closed", model.automationOutputVisible)
                assertTrue(model.automationOutput.contains("last chunk"))
                model.dismissAutomationAlreadyRunningNotice()
                assertNull(model.automationAlreadyRunningNotice)
            }
        } finally {
            if (!transport.release.isCompleted) transport.release.complete(Unit)
            clearViewModelsAndAwaitTerminalJobs(store, main)
            Dispatchers.resetMain()
            main.close()
        }
    }

    /** One-shot commands answer from the script; the playbook stream is held open. */
    private class HeldPlaybookTransport : SshTransport {
        val release = CompletableDeferred<Unit>()
        val events = CopyOnWriteArrayList<String>()

        override suspend fun exec(creds: SshCredentials, command: String, stdin: String?): String {
            events.add("exec:$command")
            return when {
                command == "pwd" -> "/home/fixture\n"
                "OT-WRITTEN" in command -> "OT-WRITTEN\n"
                else -> ""
            }
        }

        override suspend fun execStream(
            creds: SshCredentials,
            command: String,
            stdin: String?,
            onChunk: suspend (String) -> Unit,
        ): String {
            events.add("stream:$command")
            if ("ansible-playbook" !in command) return "OMNITERM_RC=0\n"
            onChunk("first chunk\n")
            release.await()
            onChunk("last chunk\nOMNITERM_RC=0\n")
            return "first chunk\nlast chunk\nOMNITERM_RC=0\n"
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
