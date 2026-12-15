package com.jetsetslow.omniterm

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.text.TextLayoutResult
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.ViewModelProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.jetsetslow.omniterm.data.tunnel.TunnelManager
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.BroadcastStatus
import com.jetsetslow.omniterm.ui.HOST_BAR_NAME_TAG
import com.jetsetslow.omniterm.ui.Screen
import com.jetsetslow.omniterm.ui.ShellSession
import com.jetsetslow.omniterm.ui.TUNNEL_BADGE_TAG
import com.jetsetslow.omniterm.ui.TermKey
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

/**
 * The owner's v0.9.320 terminal reports (2026-12-14), on a host reached through the repository's
 * WireGuard fixture: the host bar names the host in full on Monitor and Term; a tap on the
 * terminal of an app that tracks the mouse sends no click and brings the keyboard back; a drag
 * there scrolls instead of selecting; a long press copies; one tap on an extra-keys arrow moves
 * the cursor one place. It keeps pictures of each (`uireg-<shot_tag>-*`, `shot_tag` defaults to
 * `after`) and reports every failed check at the end, so the pictures exist on unfixed code too.
 * Run with `./scripts/test-hosts.sh suite E2eTerminalUiRegressionsTest omniterm_e2e_ui_regressions=yes
 * wg_client_key wg_server_pub user pass`. Everything it adds is removed again.
 */
class E2eTerminalUiRegressionsTest {
    @get:Rule val composeRule = createAndroidComposeRule<MainActivity>()

