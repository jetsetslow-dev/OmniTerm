package com.jetsetslow.omniterm

import android.app.Application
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
import com.jetsetslow.omniterm.ui.ComposeStackDraft
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

/**
 * Stack Update, exercised as it actually runs rather than as a command string.
 *
 * `ComposeCommandTest` already pins what the update script contains — four named stages, a
 * non-fatal pull, `build --pull`, `up -d`. What it cannot show is how the app behaves while that
 * script is running on a real host, and update is the slowest action in the app: a registry pull
 * followed by a local image build can go minutes between writes, and the build stage is exactly
 * where a private-registry pull failure lands on stderr.
 *
 * Three things can go wrong there and none of them are visible from the command string:
 * output could be buffered until the command exits (leaving the user watching an empty box through
 * the whole build), a non-fatal pull failure could be swallowed so the local-build fallback looks
 * like a silent success, and a failure-flavoured stream could be replayed automatically. The
 * handover names all three.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class ComposeStackUpdateStreamingRobolectricTest {
    private val project = "fixture-stack"
    private val workingDir = "/srv/fixture-stack"
    private val configFiles = "compose.yml"

    /**
     * Update's stages reach the popup while the command is still running, not in one batch at the
     * end. Pull and build are minutes apart on a real host.
     */
    @Test
    fun updateStreamsEachStageWhileStillRunning() = withUpdate { model, transport, main ->
        transport.emit("[1/4] Pulling images\n")
        waitWhileOnMain(main) { !model.actionStreamOutput.contains("[1/4]") }
        assertTrue("update must show it is still running", model.actionStreamRunning)
        assertFalse(
            "later stages must not already be present — that would mean output was batched",
            model.actionStreamOutput.contains("[4/4]"),
        )

        transport.emit("[2/4] Building images\n")
        waitWhileOnMain(main) { !model.actionStreamOutput.contains("[2/4]") }
        assertTrue("an earlier stage must not be dropped as later ones arrive", model.actionStreamOutput.contains("[1/4]"))

        transport.emit("[3/4] Recreating services\n[4/4] Checking services\n")
        transport.finish()
        waitWhileOnMain(main) { model.actionStreamRunning }
        for (stage in listOf("[1/4]", "[2/4]", "[3/4]", "[4/4]")) {
            assertTrue("stage $stage missing from the finished transcript", model.actionStreamOutput.contains(stage))
        }
    }

    /**
     * A pull that fails (private registry, no login) is non-fatal by design: the script carries on
     * and builds the image locally. The warning must still be readable afterwards, or that fallback
     * is indistinguishable from a clean pull.
     */
    @Test
    fun pullFailureStaysVisibleWhileTheLocalBuildProceeds() = withUpdate { model, transport, main ->
        transport.emit("[1/4] Pulling images\n")
        transport.emit("Warning: pull failed for fixture-stack, building locally instead\n")
        waitWhileOnMain(main) { !model.actionStreamOutput.contains("Warning:") }
        assertTrue("a non-fatal pull failure must not end the run", model.actionStreamRunning)

        transport.emit("[2/4] Building images\n[3/4] Recreating services\n[4/4] Checking services\n")
        transport.finish()
        waitWhileOnMain(main) { model.actionStreamRunning }

        assertTrue(
            "the pull warning must survive to the end — it is the only sign the image was built locally",
            model.actionStreamOutput.contains("Warning: pull failed"),
        )
        assertTrue("the local build must still have run", model.actionStreamOutput.contains("[2/4]"))
        assertTrue("the stack must still be recreated", model.actionStreamOutput.contains("[3/4]"))
        assertEquals("a tolerated pull failure must not re-run update", 1, transport.commands.size)
    }

    /** The Update button must send the audited update script, and send it exactly once. */
    @Test
    fun updateSendsTheAuditedScriptOnceAndNeverReplaysIt() = withUpdate { model, transport, main ->
        transport.emit("SSH Error: connection reset\n")
        transport.finish()
        waitWhileOnMain(main) { model.actionStreamRunning }

        assertEquals(
            "Update must send the same script ComposeCommandTest audits, not a hand-rolled variant",
            listOf(RemoteCommands.dockerComposeAction(project, workingDir, configFiles, "update", runtime = "docker")),
            transport.commands.toList(),
        )
        assertTrue("the failure must be shown, not swallowed", model.actionStreamOutput.contains("SSH Error"))
    }

    /**
     * A stack with no compose working directory cannot have an update run for it. It must say so
     * rather than dispatch a `cd ` into nowhere.
     */
    @Test
    fun aStackWithoutAWorkingDirectoryRunsNothing() = runBlocking {
        val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        Dispatchers.setMain(main)
        val store = ViewModelStore()
        val transport = UpdateTransport()
        try {
            val model = newModel(transport, store, main)
            withContext(main) { model.dockerStackUpdate("standalone", "", configFiles, "docker") }
            delay(300)
            assertEquals("no command may be dispatched for a stack with no compose dir", 0, transport.commands.size)
            assertTrue("the refusal must be explained", model.actionStreamOutput.isNotBlank())
            assertFalse(model.actionStreamRunning)
        } finally {
            transport.finish(); clearViewModelsAndAwaitTerminalJobs(store, main); Dispatchers.resetMain(); main.close()
        }
    }

    @Test
    fun stoppingServiceContainersDoesNotRequireItsDeletedComposeFile() = runBlocking {
        val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        Dispatchers.setMain(main)
        val store = ViewModelStore()
        val transport = UpdateTransport()
        transport.psOutput = listOf(
            "docker\tfirst\tfixture_front_1\tnginx\tUp 1 hour\t—\tfixture-stack\tfront\t/deleted/stack\tcompose.yml\t",
            "docker\tsecond\tfixture_front_2\tnginx\tUp 1 hour\t—\tfixture-stack\tfront\t/deleted/stack\tcompose.yml\t",
            "docker\tdb\tfixture_db_1\tnginx\tUp 1 hour\t—\tfixture-stack\tdb\t/deleted/stack\tcompose.yml\t",
            "podman\tother\tfixture_front_1\tnginx\tUp 1 hour\t—\tfixture-stack\tfront\t/deleted/stack\tcompose.yml\t",
        ).joinToString("\n")
        try {
            val model = newModel(transport, store, main)
            withContext(main) { model.loadDocker() }
            waitWhileOnMain(main) { model.dockerLoading || model.dockerContainers.size != 4 }
            withContext(main) {
                model.dockerStackServiceAction(project, "/deleted/stack", configFiles, "front", "serviceStop", runtime = "docker")
            }
            withTimeout(5_000) { while (transport.commands.isEmpty()) delay(10) }
            assertEquals("docker stop 'first' 'second' 2>&1", transport.commands.single())
            assertTrue("operation must stay pending while transport waits", model.actionStreamRunning)
        } finally {
            transport.finish(); clearViewModelsAndAwaitTerminalJobs(store, main); Dispatchers.resetMain(); main.close()
        }
    }

    /**
     * N3: a read-only Logs tap while a mutating Update streams must not cancel the update (the
     * panel shows one stream at a time; the tap is refused and the update runs to its end).
     */
    @Test
    fun updateSurvivesALogsTapWhileItRuns() = withUpdate { model, transport, main ->
        transport.emit("[1/4] Pulling images\n")
        waitWhileOnMain(main) { !model.actionStreamOutput.contains("[1/4]") }

        withContext(main) { model.dockerContainerLogs("c0ffee000001", "web-1", "docker") }
        delay(300)

        assertTrue("the update is still streaming", model.actionStreamRunning)
        assertTrue("its output is untouched", model.actionStreamOutput.contains("[1/4]"))
        assertEquals("no second command was streamed", 1, transport.commands.size)

        transport.emit("[4/4] Checking services\n")
        transport.finish()
        waitWhileOnMain(main) { model.actionStreamRunning }
        assertTrue(model.actionStreamOutput.contains("[4/4]"))
    }

    /** N4: a deploy attempted while an update streams is refused before anything is sent. */
    @Test
    fun deployIsRefusedWhileAStackUpdateStreams() = withUpdate { model, transport, main ->
        transport.emit("[1/4] Pulling images\n")
        waitWhileOnMain(main) { !model.actionStreamOutput.contains("[1/4]") }
        val hostId = model.selectedServerId
        val deployed = CompletableDeferred<Pair<Boolean, String>>()
        deployFixture(model, main, hostId, deployed)
        val (ok, msg) = withTimeout(5_000) { deployed.await() }
        assertFalse(msg, ok)
        assertTrue(msg, msg.contains("Another action is running"))
        assertTrue(
            "no deploy script was sent",
            transport.execCommands.none { "OMNITERM_DEPLOY_OK" in it },
        )
        assertEquals(1, transport.commands.size)
        assertTrue("the update is still streaming", model.actionStreamRunning)
        assertEquals("the refusal is the Builder-visible deploy outcome", false to msg, model.composeDeploySlot(hostId)?.result)
        assertFalse(model.isComposeDeployRunning(hostId))

        transport.finish()
        waitWhileOnMain(main) { model.actionStreamRunning }
    }

    /** N4, vice versa: no action-panel stream may start while a deploy is in flight. */
    @Test
    fun stackActionsAreRefusedWhileADeployRuns() = runBlocking {
        val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        Dispatchers.setMain(main)
        val store = ViewModelStore()
        val transport = UpdateTransport()
        transport.deployGate = CompletableDeferred()
        try {
            val model = newModel(transport, store, main)
            val hostId = model.selectedServerId
            val deployed = CompletableDeferred<Pair<Boolean, String>>()
            deployFixture(model, main, hostId, deployed)
            withTimeout(5_000) { transport.deployStarted.await() }
            assertTrue("the deploy is in flight in VM-visible state", model.isComposeDeployRunning(hostId))
            assertTrue(model.composeDeployRunning)

            withContext(main) {
                model.dockerStackUpdate(project, workingDir, configFiles, "docker")
                model.dockerContainerLogs("c0ffee000001", "web-1", "docker")
            }
            delay(300)
            assertTrue("no stream started over the deploy", transport.commands.isEmpty())
            assertFalse(model.actionStreamRunning)

            transport.deployGate?.complete(Unit)
            val (ok, msg) = withTimeout(5_000) { deployed.await() }
            assertTrue(msg, ok)
            assertFalse("the gate clears when the deploy lands", model.composeDeployRunning)
            assertEquals(true to msg, model.composeDeploySlot(hostId)?.result)
        } finally {
            transport.deployGate?.complete(Unit)
            transport.finish(); clearViewModelsAndAwaitTerminalJobs(store, main); Dispatchers.resetMain(); main.close()
        }
    }

    /** Begin the fixture draft and deploy it, reporting the outcome into [deployed]. */
    private suspend fun deployFixture(
        model: AppViewModel,
        main: CoroutineDispatcher,
        hostId: Int?,
        deployed: CompletableDeferred<Pair<Boolean, String>>,
    ) {
        withContext(main) { model.beginComposeDraft(ComposeStackDraft(projectName = project)) }
        withContext(main) {
            model.deployComposeStack(
                "/srv/$project/$configFiles", project, "services: {}\n",
                workingDir = workingDir, configFiles = configFiles, runtime = "docker", expectedServerId = hostId,
            ) { ok, out -> deployed.complete(ok to out) }
        }
    }

    private fun withUpdate(body: suspend (AppViewModel, UpdateTransport, CoroutineDispatcher) -> Unit) = runBlocking {
        // Real time: AppViewModel does its database work on Dispatchers.IO.
        val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        Dispatchers.setMain(main)
        val store = ViewModelStore()
        val transport = UpdateTransport()
        try {
            val model = newModel(transport, store, main)
            withContext(main) { model.dockerStackUpdate(project, workingDir, configFiles, "docker") }
            withTimeout(5_000) { while (transport.commands.isEmpty()) delay(10) }
            body(model, transport, main)
        } finally {
            transport.finish()
            clearViewModelsAndAwaitTerminalJobs(store, main)
            Dispatchers.resetMain()
            main.close()
        }
    }

    private suspend fun newModel(
        transport: UpdateTransport,
        store: ViewModelStore,
        main: CoroutineDispatcher,
    ): AppViewModel {
        val application = ApplicationProvider.getApplicationContext<Application>()
        val repository = AppRepository(AppDatabase.getDatabase(application))
        val id = repository.insertServer(
            ServerEntity(name = "Stack fixture", host = "fixture.invalid", username = "fixture"),
        ).toInt()
        val model = withContext(main) { AppViewModel(application, transport) }
        store.put("test", model)
        waitWhileOnMain(main, 10_000) { model.servers.value.none { it.id == id } }
        withContext(main) { model.selectedServerId = id }
        return model
    }

    /**
     * Holds the stream open so the test controls exactly when each stage lands. A channel rather
     * than a shared flow: `execStream` then returns precisely when the last chunk has been
     * delivered, so the assertions never race a drain timer.
     */
    private class UpdateTransport : SshTransport {
        val commands = CopyOnWriteArrayList<String>()
        /** Every one-shot `exec` command, for the deploy script (which is not streamed). */
        val execCommands = CopyOnWriteArrayList<String>()
        private val chunks = Channel<String>(Channel.UNLIMITED)

        suspend fun emit(chunk: String) { chunks.send(chunk) }
        fun finish() { chunks.close() }

        var psOutput = ""

        /** Gate that can hold a deploy's script open; [deployStarted] fires when it arrives. */
        @Volatile var deployGate: CompletableDeferred<Unit>? = null
        val deployStarted = CompletableDeferred<Unit>()
        @Volatile var deployOutput = " Container web-1 Started\nOMNITERM_DEPLOY_OK\n"

        // loadDocker() runs as update's onComplete; it must find nothing rather than fail.
        override suspend fun exec(creds: SshCredentials, command: String, stdin: String?): String {
            execCommands.add(command)
            if ("OMNITERM_DEPLOY_OK" in command) {
                deployStarted.complete(Unit)
                deployGate?.await()
                return deployOutput
            }
            return if (command.contains("ps -a --no-trunc")) psOutput else ""
        }

        override suspend fun execStream(
            creds: SshCredentials,
            command: String,
            stdin: String?,
            onChunk: suspend (String) -> Unit,
        ): String {
            commands.add(command)
            val transcript = StringBuilder()
            for (chunk in chunks) {
                transcript.append(chunk)
                onChunk(chunk)
            }
            return transcript.toString()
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
