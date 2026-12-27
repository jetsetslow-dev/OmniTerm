package com.jetsetslow.omniterm

import android.app.Application
import android.content.ClipboardManager
import android.text.Selection
import android.text.Spannable
import android.view.ActionMode
import android.view.Menu
import android.view.MenuInflater
import android.view.View
import android.widget.PopupMenu
import android.widget.TextView
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.SoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyChild
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.billing.UnlockState
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.data.term.TerminalEmulator
import com.jetsetslow.omniterm.ui.CopyDialogKind
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.ShellScreen
import com.jetsetslow.omniterm.ui.ShellSession
import com.jetsetslow.omniterm.ui.TerminalInputQueue
import com.jetsetslow.omniterm.ui.TerminalSessionManager
import com.jetsetslow.omniterm.ui.theme.MyApplicationTheme
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import java.util.concurrent.Executors

/**
 * Button-audit states on the real Term screen: quick connect keeps its proxy section collapsed
 * behind one summary row until opened, and the chosen type stays named on that row; the copy
 * dialog keeps paste, copy, Find and Visible screen one tap away and groups the rest in its menu.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
@OptIn(ExperimentalCoroutinesApi::class)
class TerminalButtonAuditRobolectricTest {

    @get:Rule val composeRule = createComposeRule()

    @Before
    fun skipOnAarch64() {
        assumeFalse(
            "Robolectric native runtime is not available on Linux aarch64 hosts.",
            System.getProperty("os.name").equals("Linux", ignoreCase = true) &&
                System.getProperty("os.arch").equals("aarch64", ignoreCase = true),
        )
    }

    @Test
    fun quickConnectProxyStaysCollapsedUntilItsRowIsOpened() = withTerminal { model, _, main ->
        withContext(main) {
            model.updateLicenseEntitlement(enabled = false, unlock = UnlockState.UNKNOWN)
            model.quickConnectSheetOpen = true
        }
        composeRule.waitForIdle()
        assertTrue("auth chips stay visible", texts("SSH key").isNotEmpty() && texts("Profile").isNotEmpty())
        composeRule.onNodeWithText("Proxy / jump host: None").assertExists()
        assertTrue("proxy chips start collapsed", texts("SOCKS5").isEmpty())
        assertTrue("proxy fields start collapsed", texts("Proxy host").isEmpty())
        composeRule.onNodeWithTag("quickConnect.proxy.toggle").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("SOCKS5").performScrollTo().assertExists()
        listOf("SSH jump", "SOCKS5").forEach { chip ->
            val layouts = composeRule.onNodeWithText(chip).fetchSemanticsNode().textLayouts()
            assertTrue("$chip stays on one line", layouts.isNotEmpty() && layouts.all { it.lineCount == 1 })
        }
        composeRule.onNodeWithText("SOCKS5").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Proxy host").assertExists()
        composeRule.onNodeWithTag("quickConnect.proxy.toggle").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Proxy / jump host: SOCKS5").assertExists()
        assertTrue("proxy chips collapse again", texts("SOCKS5").isEmpty())
        assertTrue("proxy fields collapse again", texts("Proxy host").isEmpty())
    }

    @Test
    fun copyDialogShowsEveryActionAsAButton() = withTerminal { _, shell, main ->
        withContext(main) { shell.copyOptionsOpen = true }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Paste from clipboard").assertExists()
        composeRule.onNodeWithTag("terminal.clipboard.copyHost").assertExists()
        composeRule.onNodeWithText("Find in terminal").assertExists()
        composeRule.onNodeWithText("Visible screen").assertExists()
        composeRule.onNodeWithTag("terminal.clipboard.fullBuffer").assertExists()
        composeRule.onNodeWithText("Cancel").assertExists()
        for (tag in listOf("terminal.clipboard.pasteHost", "terminal.typing.options")) {
            composeRule.onNodeWithTag(tag, useUnmergedTree = true).performScrollTo().assertIsDisplayed()
        }
        composeRule.onNodeWithText("Clear scrollback").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Clear scrollback?").assertExists()
        composeRule.onNodeWithTag("confirm.cancel").performClick()
        composeRule.waitForIdle()
        assertTrue("confirmation dismissed", texts("Clear scrollback?").isEmpty())
    }

    @Test
    fun copyDialogOnATmuxSessionShowsTmuxLabelsAndSendToTmux() = withTerminal { _, shell, main ->
        withContext(main) {
            shell.persistent = true
            shell.copyOptionsOpen = true
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Copy tmux buffer").assertExists()
        composeRule.onNodeWithText("Paste tmux buffer").assertExists()
        composeRule.onNodeWithTag("terminal.clipboard.sendToTmux").assertExists()
    }

    @Test
    fun copyDialogInReadOnlyModeKeepsDisabledPasteWithItsReason() = withTerminal { _, shell, main ->
        withContext(main) {
            shell.inputLocked = true
            shell.copyOptionsOpen = true
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("terminal.clipboard.pasteHost").assertIsNotEnabled()
        assertEquals("phone paste and host paste both give the reason", 2, texts("Paste unavailable in read-only mode").size)
    }

    @Test
    // Short enough that the buttons alone are taller than the window.
    @Config(sdk = [35], qualifiers = "w320dp-h520dp", fontScale = 2f)
    fun copyDialogKeepsItsLastRowOnScreenWithLargeText() = withTerminal { _, shell, main ->
        withContext(main) { shell.copyOptionsOpen = true }
        composeRule.waitForIdle()
        // A squeezed button still counts as displayed, so its height on screen is what tells.
        val heights = listOf(composeRule.onNodeWithTag("terminal.clipboard.clearScrollback"), composeRule.onNodeWithText("Cancel"))
            .map { it.fetchSemanticsNode().boundsInWindow.height / composeRule.density.density }
        assertTrue("Clear scrollback and Cancel are cut, heights on screen: $heights dp", heights.all { it >= 36f })
        // Unmerged: the card takes taps, so in the merged tree it stands in for the list inside it.
        composeRule.onNodeWithTag("terminal.clipboard.fullBuffer", useUnmergedTree = true).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("terminal.clipboard.pasteHost").assertExists()
        val split = composeRule.onNodeWithTag("terminal.clipboard.fullBuffer", useUnmergedTree = true).fetchSemanticsNode().textLayouts().filter { it.splitsAWord() }
        assertTrue("split: ${split.map { it.layoutInput.text.text }}", split.isEmpty())
    }

    @Test
    @Config(sdk = [35], qualifiers = "w320dp-h600dp", fontScale = 2f)
    fun copyWindowKeepsItsTitleTextAndButtonsWithLargeText() = withTerminal { _, shell, main ->
        withContext(main) {
            shell.copyDialogText = "some output"
            shell.copyDialogKind = CopyDialogKind.Visible
        }
        composeRule.waitForIdle()
        val split = composeRule.onNodeWithText("Visible screen", useUnmergedTree = true).fetchSemanticsNode().textLayouts().filter { it.splitsAWord() }
        assertTrue("the title is split", split.isEmpty())
        // A squeezed button still counts as displayed, so its height on screen is what tells.
        val heights = listOf("Close", "Copy unwrapped", "Copy all")
            .associateWith { composeRule.onNodeWithText(it).fetchSemanticsNode().boundsInWindow.height / composeRule.density.density }
        assertTrue("buttons are cut, heights on screen: $heights dp", heights.values.all { it >= 36f })
    }

    // Usual phones and the smallest ones, with large text: whichever way the dialog is laid out there, nothing in it may be cut.
    @Test @Config(sdk = [35], qualifiers = "w914dp-h411dp-land", fontScale = 1.5f)
    fun copyDialogIsWholeAt914x411Text15() = assertCopyDialogWhole(copyActionsWithoutScroll = true)

    @Test @Config(sdk = [35], qualifiers = "w914dp-h411dp-land", fontScale = 2f)
    fun copyDialogIsWholeAt914x411Text20() = assertCopyDialogWhole(copyActionsWithoutScroll = true)

    @Test @Config(sdk = [35], qualifiers = "w411dp-h914dp", fontScale = 1.5f)
    fun copyDialogIsWholeAt411x914Text15() = assertCopyDialogWhole(copyActionsWithoutScroll = true)

    @Test @Config(sdk = [35], qualifiers = "w411dp-h914dp", fontScale = 2f)
    fun copyDialogIsWholeAt411x914Text20() = assertCopyDialogWhole(copyActionsWithoutScroll = true)

    @Test @Config(sdk = [35], qualifiers = "w851dp-h393dp-land", fontScale = 1.5f)
    fun copyDialogIsWholeAt851x393Text15() = assertCopyDialogWhole()

    @Test @Config(sdk = [35], qualifiers = "w851dp-h393dp-land", fontScale = 2f)
    fun copyDialogIsWholeAt851x393Text20() = assertCopyDialogWhole()

    @Test @Config(sdk = [35], qualifiers = "w393dp-h851dp", fontScale = 1.5f)
    fun copyDialogIsWholeAt393x851Text15() = assertCopyDialogWhole()

    @Test @Config(sdk = [35], qualifiers = "w393dp-h851dp", fontScale = 2f)
    fun copyDialogIsWholeAt393x851Text20() = assertCopyDialogWhole()

    @Test @Config(sdk = [35], qualifiers = "w780dp-h360dp-land", fontScale = 1.5f)
    fun copyDialogIsWholeAt780x360Text15() = assertCopyDialogWhole()

    @Test @Config(sdk = [35], qualifiers = "w780dp-h360dp-land", fontScale = 2f)
    fun copyDialogIsWholeAt780x360Text20() = assertCopyDialogWhole()

    @Test @Config(sdk = [35], qualifiers = "w360dp-h780dp", fontScale = 1.5f)
    fun copyDialogIsWholeAt360x780Text15() = assertCopyDialogWhole()

    @Test @Config(sdk = [35], qualifiers = "w360dp-h780dp", fontScale = 2f)
    fun copyDialogIsWholeAt360x780Text20() = assertCopyDialogWhole()

    @Test @Config(sdk = [35], qualifiers = "w640dp-h320dp-land", fontScale = 2f)
    fun copyDialogIsWholeAt640x320Text20() = assertCopyDialogWhole()

    @Test @Config(sdk = [35], qualifiers = "w320dp-h711dp", fontScale = 2f)
    fun copyDialogIsWholeAt320x711Text20() = assertCopyDialogWhole()

    /**
     * Clear scrollback and Cancel stand whole on screen at once; every copy action does too, or after a scroll
     * unless [copyActionsWithoutScroll]. A squeezed button still counts as displayed, so heights decide.
     */
    private fun assertCopyDialogWhole(copyActionsWithoutScroll: Boolean = false) = withTerminal { _, shell, main ->
        withContext(main) { shell.copyOptionsOpen = true }
        composeRule.waitForIdle()
        fun fault(name: String, node: SemanticsNodeInteraction): String? {
            val laidOut = node.fetchSemanticsNode()
            val density = composeRule.density.density
            val shown = laidOut.boundsInWindow.height / density
            val height = laidOut.size.height / density
            val textCut = laidOut.textLayouts().any { it.isCut() || it.splitsAWord() }
            return "$name: $shown of $height dp, text cut: $textCut".takeIf { shown < height - 1 || height < 36 || textCut }
        }
        // Unmerged: the card takes taps, so in the merged tree it stands in for the list inside it.
        fun button(label: String) = composeRule.onNode(
            SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button) and hasAnyChild(hasText(label)),
            useUnmergedTree = true,
        )
        val faults = listOfNotNull(
            fault("Clear scrollback", composeRule.onNodeWithTag("terminal.clipboard.clearScrollback", useUnmergedTree = true)),
            fault("Cancel", button("Cancel")),
        ) + listOf("Paste from clipboard", "Copy host clipboard", "Find in terminal", "Visible screen", "Full buffer").mapNotNull { label ->
            val action = button(label)
            val scrolls = composeRule.onAllNodes(hasScrollAction() and hasAnyDescendant(hasText(label)), useUnmergedTree = true)
                .fetchSemanticsNodes().isNotEmpty()
            if (scrolls && !copyActionsWithoutScroll) action.performScrollTo()
            fault(label, action)
        }
        assertTrue(faults.joinToString("\n"), faults.isEmpty())
    }

    @Test
    fun theCopyWindowsCloseTheKeyboardTheyCover() = withTerminal { _, shell, main ->
        withContext(main) { shell.copyOptionsOpen = true }
        composeRule.waitForIdle()
        assertTrue("the copy options window left the keyboard up", keyboard.hides > 0)
        withContext(main) {
            shell.copyOptionsOpen = false
            shell.copyDialogKind = CopyDialogKind.Visible
        }
        composeRule.waitForIdle()
        assertTrue("the copy text window left the keyboard up", keyboard.hides > 1)
    }

    @Test
    fun copyUnwrappedTakesOnlyTheSelectedLines() = withTerminal { _, shell, main ->
        val clipboard = ApplicationProvider.getApplicationContext<Application>().getSystemService(ClipboardManager::class.java)
        fun copied() = clipboard.primaryClip?.getItemAt(0)?.text?.toString()
        val wanted = "see /srv/valida\n  tion/report.txt"
        // The same text both times: the window opened again must show it, not an empty view.
        val screenText = "before\n$wanted\nafter"
        suspend fun openAndSelect(): TextView {
            withContext(main) {
                shell.copyDialogText = screenText
                shell.copyDialogKind = CopyDialogKind.Visible
            }
            composeRule.waitForIdle()
            return withContext(main) {
                val view = ShadowDialog.getLatestDialog().window!!.decorView.findViewWithTag<TextView>("terminal_copy_text")
                val from = view.text.indexOf(wanted)
                Selection.setSelection(view.text as Spannable, from, from + wanted.length)
                view
            }
        }

        openAndSelect()
        composeRule.onNodeWithText("Copy unwrapped").performClick()
        composeRule.waitForIdle()
        assertEquals("the button", "see /srv/validation/report.txt", copied())

        withContext(main) { clipboard.clearPrimaryClip() }
        val view = openAndSelect()
        withContext(main) {
            val menu = PopupMenu(view.context, view).menu
            menu.add(Menu.NONE, android.R.id.copy, 5, "Copy")
            menu.add(Menu.NONE, android.R.id.shareText, 7, "Share")
            val mode = FinishedMode(menu)
            val callback = view.customSelectionActionModeCallback
            callback.onCreateActionMode(mode, menu)
            assertEquals(listOf("Copy", "Copy unwrapped", "Share"), List(menu.size()) { menu.getItem(it).title.toString() })
            assertFalse("Android's own Copy stays exact", callback.onActionItemClicked(mode, menu.getItem(0)))
            assertTrue(callback.onActionItemClicked(mode, menu.getItem(1)))
            assertTrue("the selection menu stayed open", mode.finished)
        }
        composeRule.waitForIdle()
        assertEquals("the selection menu", "see /srv/validation/report.txt", copied())
        assertEquals("the window closed", CopyDialogKind.Visible, shell.copyDialogKind)
    }

    private class FinishedMode(private val menu: Menu) : ActionMode() {
        var finished = false
        override fun finish() { finished = true }
        override fun getMenu() = menu
        override fun invalidate() {}
        override fun getTitle(): CharSequence? = null
        override fun getSubtitle(): CharSequence? = null
        override fun getCustomView(): View? = null
        override fun getMenuInflater(): MenuInflater? = null
        override fun setTitle(title: CharSequence?) {}
        override fun setTitle(resId: Int) {}
        override fun setSubtitle(subtitle: CharSequence?) {}
        override fun setSubtitle(resId: Int) {}
        override fun setCustomView(view: View?) {}
    }

    private fun texts(text: String) = composeRule.onAllNodesWithText(text).fetchSemanticsNodes()

    /** Counts what the terminal asks of the keyboard, which the copy windows must close. */
    private class CountingKeyboard : SoftwareKeyboardController {
        var hides = 0
        override fun show() {}
        override fun hide() { hides++ }
    }

    private val keyboard = CountingKeyboard()

    private fun withTerminal(
        body: suspend (AppViewModel, ShellSession, CoroutineDispatcher) -> Unit,
    ) = runBlocking {
        val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        Dispatchers.setMain(main)
        val store = ViewModelStore()
        val application = ApplicationProvider.getApplicationContext<Application>()
        val db = AppDatabase.getDatabase(application)
        try {
            TerminalSessionManager.clearAll()
            withContext(Dispatchers.IO) { db.clearAllTables() }
            val model = withContext(main) { AppViewModel(application) }
            store.put("buttons", model)
            val shell = withContext(main) {
                ShellSession(0, HOST, TypingFixtureTransport(), TerminalEmulator()).apply {
                    terminalInputQueue = TerminalInputQueue()
                    unsavedHost = ServerEntity(name = HOST, host = "buttons.invalid", username = "fixture")
                    TerminalSessionManager.addSession(this)
                    model.currentSessionId = id
                }
            }
            composeRule.setContent {
                MyApplicationTheme {
                    CompositionLocalProvider(
                        LocalLifecycleOwner provides AnyThreadLifecycle,
                        LocalSoftwareKeyboardController provides keyboard,
                    ) { ShellScreen(model) }
                }
            }
            composeRule.waitForIdle()
            body(model, shell, main)
        } finally {
            try {
                clearViewModelsAndAwaitTerminalJobs(store, main)
                withContext(Dispatchers.IO) { db.clearAllTables() }
            } finally {
                Dispatchers.resetMain()
                main.close()
            }
        }
    }

    private companion object {
        const val HOST = "Fixture host"
    }
}
