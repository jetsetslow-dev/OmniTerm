package com.jetsetslow.omniterm

import android.content.pm.ActivityInfo
import android.content.res.Configuration
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.FleetTab
import com.jetsetslow.omniterm.ui.INFRA_SECTION_ANSIBLE
import com.jetsetslow.omniterm.ui.INFRA_SECTION_CONTAINERS
import com.jetsetslow.omniterm.ui.INFRA_SECTION_KUBERNETES
import com.jetsetslow.omniterm.ui.INFRA_SECTION_TERRAFORM
import com.jetsetslow.omniterm.ui.INFRA_TAB_COUNT
import com.jetsetslow.omniterm.ui.MonitorTab
import com.jetsetslow.omniterm.ui.Screen
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

/**
 * Broad physical smoke/soak over every screen, subtab, theme, refresh, and core remote loader. Run
 * with `./scripts/test-hosts.sh suite E2eAppSurfaceStressTest omniterm_e2e_surfaces=yes
 * omniterm_e2e_sftp_home`: the lab host's home comes from that fixture itself.
 */
class E2eAppSurfaceStressTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Test
    fun everyScreenSubtabThemeAndRemoteLoaderSurvivesNavigationAndRotation() = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("omniterm_e2e_surfaces") == "yes")
        val vm = ViewModelProvider(composeRule.activity)[AppViewModel::class.java]
        await("seeded direct host", 15_000) { vm.servers.value.any { it.name == HOST } }
        val host = requireNotNull(vm.servers.value.find { it.name == HOST })
        composeRule.runOnUiThread { vm.selectedServerId = host.id }

        val originalDark = vm.isDarkModeEnabled
        val originalAmoled = vm.isAmoledEnabled
        val originalHighContrast = vm.isAccessibilityEnabled
        val originalTerminalTheme = vm.terminalTheme
        try {
            walkEveryScreenSubtabAndTheme(vm)

            // Real read-only remote feature paths against the disposable RPi.
            composeRule.runOnUiThread { vm.selectedServerId = host.id }
            vm.loadProcesses()
            awaitLoader("process loader", 20_000) { vm.processesLoading }
            vm.loadServices()
            awaitLoader("service loader", 20_000) { vm.servicesLoading }
            vm.loadLogs("ALL")
            awaitLoader("log loader", 20_000) { vm.logsLoading }
            vm.loadCron()
            awaitLoader("cron loader", 20_000) { vm.cronLoading }
            vm.loadDocker()
            awaitLoader("container loader", 30_000) { vm.dockerLoading }
            // The disposable lab username is supplied at seed time. Never couple the broad suite
            // to one developer's local account name; doing so turns a valid lab into a false SFTP
            // failure as soon as the runtime fixture uses another user.
            // Await the load's OUTCOME rather than the loading-flag start edge: with a warm pooled
            // SFTP session a LAN listing completes faster than one poll interval, so the
            // true-then-false pulse can be missed entirely and the start await times out.
            // The home LAYOUT is as fixture-specific as the name: the edge containers put it at
            // /config, the runtime host the suites share at /home/<user>. Assumed, it fails as soon
            // as the lab host is another fixture, so it is passed: the shared run script reads it
            // from the lab host's fixture, and a physical lab passes omniterm_e2e_sftp_home=<path>.
            val sftpHome = E2eArgs.require("omniterm_e2e_sftp_home")
            // Join the exact request, not a brief loading pulse or a success-only predicate
            // that hides a completed failure behind a generic timeout.
            lateinit var sftpLoad: kotlinx.coroutines.Job
            composeRule.runOnUiThread { sftpLoad = vm.loadSftp(sftpHome) }
            withTimeout(20_000) { sftpLoad.join() }
            assertTrue("SFTP loader failed: ${vm.sftpError}", vm.sftpError.isNullOrBlank())
            assertEquals("SFTP path after completed load", sftpHome, vm.sftpPath)

            vm.runFleetBroadcast("printf 'FLEET-SURFACE-OK\\n'", resolvedIds = listOf(host.id))
            await("Fleet broadcast", 30_000) { !vm.isBroadcastExecuting && vm.broadcastResults.isNotEmpty() }
            assertTrue(vm.broadcastResults.single().output.contains("FLEET-SURFACE-OK"))

            navigationPathsAndRotation(vm)
        } finally {
            vm.saveDarkModeToggle(originalDark)
            vm.saveAmoledToggle(originalAmoled)
            vm.saveAccessibilityToggle(originalHighContrast)
            vm.saveTerminalTheme(originalTerminalTheme)
            vm.settingsDirty = false
        }
    }

    /**
     * The same walk with no lab host, for scripts/crash-smoke.sh after a clean install: every
     * screen, subtab and theme, the navigation paths and rotations, then a predictive back gesture
     * on every screen and on the dialogs the app opens by itself, cancelled and then completed.
     * Run with `omniterm_e2e_crash_smoke=yes` under gesture navigation with predictive back on
     * (the script turns both on).
     */
    @Test
    fun withNoHostEveryScreenSurvivesNavigationThemesRotationAndBackGestures() = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("omniterm_e2e_crash_smoke") == "yes")
        val vm = ViewModelProvider(composeRule.activity)[AppViewModel::class.java]
        val originalDark = vm.isDarkModeEnabled
        val originalAmoled = vm.isAmoledEnabled
        val originalHighContrast = vm.isAccessibilityEnabled
        val originalTerminalTheme = vm.terminalTheme
        try {
            walkEveryScreenSubtabAndTheme(vm)
            navigationPathsAndRotation(vm)
            turnScreen(Configuration.ORIENTATION_PORTRAIT) {
                composeRule.runOnUiThread {
                    composeRule.activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                }
            }
            composeRule.waitForIdle()
            backGesturesOnEveryScreenAndDialog(vm)
        } finally {
            vm.saveDarkModeToggle(originalDark)
            vm.saveAmoledToggle(originalAmoled)
            vm.saveAccessibilityToggle(originalHighContrast)
            vm.saveTerminalTheme(originalTerminalTheme)
            vm.settingsDirty = false
        }
    }

    /** Every route, nested tab, app theme and terminal palette; no host needed. */
    private suspend fun walkEveryScreenSubtabAndTheme(vm: AppViewModel) {
        val highContrastBefore = vm.isAccessibilityEnabled
        // Every route, including non-bottom-nav tool routes, must compose without a stale-state
        // crash. Alternate orientation halfway through to exercise compact and wide layouts.
        Screen.entries.forEachIndexed { index, screen ->
            if (screen == Screen.Shell) return@forEachIndexed // terminal has dedicated physical soaks
            if (index == Screen.entries.size / 2) {
                turnScreen(Configuration.ORIENTATION_PORTRAIT) {
                    composeRule.runOnUiThread {
                        composeRule.activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                    }
                }
            }
            composeRule.runOnUiThread { vm.navigateTo(screen) }
            // Health scoring is a tab of Alerts & rules now, so its old route lands there.
            val landed = if (screen == Screen.HealthScoring) Screen.Alerts else screen
            composeRule.waitUntil(15_000) { vm.currentScreen == landed }
            composeRule.waitForIdle()
            composeRule.runOnUiThread { assertFalse(composeRule.activity.isFinishing) }
        }

        // Render every nested tab; this catches tab-specific LaunchedEffect, empty/error state,
        // and compact-layout crashes without duplicating the dedicated network/compose suites.
        renderSubtabs(vm, Screen.Fleet, FleetTab.entries.size) { vm.fleetTabIndex = it }
        renderSubtabs(vm, Screen.Monitor, MonitorTab.entries.size) { vm.activeMonitorTab = it }
        renderSubtabs(vm, Screen.SFTP, 4) { vm.activeSftpTab = it }
        // Infrastructure sections first (Ansible/Kubernetes/Terraform are single pages), then the
        // Containers section's runtime tabs.
        listOf(INFRA_SECTION_ANSIBLE, INFRA_SECTION_KUBERNETES, INFRA_SECTION_TERRAFORM).forEach { section ->
            composeRule.runOnUiThread {
                vm.navigateTo(Screen.Infra)
                vm.infraSection = section
            }
            composeRule.waitUntil(15_000) { vm.currentScreen == Screen.Infra }
            composeRule.waitForIdle()
            delay(100)
        }
        composeRule.runOnUiThread { vm.infraSection = INFRA_SECTION_CONTAINERS }
        renderSubtabs(vm, Screen.Infra, INFRA_TAB_COUNT) { vm.activeInfraTab = it }
        renderSubtabs(vm, Screen.Network, 9) { vm.activeNetworkTab = it }
        renderSubtabs(vm, Screen.Alerts, 4) { vm.activeAlertsTab = it }
        renderSubtabs(vm, Screen.QuickScripts, 2) { vm.activeScriptsTab = it }

        // App themes plus all terminal palettes. State and UI must settle for every variant.
        listOf<Boolean?>(null, false, true).forEach { dark ->
            vm.saveDarkModeToggle(dark)
            await("dark theme $dark", 5_000) { vm.isDarkModeEnabled == dark }
            composeRule.waitForIdle()
        }
        vm.saveAmoledToggle(true)
        await("AMOLED theme", 5_000) { vm.isAmoledEnabled }
        vm.saveAmoledToggle(false)
        // High contrast, light and dark.
        for (dark in listOf(false, true)) {
            vm.saveDarkModeToggle(dark)
            vm.saveAccessibilityToggle(true)
            await("high contrast, dark $dark", 5_000) { vm.isAccessibilityEnabled && vm.isDarkModeEnabled == dark }
            composeRule.waitForIdle()
        }
        vm.saveAccessibilityToggle(highContrastBefore)
        for (theme in listOf("system", "omni_dark", "solarized_dark", "matrix", "light")) {
            vm.saveTerminalTheme(theme)
            assertEquals(theme, vm.terminalTheme)
        }
    }

    /** The Settings dirty guard, swipes across subtab edges, and a rotation to landscape. */
    private fun navigationPathsAndRotation(vm: AppViewModel) {
        // Non-vanilla navigation paths: Settings dirty guard and swipe carry-over at subtab edges.
        composeRule.runOnUiThread {
            vm.navigateTo(Screen.Settings)
            vm.settingsDirty = true
            vm.navigateTo(Screen.About)
        }
        assertEquals(Screen.Settings, vm.currentScreen)
        assertTrue(vm.showSettingsDiscardDialog)
        composeRule.runOnUiThread { vm.discardSettingsAndLeave() }
        assertEquals(Screen.About, vm.currentScreen)

        // Swipe through every Fleet tab into Monitor, and back: a swipe back lands on the tab
        // next to where it came from (Fleet's last, Monitor's last).
        composeRule.runOnUiThread {
            vm.navigateTo(Screen.Fleet)
            vm.fleetTabIndex = 0
        }
        // Monitor has its subtabs only while a host is online: with none (the crash smoke's clean
        // install), a swipe passes straight through it and leaves its remembered tab alone.
        val monitorHasTabs = vm.servers.value.any { it.status == "online" }
        for (expected in 1 until FleetTab.entries.size) {
            composeRule.runOnUiThread { vm.swipeNavigate(forward = true) }
            assertEquals(Screen.Fleet, vm.currentScreen)
            assertEquals(expected, vm.fleetTabIndex)
        }
        composeRule.runOnUiThread { vm.swipeNavigate(forward = true) }
        assertEquals(Screen.Monitor, vm.currentScreen)
        if (monitorHasTabs) assertEquals(0, vm.activeMonitorTab)
        composeRule.runOnUiThread { vm.swipeNavigate(forward = false) }
        assertEquals(Screen.Fleet, vm.currentScreen)
        assertEquals(FleetTab.entries.lastIndex, vm.fleetTabIndex)
        composeRule.runOnUiThread { vm.navigateTo(Screen.Shell) }
        composeRule.waitUntil(15_000) { vm.currentScreen == Screen.Shell }
        composeRule.runOnUiThread { vm.swipeNavigate(forward = false) }
        assertEquals(Screen.Monitor, vm.currentScreen)
        if (monitorHasTabs) assertEquals(MonitorTab.entries.lastIndex, vm.activeMonitorTab)

        composeRule.runOnUiThread {
            vm.navigateTo(Screen.Monitor)
            vm.activeMonitorTab = MonitorTab.entries.lastIndex
            vm.swipeNavigate(forward = true)
        }
        assertEquals(Screen.Shell, vm.currentScreen)
        composeRule.runOnUiThread { vm.swipeNavigate(forward = true) }
        assertEquals(Screen.SFTP, vm.currentScreen)
        assertEquals(0, vm.activeSftpTab)

        turnScreen(Configuration.ORIENTATION_LANDSCAPE) {
            composeRule.runOnUiThread {
                composeRule.activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
            }
        }
        composeRule.waitForIdle()
        assertEquals(Screen.SFTP, vm.currentScreen)
    }

    /**
     * A back gesture on every screen, from a screen one step in: one that goes in and comes back
     * (Android cancels it), then one that completes. Then the same on each dialog the app opens by
     * itself. scripts/crash-smoke.sh runs E2ePredictiveBackPopupTest with this, which checks that
     * the device really sends predictive back gestures (to a pop-up, the case that crashed in
     * v0.9.300); on API 35 the main window, which has not opted in, takes the gesture as a plain
     * back even with predictive back forced on.
     */
    private fun backGesturesOnEveryScreenAndDialog(vm: AppViewModel) {
        assertEquals(
            "gesture navigation must be on (scripts/crash-smoke.sh turns it on)",
            "2",
            DeviceShell.run("settings get secure navigation_mode").trim(),
        )
        val decor = composeRule.activity.window.decorView
        val width = decor.width.toFloat()
        val swipe = EdgeSwipe(decor.height / 2f)
        Screen.entries.forEach { screen ->
            composeRule.runOnUiThread {
                vm.navigateTo(Screen.Servers)
                vm.navigateTo(screen)
            }
            // Health scoring is a tab of Alerts & rules now, so its old route lands there.
            val landed = if (screen == Screen.HealthScoring) Screen.Alerts else screen
            composeRule.waitUntil(15_000) { vm.currentScreen == landed }
            composeRule.waitForIdle()
            swipe.cancelled(width)
            composeRule.waitForIdle()
            assertRunning("a cancelled back gesture on $screen")
            // Back from the first screen would leave the app: only a screen one step in goes back.
            if (vm.screenHistory.size > 1 && vm.currentScreen == landed) {
                swipe.committed(width)
                composeRule.waitForIdle()
                assertRunning("a back gesture on $screen")
            }
        }
        val dialogs: List<Pair<String, () -> Unit>> = listOf(
            "the alerts pop-up" to { vm.openAlertsPopup() },
            "the battery saver question" to { vm.showBatterySaverDialog = true },
            "the keep-screen-on warning" to { vm.showKeepScreenOnBatteryWarning = true },
            "the new host editor" to { vm.addServerSheetRequested = true },
            "unsaved settings" to {
                vm.navigateTo(Screen.Settings)
                vm.settingsDirty = true
                vm.navigateTo(Screen.About)
            },
        )
        dialogs.forEach { (name, open) ->
            composeRule.runOnUiThread {
                vm.navigateTo(Screen.Servers)
                vm.navigateTo(Screen.Tools)
                open()
            }
            composeRule.waitForIdle()
            swipe.cancelled(width)
            composeRule.waitForIdle()
            assertRunning("a cancelled back gesture on $name")
            swipe.committed(width)
            composeRule.waitForIdle()
            assertRunning("a back gesture on $name")
            composeRule.runOnUiThread {
                vm.closeAlertsPopup()
                vm.showBatterySaverDialog = false
                vm.showKeepScreenOnBatteryWarning = false
                vm.addServerSheetRequested = false
                if (vm.showSettingsDiscardDialog) vm.discardSettingsAndLeave()
                vm.settingsDirty = false
            }
            composeRule.waitForIdle()
        }
    }

    private fun assertRunning(after: String) {
        composeRule.runOnUiThread {
            assertFalse("the app closed after $after", composeRule.activity.isFinishing || composeRule.activity.isDestroyed)
        }
    }

    private suspend fun renderSubtabs(
        vm: AppViewModel,
        screen: Screen,
        count: Int,
        select: (Int) -> Unit,
    ) {
        repeat(count) { tab ->
            composeRule.runOnUiThread {
                vm.navigateTo(screen)
                select(tab)
            }
            composeRule.waitUntil(15_000) { vm.currentScreen == screen }
            composeRule.waitForIdle()
            delay(100)
        }
    }

    private suspend fun await(label: String, timeoutMs: Long, pollMs: Long = 100, predicate: () -> Boolean) {
        try {
            withTimeout(timeoutMs) {
                while (!predicate()) delay(pollMs)
            }
        } catch (timeout: kotlinx.coroutines.TimeoutCancellationException) {
            throw AssertionError("$label did not finish within ${timeoutMs}ms", timeout)
        }
    }

    /**
     * ViewModel loaders launch on Main and set their loading flag inside the new coroutine. Waiting
     * only for `!loading` can therefore succeed before the work starts and accidentally assert on
     * stale state from an earlier screen. Observe both edges so this suite covers the remote call.
     * The start edge is polled at millisecond granularity: on a warm pooled SSH session a LAN
     * loader's true-then-false pulse is shorter than the default poll interval and was missed.
     */
    private suspend fun awaitLoader(label: String, timeoutMs: Long, isLoading: () -> Boolean) {
        await("$label start", 5_000, pollMs = 1, predicate = isLoading)
        await("$label finish", timeoutMs) { !isLoading() }
    }

    private companion object {
        const val HOST = "E2E Foreground Demo"
    }
}
