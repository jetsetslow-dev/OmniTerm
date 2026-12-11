package com.jetsetslow.omniterm

import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.Screen
import com.jetsetslow.omniterm.ui.TerminalSessionManager
import com.jetsetslow.omniterm.ui.theme.OmniThemeKind
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

/**
 * Opt-in tool: the main screens in all five app themes, saved as pictures for a person to look at
 * after a change to the look (the "Console" redesign checks each phase this way). With `terminal=yes`
 * it also opens a terminal on the seeded fixture host and prints the 16 ANSI colours in each theme.
 * Fixture hosts only; FLAG_SECURE is off for the run and restored after. Run the whole tour once per
 * font scale (`adb shell settings put system font_scale 2.0` first for 200 %):
 *
 * ```
 * ./scripts/test-hosts.sh suite E2eThemeTourTest omniterm_e2e_theme_tour=yes tour_label=default terminal=yes
 * ```
 *
 * PNGs land in the app's external files folder as `tour-<label>-<theme>-<screen>.png` for `adb pull`.
 */
class E2eThemeTourTest {
    @get:Rule val composeRule = createAndroidComposeRule<MainActivity>()

    @Test
    fun everyMainScreenInEveryTheme() {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("omniterm_e2e_theme_tour") == "yes")
        val label = args.getString("tour_label") ?: "default"
        val withTerminal = args.getString("terminal") == "yes"
        val vm = ViewModelProvider(composeRule.activity)[AppViewModel::class.java]
        val original = composeRule.runOnIdle { Triple(vm.isDarkModeEnabled, vm.isAmoledEnabled, vm.isAccessibilityEnabled) }
        val blocked = composeRule.allowE2eScreenshots(vm)
        try {
            composeRule.runOnUiThread { vm.isAppLocked = false }
            composeRule.waitUntil(15_000) { vm.servers.value.any { it.name == HOST } }
            val host = vm.servers.value.first { it.name == HOST }
            composeRule.runOnUiThread { vm.selectedServerId = host.id }
            if (withTerminal) openTerminal(vm)
            for (kind in OmniThemeKind.entries) {
                apply(vm, kind)
                for ((name, screen) in SCREENS) {
                    composeRule.runOnUiThread { vm.navigateTo(screen) }
                    // Leaving Shell with a session open, and leaving Settings with the theme
                    // toggles unsaved, each intercept the navigation for a decision dialog;
                    // answer both the way a reader leaving the screen would (keep the session,
                    // discard the unsaved toggles) until the screen settles.
                    composeRule.waitUntil(10_000) {
                        composeRule.runOnIdle {
                            if (vm.showDisconnectTerminalDialog) vm.completeTerminalNavigation(disconnect = false)
                            if (vm.showSettingsDiscardDialog) vm.discardSettingsAndLeave()
                        }
                        vm.currentScreen == screen
                    }
                    Thread.sleep(SETTLE_MS)
                    composeRule.saveScreen("tour-$label-${kind.name.lowercase()}-$name")
                }
            }
        } finally {
            runCatching {
                composeRule.runOnUiThread {
                    vm.saveDarkModeToggle(original.first)
                    vm.saveAmoledToggle(original.second)
                    vm.saveAccessibilityToggle(original.third)
                }
            }
            runCatching { vm.activeSessions.toList().forEach { vm.disconnectSession(it.id) } }
            TerminalSessionManager.clearAll()
            runCatching { composeRule.blockE2eScreenshots(vm, blocked) }
        }
    }

    private fun apply(vm: AppViewModel, kind: OmniThemeKind) {
        val highContrast = kind == OmniThemeKind.HighContrastLight || kind == OmniThemeKind.HighContrastDark
        composeRule.runOnUiThread {
            vm.saveDarkModeToggle(kind.isDark)
            vm.saveAmoledToggle(kind == OmniThemeKind.Amoled)
            vm.saveAccessibilityToggle(highContrast)
        }
        composeRule.waitUntil(5_000) {
            vm.isDarkModeEnabled == kind.isDark && vm.isAmoledEnabled == (kind == OmniThemeKind.Amoled) &&
                vm.isAccessibilityEnabled == highContrast
        }
    }

    /** A session on the fixture host showing every ANSI text colour, normal and bright, by number. */
    private fun openTerminal(vm: AppViewModel) {
        TerminalSessionManager.clearAll()
        composeRule.runOnUiThread {
            vm.navigateTo(Screen.Shell)
            vm.connectTerminal()
        }
        composeRule.waitUntil(40_000) {
            composeRule.runOnIdle {
                if (vm.pendingHostKeyApproval != null) vm.approveHostKey(true)
                if (vm.offlineConnectPromptServer != null) vm.connectTerminalConfirmedOffline()
            }
            !vm.isTerminalConnecting && vm.currentSession?.isConnected == true &&
                vm.focusedTerminalSession == vm.currentSession
        }
        val session = requireNotNull(vm.currentSession)
        composeRule.waitUntil(15_000) { vm.terminalBufferTextFor(session, full = true).isNotBlank() }
        val colours = "clear; for i in 0 1 2 3 4 5 6 7; do printf '\\033[3%sm %s \\033[9%sm 1%s \\033[0m\\n' \$i \$i \$i \$i; done\n"
        // The command is idempotent, so send it again if the first paste lands before the shell
        // is reading input. A paste carrying line breaks waits for confirmation when several
        // terminals are selected for typing; none are here, but confirm a pending paste the same
        // way the dialog's Paste button does, so the colours reach the shell on every build.
        var failure: Throwable? = null
        for (attempt in 1..3) {
            composeRule.runOnUiThread { vm.pasteText(colours) }
            vm.pendingTerminalPaste?.let { pending ->
                composeRule.runOnUiThread {
                    vm.pendingTerminalPaste = null
                    vm.pasteText(pending.text, pending.target, confirmed = true)
                }
            }
            try {
                // The last line reads " 7  17" at the end of its row (the buffer trims trailing
                // spaces), so the marker carries no trailing space.
                composeRule.waitUntil(10_000) { vm.terminalBufferTextFor(session, full = true).contains("7  17") }
                failure = null
                break
            } catch (e: Throwable) {
                failure = e
            }
        }
        failure?.let { error ->
            val buffer = vm.terminalBufferTextFor(session, full = true)
            throw AssertionError(
                "ANSI colours never printed; connected=${session.isConnected} " +
                    "focused=${vm.focusedTerminalSession == session} inputLocked=${session.inputLocked} " +
                    "pendingPaste=${vm.pendingTerminalPaste != null} buffer tail: ${buffer.takeLast(800)}",
                error,
            )
        }
    }

    private companion object {
        const val HOST = "E2E Foreground Demo"
        const val SETTLE_MS = 1_200L
        val SCREENS = listOf(
            "servers" to Screen.Servers,
            "fleet" to Screen.Fleet,
            "monitor" to Screen.Monitor,
            "containers" to Screen.Infra,
            "files" to Screen.SFTP,
            "term" to Screen.Shell,
            "tools" to Screen.Tools,
            "settings" to Screen.Settings,
        )
    }
}