    @Test fun theHostBarTapsDragsAndKeysBehaveOnARealDevice() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("omniterm_e2e_ui_regressions") == "yes")
        val clientKey = E2eArgs.require("wg_client_key")
        val serverPub = E2eArgs.require("wg_server_pub")
        val user = E2eArgs.require("user")
        val pass = E2eArgs.require("pass")
        val shot = E2eArgs.get("shot_tag") ?: "after"
        val vm = ViewModelProvider(composeRule.activity)[AppViewModel::class.java]
        composeRule.runOnUiThread { vm.isAppLocked = false }
        val stamp = System.currentTimeMillis().toString().takeLast(6)
        val failures = mutableListOf<String>()
        fun check(ok: Boolean, what: String) { if (!ok) failures += what }
        fun has(tag: String) = composeRule.showsNode(hasTestTag(tag))
        fun session(): ShellSession? = composeRule.runOnIdle { vm.currentSession?.takeIf { it.isConnected } }
        fun screen(s: ShellSession) = composeRule.runOnIdle { vm.terminalBufferTextFor(s, full = false) }
        fun imeShown(): Boolean = composeRule.runOnIdle {
            ViewCompat.getRootWindowInsets(composeRule.activity.window.decorView)?.isVisible(WindowInsetsCompat.Type.ime()) == true
        }
        fun nameCut(): Boolean {
            val layouts = mutableListOf<TextLayoutResult>()
            composeRule.onNodeWithTag(HOST_BAR_NAME_TAG, useUnmergedTree = true).performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
            return layouts.single().isLineEllipsized(0)
        }

        val screenshotsBlocked = composeRule.allowE2eScreenshots(vm)
        var hostId: Int? = null
        try {
            var saved: String? = "pending"
            composeRule.runOnUiThread {
                vm.saveTunnel(null, "WireGuard $stamp", wireGuardTestConf(clientKey, serverPub, endpoint = "10.0.2.2:51820", dns = "10.77.0.1")) { saved = it }
            }
            composeRule.waitUntil(15_000) { saved != "pending" }
            val tunnel = vm.tunnels.value.single { it.name == "WireGuard $stamp" }
            var added: String? = "pending"
            composeRule.runOnUiThread {
                vm.addServer(
                    name = HOST_NAME, host = "internal-a.lab.vpn", port = 22, username = user, group = "E2E", authType = "password",
                    notes = "", keepAlive = 30, compression = false, proxy = "", password = pass,
                    tunnelId = tunnel.id, tunnelHost = "",
                ) { added = it }
            }
            composeRule.waitUntil(15_000) { added != "pending" }
            composeRule.waitUntil(15_000) { vm.servers.value.any { it.name == HOST_NAME } }
            val id = vm.servers.value.single { it.name == HOST_NAME }.id.also { hostId = it }
            // Reached once through the tunnel, its disposable host key accepted.
            val (reached, out) = composeRule.tunnelBroadcast(vm, id, "echo up-$stamp")
            assertTrue(out, reached == BroadcastStatus.Success && out.contains("up-$stamp"))
            composeRule.runOnUiThread { vm.refreshServer(id) }
            composeRule.waitUntil(60_000) { vm.servers.value.single { it.id == id }.status == "online" }

            // 1. Monitor's host bar, with its tunnel badge, names the host in full.
            composeRule.runOnUiThread {
                vm.selectedServerId = id
                vm.navigateTo(Screen.Monitor)
            }
            composeRule.waitUntil(30_000) { has(HOST_BAR_NAME_TAG) && has(TUNNEL_BADGE_TAG) }
            composeRule.saveScreen("uireg-$shot-monitor-topbar")
            check(!nameCut(), "Monitor's host bar cuts the name")

            // Term, keyboard up.
            composeRule.runOnUiThread {
                vm.navigateTo(Screen.Shell)
                vm.connectTerminal()
            }
            composeRule.waitUntil(30_000) { session() != null }
            val s = requireNotNull(session())
            composeRule.waitUntil(15_000) { screen(s).contains("$") }
            composeRule.waitUntil(10_000) { has("terminal.canvas.${s.id}") }
            composeRule.onNodeWithTag("terminal.canvas.${s.id}").performTouchInput { click(center) }
            composeRule.waitUntil(10_000) { imeShown() }
            composeRule.saveScreen("uireg-$shot-terminal-keyboard")
            check(!nameCut(), "Term's host bar cuts the name")

            // 6. One tap on ← moves the cursor one place: echo abcdef, ←, X → abcdeXf.
            composeRule.runOnUiThread { vm.typeText("echo abcdef") }
            composeRule.waitUntil(5_000) { screen(s).contains("echo abcdef") }
            composeRule.onNodeWithText("←").performTouchInput { click(center) }
            composeRule.waitForIdle()
            Thread.sleep(500)
            composeRule.runOnUiThread {
                vm.typeText("X")
                vm.sendKey(TermKey.ENTER)
            }
            composeRule.waitUntil(10_000) { Regex("""(?m)^abc\w*X\w*$""").containsMatchIn(screen(s)) }
            check(screen(s).lines().any { it.trim() == "abcdeXf" }, "one ← tap moved the cursor more than one place: ${screen(s).lines().lastOrNull { "X" in it }}")
            composeRule.saveScreen("uireg-$shot-extra-keys")
            // A keyboard's own arrow key (hardware, or a soft keyboard's arrow) moves one place too.
            composeRule.runOnUiThread { vm.typeText("echo ghijkl") }
            composeRule.waitUntil(5_000) { screen(s).contains("echo ghijkl") }
            InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_DPAD_LEFT)
            Thread.sleep(500)
            composeRule.runOnUiThread {
                vm.typeText("X")
                vm.sendKey(TermKey.ENTER)
            }
            composeRule.waitUntil(10_000) { Regex("""(?m)^ghi\w*X\w*$""").containsMatchIn(screen(s)) }
            check(screen(s).lines().any { it.trim() == "ghijkXl" }, "one keyboard ← moved the cursor more than one place: ${screen(s).lines().lastOrNull { "X" in it }}")

            // 2/4. An app that tracks the mouse (what tmux with mouse on asks for); cat -v shows
            // every byte a gesture sends.
            composeRule.runOnUiThread { vm.typeText("clear; printf '\\033[?1000h\\033[?1002h\\033[?1006h'; cat -v\r") }
            composeRule.waitUntil(10_000) { vm.terminalMouseReportsFor(s) }
            Thread.sleep(500)
            InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand("input keyevent KEYCODE_BACK").close()
            composeRule.waitUntil(10_000) { !imeShown() }
            composeRule.onNodeWithTag("terminal.canvas.${s.id}").performTouchInput { click(center) }
            val keyboardBack = runCatching { composeRule.waitUntil(10_000) { imeShown() } }.isSuccess
            check(keyboardBack, "a tap did not bring the keyboard back")
            Thread.sleep(500)
            check(!screen(s).contains("[<0;"), "a tap sent a mouse click: ${screen(s).lines().lastOrNull { "[<" in it }}")
            composeRule.onNodeWithTag("terminal.canvas.${s.id}").performTouchInput { swipeDown() }
            Thread.sleep(800)
            check(!Regex("""\[<(0|32);""").containsMatchIn(screen(s)), "a drag pressed or dragged a mouse button: ${screen(s).lines().lastOrNull { "[<" in it }}")
            check(imeShown(), "the drag took the keyboard away")
            composeRule.saveScreen("uireg-$shot-terminal-mouse-app")
            composeRule.onNodeWithTag("terminal.canvas.${s.id}").performTouchInput { longClick(center) }
            composeRule.waitForIdle()
            val copyOpened = runCatching { composeRule.waitUntil(5_000) { composeRule.runOnIdle { s.copyDialogKind != null } } }.isSuccess
            check(copyOpened, "a long press did not open the copy sheet")
            composeRule.saveScreen("uireg-$shot-terminal-long-press")
            composeRule.runOnUiThread {
                s.copyDialogKind = null
                vm.typeText("\u0003")
                vm.typeText("printf '\\033[?1000l\\033[?1002l\\033[?1006l'\r")
            }
            assertTrue("failed checks:\n" + failures.joinToString("\n"), failures.isEmpty())
        } finally {
            runCatching { composeRule.blockE2eScreenshots(vm, screenshotsBlocked) }
            composeRule.runOnUiThread {
                vm.activeSessions.toList().forEach { vm.disconnectSession(it.id) }
                hostId?.let { id -> vm.servers.value.find { it.id == id }?.let { vm.deleteServer(it) } }
            }
            composeRule.waitUntil(15_000) { vm.servers.value.none { it.id == hostId } }
            vm.tunnels.value.filter { it.name.endsWith(stamp) }.forEach { t ->
                var done: String? = "pending"
                composeRule.runOnUiThread { vm.deleteTunnel(t.id) { done = it } }
                composeRule.waitUntil(15_000) { done != "pending" }
            }
            TunnelManager.stopAll()
        }
    }

    private companion object {
        /** Fifteen characters, a common host name length: too long for the old shared line. */
        const val HOST_NAME = "prod-db-primary"
    }
}
