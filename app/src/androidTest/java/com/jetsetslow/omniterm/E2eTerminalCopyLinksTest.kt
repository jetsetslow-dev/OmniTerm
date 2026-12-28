package com.jetsetslow.omniterm

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.app.Activity
import android.app.Instrumentation
import android.content.ClipboardManager
import android.content.Intent
import android.os.SystemClock
import android.text.Selection
import android.text.Spannable
import android.view.InputDevice
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inspector.WindowInspector
import android.widget.TextView
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.CopyDialogKind
import com.jetsetslow.omniterm.ui.Screen
import com.jetsetslow.omniterm.ui.ShellSession
import com.jetsetslow.omniterm.ui.TermKey
import com.jetsetslow.omniterm.ui.TerminalSessionManager
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Owner bugs, 2026-12: a typed line plus Enter from the keyboard is not a paste (no dialog), the
 * copy dialog's Copy unwrapped joins a hard-wrapped path, also for selected lines only, and a hard-wrapped URL and an OSC 8
 * link open when tapped. Real pastes with line breaks keep asking (E2eTerminalPasteConfirmTest).
 */
class E2eTerminalCopyLinksTest {
    @get:Rule val composeRule = createAndroidComposeRule<MainActivity>()

    @Test
    fun typedLineCopyUnwrappedAndLinkTaps() = runBlocking {
        assumeTrue(E2eArgs.on("omniterm_e2e_copy_links"))
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val repository = AppRepository(AppDatabase.getDatabase(context))
        val vm = ViewModelProvider(composeRule.activity)[AppViewModel::class.java]
        await("provisioned repository host") { vm.servers.value.any { it.name == HOST } }
        val fixture = vm.servers.value.single { it.name == HOST }
        val clipboard = context.getSystemService(ClipboardManager::class.java)
        try {
            repository.updateServer(fixture.copy(persistentSession = false))
            await("plain shell fixture published") { vm.servers.value.any { it.id == fixture.id && !it.persistentSession } }
            composeRule.runOnUiThread {
                TerminalSessionManager.clearAll()
                vm.isAppLocked = false
                vm.navigateTo(Screen.Shell)
                vm.saveTmuxControlMode(false)
                vm.selectedServerId = fixture.id
                vm.connectTerminal()
            }
            await("SSH fixture", 40_000) {
                if (vm.pendingHostKeyApproval != null) vm.approveHostKey(true)
                if (vm.offlineConnectPromptServer != null) vm.connectTerminalConfirmedOffline()
                !vm.isTerminalConnecting && vm.currentSession?.serverId == fixture.id && vm.currentSession?.isConnected == true
            }
            val shell = checkNotNull(vm.currentSession)
            composeRule.runOnUiThread { vm.updateTerminalReadOnly(false) }
            fence(vm, shell, "READY")

            // 1. The keyboard commits a typed line and its Enter in one edit: it runs, no dialog.
            composeRule.onNodeWithTag("terminal.input.${shell.id}")
                .performTextInput("printf '%s%s\\n' 'TYPED-' 'RAN'\n")
            // A line committed together with its Enter is sent one frame later (HeldTypedLine), and
            // this rule's clock only draws frames while the test waits for idle.
            composeRule.waitForIdle()
            await("typed line ran") { buffer(vm, shell).contains("TYPED-RAN") }
            assertEquals("no paste dialog for a typed line", 0,
                composeRule.onAllNodesWithText("Terminal paste").fetchSemanticsNodes().size)

            // 2. Copy unwrapped joins a path a full-screen app hard-wrapped with a 2-space indent.
            composeRule.runOnUiThread { vm.typeText("clear; printf '%s\\n' 'see /srv/data/very-long-' '  directory-name/file.txt' 'end'"); vm.sendKey(TermKey.ENTER) }
            fence(vm, shell, "WRAP")
            composeRule.runOnUiThread {
                shell.copyDialogKind = CopyDialogKind.Visible
                shell.copyDialogText = "see /srv/data/very-long-\n  directory-name/file.txt\nend"
            }
            composeRule.onNodeWithText("Copy unwrapped").performClick()
            var copied = ""
            composeRule.runOnUiThread { copied = clipboard.primaryClip?.getItemAt(0)?.text?.toString().orEmpty() }
            assertEquals("see /srv/data/very-long-directory-name/file.txt\nend", copied)

            // Long-pressing the text offers the same for just the selected lines, beside Android's Copy.
            composeRule.runOnUiThread {
                clipboard.clearPrimaryClip()
                shell.copyDialogText = "before\nsee /srv/data/very-long-\n  directory-name/file.txt\nafter"
                shell.copyDialogKind = CopyDialogKind.Visible
            }
            copyUnwrappedFromSelectionMenu(from = "see ", to = "file.txt")
            await("selected lines copied") { clipboard.hasPrimaryClip() }
            composeRule.runOnUiThread { copied = clipboard.primaryClip?.getItemAt(0)?.text?.toString().orEmpty() }
            assertEquals("see /srv/data/very-long-directory-name/file.txt", copied)
            composeRule.onNodeWithText("Close").performClick()

            // 3. A URL the app hard-wrapped at the last column, and an OSC 8 link, open on tap.
            val cols = shell.terminalScreen.cols
            val url = ("https://example.com/" + "a/".repeat(cols)).take(cols + 12)
            composeRule.runOnUiThread {
                vm.typeText("clear; printf '%s\\n%s\\n' '${url.take(cols)}' '${url.drop(cols)}'; " +
                    "printf '\\033]8;;https://example.org/osc8\\033\\\\LINKTEXT\\033]8;;\\033\\\\\\n'")
                vm.sendKey(TermKey.ENTER)
            }
            fence(vm, shell, "LINKS")
            // Read-only keeps the keyboard down, also on the way back from the browser: otherwise it
            // opens and closes around every tap and each time moves the rows the test aims at.
            composeRule.runOnUiThread { vm.updateTerminalReadOnly(true) }
            tapRowAndExpectOpen(vm, shell, "https://", 0, 3, "hard-wrapped URL, first row")
            tapRowAndExpectOpen(vm, shell, "https://", 1, 2, "hard-wrapped URL, second row")
            tapRowAndExpectOpen(vm, shell, "LINKTEXT", 0, 3, "OSC 8 link")
        } finally {
            composeRule.runOnUiThread {
                vm.updateTerminalReadOnly(false)
                clipboard.clearPrimaryClip()
                TerminalSessionManager.clearAll()
            }
            repository.updateServer(fixture)
        }
    }

