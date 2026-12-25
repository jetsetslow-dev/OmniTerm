package com.jetsetslow.omniterm

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.Density
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.CredentialProfileEntity
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.data.SystemSpecsParser
import com.jetsetslow.omniterm.data.ssh.SshCredentials
import com.jetsetslow.omniterm.data.ssh.SshTransport
import com.jetsetslow.omniterm.data.ssh.TerminalSession
import com.jetsetslow.omniterm.ui.ActionStreamDialog
import com.jetsetslow.omniterm.ui.AddServerSheet
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.BroadcastResultItem
import com.jetsetslow.omniterm.ui.BroadcastStatus
import com.jetsetslow.omniterm.ui.CreateCredentialProfileDialog
import com.jetsetslow.omniterm.ui.EditCredentialProfileDialog
import com.jetsetslow.omniterm.ui.FleetScreen
import com.jetsetslow.omniterm.ui.FullScreenEditorHost
import com.jetsetslow.omniterm.ui.HostEditorTab
import com.jetsetslow.omniterm.ui.LocalFullScreenEditorHost
import com.jetsetslow.omniterm.ui.SftpFilesTab
import com.jetsetslow.omniterm.ui.SudoPasswordHostEditor
import com.jetsetslow.omniterm.ui.SystemSpecsContent
import com.jetsetslow.omniterm.ui.SystemSpecsState
import com.jetsetslow.omniterm.ui.TmuxInstallDialog
import com.jetsetslow.omniterm.ui.theme.MyApplicationTheme
import java.util.concurrent.Executors
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The sudo password on screen: a host's editor says whose it uses, a profile's dialogs save one, and
 * wherever sudo refused for want of the right one, a button opens the host's editor at the field.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w320dp-h800dp")
@OptIn(ExperimentalCoroutinesApi::class)
class SudoPasswordUiRobolectricTest {
    @get:Rule val compose = createComposeRule()
    @get:Rule val keyStore = TestAndroidKeyStore()

    private val fontScale = mutableFloatStateOf(1f)

    @Before
    fun skipOnAarch64() {
        assumeFalse(
            "Robolectric native runtime is not available on Linux aarch64 hosts.",
            System.getProperty("os.name").equals("Linux", ignoreCase = true) &&
                System.getProperty("os.arch").equals("aarch64", ignoreCase = true),
        )
    }

    @Test
    fun theHostEditorNamesTheProfileWhosePasswordItUses() = withModel(PROFILE_SUDO) { model, _, _, id, repo ->
        val host = runBlocking { repo.getServerById(id)!! }
        show { AddServerSheet(model, serverToEdit = host, initialTab = HostEditorTab.Credentials, onDismiss = {}) }
        await(USES_PROFILE)
        checkWhole(USES_PROFILE)
        // Its own wins as soon as one is typed.
        val field = compose.onNode(hasSetTextAction() and hasText(SUDO_LABEL))
        field.performScrollTo().performTextInput("typed-here")
        gone(USES_PROFILE)
        field.performTextClearance()
        await(USES_PROFILE)
    }

    @Test
    fun aHostWithItsOwnOrAProfileWithNoneNamesNoProfile() = withModel(null) { model, _, _, id, repo ->
        val host = runBlocking { repo.getServerById(id)!! }
        show { AddServerSheet(model, serverToEdit = host.copy(sudoPassword = "own-sudo"), initialTab = HostEditorTab.Credentials, onDismiss = {}) }
        await(SUDO_LABEL)
        gone("Uses the sudo password of profile")
    }

    @Test
    fun aProfilesDialogsSaveAndRemoveIt() = withModel(null) { model, _, _, _, repo ->
        fun saved(name: String) = runBlocking { repo.getAllProfiles().firstOrNull { it.profileName == name }?.sudoPassword.orEmpty() }
        var screen by mutableStateOf("create")
        var editing by mutableStateOf(runBlocking { repo.getAllProfiles().single() })
        show {
            when (screen) {
                "create" -> CreateCredentialProfileDialog(model, onDismiss = { screen = "" })
                "edit" -> key(editing) { EditCredentialProfileDialog(model, editing, onDismiss = {}) { ok, _ -> if (ok) screen = "" } }
            }
        }
        type("Profile Name", "Fresh")
        type("Username", "ops")
        type("Password", "login-pw")
        type(SUDO_LABEL, "made-with-it")
        compose.onNodeWithText("Save Profile", ignoreCase = true).performClick()
        compose.waitUntil(10_000) { screen == "" }
        assertEquals("made-with-it", saved("Fresh"))

        screen = "edit"
        type(SUDO_LABEL, "added-later")
        compose.onNodeWithText("Save changes", ignoreCase = true).performClick()
        compose.waitUntil(10_000) { screen == "" }
        assertEquals("added-later", saved(PROFILE_NAME))

        // Forget, in the password's own row, is the one way to remove it; the saved one is never shown.
        editing = runBlocking { repo.getAllProfiles().single { it.profileName == PROFILE_NAME } }
        screen = "edit"
        await("Forget")
        assertTrue(compose.onAllNodesWithText("added-later", substring = true).fetchSemanticsNodes().isEmpty())
        compose.onNodeWithText("Forget").performScrollTo().performClick()
        compose.onNodeWithText("Save changes", ignoreCase = true).performClick()
        compose.waitUntil(10_000) { screen == "" }
        assertEquals("", saved(PROFILE_NAME))
    }

