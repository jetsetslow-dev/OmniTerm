package com.jetsetslow.omniterm

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.SoftwareKeyboardController
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertTouchHeightIsEqualTo
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onParent
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.ShellScreen
import com.jetsetslow.omniterm.ui.ShellSession
import com.jetsetslow.omniterm.ui.TermKey
import com.jetsetslow.omniterm.ui.TerminalSessionManager
import com.jetsetslow.omniterm.ui.theme.MyApplicationTheme
import com.jetsetslow.omniterm.ui.theme.OmniSpace
import kotlinx.coroutines.CoroutineDispatcher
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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.concurrent.Executors

/**
 * The terminal's touch gestures under an app that tracks the mouse (tmux with mouse on, vim, most
 * TUIs), as the owner reported them on v0.9.320 (2026-12-14): a tap moved the cursor and never
 * brought the keyboard back, a drag selected text, and an extra-keys arrow moved two places.
 * A finger keeps the terminal's own gestures: a tap shows the keyboard (and never hides it), a
 * drag scrolls, a long press copies. A real mouse still clicks and drags in the app, and a tap
 * reaches it as one click only when the user opts in. Each extra key sends once per press.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
@OptIn(ExperimentalCoroutinesApi::class)
class TerminalTouchGesturesRobolectricTest {

    @get:Rule val compose = createComposeRule()

    @Before
    fun skipOnAarch64() {
        assumeFalse(
            "Robolectric native runtime is not available on Linux aarch64 hosts.",
            System.getProperty("os.name").equals("Linux", ignoreCase = true) &&
                System.getProperty("os.arch").equals("aarch64", ignoreCase = true),
        )
    }

    @Test
    fun aTapShowsTheKeyboardAndSendsNothingToAMouseApp() = withTerminal(mouseApp = true) { main, shell, session, keyboard ->
        keyboard.reset()
        compose.onNodeWithTag("terminal.canvas.${session.id}").performTouchInput { click(center) }
        compose.waitForIdle()
        assertEquals("a tap sends nothing: no click, no arrow keys", "", sent(main, shell, session))
        assertTrue("a tap brings the keyboard up", keyboard.shows > 0)
        assertEquals("a tap never takes the keyboard away", 0, keyboard.hides)
    }

    @Test
    fun aDragScrollsAndNeverPressesAMouseButton() = withTerminal(mouseApp = true) { main, shell, session, keyboard ->
        keyboard.reset()
        compose.onNodeWithTag("terminal.canvas.${session.id}").performTouchInput { swipeDown() }
        compose.waitForIdle()
        val sent = sent(main, shell, session)
        assertFalse("no button press or button drag, which tmux takes as a selection: ${visible(sent)}", BUTTON_OR_DRAG.containsMatchIn(sent))
        assertTrue("the drag scrolls the app's history as wheel ticks: ${visible(sent)}", WHEEL.containsMatchIn(sent))
        assertEquals(0, keyboard.hides)
    }

    @Test
    fun aLongPressCopiesInsteadOfPressingAMouseButton() = withTerminal(mouseApp = true) { main, shell, session, _ ->
        compose.onNodeWithTag("terminal.canvas.${session.id}").performTouchInput { longClick(center) }
        compose.waitForIdle()
        assertEquals("", sent(main, shell, session))
        assertNotNull("the long press opens the copy sheet", withContext(main) { session.copyDialogKind })
    }

    @Test
    fun withTheOptInATapIsOneClickAndStillShowsTheKeyboard() = withTerminal(mouseApp = true, tapClicks = true) { main, shell, session, keyboard ->
        keyboard.reset()
        compose.onNodeWithTag("terminal.canvas.${session.id}").performTouchInput { click(center) }
        compose.waitForIdle()
        val sent = sent(main, shell, session)
        assertEquals("one press and one release: ${visible(sent)}", 1, PRESS.findAll(sent).count())
        assertEquals("one press and one release: ${visible(sent)}", 1, RELEASE.findAll(sent).count())
        assertTrue("the keyboard still comes up", keyboard.shows > 0)
        assertEquals(0, keyboard.hides)
    }

    @Test
    fun aRealMouseStillClicksInAMouseApp() = withTerminal(mouseApp = true) { main, shell, session, _ ->
        compose.onNodeWithTag("terminal.canvas.${session.id}").performMouseInput { click(center) }
        compose.waitForIdle()
        val sent = sent(main, shell, session)
        assertEquals("a mouse click is forwarded: ${visible(sent)}", 1, PRESS.findAll(sent).count())
        assertEquals(1, RELEASE.findAll(sent).count())
    }

    @Test
    fun aPlainShellTapAlsoShowsTheKeyboardAndSendsNothing() = withTerminal(mouseApp = false) { main, shell, session, keyboard ->
        keyboard.reset()
        compose.onNodeWithTag("terminal.canvas.${session.id}").performTouchInput { click(center) }
        compose.waitForIdle()
        assertEquals("", sent(main, shell, session))
        assertTrue(keyboard.shows > 0)
        assertEquals(0, keyboard.hides)
    }

    /** Every repeating extra key (arrows, ⌫, DEL, HOME/END, PGUP/PGDN, TAB) sends once per tap. */
    @Test
    fun eachExtraKeyTapSendsItsSequenceOnce() = withTerminal(mouseApp = false) { main, shell, session, _ ->
        for ((label, sequence) in REPEATING_KEYS) {
            shell.writes.clear()
            compose.onNodeWithText(label).performTouchInput { click(center) }
            compose.waitForIdle()
            val sent = sent(main, shell, session)
            assertEquals("one $label per tap: ${visible(sent)}", sequence, sent)
        }
        // TalkBack's click (the semantics action) sends it once too.
        shell.writes.clear()
        compose.onNodeWithText("↑").performClick()
        compose.waitForIdle()
        assertEquals("\u001B[A", sent(main, shell, session))
    }

    /**
     * The two extra-key rows sit OmniSpace.xs apart, cap to cap, and every cap still takes a 48 dp
     * touch (owner, 2026-12-14: "a huge gap between the mini keyboard lines"). A 48 dp layout
     * floor around each 34 dp cap had put 18 dp of blank between the rows.
     */
    @Test
    fun theKeyRowsAreCompactAndEveryKeyKeepsA48dpTouch() = withTerminal(mouseApp = false) { _, _, _, _ ->
        val up = compose.onNodeWithText("↑").getUnclippedBoundsInRoot()
        val down = compose.onNodeWithText("↓").getUnclippedBoundsInRoot()
        assertEquals("the drawn cap is the key: 34 dp tall", 34f, (up.bottom - up.top).value, 0.5f)
        assertEquals("one row's caps start OmniSpace.xs under the other's", 34f + OmniSpace.xs.value, (down.top - up.top).value, 0.5f)
        for (label in listOf("↑", "↓", "ESC", "TAB", "SYM")) {
            compose.onNodeWithText(label).assertTouchHeightIsEqualTo(OmniSpace.minTouch)
        }
    }

    /**
     * The header's quick row (OPEN, Disconnect, Background, Split, Read-only, ⋮) is no taller than
     * an extra key, and every action in it still takes a 48 dp touch (owner, 2026-12-14: "the top
     * bar sizing in terminal for quick shortcuts is too big"). A 48 dp layout floor on OPEN had
     * made the row 56 dp.
     */
    @Test
    @Config(qualifiers = "w411dp-h891dp")
    fun theQuickRowIsCompactAndEveryActionKeepsA48dpTouch() = withTerminal(mouseApp = false) { _, _, _, _ ->
        val open = compose.onNodeWithContentDescription("Open or switch terminal session", useUnmergedTree = true)
        val openBounds = open.getUnclippedBoundsInRoot()
        assertEquals("OPEN is drawn as tall as an extra key", 34f, (openBounds.bottom - openBounds.top).value, 0.5f)
        open.assertTouchHeightIsEqualTo(OmniSpace.minTouch)
        fun isCompactWithAFullTouch(action: SemanticsNodeInteraction) {
            val bounds = action.getUnclippedBoundsInRoot()
            assertEquals("a quick action is drawn compact", OmniSpace.compactControl.value, (bounds.bottom - bounds.top).value, 0.5f)
            action.assertTouchHeightIsEqualTo(OmniSpace.minTouch)
        }
        QUICK_ACTION_TAGS.forEach { isCompactWithAFullTouch(compose.onNodeWithTag(it)) }
        isCompactWithAFullTouch(compose.onNodeWithContentDescription("Session actions", useUnmergedTree = true).onParent())
    }

    /**
     * BT-14: the quick row's leave/background, split-layout and read-only descriptions are string
     * resources, and Disconnect no longer comes first: it follows the harmless actions, behind a
     * divider.
     */
    @Test
    @Config(qualifiers = "w411dp-h891dp")
    fun theQuickRowPutsDisconnectLastBehindADividerAndUsesResources() = withTerminal(mouseApp = false) { main, _, _, _ ->
        withContext(main) { model.enterMultiSsh() }
        compose.waitForIdle()
        val app = ApplicationProvider.getApplicationContext<Application>()
        compose.onNodeWithContentDescription(app.getString(R.string.send_current_session_to_background), useUnmergedTree = true).assertExists()
        compose.onNodeWithContentDescription(app.getString(R.string.stack_split_panes), useUnmergedTree = true).assertExists()
        compose.onNodeWithContentDescription(app.getString(R.string.enable_read_only_terminal_mode), useUnmergedTree = true).assertExists()

        val leave = compose.onNodeWithTag("term.quick.leave").getUnclippedBoundsInRoot()
        val split = compose.onNodeWithTag("term.quick.split").getUnclippedBoundsInRoot()
        val readonly = compose.onNodeWithTag("term.quick.readonly").getUnclippedBoundsInRoot()
        val divider = compose.onNodeWithTag("term.quick.divider", useUnmergedTree = true).getUnclippedBoundsInRoot()
        val disconnect = compose.onNodeWithTag("term.disconnect.quick").getUnclippedBoundsInRoot()
        assertTrue("Disconnect comes after Leave", disconnect.left >= leave.right)
        assertTrue("Disconnect comes after the split action", disconnect.left >= split.right)
        assertTrue("Disconnect comes after Read-only", disconnect.left >= readonly.right)
        assertTrue("a divider comes before Disconnect", divider.left >= readonly.right && disconnect.left >= divider.right)
    }

    /** Shown as a button of the quick row, and not only in its open ⋮ menu. */
    private fun quickButton(description: Int) = compose.onAllNodesWithContentDescription(
        ApplicationProvider.getApplicationContext<Application>().getString(description), useUnmergedTree = true,
    ).fetchSemanticsNodes()

    /**
     * Owner, 2026-12-25: "the terminal quick buttons are also reduced with empty space". The room
     * between Disconnect and the ⋮ holds actions of the ⋮, most used first.
     */
    @Test
    @Config(qualifiers = "w411dp-h891dp")
    fun theQuickRowFillsItsRoomAndTheMenuHoldsOnlyTheRest() = withTerminal(mouseApp = false) { main, _, session, _ ->
        assertEquals("Terminal options is a button", 1, quickButton(R.string.open_terminal_options).size)
        assertEquals("Find is a button", 1, quickButton(R.string.find_in_terminal).size)
        assertEquals("Alerts did not fit", 0, quickButton(R.string.open_alerts_popup).size)

        val disconnect = compose.onNodeWithTag("term.disconnect.quick").getUnclippedBoundsInRoot()
        val more = compose.onNodeWithContentDescription("Session actions", useUnmergedTree = true).onParent()
        val gap = more.getUnclippedBoundsInRoot().left - disconnect.right
        assertTrue("room for another button is left empty: $gap", gap < OmniSpace.compactControl)

        more.performClick()
        compose.waitForIdle()
        assertEquals("the ⋮ holds Alerts", 1, quickButton(R.string.open_alerts_popup).size)
        assertEquals("Terminal options is not in both", 1, quickButton(R.string.open_terminal_options).size)
        compose.onNodeWithContentDescription("Open alerts popup").performClick()
        compose.waitForIdle()

        compose.onNodeWithContentDescription("Find in terminal").performClick()
        compose.waitForIdle()
        assertEquals("Find opens the find bar", "", withContext(main) { session.findQuery })
        compose.onNodeWithContentDescription("Open terminal options").performClick()
        compose.waitForIdle()
        assertTrue("this terminal's options open", withContext(main) { session.copyOptionsOpen })
    }

    @Test
    @Config(qualifiers = "w800dp-h600dp")
    fun aWideQuickRowNeedsNoMenu() = withTerminal(mouseApp = false) { _, _, _, _ ->
        listOf(R.string.open_terminal_options, R.string.find_in_terminal, R.string.enable_keep_screen_on, R.string.session_actions)
            .map { quickButton(it).size }
            .let { assertEquals("options, find, keep screen on, and no ⋮", listOf(1, 1, 1, 0), it) }
        compose.onNodeWithTag("term.disconnect.quick").assertExists()
    }

    /**
     * Holding an extra key repeats it only after 400 ms, so a slow tap on ↓ in a TUI list (Claude
     * Code's options) still moves one row; held past the delay it repeats, and stops on release.
     */
    @Test
    fun holdingAnExtraKeyRepeatsOnlyAfterItsDelay() = withTerminal(mouseApp = false) { main, shell, session, _ ->
        val down = "\u001B[B"
        suspend fun downs() = sent(main, shell, session).windowed(down.length).count { it == down }
        compose.mainClock.autoAdvance = false
        try {
            compose.onNodeWithText("↓").performTouchInput { down(center) }
            compose.mainClock.advanceTimeBy(350)
            assertEquals("held 350 ms: one ↓, no repeat yet", 1, downs())
            compose.mainClock.advanceTimeBy(250)
            val held = downs()
            assertTrue("held 600 ms: it repeats ($held)", held >= 3)
            compose.onNodeWithText("↓").performTouchInput { up() }
            compose.mainClock.advanceTimeBy(500)
            assertEquals("released: no more", held, downs())
        } finally {
            compose.mainClock.autoAdvance = true
        }
    }

    /**
     * What reached the shell before this call. A PageUp sent after it goes down the same ordered
     * input queue, so once that fence arrives, everything sent before it has too: no wall clock.
     * PageUp skips sendBytes, so it never unwinds a drag's tmux copy-mode by itself.
     */
    private suspend fun sent(main: CoroutineDispatcher, shell: RecordedShell, session: ShellSession): String {
        val fences = shell.writtenText().split(FENCE).size
        withContext(main) { model.terminalSendPageKeysFor(session, up = true, count = 1) }
        withTimeout(10_000) { while (shell.writtenText().split(FENCE).size <= fences) delay(5) }
        val text = shell.writtenText()
        return text.substring(0, text.lastIndexOf(FENCE))
    }

    /** [sent], once [expected] (itself a PageUp) has arrived, so it is not taken for the fence. */
    private suspend fun sentAfter(main: CoroutineDispatcher, shell: RecordedShell, session: ShellSession, expected: String): String {
        withTimeout(10_000) { while (!shell.writtenText().contains(expected)) delay(5) }
        return sent(main, shell, session)
    }

    /**
     * tmux with `mouse on` (the owner's setup): a drag's wheel-up ticks put the pane in copy-mode,
     * where typed letters are copy-mode commands, so the next typed input never reached the shell.
     * Every input path (IME text, IME composition and hardware text, hardware/extra-key keys, a
     * confirmed paste) first sends as many wheel-down ticks, which scroll tmux's `copy-mode -e`
     * back to the bottom and out of it. PageUp keeps paging; with nothing outstanding, input
     * goes alone.
     */
    @Test
    fun everyInputPathLeavesADragsTmuxCopyModeFirst() = withTerminal(mouseApp = true) { main, shell, session, _ ->
        withContext(main) { session.persistent = true }
        val paths: List<Triple<String, String, suspend () -> Unit>> = listOf(
            Triple("IME text", "ls", { withContext(main) { model.typeText("ls") } }),
            Triple("IME composition / hardware text", "pwd", { withContext(main) { model.pasteText("pwd") } }),
            Triple("hardware Enter", "\r", { withContext(main) { model.sendKey(TermKey.ENTER) } }),
            Triple("extra key ↑", "\u001B[A", { compose.onNodeWithText("↑").performTouchInput { click(center) } }),
            Triple("confirmed clipboard paste", "a\rb", {
                withContext(main) { model.pasteText("a\nb", model.captureTerminalPasteTarget(session), confirmed = true) }
            }),
        )
        for ((path, expected, input) in paths) {
            shell.writes.clear()
            compose.onNodeWithTag("terminal.canvas.${session.id}").performTouchInput { swipeDown() }
            compose.waitForIdle()
            val drag = sent(main, shell, session)
            val net = Regex("\u001B\\[<64;").findAll(drag).count() - Regex("\u001B\\[<65;").findAll(drag).count()
            assertTrue("$path: the drag wheeled up", net > 0)
            shell.writes.clear()
            input()
            compose.waitForIdle()
            val sent = sent(main, shell, session)
            assertTrue(
                "$path: $net wheel-down ticks, then the input: ${visible(sent)}",
                Regex("(\u001B\\[<65;\\d+;\\d+M){$net}" + Regex.escape(expected)).matches(sent),
            )
        }
        shell.writes.clear()
        withContext(main) { model.typeText("x") }
        assertEquals("nothing outstanding: just the text", "x", sent(main, shell, session))
        compose.onNodeWithTag("terminal.canvas.${session.id}").performTouchInput { swipeDown() }
        compose.waitForIdle()
        sent(main, shell, session)
        shell.writes.clear()
        withContext(main) { model.sendKey(TermKey.PAGE_UP) }
        assertEquals("PageUp keeps paging the scrolled-back pane", "\u001B[5~", sentAfter(main, shell, session, "\u001B[5~"))
    }

    /**
     * A drag over GNU screen (or tmux, zellij) inside a tmux pane pages nothing: the shell in it
     * took PageUp/PageDown as history recall. A PageUp key press still goes through.
     */
    @Test
    fun aDragOverANestedMultiplexerPagesNothing() = withTerminal(mouseApp = false) { main, shell, session, _ ->
        withContext(main) {
            session.persistent = true
            session.paneNestedMultiplexer = true
            model.terminalSendPageKeysFor(session, up = true, count = 2, fromDrag = true)
        }
        assertEquals("", sent(main, shell, session))
        shell.writes.clear()
        withContext(main) { model.terminalSendPageKeysFor(session, up = true, count = 1) }
        assertEquals("\u001B[5~", sentAfter(main, shell, session, "\u001B[5~"))
    }

    /**
     * UI-15: the split-pane header's chips (leave/background, the destructive disconnect and the
     * session picker) were 28 dp layouts at 9 sp, under the 48 dp floor, and the adjacent chips'
     * expanded touch targets overlapped. Every one of them is a 48 dp layout target now, the
     * empty pane's clickable header row included.
     */
    @Test
    fun splitPaneHeaderActionsMeetThe48dpFloor() = withTerminal(mouseApp = false) { main, _, session, _ ->
        withContext(main) { model.enterMultiSsh() }
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Send ${session.serverName} to background").assertHeightIsAtLeast(48.dp)
        compose.onNodeWithContentDescription("Disconnect ${session.serverName}").assertHeightIsAtLeast(48.dp)
        compose.onNodeWithContentDescription("Choose a session or host for pane 1").assertHeightIsAtLeast(48.dp)
        compose.onNodeWithContentDescription("Choose a session or host for pane 2").assertHeightIsAtLeast(48.dp)
        compose.onAllNodesWithText("Empty pane").assertCountEquals(2)
        compose.onAllNodesWithText("Empty pane")[0].assertHeightIsAtLeast(48.dp)
        compose.onAllNodesWithText("Empty pane")[1].assertHeightIsAtLeast(48.dp)
    }

    private lateinit var model: AppViewModel

    private class CountingKeyboard : SoftwareKeyboardController {
        @Volatile var shows = 0
        @Volatile var hides = 0
        override fun show() { shows++ }
        override fun hide() { hides++ }
        fun reset() { shows = 0; hides = 0 }
    }

    private fun withTerminal(
        mouseApp: Boolean,
        tapClicks: Boolean = false,
        body: suspend (CoroutineDispatcher, RecordedShell, ShellSession, CountingKeyboard) -> Unit,
    ) = runBlocking {
        val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        Dispatchers.setMain(main)
        val store = ViewModelStore()
        val transport = RecordingShellTransport()
        val application = ApplicationProvider.getApplicationContext<Application>()
        val db = AppDatabase.getDatabase(application)
        try {
            TerminalSessionManager.clearAll()
            withContext(Dispatchers.IO) { db.clearAllTables() }
            val repo = AppRepository(db)
            val id = repo.insertServer(ServerEntity(name = "gestures", host = "gestures.invalid", username = "fixture")).toInt()
            val model = withContext(main) { AppViewModel(application, transport) }
            this@TerminalTouchGesturesRobolectricTest.model = model
            store.put("gestures", model)
            waitWhileOnMain(main, 10_000) { model.servers.value.none { it.id == id } }
            withContext(main) {
                if (tapClicks) model.saveTerminalTouchSendsMouseClicks(true)
                model.selectedServerId = id
                model.connectTerminal()
            }
            val (_, shell) = withTimeout(10_000) { transport.shells.receive() }
            withTimeout(10_000) { shell.reading.await() }
            val session = withTimeout(10_000) {
                var found: ShellSession? = null
                while (found == null) {
                    found = withContext(main) { model.currentSession?.takeIf { it.isConnected } }
                    if (found == null) kotlinx.coroutines.delay(10)
                }
                found
            }
            // A prompt, then (for a mouse app) what tmux with mouse on asks of its terminal:
            // button-event tracking with SGR reports.
            shell.print("fixture$ ")
            if (mouseApp) {
                shell.print("\u001B[?1000h\u001B[?1002h\u001B[?1006h")
                waitWhileOnMain(main, 10_000) { !model.terminalMouseReportsFor(session) }
            }
            val keyboard = CountingKeyboard()
            compose.setContent {
                MyApplicationTheme {
                    CompositionLocalProvider(
                        LocalLifecycleOwner provides AnyThreadLifecycle,
                        LocalSoftwareKeyboardController provides keyboard,
                    ) { ShellScreen(model) }
                }
            }
            compose.waitUntil(10_000) {
                runCatching { compose.onNodeWithTag("terminal.canvas.${session.id}").fetchSemanticsNode() }.isSuccess
            }
            compose.waitForIdle()
            shell.writes.clear()
            body(main, shell, session, keyboard)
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

    private fun visible(text: String) = text.replace("\u001B", "ESC")

    private companion object {
        /** An SGR left-button press or release (0), or a button drag (32). */
        val BUTTON_OR_DRAG = Regex("\u001B\\[<(0|32);\\d+;\\d+[Mm]")
        val PRESS = Regex("\u001B\\[<0;\\d+;\\d+M")
        val RELEASE = Regex("\u001B\\[<0;\\d+;\\d+m")
        val WHEEL = Regex("\u001B\\[<6[45];\\d+;\\d+M")
        const val FENCE = "\u001B[5~"

        val QUICK_ACTION_TAGS = listOf("term.disconnect.quick", "term.quick.leave", "term.quick.split", "term.quick.readonly")

        val REPEATING_KEYS = listOf(
            "↑" to "\u001B[A",
            "↓" to "\u001B[B",
            "←" to "\u001B[D",
            "→" to "\u001B[C",
            "⌫" to "\u007F",
            "TAB" to "\t",
        )
    }
}