    /** Long-presses the copy window's text, selects [from]..[to] and taps Copy unwrapped in Android's selection menu. */
    private suspend fun copyUnwrappedFromSelectionMenu(from: String, to: String) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val automation = instrumentation.uiAutomation
        automation.serviceInfo = automation.serviceInfo.apply { flags = flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS }
        fun textView() = WindowInspector.getGlobalWindowViews().firstNotNullOfOrNull { it.findViewWithTag<TextView>("terminal_copy_text") }
        await("copy window's text") { textView()?.let { it.isShown && it.layout != null && from in it.text } == true }
        composeRule.waitForIdle()
        val at = IntArray(2)
        composeRule.runOnUiThread {
            val view = checkNotNull(textView())
            view.getLocationOnScreen(at)
            at[0] += view.paddingLeft + 20
            at[1] += view.paddingTop + view.layout.getLineBottom(0) / 2
        }
        val down = SystemClock.uptimeMillis()
        fun touch(action: Int) = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, at[0].toFloat(), at[1].toFloat(), 0)
            .apply { source = InputDevice.SOURCE_TOUCHSCREEN }
            .let { automation.injectInputEvent(it, true) }
        touch(MotionEvent.ACTION_DOWN)
        delay(ViewConfiguration.getLongPressTimeout() + 300L)
        touch(MotionEvent.ACTION_UP)
        // The window's own button has the same label; only the selection menu is without "Copy all".
        fun menuItem() = automation.windows.mapNotNull { it.root }
            .filter { it.findAccessibilityNodeInfosByText("Copy all").isEmpty() }
            .firstNotNullOfOrNull { it.findAccessibilityNodeInfosByText("Copy unwrapped").firstOrNull() }
        // Not [await]: its check runs on the UI thread, which has to answer these accessibility reads.
        withTimeout(20_000) { while (menuItem() == null) delay(100) }
        composeRule.runOnUiThread {
            val text = checkNotNull(textView()).text as Spannable
            Selection.setSelection(text, text.indexOf(from), text.indexOf(to) + to.length)
        }
        withTimeout(20_000) {
            while (generateSequence(menuItem()) { it.parent }.firstOrNull { it.isClickable }?.performAction(AccessibilityNodeInfo.ACTION_CLICK) != true) delay(100)
        }
    }

    /**
     * The same taps with the on-screen keyboard open: opening it shrinks the canvas and resizes
     * the grid, moving the rows, and each tap must open exactly its own URL. The URLs point at
     * this device's loopback discard port and the activity monitor answers the VIEW intent
     * itself, so no browser opens and nothing leaves the machine. Links open externally
     * (not a Custom Tab) so the monitor sees the plain VIEW intent.
     */
    @Test
    fun urlTapsOpenExactlyThatUrlWithTheKeyboardUp() = runBlocking {
        assumeTrue(E2eArgs.on("omniterm_e2e_copy_links"))
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val repository = AppRepository(AppDatabase.getDatabase(context))
        val vm = ViewModelProvider(composeRule.activity)[AppViewModel::class.java]
        await("provisioned repository host") { vm.servers.value.any { it.name == HOST } }
        val fixture = vm.servers.value.single { it.name == HOST }
        val opened = CopyOnWriteArrayList<Intent>()
        val monitor = object : Instrumentation.ActivityMonitor() {
            override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? {
                val data = intent.data
                return if (intent.action == Intent.ACTION_VIEW && data?.scheme in setOf("http", "https")) {
                    opened.add(intent)
                    Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null)
                } else null
            }
        }
        var originalLinkOpenInApp = true
        try {
            repository.updateServer(fixture.copy(persistentSession = false))
            await("plain shell fixture published") { vm.servers.value.any { it.id == fixture.id && !it.persistentSession } }
            composeRule.runOnUiThread {
                TerminalSessionManager.clearAll()
                vm.isAppLocked = false
                vm.navigateTo(Screen.Shell)
                vm.saveTmuxControlMode(false)
                vm.selectedServerId = fixture.id
                originalLinkOpenInApp = vm.linkOpenInApp
                vm.saveLinkOpenInApp(false)
                vm.connectTerminal()
            }
            await("SSH fixture", 40_000) {
                if (vm.pendingHostKeyApproval != null) vm.approveHostKey(true)
                if (vm.offlineConnectPromptServer != null) vm.connectTerminalConfirmedOffline()
                !vm.isTerminalConnecting && vm.currentSession?.serverId == fixture.id && vm.currentSession?.isConnected == true
            }
            val shell = checkNotNull(vm.currentSession)
            composeRule.runOnUiThread { vm.updateTerminalReadOnly(false) }
            fence(vm, shell, "KBREADY")
            instrumentation.addMonitor(monitor)

            // A single-line loopback URL and one hard-wrapped over two rows, printed before the
            // keyboard opens so the resize has to move them. The session starts 80 columns wide and
            // takes the screen's width a moment later, so the width is read only once it has settled.
            awaitSettledGrid(vm, shell, "opened", expectKeyboardUp = null)
            val cols = shell.terminalScreen.cols
            val single = "http://127.0.0.1:9/kb-single-2468"
            val wrapped = ("http://127.0.0.1:9/kb-wrap/" + "a/".repeat(cols)).take(cols + 12)
            composeRule.runOnUiThread {
                vm.typeText("clear; printf '%s\\n%s\\n' '$single' '${wrapped.take(cols)}'; printf '%s\\n' '${wrapped.drop(cols)}'")
                vm.sendKey(TermKey.ENTER)
            }
            fence(vm, shell, "KBURLS")

            // A tap on blank canvas brings the keyboard up; it shrinks the canvas, resizes the
            // grid and moves every row. Settle on the moved grid before aiming any tap.
            canvas(shell).performTouchInput { click(center) }
            awaitSettledGrid(vm, shell, "keyboard up", expectKeyboardUp = true)

            tapRowAndExpectUrl(vm, shell, single, opened, 0, 3, single, "keyboard-up single-line URL")
            tapRowAndExpectUrl(vm, shell, "http://127.0.0.1:9/kb-wrap/", opened, 0, 3, wrapped, "keyboard-up wrapped URL, first row")
            tapRowAndExpectUrl(vm, shell, "http://127.0.0.1:9/kb-wrap/", opened, 1, 2, wrapped, "keyboard-up wrapped URL, second row")
        } finally {
            instrumentation.removeMonitor(monitor)
            composeRule.runOnUiThread {
                vm.saveLinkOpenInApp(originalLinkOpenInApp)
                TerminalSessionManager.clearAll()
            }
            repository.updateServer(fixture)
        }
    }

    private suspend fun tapRowAndExpectUrl(
        vm: AppViewModel, shell: ShellSession, prefix: String, opened: MutableList<Intent>,
        below: Int, col: Int, expected: String, label: String,
    ) {
        awaitSettledGrid(vm, shell, label, expectKeyboardUp = true)
        val (cellWidth, cellHeight) = terminalCellPx(composeRule.activity, vm)
        val row = rowStartingWith(shell, prefix) + below
        opened.clear()
        canvas(shell).performTouchInput { click(Offset((col + 0.5f) * cellWidth, (row + 0.5f) * cellHeight)) }
        await("$label: its URL opened", 10_000) { opened.isNotEmpty() }
        assertEquals(label, expected, opened.first().data?.toString())
    }

    private fun rowStartingWith(shell: ShellSession, prefix: String): Int {
        var row = -1
        composeRule.runOnUiThread {
            row = shell.terminalScreen.rows.indexOfFirst { r -> r.spans.joinToString("") { it.text }.startsWith(prefix) }
        }
        assertTrue("a row starting with $prefix", row >= 0)
        return row
    }

    /**
     * Waits until the keyboard is in the expected state (null: either), the canvas has stopped
     * changing size and the terminal grid has the rows that canvas holds. The app resizes the grid a moment after the canvas, on the
     * Compose clock, which this rule only moves when told to.
     */
    private suspend fun awaitSettledGrid(
        vm: AppViewModel, shell: ShellSession, label: String, expectKeyboardUp: Boolean? = false,
    ) {
        val cellHeight = terminalCellPx(composeRule.activity, vm).second
        var lastHeight = -1
        var steadyReads = 0
        var seen = ""
        val deadline = System.currentTimeMillis() + 20_000
        while (steadyReads < 5) {
            if (System.currentTimeMillis() > deadline) throw AssertionError("$label: terminal grid never settled: $seen")
            composeRule.mainClock.advanceTimeBy(100)
            val height = canvas(shell).fetchSemanticsNode().size.height
            val rows = shell.terminalScreen.rows.size
            val keyboardUp = composeRule.runOnIdle {
                ViewCompat.getRootWindowInsets(composeRule.activity.window.decorView)
                    ?.isVisible(WindowInsetsCompat.Type.ime()) == true
            }
            seen = "canvas ${height}px, $rows rows of ${cellHeight}px, keyboard up $keyboardUp"
            val settled = (expectKeyboardUp == null || keyboardUp == expectKeyboardUp) && rows == (height / cellHeight).toInt() && height == lastHeight
            steadyReads = if (settled) steadyReads + 1 else 0
            lastHeight = height
            delay(100)
        }
    }

    private fun canvas(shell: ShellSession) = composeRule.onNodeWithTag("terminal.canvas.${shell.id}")

    /**
     * Taps column [col] of the row [below] the one starting with [prefix]; the activity must go to
     * the background behind the opened link.
     */
    private suspend fun tapRowAndExpectOpen(
        vm: AppViewModel, shell: ShellSession, prefix: String, below: Int, col: Int, label: String,
    ) {
        awaitSettledGrid(vm, shell, label)
        val (cellWidth, cellHeight) = terminalCellPx(composeRule.activity, vm)
        val row = rowStartingWith(shell, prefix) + below
        canvas(shell).performTouchInput { click(Offset((col + 0.5f) * cellWidth, (row + 0.5f) * cellHeight)) }
        try {
            withTimeout(10_000) {
                while (composeRule.activity.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) delay(200)
            }
        } catch (failure: kotlinx.coroutines.TimeoutCancellationException) {
            throw AssertionError("$label: tap did not open a link", failure)
        }
        InstrumentationRegistry.getInstrumentation().uiAutomation
            .performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
        await("$label: back in the app") { composeRule.activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) }
    }

    private suspend fun fence(vm: AppViewModel, shell: ShellSession, name: String) {
        composeRule.runOnUiThread {
            vm.typeText("printf '%s%s\\n' 'FENCE-' '$name'")
            vm.sendKey(TermKey.ENTER)
        }
        await("fence $name", 20_000) { buffer(vm, shell).contains("FENCE-$name") }
    }

    private fun buffer(vm: AppViewModel, shell: ShellSession): String {
        var text = ""
        composeRule.runOnUiThread { text = vm.terminalBufferTextFor(shell, true) }
        return text
    }

    private suspend fun await(label: String, timeoutMs: Long = 20_000, ready: () -> Boolean) {
        try {
            withTimeout(timeoutMs) {
                var done = false
                while (!done) {
                    composeRule.runOnUiThread { done = ready() }
                    if (!done) delay(100)
                }
            }
        } catch (failure: kotlinx.coroutines.TimeoutCancellationException) {
            throw AssertionError("$label did not finish within ${timeoutMs}ms", failure)
        }
    }

    private companion object { const val HOST = "E2E Foreground Demo" }
}