    @Test
    fun everyRefusalForWantOfAPasswordOpensTheHostEditorAtIt() = withModel(null) { model, transport, main, id, _ ->
        var screen by mutableStateOf("")
        show {
            when (screen) {
                "panel" -> ActionStreamDialog(model)
                "files" -> SftpFilesTab(model)
                "specs" -> SystemSpecsContent(model, model.servers.collectAsState().value.first { it.id == id })
                "fleet" -> FleetScreen(model)
                "tmux" -> TmuxInstallDialog(model)
                "editor" -> SudoPasswordHostEditor(model)
            }
        }
        fun onMain(block: () -> Unit) = runBlocking { withContext(main) { block() } }
        val missing = mutableListOf<String>()
        fun offers(name: String, on: String, label: String = "Add sudo password", before: () -> Unit) {
            onMain(before)
            screen = on
            val shown = runCatching { await(label) }.isSuccess
            if (!shown) {
                missing += name
            } else {
                checkWhole(label)
                compose.onAllNodesWithText(label).onFirst().performScrollToIfItCan().performClick()
                compose.waitUntil(10_000) { model.sudoPasswordHostId == id }
            }
            onMain { model.sudoPasswordHostId = null; model.closeActionStream() }
            screen = ""
            compose.waitForIdle()
        }
        fun runAndConfirm(start: () -> Unit) {
            onMain(start)
            runBlocking {
                waitWhileOnMain(main, 10_000) { model.pendingSudoAction == null }
                withContext(main) { model.confirmPendingSudoAction() }
                waitWhileOnMain(main, 10_000) { model.actionStreamRunning || model.actionStreamOutput.isBlank() }
            }
        }
        runAndConfirm { model.rebootSelectedServer(model.selectedServer!!) }
        offers("reboot", "panel") {}
        assertEquals("the panel closes behind the editor", "", model.actionStreamOutput)
        runAndConfirm { model.runServiceCommand("nginx", "restart") }
        offers("service", "panel") {}
        runAndConfirm { model.kubeCopyK3sConfig(id) }
        offers("k3s", "panel") {}
        offers("files", "files") { model.sftpSudo = true; model.sftpMkdir("made") }
        offers("specs", "specs") { model.systemSpecs[id] = SystemSpecsState(SystemSpecsParser.parse("Linux", "$NEEDED\n"), elevated = true) }
        offers("fleet", "fleet") {
            model.fleetTabIndex = 1
            model.broadcastResults += BroadcastResultItem(id, "nas", "", BroadcastStatus.Failure, note = "sudo did not run it ($NEEDED).")
        }
        offers("tmux", "tmux") { model.tmuxInstallPromptServer = model.selectedServer; model.tmuxInstallOutput = NEEDED }
        assertEquals("no way to the sudo password", emptyList<String>(), missing)

        // A host with one is offered to change it; being barred from sudo is not about the password.
        transport.answer = "SSH Error: command failed (1): sudo: ops is not in the sudoers file.\n"
        runAndConfirm { model.rebootSelectedServer(model.selectedServer!!) }
        screen = "panel"
        await("Close")
        gone("Add sudo password")
        screen = ""

        onMain { model.sudoPasswordHostId = id }
        screen = "editor"
        await(SUDO_LABEL)
    }

    @Test
    fun aRefusedProfilePasswordIsOfferedToBeChanged() = withModel(PROFILE_SUDO) { model, transport, main, _, _ ->
        transport.answer = "SSH Error: command failed (1): sudo: 1 incorrect password attempt\n"
        runBlocking {
            withContext(main) { model.rebootSelectedServer(model.selectedServer!!) }
            waitWhileOnMain(main, 10_000) { model.pendingSudoAction == null }
            withContext(main) { model.confirmPendingSudoAction() }
            waitWhileOnMain(main, 10_000) { model.actionStreamRunning || model.actionStreamOutput.isBlank() }
        }
        show { ActionStreamDialog(model) }
        await("Change sudo password")
        checkWhole("Change sudo password")
        compose.onNodeWithTag("sudo.password.button").assertExists()
    }

