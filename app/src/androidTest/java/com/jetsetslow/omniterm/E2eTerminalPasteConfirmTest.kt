package com.jetsetslow.omniterm

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.ViewModelProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.Screen
import com.jetsetslow.omniterm.ui.ShellSession
import com.jetsetslow.omniterm.ui.TermKey
import com.jetsetslow.omniterm.ui.TerminalSessionManager
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

/**
 * A paste reaches the fixture's shell only after Paste is tapped, once, and Cancel sends nothing
 * (owner, 2026-11-30: "the paste happens before the confirmation dialogue"). The fixture's shell
 * has no bracketed paste, so a line break that arrived early would run its line at once.
 *
 * Both ways in: the Paste from clipboard button, and the terminal's keyboard field (one keyboard
 * commit of the whole text, as a keyboard's clipboard sends it). Each with a short paste that has
 * line breaks, and with a single line over 100 characters.
 */
class E2eTerminalPasteConfirmTest {
    @get:Rule val composeRule = createAndroidComposeRule<MainActivity>()

    @Test
    fun aPasteWaitsForPasteAndCancelSendsNothing() = runBlocking {
        assumeTrue(E2eArgs.on("omniterm_e2e_paste_confirm"))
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

            var case = 0
            for (way in listOf("button", "keyboard")) {
                for (long in listOf(false, true)) {
                    for (confirm in listOf(false, true)) {
                        case++
                        val label = "$way, ${if (long) "long line" else "line breaks"}, ${if (confirm) "Paste" else "Cancel"}"
                        // The joined marker appears only when a line runs, never in its echo.
                        val text = if (long) {
                            "printf '%s%s\\n' 'PASTE-' 'RAN-$case-A'; : ${"x".repeat(80)}"
                        } else {
                            "printf '%s%s\\n' 'PASTE-' 'RAN-$case-A'\nprintf '%s%s\\n' 'PASTE-' 'RAN-$case-B'\n"
                        }
                        check(long == (text.length > 100) && long != text.contains('\n'))
                        when (way) {
                            "button" -> {
                                composeRule.runOnUiThread { clipboard.setPrimaryClip(ClipData.newPlainText("fixture", text)) }
                                composeRule.onNodeWithContentDescription("Session actions").performClick()
            composeRule.waitUntil(10_000) {
                composeRule.onAllNodesWithContentDescription("Open terminal options").fetchSemanticsNodes().isNotEmpty()
            }
            composeRule.onNodeWithContentDescription("Open terminal options").performClick()
                                composeRule.onNodeWithText("Paste from clipboard").performClick()
                            }
                            else -> composeRule.onNodeWithTag("terminal.input.${shell.id}").performTextInput(text)
                        }
                        composeRule.onNodeWithText("Paste ${text.length} characters?").assertIsDisplayed()
                        // Typing still reaches the shell in order; nothing of the paste may be ahead of it.
                        fence(vm, shell, "WAIT-$case")
                        assertFalse("$label: arrived before the answer", buffer(vm, shell).contains("RAN-$case-"))
                        if (confirm) {
                            composeRule.onNodeWithText("Paste").performClick()
                            if (long) {
                                // One line, no line break: it waits on the command line for Enter.
                                await("$label: on the command line") { buffer(vm, shell).contains("RAN-$case-A") }
                                composeRule.runOnUiThread { vm.sendKey(TermKey.ENTER) }
                            }
                            fence(vm, shell, "DONE-$case")
                            val after = buffer(vm, shell)
                            assertEquals("$label: ran once", 1, after.occurrences("PASTE-RAN-$case-A"))
                            if (!long) assertEquals("$label: ran once", 1, after.occurrences("PASTE-RAN-$case-B"))
                            await("$label: sent") { shell.pasteFeedback == null }
                            assertEquals("$label: no dialog after sending", 0,
                                composeRule.onAllNodesWithText("Terminal paste").fetchSemanticsNodes().size)
                        } else {
                            composeRule.onNodeWithText("Cancel").performClick()
                            composeRule.onNodeWithText("Paste cancelled. Nothing was sent.").assertIsDisplayed()
                            composeRule.onNodeWithText("OK").performClick()
                            fence(vm, shell, "GONE-$case")
                            assertFalse("$label: Cancel sent something", buffer(vm, shell).contains("RAN-$case-"))
                        }
                    }
                }
            }
        } finally {
            composeRule.runOnUiThread {
                clipboard.clearPrimaryClip()
                TerminalSessionManager.clearAll()
            }
            repository.updateServer(fixture)
        }
    }

    /** Types a marker command and waits for its output: everything sent before it has arrived. */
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

    private fun String.occurrences(marker: String) = windowed(marker.length).count { it == marker }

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
