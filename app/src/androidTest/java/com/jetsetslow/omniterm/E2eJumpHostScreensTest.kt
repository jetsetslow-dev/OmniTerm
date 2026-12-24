package com.jetsetslow.omniterm

import android.app.UiAutomation
import android.content.res.Configuration
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.lifecycle.ViewModelProvider
import androidx.test.espresso.Espresso
import androidx.test.platform.app.InstrumentationRegistry
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.HostListDensity
import com.jetsetslow.omniterm.ui.Screen
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

/**
 * Every screen that shows a host's link to a saved jump host, opened in the light and dark themes
 * and in landscape: the Hosts card in both densities, the host editor (linked, unlinked, picked
 * again, duplicated, and a jump host with a proxy of its own), the delete dialog of a jump host and
 * Quick connect. Screenshots `jump-*` in the app's files folder. Nothing is dialled.
 */
class E2eJumpHostScreensTest {
    @get:Rule val composeRule = createAndroidComposeRule<MainActivity>()

    private fun shows(matcher: SemanticsMatcher) = composeRule.showsNode(matcher)
    private fun awaitTag(tag: String) = composeRule.waitUntil(10_000) { shows(hasTestTag(tag)) }

    @Test fun everyScreenOfALinkedJumpHostOpensInBothThemesAndLandscape() {
        assumeTrue(E2eArgs.on("omniterm_e2e_jump_screens"))
        val repository = AppRepository(AppDatabase.getDatabase(InstrumentationRegistry.getInstrumentation().targetContext))
        val vm = ViewModelProvider(composeRule.activity)[AppViewModel::class.java]
        val originalDark = vm.isDarkModeEnabled
        val originalScreen = vm.currentScreen
        val originalDensity = vm.hostDensity
        val screenshotsBlocked = composeRule.allowE2eScreenshots(vm)
        val (jumpId, innerId) = runBlocking {
            removeHosts(repository)
            val jump = repository.insertServer(host(JUMP)).toInt()
            // The copied address is an old one: the screens must show the host, not the copy.
            jump to repository.insertServer(
                host(INNER).copy(proxyType = "ssh", proxyHost = OLD_ADDRESS, proxyPort = 2203, proxyUser = "e2e", jumpHostId = jump),
            ).toInt()
        }
        try {
            composeRule.runOnUiThread { vm.isAppLocked = false }
            composeRule.waitUntil(15_000) { vm.servers.value.count { it.id == jumpId || it.id == innerId } == 2 }
            for (dark in listOf(false, true)) {
                composeRule.runOnUiThread { vm.saveDarkModeToggle(dark) }
                composeRule.waitUntil(5_000) { vm.isDarkModeEnabled == dark }
                val theme = if (dark) "dark" else "light"
                hostCards(vm, innerId, theme)
                editor(vm, innerId, theme)
                duplicate(vm, innerId, theme)
                deleteDialog(vm, jumpId, theme)
                quickConnect(vm, theme)
            }

            val ui = InstrumentationRegistry.getInstrumentation().uiAutomation
            turnScreen(Configuration.ORIENTATION_LANDSCAPE) { ui.setRotation(UiAutomation.ROTATION_FREEZE_90) }
            editor(vm, innerId, "land")
            quickConnect(vm, "land")
            turnScreen(Configuration.ORIENTATION_PORTRAIT) { ui.setRotation(UiAutomation.ROTATION_FREEZE_0) }

            // A jump host reached through a proxy of its own: that proxy is not used, and it says so.
            runBlocking { repository.updateServer(repository.getServerById(jumpId)!!.copy(proxyType = "socks5", proxyHost = "proxy.invalid", proxyPort = 1080)) }
            composeRule.waitUntil(5_000) { vm.servers.value.any { it.id == jumpId && it.proxyType == "socks5" } }
            openAdvanced(vm, innerId, EDIT)
            composeRule.onNodeWithTag("serverForm.jump.ownRoute").performScrollTo().assertIsDisplayed()
            composeRule.saveScreen("jump-editor-own-route")
            closeEditor()
        } finally {
            InstrumentationRegistry.getInstrumentation().uiAutomation.setRotation(UiAutomation.ROTATION_FREEZE_0)
            composeRule.runOnUiThread {
                vm.quickConnectSheetOpen = false
                vm.updateHostDensity(originalDensity)
                vm.saveDarkModeToggle(originalDark)
                vm.navigateTo(originalScreen)
            }
            runBlocking { removeHosts(repository) }
            if (screenshotsBlocked) composeRule.blockE2eScreenshots(vm, true)
        }
    }

    private fun hostCards(vm: AppViewModel, innerId: Int, theme: String) {
        composeRule.runOnUiThread { vm.navigateTo(Screen.Servers) }
        for (density in HostListDensity.entries) {
            composeRule.runOnUiThread { vm.updateHostDensity(density) }
            showHost(innerId)
            composeRule.waitUntil(10_000) { shows(hasText(JUMP_LINE, substring = true)) }
            check(!shows(hasText(OLD_ADDRESS, substring = true))) { "the $density card shows the copied address" }
            composeRule.saveScreen("jump-card-${density.settingValue}-$theme")
        }
        composeRule.runOnUiThread { vm.updateHostDensity(HostListDensity.Comfortable) }
    }