    /** The toolbar, the sudo notice and the error filled a short screen, and the offer under them could not be reached. */
    @Test
    @Config(qualifiers = "w320dp-h340dp")
    fun onAShortScreenWithBigTextFilesScrollsToTheOffer() = withModel(null) { model, _, main, _, _ ->
        fontScale.floatValue = 2f
        runBlocking { withContext(main) { model.sftpSudo = true; model.sftpMkdir("made") } }
        show { SftpFilesTab(model) }
        await("Add sudo password")
        val button = compose.onNodeWithTag("sudo.password.button").performScrollTo().fetchSemanticsNode()
        assertEquals("all of the button is on screen", button.size.height.toFloat(), button.boundsInRoot.height, 1f)
    }

    private fun androidx.compose.ui.test.SemanticsNodeInteraction.performScrollToIfItCan() =
        also { runCatching { performScrollTo() } }

    private fun type(label: String, text: String) {
        await(label)
        compose.onNode(hasSetTextAction() and hasText(label, ignoreCase = true)).performScrollTo().performTextInput(text)
    }

    private fun await(text: String) = compose.waitUntil("\"$text\" is shown", 10_000) {
        compose.onAllNodesWithText(text, ignoreCase = true).fetchSemanticsNodes().isNotEmpty()
    }

    private fun gone(text: String) = compose.waitUntil("\"$text\" is gone", 10_000) {
        compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isEmpty()
    }

    /** [text] is whole on a 320 dp phone at the normal text size and at twice it. */
    private fun checkWhole(text: String) {
        for (scale in listOf(1f, 2f)) {
            fontScale.floatValue = scale
            compose.waitForIdle()
            val layouts = compose.onAllNodesWithText(text, useUnmergedTree = true).fetchSemanticsNodes().flatMap { it.textLayouts() }
            assertTrue("\"$text\" is laid out at $scale", layouts.isNotEmpty())
            layouts.forEach { assertTrue("\"$text\" is cut at text size $scale", !it.isCut() && !it.runsPastItsWidth() && !it.splitsAWord()) }
        }
        fontScale.floatValue = 1f
        compose.waitForIdle()
    }

    private fun show(content: @Composable () -> Unit) = compose.setContent {
        val density = LocalDensity.current
        MyApplicationTheme {
            CompositionLocalProvider(
                LocalFullScreenEditorHost provides remember { FullScreenEditorHost() },
                LocalDensity provides Density(density.density, fontScale.floatValue),
            ) { OnAnyThreadLifecycle { Box(Modifier.fillMaxSize()) { content() } } }
        }
    }

    /** A model with one selected host that signs in with a profile whose sudo password is [profileSudo]. */
    private fun withModel(
        profileSudo: String?,
        body: (AppViewModel, RefusingTransport, CoroutineDispatcher, Int, AppRepository) -> Unit,
    ) {
        val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        Dispatchers.setMain(main)
        val store = ViewModelStore()
        val transport = RefusingTransport()
        val application = ApplicationProvider.getApplicationContext<Application>()
        val db = AppDatabase.getDatabase(application)
        try {
            val repo = AppRepository(db)
            val (model, id) = runBlocking {
                withContext(Dispatchers.IO) { db.clearAllTables() }
                val profile = repo.insertProfile(
                    CredentialProfileEntity(profileName = PROFILE_NAME, username = "ops", authType = "password", password = "login-pw", sudoPassword = profileSudo),
                ).toInt()
                val id = repo.insertServer(
                    ServerEntity(name = "nas", host = "nas.invalid", username = "", authType = "profile", authProfileId = profile, status = "online"),
                ).toInt()
                val model = withContext(main) { AppViewModel(application, transport) }
                store.put("test", model)
                waitWhileOnMain(main, 10_000) { model.servers.value.none { it.id == id } }
                withContext(main) { model.selectedServerId = id }
                model to id
            }
            body(model, transport, main, id, repo)
        } finally {
            runBlocking {
                try {
                    clearViewModelsAndAwaitTerminalJobs(store, main)
                    withContext(Dispatchers.IO) { db.clearAllTables() }
                } finally {
                    Dispatchers.resetMain()
                    main.close()
                }
            }
        }
    }

    /** A host where every sudo command ends with [answer]. */
    private class RefusingTransport : SshTransport {
        @Volatile var answer = "SSH Error: command failed (1): $NEEDED\n"

        override suspend fun exec(creds: SshCredentials, command: String, stdin: String?): String = if ("sudo " in command) answer else ""

        override suspend fun execStream(creds: SshCredentials, command: String, stdin: String?, onChunk: suspend (String) -> Unit): String =
            exec(creds, command, stdin)

        override suspend fun testConnection(creds: SshCredentials): String? = null

        override suspend fun openShell(creds: SshCredentials, cols: Int, rows: Int, onPhaseChange: ((String) -> Unit)?): TerminalSession = IdleShell()
    }

    private companion object {
        const val NEEDED = "sudo: a password is required"
        const val PROFILE_NAME = "Admins"
        const val PROFILE_SUDO = "sudo-from-profile"
        const val SUDO_LABEL = "Sudo password (optional)"
        const val USES_PROFILE = "Uses the sudo password of profile $PROFILE_NAME."
    }
}
