package com.jetsetslow.omniterm

import android.app.Application
import android.os.Looper
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.data.term.TerminalEmulator
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.ShellScreen
import com.jetsetslow.omniterm.ui.ShellSession
import com.jetsetslow.omniterm.ui.TerminalInputQueue
import com.jetsetslow.omniterm.ui.TerminalSessionManager
import com.jetsetslow.omniterm.ui.TerminalWriteOutcome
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
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowToast
import java.util.concurrent.Executors

/**
 * A paste typed into the terminal's keyboard field sends nothing until the user confirms it, and
 * Cancel sends nothing at all (owner, 2026-11-30: "the paste happens before the confirmation
 * dialogue"). These drive the real Term screen's hidden field through its keyboard connection, as
 * a keyboard's clipboard or Paste does, and read what reached the session's input queue.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
@OptIn(ExperimentalCoroutinesApi::class)
class TerminalPasteConfirmRobolectricTest {

    @get:Rule val composeRule = createComposeRule()

    @Before
    fun skipOnAarch64() {
        assumeFalse(
            "Robolectric native runtime is not available on Linux aarch64 hosts.",
            System.getProperty("os.name").equals("Linux", ignoreCase = true) &&
                System.getProperty("os.arch").equals("aarch64", ignoreCase = true),
        )
    }

    /** A short paste with line breaks ran its commands at once; now it waits, and Cancel sends nothing. */
    @Test
    fun aShortPasteWithLineBreaksWaitsAndCancelSendsNothing() = withTerminal { shell, _ ->
        ime { commitText(SHORT, 1) }
        assertEquals("nothing before the answer", "", drain(shell))
        composeRule.onNodeWithText("Paste ${SHORT.length} characters?").assertExists()
        composeRule.onNodeWithText("Cancel").performClick()
        composeRule.waitForIdle()
        assertEquals("Cancel sends nothing", "", drain(shell))
        composeRule.onNodeWithText("Paste cancelled. Nothing was sent.").assertExists()
    }

    /** Paste sends the text once, every line break as Enter, and then only a short notice shows. */
    @Test
    fun confirmingSendsThePasteOnceWithoutAnotherDialog() = withTerminal { shell, main ->
        ime { commitText(SHORT, 1) }
        assertEquals("", drain(shell))
        composeRule.onNodeWithText("Paste").performClick()
        composeRule.waitForIdle()
        assertEquals("echo one\recho two\r", drain(shell))
        waitWhileOnMain(main) { shell.pasteFeedback != null }
        shadowOf(Looper.getMainLooper()).idle()
        composeRule.waitForIdle()
        assertEquals("Sent ${SHORT.length} characters to terminal.", ShadowToast.getTextOfLatestToast())
        assertTrue("no dialog once the text is sent", composeRule.onAllNodesWithText("Terminal paste").fetchSemanticsNodes().isEmpty())
        assertEquals("sent once", "", drain(shell))
    }

    /**
     * The field holds a long paste until its next frame. A keyboard's follow-up edit in that frame
     * (here it moves the selection) was diffed against the paste: swipe-typing mode pressed Enter on
     * the first line and sent the rest while the dialog was open.
     */
    @Test
    fun aKeyboardEditRightAfterALongPasteSendsNothing() = withTerminal(swipe = true) { shell, _ ->
        ime {
            commitText(LONG, 1)
            setSelection(0, 0)
        }
        assertEquals("nothing before the answer", "", drain(shell))
        composeRule.onNodeWithText("Paste ${LONG.length} characters?").assertExists()
        composeRule.onNodeWithText("Cancel").performClick()
        composeRule.waitForIdle()
        assertEquals("Cancel sends nothing", "", drain(shell))
    }

    /** A keyboard that commits a paste in pieces: the pieces after the first line break join the paste. */
    @Test
    fun aPasteCommittedInPiecesWaitsAsOne() = withTerminal { shell, _ ->
        ime {
            commitText("echo one\n", 1)
            commitText("echo two\n", 1)
        }
        assertEquals("nothing before the answer", "", drain(shell))
        composeRule.onNodeWithText("Paste ${SHORT.length} characters?").assertExists()
        composeRule.onNodeWithText("Paste").performClick()
        composeRule.waitForIdle()
        assertEquals("echo one\recho two\r", drain(shell))
    }

    /** A keyboard that commits a suggestion and Enter together is typing: sent once, with no dialog. */
    @Test
    fun aSuggestionCommittedWithItsEnterIsSentAsTyped() = aCommittedLineIsSentAsTyped(swipe = false)

    @Test
    fun aSuggestionCommittedWithItsEnterIsSentAsTypedInSwipeMode() = aCommittedLineIsSentAsTyped(swipe = true)

    private fun aCommittedLineIsSentAsTyped(swipe: Boolean) = withTerminal(swipe) { shell, _ ->
        ime { commitText("/context\n", 1) }
        assertEquals("/context\r", drain(shell))
        assertTrue("no paste dialog", composeRule.onAllNodesWithText("characters?", substring = true).fetchSemanticsNodes().isEmpty())
    }

    /** Typing a command and pressing Enter is not a paste: it is sent as typed, with no dialog. */
    @Test
    fun typingAndEnterAreNotAPaste() = withTerminal { shell, _ ->
        ime {
            commitText("ls", 1)
            commitText("\n", 1)
        }
        assertEquals("ls\r", drain(shell))
        assertTrue("no paste dialog", composeRule.onAllNodesWithText("characters?", substring = true).fetchSemanticsNodes().isEmpty())
    }

    private lateinit var view: View

    /** Runs [edits] on the field's keyboard connection in one frame, as a keyboard sends them. */
    private fun ime(edits: InputConnection.() -> Unit) {
        composeRule.runOnIdle { requireNotNull(view.onCreateInputConnection(EditorInfo())).edits() }
        composeRule.waitForIdle()
    }

    /** What reached [shell]'s input queue since the last drain, each write accepted. */
    private fun drain(shell: ShellSession): String = buildString {
        val queue = checkNotNull(shell.terminalInputQueue)
        while (true) {
            val bytes = queue.channel.tryReceive().getOrNull() ?: break
            append(bytes.decodeToString())
            if (queue.beginWrite(bytes)) queue.finishWrite(bytes, TerminalWriteOutcome.ACCEPTED)
        }
    }

    private fun withTerminal(
        swipe: Boolean = false,
        body: suspend (ShellSession, CoroutineDispatcher) -> Unit,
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
            store.put("paste", model)
            val shell = withContext(main) {
                ShellSession(0, HOST, TypingFixtureTransport(), TerminalEmulator()).apply {
                    terminalInputQueue = TerminalInputQueue()
                    unsavedHost = ServerEntity(name = HOST, host = "paste.invalid", username = "fixture")
                    TerminalSessionManager.addSession(this)
                    model.currentSessionId = id
                    model.saveSmartSwipeInput(swipe)
                }
            }
            composeRule.setContent {
                view = LocalView.current
                MyApplicationTheme {
                    CompositionLocalProvider(LocalLifecycleOwner provides AnyThreadLifecycle) { ShellScreen(model) }
                }
            }
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("terminal.input.${shell.id}").performSemanticsAction(SemanticsActions.RequestFocus)
            composeRule.waitForIdle()
            drain(shell)
            body(shell, main)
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
        const val SHORT = "echo one\necho two\n"
        val LONG = (1..6).joinToString("") { "printf '%s\\n' 'paste line $it of six'\n" }
    }
}
