package com.jetsetslow.omniterm

import android.app.Application
import android.app.Dialog
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.data.ssh.SshCredentials
import com.jetsetslow.omniterm.data.ssh.SshTransport
import com.jetsetslow.omniterm.data.ssh.TerminalSession
import com.jetsetslow.omniterm.ui.AddServerSheet
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.EditorTabRow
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
import org.robolectric.shadows.ShadowDialog
import java.util.Collections
import java.util.concurrent.Executors

/**
 * The host editor's buttons. Cancel, Test and Save are on every tab: Test was only on Credentials,
 * Save only on Advanced, and the other tabs had Back and Next. Save checks every tab: a port of 70000
 * typed on Connection was only checked by Next, so jumping to Advanced and saving kept it. Back with
 * unsaved changes asks before it discards them.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
@OptIn(ExperimentalCoroutinesApi::class)
class HostEditorActionsRobolectricTest {

    @get:Rule val composeTestRule = createComposeRule()

    @Test
    fun savingFromAdvancedRefusesAPortOutOfRangeAndOpensItsTab() = withEditor { model, _ ->
        field("Display Name (Unique)").performTextInput("Port fixture")
        field("IP Address / Hostname").performTextInput("port.invalid")
        field("SSH Port").performTextReplacement("70000")

        composeTestRule.onNodeWithText("Advanced").performClick()
        composeTestRule.onNodeWithText("Save Server").performClick()

        awaitText("SSH port: Must be 1-65535")
        field("Display Name (Unique)").assertExists()
        check(composeTestRule.onAllNodes(hasTestTag("serverForm.unverified.dialog")).fetchSemanticsNodes().isEmpty()) {
            "Save went on to the save-without-testing question with port 70000"
        }
        check(model.servers.value.none { it.name == "Port fixture" }) { "a host with port 70000 was saved" }
    }

    @Test
    fun cancelAndTestAreOnEveryTabAndTestTheDraftAsItStands() = withEditor { _, transport ->
        field("Display Name (Unique)").performTextInput("Draft fixture")
        field("IP Address / Hostname").performTextInput("editor.invalid")
        field("SSH Port").performTextReplacement("2222")

        listOf("Connection", "Credentials", "Advanced").forEachIndexed { index, tab ->
            composeTestRule.onNodeWithText(tab).performClick()
            composeTestRule.waitForIdle()
            check(composeTestRule.onAllNodes(hasText("Cancel") and hasClickAction()).fetchSemanticsNodes().isNotEmpty()) {
                "no Cancel on the $tab tab"
            }
            val test = composeTestRule.onAllNodes(hasText("Test", substring = true) and hasClickAction()).fetchSemanticsNodes()
            check(test.size == 1) { "${test.size} Test buttons on the $tab tab" }
            composeTestRule.onNode(hasText("Test", substring = true) and hasClickAction()).performClick()
            composeTestRule.waitUntil(10_000) { transport.tested.size == index + 1 }
            val creds = transport.tested.last()
            check(creds.host == "editor.invalid" && creds.port == 2222) { "the $tab tab tested ${creds.host}:${creds.port}" }
            awaitText("Connection failed")
            composeTestRule.waitUntil(10_000) {
                composeTestRule.onAllNodes(hasText("Test", substring = true) and hasClickAction())
                    .fetchSemanticsNodes().singleOrNull()?.config?.contains(androidx.compose.ui.semantics.SemanticsProperties.Disabled) == false
            }
        }
    }

    @Test
    fun backWithUnsavedChangesAsksBeforeItDiscardsThem() = withEditor { _, _ ->
        // Nothing typed: Back closes it straight away.
        backOnEditor()
        composeTestRule.waitUntil(10_000) { !open }
        open = true
        captureEditor()

        field("Display Name (Unique)").performTextInput("Unsaved fixture")
        backOnEditor()
        awaitText("Discard changes?")
        check(open) { "Back closed the editor with unsaved changes" }
        composeTestRule.onNodeWithTag("confirm.cancel").performClick()
        composeTestRule.waitForIdle()
        check(open) { "keeping the changes closed the editor" }
        awaitText("Unsaved fixture")

        backOnEditor()
        awaitText("Discard changes?")
        composeTestRule.onNodeWithTag("confirm.ok").performClick()
        composeTestRule.waitUntil(10_000) { !open }
    }

    /**
     * A marked tab keeps its label on one line, at the width the tab row has in the editor on a
     * 411 dp phone (272 dp). The marker sat beside the label and took the room "Connection" needs,
     * so the word broke in two. The tab row is drawn alone: Robolectric never settled the whole
     * editor's layout at a phone's size, where the phone itself draws it once.
     */
    @Test
    fun aMarkedTabKeepsItsLabelOnOneLine() {
        val labels = listOf("Connection", "Credentials", "Advanced")
        composeTestRule.setContent {
            MyApplicationTheme {
                EditorTabRow(
                    labels = labels,
                    selected = 0,
                    flagged = labels.indices.toSet(),
                    onSelect = {},
                    tags = labels.map { "tab.$it" },
                    modifier = Modifier.width(272.dp),
                )
            }
        }
        labels.forEach { label ->
            val text = composeTestRule.onNode(hasText(label) and hasAnyAncestor(hasTestTag("tab.$label")), useUnmergedTree = true)
                .fetchSemanticsNode()
            val layouts = mutableListOf<TextLayoutResult>()
            text.config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts)
            val layout = layouts.single()
            // One line, and its letters end inside the label.
            check(layout.lineCount == 1 && layout.getLineRight(0) <= layout.size.width) {
                "the $label tab's label takes ${layout.lineCount} lines, ending at ${layout.getLineRight(0)} of ${layout.size.width}px"
            }
            // The marker covers none of the letters and stays on its own tab.
            val marker = composeTestRule.onNode(
                hasContentDescription("Needs attention") and hasAnyAncestor(hasTestTag("tab.$label")),
                useUnmergedTree = true,
            ).fetchSemanticsNode().boundsInRoot
            val letters = text.boundsInRoot.left + layout.getLineRight(0)
            val tab = composeTestRule.onNode(hasTestTag("tab.$label")).fetchSemanticsNode().boundsInRoot
            check(marker.left >= letters && marker.right <= tab.right) {
                "the $label tab's marker spans ${marker.left}..${marker.right}: letters end at $letters, the tab at ${tab.right}"
            }
        }
    }

    private var open by mutableStateOf(true)
    private var editorDialog: Dialog? = null

    /** Back, as the system sends it to the editor's window. */
    private fun backOnEditor() {
        val dialog = checkNotNull(editorDialog) { "the editor's dialog was not found" }
        composeTestRule.runOnUiThread { dialog.onBackPressed() }
        composeTestRule.waitForIdle()
    }

    private fun field(label: String): SemanticsNodeInteraction =
        composeTestRule.onNode(hasSetTextAction() and hasText(label))

    private fun awaitText(text: String) {
        composeTestRule.waitUntil(10_000) {
            composeTestRule.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()
        }
    }

    /** Waits for the editor to show, and keeps its dialog window for [backOnEditor]. */
    private fun captureEditor() {
        composeTestRule.waitUntil(10_000) {
            composeTestRule.onAllNodes(hasSetTextAction() and hasText("Display Name (Unique)")).fetchSemanticsNodes().isNotEmpty()
        }
        editorDialog = ShadowDialog.getLatestDialog()
    }

    private fun withEditor(body: (AppViewModel, RecordingHost) -> Unit) {
        assumeFalse(
            "Robolectric native runtime is not available on Linux aarch64 hosts.",
            System.getProperty("os.name").equals("Linux", ignoreCase = true) &&
                System.getProperty("os.arch").equals("aarch64", ignoreCase = true),
        )
        val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        Dispatchers.setMain(main)
        val store = ViewModelStore()
        val transport = RecordingHost()
        try {
            val application = ApplicationProvider.getApplicationContext<Application>()
            val model = runBlocking { withContext(main) { AppViewModel(application, transport) } }
            store.put("test", model)
            open = true
            composeTestRule.setContent {
                MyApplicationTheme {
                    CompositionLocalProvider(LocalLifecycleOwner provides AnyThreadLifecycle) {
                        if (open) AddServerSheet(model, serverToEdit = null, onDismiss = { open = false })
                    }
                }
            }
            captureEditor()
            body(model, transport)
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

    /** Answers every connection test with a refusal, and records what it was asked to test. */
    private class RecordingHost : SshTransport {
        val tested: MutableList<SshCredentials> = Collections.synchronizedList(mutableListOf())

        override suspend fun exec(creds: SshCredentials, command: String, stdin: String?): String = ""

        override suspend fun execStream(
            creds: SshCredentials,
            command: String,
            stdin: String?,
            onChunk: suspend (String) -> Unit,
        ): String = ""

        override suspend fun testConnection(creds: SshCredentials): String? {
            tested += creds
            return "refused by the fixture"
        }

        override suspend fun openShell(
            creds: SshCredentials,
            cols: Int,
            rows: Int,
            onPhaseChange: ((String) -> Unit)?,
        ): TerminalSession = IdleShell()
    }
}