    private fun editor(vm: AppViewModel, innerId: Int, theme: String) {
        openAdvanced(vm, innerId, EDIT)
        composeRule.onNodeWithTag("serverForm.jump.via").performScrollTo().assertTextEquals("Via $JUMP")
        check(!shows(hasText(OLD_ADDRESS))) { "the typed fields show beside a link" }
        check(!shows(hasTestTag("serverForm.jump.ownRoute")))
        composeRule.saveScreen("jump-editor-$theme")
        composeRule.onNodeWithTag("serverForm.jump.unlink").performScrollTo().performClick()
        composeRule.waitUntil(5_000) { !shows(hasTestTag("serverForm.jump.via")) }
        composeRule.onNodeWithTag("serverForm.proxyHost.pick").performScrollTo()
        composeRule.saveScreen("jump-editor-unlinked-$theme")
        composeRule.onNodeWithTag("serverForm.proxyHost.pick").performClick()
        pickJump("jump-picker-$theme")
        awaitTag("serverForm.jump.via")
        composeRule.onNodeWithTag("serverForm.jump.via").assertTextEquals("Via $JUMP")
        closeEditor()
    }

    private fun duplicate(vm: AppViewModel, innerId: Int, theme: String) {
        openAdvanced(vm, innerId, "Duplicate Host (reuse credentials)")
        composeRule.onNodeWithTag("serverForm.jump.via").performScrollTo().assertTextEquals("Via $JUMP")
        composeRule.saveScreen("jump-duplicate-$theme")
        closeEditor()
    }

    private fun deleteDialog(vm: AppViewModel, jumpId: Int, theme: String) {
        openMenu(vm, jumpId)
        composeRule.onNodeWithText("Delete Server Host Connection", ignoreCase = true).performScrollTo().performClick()
        composeRule.awaitWindowFocus(hasText("1 other host goes through it", substring = true))
        composeRule.saveScreen("jump-delete-$theme")
        Espresso.pressBack()
        composeRule.waitUntil(5_000) { !shows(hasText("1 other host goes through it", substring = true)) }
        check(vm.servers.value.any { it.id == jumpId }) { "cancelling deleted the jump host" }
    }

    private fun quickConnect(vm: AppViewModel, theme: String) {
        composeRule.runOnUiThread { vm.navigateTo(Screen.Shell); vm.quickConnectSheetOpen = true }
        awaitTag("quickConnect.proxy.toggle") // the proxy fields start folded
        composeRule.onNodeWithTag("quickConnect.proxy.toggle").performScrollTo().performClick()
        composeRule.waitUntil(5_000) { shows(hasText("SSH jump")) }
        composeRule.onNodeWithText("SSH jump").performScrollTo().performClick()
        awaitTag("quickConnect.proxyHost.pick")
        composeRule.onNodeWithTag("quickConnect.proxyHost.pick").performScrollTo().performClick()
        pickJump(null)
        awaitTag("quickConnect.jump.via")
        composeRule.onNodeWithTag("quickConnect.jump.via").performScrollTo().assertTextEquals("Via $JUMP")
        composeRule.saveScreen("jump-quick-connect-$theme")
        composeRule.onNodeWithTag("quickConnect.jump.unlink").performScrollTo().performClick()
        awaitTag("quickConnect.proxyHost.pick")
        composeRule.runOnUiThread { vm.quickConnectSheetOpen = false; vm.navigateTo(Screen.Servers) }
        composeRule.waitUntil(5_000) { !shows(hasTestTag("quickConnect.proxyHost.pick")) }
    }

    /** Taps the jump host in the open host picker, the front-most dialog. */
    private fun pickJump(picture: String?) {
        val row = hasText(JUMP) and hasAnyAncestor(isDialog())
        composeRule.waitUntil(5_000) { shows(row) }
        picture?.let { composeRule.saveScreen(it) }
        composeRule.onAllNodes(row).onLast().performClick()
    }

    private fun showHost(id: Int) {
        awaitTag("hosts.list")
        composeRule.onNodeWithTag("hosts.list").performScrollToNode(hasTestTag("server.actions.$id"))
    }

    private fun openMenu(vm: AppViewModel, id: Int) {
        composeRule.runOnUiThread { vm.navigateTo(Screen.Servers) }
        showHost(id)
        composeRule.onNodeWithTag("server.actions.$id").performClick()
    }

    private fun openAdvanced(vm: AppViewModel, id: Int, action: String) {
        openMenu(vm, id)
        composeRule.onNodeWithText(action).performScrollTo().performClick()
        awaitTag("serverForm.tab.advanced")
        composeRule.onNodeWithTag("serverForm.tab.advanced").performClick()
        awaitTag("serverForm.jump.via")
    }

    /** Leaves the editor without saving, through "Discard changes" when it asks. */
    private fun closeEditor() {
        composeRule.awaitWindowFocus(hasTestTag("serverForm.tab.advanced"))
        Espresso.pressBack()
        composeRule.waitUntil(5_000) { shows(hasText("Discard")) || !shows(hasTestTag("serverForm.tab.advanced")) }
        if (shows(hasText("Discard"))) composeRule.onNodeWithText("Discard").performClick()
        composeRule.waitUntil(5_000) { !shows(hasTestTag("serverForm.tab.advanced")) }
    }

    private suspend fun removeHosts(repository: AppRepository) =
        repository.getAllServers().filter { it.name == INNER || it.name == JUMP }.forEach { repository.deleteServerAndDependents(it.id) }

    private fun host(name: String) = ServerEntity(
        name = name, host = "${name.lowercase().replace(' ', '-')}.invalid", port = 22, username = "e2e", authType = "password", autoRefresh = false,
    )

    private companion object {
        const val JUMP = "E2E jump bastion"
        const val INNER = "E2E jump inner"
        const val JUMP_LINE = "Jump: $JUMP"
        const val OLD_ADDRESS = "old-bastion.invalid"
        const val EDIT = "Edit Server Configuration"
    }
}
