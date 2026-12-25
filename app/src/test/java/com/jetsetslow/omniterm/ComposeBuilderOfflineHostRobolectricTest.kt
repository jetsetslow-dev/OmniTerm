package com.jetsetslow.omniterm

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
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
import com.jetsetslow.omniterm.ui.ComposeBuilder
import com.jetsetslow.omniterm.ui.FullScreenEditorHost
import com.jetsetslow.omniterm.ui.LocalFullScreenEditorHost
import com.jetsetslow.omniterm.ui.theme.MyApplicationTheme
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.concurrent.Executors

/**
 * The Compose Builder kept Deploy enabled, with no word about the host, after its host went
 * offline: it looked the host up once, so a status change never reached it. It follows the host
 * both ways, and the draft stays put. What is typed as raw YAML is part of that draft.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
@OptIn(ExperimentalCoroutinesApi::class)
class ComposeBuilderOfflineHostRobolectricTest {

    @get:Rule val composeTestRule = createComposeRule()

    private val offlineNote = "Builder fixture is offline. Your changes stay here until it is back, even if you switch hosts."

    @Test
    fun deployFollowsTheHostGoingOfflineAndComingBack() = withBuilder { _, repo, id ->
        val deploy = hasText("Deploy Stack") and hasClickAction()
        // Every launch marks the saved hosts offline until they have been checked again.
        composeTestRule.waitUntil(10_000) { composeTestRule.onAllNodes(deploy and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        composeTestRule.onNodeWithText(offlineNote).assertDoesNotExist()

        runBlocking { repo.updateReachability(id, "offline", 0) }
        composeTestRule.waitUntil(10_000) {
            composeTestRule.onAllNodesWithText(offlineNote).fetchSemanticsNodes().isNotEmpty()
        }
        composeTestRule.onNode(deploy).assertIsNotEnabled()

        runBlocking { repo.updateReachability(id, "online", 5) }
        composeTestRule.waitUntil(10_000) {
            composeTestRule.onAllNodesWithText(offlineNote).fetchSemanticsNodes().isEmpty()
        }
        composeTestRule.onNode(deploy).assertIsEnabled()
    }

    /** Leaving the tab or turning the phone brings back what the view model holds, so typed YAML must reach it. */
    @Test
    fun typedRawYamlReachesTheDraftThatSurvivesLeavingTheScreen() = withBuilder { model, _, _ ->
        composeTestRule.onNodeWithText("Raw YAML").performScrollTo().performClick()
        composeTestRule.waitUntil(10_000) { model.activeComposeRawMode }
        composeTestRule.onNodeWithTag("code-editor-input").performTextInput("# typed by hand\n")
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("code-editor-input").assertTextContains("# typed by hand", substring = true)
        assertTrue(
            "the typed line is on screen but not in the kept draft",
            model.activeComposeRawText.orEmpty().contains("# typed by hand"),
        )
    }

    private fun withBuilder(test: (AppViewModel, AppRepository, Int) -> Unit) {
        assumeFalse("Robolectric native runtime is not available on Linux aarch64 hosts.", isLinuxAarch64())
        val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        Dispatchers.setMain(main)
        val store = ViewModelStore()
        val transport = UnansweredCheckHost()
        var repository: AppRepository? = null
        var serverId: Int? = null
        try {
            val application = ApplicationProvider.getApplicationContext<Application>()
            val repo = AppRepository(AppDatabase.getDatabase(application))
            repository = repo
            val model = runBlocking {
                val id = repo.insertServer(
                    ServerEntity(name = "Builder fixture", host = "fixture.invalid", username = "fixture", status = "offline"),
                ).toInt()
                serverId = id
                val model = withContext(main) { AppViewModel(application, transport) }
                store.put("test", model)
                // Its check of the host is under way and stays so: one that finished later would
                // write its own verdict over the state a test sets. The launch reset, which marks
                // every saved host offline, is over too: the check of an offline host first writes
                // "connecting", and that write waits for the reset.
                withTimeout(10_000) { transport.checkBegan.await() }
                repo.updateReachability(id, "online", 5)
                // Says which side is behind: the saved row overwritten, or the list never told of the write.
                if (!clearsOnMainWithin(main, 10_000) { model.servers.value.none { it.id == id && it.status == "online" } }) {
                    val listed = withContext(main) { model.servers.value.map { it.id to it.status } }
                    error("host $id is not online: saved ${repo.getServerById(id)?.status}, listed $listed")
                }
                withContext(main) { model.selectedServerId = id }
                model
            }
            val id = checkNotNull(serverId)

            composeTestRule.setContent {
                MyApplicationTheme {
                    CompositionLocalProvider(
                        LocalFullScreenEditorHost provides remember { FullScreenEditorHost() },
                        LocalLifecycleOwner provides AnyThreadLifecycle,
                    ) {
                        ComposeBuilder(model)
                    }
                }
            }
            test(model, repo, id)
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

    /**
     * The keyboard shrinks the frame the builder is measured in, not the window. A 300 dp frame on
     * an 891 dp window is that measurement: Deploy must stay pinned below the form, never move into
     * the scrolling column (where it would slide out of view while typing).
     */
    @Test
    @Config(qualifiers = "w411dp-h891dp")
    fun theDeployFooterStaysPinnedWhenTheFrameIsShort() {
        assumeFalse("Robolectric native runtime is not available on Linux aarch64 hosts.", isLinuxAarch64())
        val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        Dispatchers.setMain(main)
        val store = ViewModelStore()
        try {
            val application = ApplicationProvider.getApplicationContext<Application>()
            val model = runBlocking { withContext(main) { AppViewModel(application) } }
            store.put("test", model)
            composeTestRule.setContent {
                MyApplicationTheme {
                    CompositionLocalProvider(
                        LocalFullScreenEditorHost provides remember { FullScreenEditorHost() },
                        LocalLifecycleOwner provides AnyThreadLifecycle,
                    ) {
                        Box(Modifier.height(300.dp)) { ComposeBuilder(model) }
                    }
                }
            }
            val deploy = hasText("Deploy Stack") and hasClickAction()
            composeTestRule.waitUntil(10_000) { composeTestRule.onAllNodes(deploy).fetchSemanticsNodes().isNotEmpty() }
            var node = composeTestRule.onNode(deploy).fetchSemanticsNode().parent
            while (node != null && !node.config.contains(SemanticsActions.ScrollBy)) node = node.parent
            check(node == null) { "Deploy sits inside the scrolling form when the frame is short" }
        } finally {
            runBlocking {
                try {
                    clearViewModelsAndAwaitTerminalJobs(store, main)
                } finally {
                    Dispatchers.resetMain()
                    main.close()
                }
            }
        }
    }

    /**
     * The whole builder on a 320 dp phone at text 2.0, on a host with both runtimes: no text is
     * cut or split, the header's button keeps its label beside the title, and the runtime chips
     * keep theirs beside the "Runtime" label.
     */
    @Test
    @Config(qualifiers = "w320dp-h800dp")
    fun noTextInTheBuilderIsCutOrSplitAtSmallWidth() {
        assumeFalse("Robolectric native runtime is not available on Linux aarch64 hosts.", isLinuxAarch64())
        RuntimeEnvironment.setFontScale(2.0f)
        val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        Dispatchers.setMain(main)
        val store = ViewModelStore()
        val transport = BothRuntimesHost()
        var repository: AppRepository? = null
        var serverId: Int? = null
        try {
            val application = ApplicationProvider.getApplicationContext<Application>()
            val repo = AppRepository(AppDatabase.getDatabase(application))
            repository = repo
            val model = runBlocking {
                val id = repo.insertServer(
                    ServerEntity(name = "Builder fixture", host = "fixture.invalid", username = "fixture", status = "online"),
                ).toInt()
                serverId = id
                val model = withContext(main) { AppViewModel(application, transport) }
                store.put("test", model)
                waitWhileOnMain(main, 10_000) { model.servers.value.none { it.id == id } }
                withContext(main) { model.selectedServerId = id }
                model
            }
            composeTestRule.setContent {
                MyApplicationTheme {
                    CompositionLocalProvider(
                        LocalFullScreenEditorHost provides remember { FullScreenEditorHost() },
                        LocalLifecycleOwner provides AnyThreadLifecycle,
                    ) {
                        ComposeBuilder(model)
                    }
                }
            }
            composeTestRule.waitUntil(10_000) { composeTestRule.onAllNodesWithText("Deploy Stack").fetchSemanticsNodes().isNotEmpty() }
            runBlocking { withContext(main) { model.loadDocker() } }
            composeTestRule.waitUntil(10_000) {
                model.availableContainerRuntimes.containsAll(setOf("docker", "podman")) &&
                    composeTestRule.onAllNodesWithText("Podman").fetchSemanticsNodes().isNotEmpty()
            }
            // The header button (only once a draft is active) and the runtime picker are on
            // screen: wait for the button before judging its label.
            composeTestRule.waitUntil(10_000) { composeTestRule.onAllNodesWithText("New / Clear").fetchSemanticsNodes().isNotEmpty() }
            val layouts = composeTestRule.onRoot(useUnmergedTree = true).fetchSemanticsNode().textLayouts()
            assertTrue("no text was laid out", layouts.isNotEmpty())
            val bad = layouts.filter { it.splitsAWord() || it.isCut() || it.runsPastItsWidth() }
                .map { "'${it.layoutInput.text.text}' lines=${it.lineCount} split=${it.splitsAWord()} cut=${it.isCut()} pastWidth=${it.runsPastItsWidth()} size=${it.size} maxWidth=${it.layoutInput.constraints.maxWidth}" }
            assertTrue("cut or split texts: $bad", bad.isEmpty())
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

    private fun isLinuxAarch64(): Boolean =
        System.getProperty("os.name").equals("Linux", ignoreCase = true) &&
            System.getProperty("os.arch").equals("aarch64", ignoreCase = true)

    /** A host with both container runtimes; every other command answers nothing. */
    private class BothRuntimesHost : SshTransport {
        override suspend fun exec(creds: SshCredentials, command: String, stdin: String?): String =
            if (command == RemoteCommands.DOCKER_RUNTIMES) "docker\npodman\n" else ""

        override suspend fun execStream(
            creds: SshCredentials,
            command: String,
            stdin: String?,
            onChunk: suspend (String) -> Unit,
        ): String = exec(creds, command, stdin)

        override suspend fun testConnection(creds: SshCredentials): String? = null

        override suspend fun openShell(
            creds: SshCredentials,
            cols: Int,
            rows: Int,
            onPhaseChange: ((String) -> Unit)?,
        ): TerminalSession = IdleShell()
    }

    /** A host whose state only the test decides: the app's own check of it begins and is never answered. */
    private class UnansweredCheckHost : SshTransport {
        val checkBegan = CompletableDeferred<Unit>()

        override suspend fun exec(creds: SshCredentials, command: String, stdin: String?): String {
            if (command != RemoteCommands.OS_PROBE) return ""
            checkBegan.complete(Unit)
            awaitCancellation()
        }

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
