package com.jetsetslow.omniterm

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.compose.LocalLifecycleOwner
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
import com.jetsetslow.omniterm.ui.FullScreenEditorHost
import com.jetsetslow.omniterm.ui.INFRA_TAB_BUILDER
import com.jetsetslow.omniterm.ui.INFRA_TAB_STACKS
import com.jetsetslow.omniterm.ui.InfraScreen
import com.jetsetslow.omniterm.ui.LocalFullScreenEditorHost
import com.jetsetslow.omniterm.ui.classifySshConnectionFailure
import com.jetsetslow.omniterm.ui.theme.MyApplicationTheme
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import org.junit.Assert.assertEquals

/**
 * The Stacks screen's own state: the Scale dialog starts from the service's real running count,
 * a failed Edit-in-Builder read belongs to its host and can be dismissed, a compose file that cannot
 * be read never opens an empty Builder, and a list that failed is an error on its own tab only.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w320dp-h800dp")
class InfraScreenStatesRobolectricTest {
    @get:Rule val compose = createComposeRule()

    private lateinit var main: CoroutineDispatcher

    @Before
    fun skipOnAarch64() = assumeFalse(
        "Robolectric native runtime is not available on Linux aarch64 hosts.",
        System.getProperty("os.name").equals("Linux", ignoreCase = true) &&
            System.getProperty("os.arch").equals("aarch64", ignoreCase = true),
    )

    private val runningContainer =
        "docker\tc0ffee000001\tweb-1\tnginx\tUp 1 minute\t8080:80\tmedia\tweb\t/srv/media\tdocker-compose.yml\t2026-12-12"
    private val exitedContainer =
        "docker\tc0ffee000001\tweb-1\tnginx\tExited (0) 2 hours ago\t8080:80\tmedia\tweb\t/srv/media\tdocker-compose.yml\t2026-12-12"

    /** The screen over a real view model and database, with two saved hosts (a selected, b spare). */
    private fun withScreen(body: suspend (AppViewModel, FakeTransport, Int, Int) -> Unit) = runBlocking {
        val dispatcher = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        main = dispatcher
        Dispatchers.setMain(dispatcher)
        val store = ViewModelStore()
        val transport = FakeTransport()
        var a = 0
        var b = 0
        try {
            val application = ApplicationProvider.getApplicationContext<Application>()
            val repository = AppRepository(AppDatabase.getDatabase(application))
            a = repository.insertServer(ServerEntity(name = "a", host = "a.invalid", username = "fixture")).toInt()
            b = repository.insertServer(ServerEntity(name = "b", host = "b.invalid", username = "fixture")).toInt()
            val model = withContext(main) { AppViewModel(application, transport) }
            store.put("test", model)
            waitWhileOnMain(main, 10_000) { model.servers.value.count { it.id == a || it.id == b } < 2 }
            withContext(main) { model.selectedServerId = a }
            body(model, transport, a, b)
        } finally {
            try {
                clearViewModelsAndAwaitTerminalJobs(store, main)
                val repository = AppRepository(AppDatabase.getDatabase(ApplicationProvider.getApplicationContext<Application>()))
                listOf(a, b).filter { it != 0 }.forEach { id -> repository.getServerById(id)?.let { repository.deleteServer(it) } }
            } finally {
                Dispatchers.resetMain()
                dispatcher.close()
            }
        }
    }

    private fun showScreen(model: AppViewModel) {
        compose.setContent {
            MyApplicationTheme {
                CompositionLocalProvider(
                    LocalFullScreenEditorHost provides remember { FullScreenEditorHost() },
                    LocalLifecycleOwner provides AnyThreadLifecycle,
                ) {
                    InfraScreen(model)
                }
            }
        }
    }

    /** The stack card is on screen before a test taps its menu. */
    private fun awaitStackCard() {
        compose.waitUntil(10_000) {
            compose.onAllNodesWithTag("infra.stack.docker.media").fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun editInBuilder() {
        compose.onNodeWithTag("infra.stack.docker.media.more").performClick()
        compose.onNodeWithTag("infra.stack.docker.media.edit").performClick()
    }

    /** The question before an unsaved draft is replaced is up. */
    private fun awaitBuilderQuestion() {
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Keep editing").fetchSemanticsNodes().isNotEmpty() }
    }

    /** A draft with one edit on [host], so it counts as unsaved. */
    private suspend fun seedUnsavedDraft(model: AppViewModel, host: Int) {
        val draft = ComposeStackDraft(projectName = "unsaved")
        withContext(main) {
            model.beginComposeDraft(draft, expectedServerId = host)
            model.updateComposeDraft(model.activeComposeGeneration, draft.copy(stackName = "edited"))
        }
    }

    @Test
    fun scaleStartsAtTheRealRunningCountSoZeroStaysZero() = withScreen { model, transport, a, _ ->
        transport.psOutput = exitedContainer
        withContext(main) { model.loadDocker() }
        waitWhileOnMain(main, 10_000) { model.dockerLoading || model.dockerContainers.isEmpty() }
        withContext(main) {
            model.beginStackScale("media", "/srv/media", "docker-compose.yml", "web", "docker", a, running = 0)
        }
        showScreen(model)
        awaitStackCard()

        compose.onNode(hasSetTextAction()).assertTextContains("0")
        compose.onNodeWithText("Scale").performClick()
        withTimeout(5_000) { while (transport.streamed.isEmpty()) delay(10) }
        assertTrue(transport.streamed.single().second, "--scale 'web'=0" in transport.streamed.single().second)
    }

    @Test
    fun aFailedBuilderReadIsShownForItsHostAndCanBeDismissed() = withScreen { model, transport, a, b ->
        transport.psOutput = runningContainer
        transport.composeReadOutput = "SSH Error: permission denied"
        withContext(main) { model.loadDocker() }
        waitWhileOnMain(main, 10_000) { model.dockerLoading || model.dockerContainers.isEmpty() }
        showScreen(model)
        awaitStackCard()
        val error = classifySshConnectionFailure("SSH Error: permission denied").userMessage

        fun editInBuilder() {
            compose.onNodeWithTag("infra.stack.docker.media.more").performClick()
            compose.onNodeWithTag("infra.stack.docker.media.edit").performClick()
        }

        editInBuilder()
        compose.waitUntil(10_000) { compose.onAllNodesWithText(error).fetchSemanticsNodes().isNotEmpty() }

        withContext(main) { model.selectedServerId = b }
        compose.waitForIdle()
        compose.onAllNodesWithText(error).assertCountEquals(0)

        withContext(main) { model.selectedServerId = a }
        awaitStackCard()
        editInBuilder()
        compose.waitUntil(10_000) { compose.onAllNodesWithText(error).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription("Dismiss").performClick()
        compose.waitForIdle()
        compose.onAllNodesWithText(error).assertCountEquals(0)
    }

    /** The host answers the same for a missing file and one it may not read; an empty Builder would deploy over it. */
    @Test
    fun aComposeFileThatCannotBeReadIsAnErrorAndLeavesTheDraftAlone() = withScreen { model, transport, a, _ ->
        transport.psOutput = runningContainer
        transport.composeReadOutput = "OMNITERM_NO_FILE"
        withContext(main) { model.loadDocker() }
        waitWhileOnMain(main, 10_000) { model.dockerLoading || model.dockerContainers.isEmpty() }
        val draft = ComposeStackDraft(projectName = "unsaved")
        withContext(main) { model.beginComposeDraft(draft, expectedServerId = a) }
        showScreen(model)
        awaitStackCard()

        compose.onNodeWithTag("infra.stack.docker.media.more").performClick()
        compose.onNodeWithTag("infra.stack.docker.media.edit").performClick()
        compose.waitUntil(10_000) {
            compose.onAllNodesWithText("Could not read compose file", substring = true).fetchSemanticsNodes().isNotEmpty()
        }
        withContext(main) {
            assertEquals(INFRA_TAB_STACKS, model.activeInfraTab)
            assertEquals("unsaved", model.activeComposeDraft?.projectName)
        }
    }

    /** Edit in Builder over an unsaved draft asks first; Keep editing opens the Builder with the old text. */
    @Test
    fun keepEditingOpensTheBuilderWithTheOldDraft() = withScreen { model, transport, a, _ ->
        transport.psOutput = runningContainer
        transport.composeReadOutput = "services:\n  web:\n    image: nginx\n"
        withContext(main) { model.loadDocker() }
        waitWhileOnMain(main, 10_000) { model.dockerLoading || model.dockerContainers.isEmpty() }
        seedUnsavedDraft(model, a)
        showScreen(model)
        awaitStackCard()

        editInBuilder()
        awaitBuilderQuestion()
        compose.onNodeWithText("Keep editing").performClick()
        compose.waitForIdle()

        withContext(main) {
            assertEquals(INFRA_TAB_BUILDER, model.activeInfraTab)
            assertEquals("edited", model.activeComposeDraft?.stackName)
        }
        assertTrue("the stack's file is not read before the answer", transport.streamed.none { it.second.startsWith("cat ") })
    }

    /** Replace reads the stack's file and seeds the Builder with it. */
    @Test
    fun replaceOpensTheStackInTheBuilder() = withScreen { model, transport, a, _ ->
        transport.psOutput = runningContainer
        transport.composeReadOutput = "services:\n  web:\n    image: nginx\n"
        withContext(main) { model.loadDocker() }
        waitWhileOnMain(main, 10_000) { model.dockerLoading || model.dockerContainers.isEmpty() }
        seedUnsavedDraft(model, a)
        showScreen(model)
        awaitStackCard()

        editInBuilder()
        awaitBuilderQuestion()
        compose.onNodeWithText("Replace").performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Editing existing stack").fetchSemanticsNodes().isNotEmpty() }
        withContext(main) {
            assertEquals(INFRA_TAB_BUILDER, model.activeInfraTab)
            assertEquals("/srv/media/docker-compose.yml", model.activeComposeDraft?.composeFilePath)
        }
    }

    /** A draft with no changes is opened directly, as before: no question. */
    @Test
    fun aDraftWithoutChangesOpensWithoutAQuestion() = withScreen { model, transport, a, _ ->
        transport.psOutput = runningContainer
        transport.composeReadOutput = "services:\n  web:\n    image: nginx\n"
        withContext(main) { model.loadDocker() }
        waitWhileOnMain(main, 10_000) { model.dockerLoading || model.dockerContainers.isEmpty() }
        withContext(main) { model.beginComposeDraft(ComposeStackDraft(projectName = "clean"), expectedServerId = a) }
        showScreen(model)
        awaitStackCard()

        editInBuilder()
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Editing existing stack").fetchSemanticsNodes().isNotEmpty() }
        compose.onAllNodesWithText("Keep editing").assertCountEquals(0)
    }

    /** A read that fails after Replace keeps the old draft and shows the error. */
    @Test
    fun aFailedReadAfterReplaceKeepsTheDraft() = withScreen { model, transport, a, _ ->
        transport.psOutput = runningContainer
        transport.composeReadOutput = "SSH Error: permission denied"
        withContext(main) { model.loadDocker() }
        waitWhileOnMain(main, 10_000) { model.dockerLoading || model.dockerContainers.isEmpty() }
        seedUnsavedDraft(model, a)
        showScreen(model)
        awaitStackCard()

        editInBuilder()
        awaitBuilderQuestion()
        compose.onNodeWithText("Replace").performClick()
        val error = classifySshConnectionFailure("SSH Error: permission denied").userMessage
        compose.waitUntil(10_000) { compose.onAllNodesWithText(error).fetchSemanticsNodes().isNotEmpty() }
        withContext(main) {
            assertEquals(INFRA_TAB_STACKS, model.activeInfraTab)
            assertEquals("edited", model.activeComposeDraft?.stackName)
        }
    }

    /** A read answered after the user switched hosts seeds neither host's Builder. */
    @Test
    fun anAnswerAfterAHostSwitchDoesNotSeedTheBuilder() = withScreen { model, transport, a, b ->
        transport.psOutput = runningContainer
        transport.composeReadOutput = "services:\n  web:\n    image: nginx\n"
        withContext(main) { model.loadDocker() }
        waitWhileOnMain(main, 10_000) { model.dockerLoading || model.dockerContainers.isEmpty() }
        seedUnsavedDraft(model, a)
        transport.composeReadGate = CompletableDeferred()
        showScreen(model)
        awaitStackCard()

        editInBuilder()
        awaitBuilderQuestion()
        compose.onNodeWithText("Replace").performClick()
        withTimeout(5_000) { transport.composeReadStarted.await() }
        withContext(main) { model.selectedServerId = b }
        transport.composeReadGate?.complete(Unit)
        // The read's end is shown by the Edit buttons becoming usable again.
        compose.waitUntil(10_000) {
            compose.onAllNodesWithTag("infra.stack.docker.media.edit").fetchSemanticsNodes()
                .singleOrNull()?.config?.contains(androidx.compose.ui.semantics.SemanticsProperties.Disabled) == false
        }

        withContext(main) {
            assertEquals("b's Builder is untouched", null, model.activeComposeDraft)
            assertEquals(INFRA_TAB_STACKS, model.activeInfraTab)
            model.selectedServerId = a
            assertEquals("a's draft is untouched too", "edited", model.activeComposeDraft?.stackName)
        }
    }

    /** At 320dp and font scale 2.0 the question lays out whole: the message scrolls, it is not cut. */
    @Test
    @Config(fontScale = 2.0f)
    fun theBuilderQuestionIsNotCutAtTheLargestScale() = withScreen { model, transport, a, _ ->
        transport.psOutput = runningContainer
        transport.composeReadOutput = "services:\n  web:\n    image: nginx\n"
        withContext(main) { model.loadDocker() }
        waitWhileOnMain(main, 10_000) { model.dockerLoading || model.dockerContainers.isEmpty() }
        seedUnsavedDraft(model, a)
        showScreen(model)
        awaitStackCard()

        editInBuilder()
        awaitBuilderQuestion()
        compose.waitForIdle()
        val question = compose.onAllNodes(isRoot(), useUnmergedTree = true).fetchSemanticsNodes()
            .flatMap { it.textLayouts() }
            .filter {
                val text = it.layoutInput.text.text
                text == "Replace Builder draft?" || text == "Keep editing" || text == "Replace" ||
                    text.startsWith("The Builder has unsaved changes")
            }
        assertEquals("the title, the message and both answers", 4, question.size)
        assertEquals(emptyList<String>(), question.filter { it.isCut() || it.runsPastItsWidth() }.map { it.layoutInput.text.text })
    }

    @Test
    fun aListThatFailedSaysSoOnItsOwnTabAndTheStacksStay() = withScreen { model, transport, _, _ ->
        transport.psOutput = runningContainer
        transport.imagesOutput = "SSH Error: connection lost before the command finished"
        withContext(main) { model.loadDocker() }
        waitWhileOnMain(main, 10_000) { model.dockerLoading || model.dockerContainers.isEmpty() }
        showScreen(model)
        awaitStackCard()
        compose.onNodeWithText("Images").performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Could not load images").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Retry").assertExists()
    }

    /** Podman hangs, Docker answers: its stacks show with the reason, and Podman's are not "down". */
    @Test
    fun aRuntimeThatHangsIsNamedAboveTheOthersStacks() = withScreen { model, transport, a, _ ->
        val repository = AppRepository(AppDatabase.getDatabase(ApplicationProvider.getApplicationContext<Application>()))
        transport.psOutput = runningContainer + "\n" + runningContainer.replace("docker\t", "podman\t").replace("media", "books")
        withContext(main) { model.loadDocker() }
        waitWhileOnMain(main, 10_000) { model.dockerLoading || model.dockerContainers.size < 2 }
        withTimeout(10_000) { while (repository.getStacksForServer(a).size < 2) delay(20) }

        transport.psOutput = "$runningContainer\n!PARTIAL podman did not answer within 10s"
        withContext(main) { model.loadDocker() }
        waitWhileOnMain(main, 10_000) { model.dockerLoading || model.dockerNotes.isEmpty() }
        showScreen(model)
        awaitStackCard()
        compose.onNodeWithTag("infra.partial.$INFRA_TAB_STACKS").assertExists()
        compose.onNodeWithText("podman did not answer within 10s").assertExists()
        compose.onNodeWithTag("infra.stack.podman.books").assertDoesNotExist()

        transport.psOutput = runningContainer
        withContext(main) { model.loadDocker() }
        waitWhileOnMain(main, 10_000) { model.dockerLoading || model.dockerNotes.isNotEmpty() }
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("infra.stack.podman.books").fetchSemanticsNodes().isNotEmpty() }
    }

    /** Answers the container probes, streams actions, and records every streamed command. */
    private class FakeTransport : SshTransport {
        @Volatile var psOutput = ""
        @Volatile var composeReadOutput = ""
        @Volatile var imagesOutput = ""
        /** Holds a compose-file read open, and signals that one started. */
        @Volatile var composeReadGate: CompletableDeferred<Unit>? = null
        val composeReadStarted = CompletableDeferred<Unit>()
        val streamed = CopyOnWriteArrayList<Pair<String, String>>()

        override suspend fun exec(creds: SshCredentials, command: String, stdin: String?): String =
            when (command) {
                RemoteCommands.DOCKER_PS -> psOutput
                RemoteCommands.DOCKER_IMAGES -> imagesOutput
                else -> ""
            }

        override suspend fun execStream(
            creds: SshCredentials,
            command: String,
            stdin: String?,
            onChunk: suspend (String) -> Unit,
        ): String {
            streamed.add(creds.host to command)
            if (command.startsWith("cat ")) {
                composeReadStarted.complete(Unit)
                composeReadGate?.await()
                onChunk(composeReadOutput)
                return composeReadOutput
            }
            return ""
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
