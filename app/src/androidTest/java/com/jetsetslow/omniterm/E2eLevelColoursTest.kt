package com.jetsetslow.omniterm

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.lifecycle.ViewModelProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.MEMORY_GAUGE_TAG
import com.jetsetslow.omniterm.ui.Screen
import com.jetsetslow.omniterm.ui.theme.OmniThemeKind
import com.jetsetslow.omniterm.ui.theme.omniPalette
import com.jetsetslow.omniterm.ui.theme.omniStatusColors
import com.jetsetslow.omniterm.ui.usageLevelColor
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import kotlin.math.abs

/**
 * The Light theme's colour fixes as the phone draws them, on the lab host [E2eLabHostProvisioner]
 * seeds ("E2E Foreground Demo"). Run with
 * `./scripts/test-hosts.sh suite E2eLevelColoursTest omniterm_e2e_colours=yes`.
 * - Monitor's memory gauge is in the colour of the level its own reading is at (normal, warning
 *   or critical), not the warning amber at every level. The level comes from the host's reading,
 *   so the check holds whatever the machine running the fixture uses.
 * - A selected chip (SNMP's "v2c") is Light's own light cyan, not Material's default lavender.
 * - Settings' sliders (moved onto Compose 1.13's slider) show their values (screenshot).
 */
class E2eLevelColoursTest {
    @get:Rule val composeRule = createAndroidComposeRule<MainActivity>()

    private fun has(matcher: SemanticsMatcher) = composeRule.onAllNodes(matcher, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    /** Scrolls whichever lazy list holds [matcher] to it. */
    private fun scrollTo(matcher: SemanticsMatcher) {
        val lists = composeRule.onAllNodes(hasScrollToNodeAction())
        for (i in lists.fetchSemanticsNodes().indices) {
            if (runCatching { lists[i].performScrollToNode(matcher) }.isSuccess && has(matcher)) return
        }
    }

    private fun near(a: Color, b: Color) = abs(a.red - b.red) < 0.03f && abs(a.green - b.green) < 0.03f && abs(a.blue - b.blue) < 0.03f

    @Test fun lightThemesLevelAndChipColoursOnThePhone() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("omniterm_e2e_colours") == "yes")
        val vm = ViewModelProvider(composeRule.activity)[AppViewModel::class.java]
        composeRule.runOnUiThread { vm.isAppLocked = false }
        composeRule.waitUntil(15_000) { vm.servers.value.any { it.name == LAB_HOST } }
        val host = vm.servers.value.single { it.name == LAB_HOST }
        val dark = vm.isDarkModeEnabled
        val highContrast = vm.isAccessibilityEnabled
        val screenshotsBlocked = composeRule.allowE2eScreenshots(vm)
        try {
            composeRule.runOnUiThread {
                vm.saveDarkModeToggle(false)
                vm.saveAccessibilityToggle(false)
            }
            composeRule.waitUntil(5_000) { vm.isDarkModeEnabled == false && !vm.isAccessibilityEnabled }

            // Memory: the gauge in the colour of its own reading's level.
            composeRule.runOnUiThread {
                vm.selectedServerId = host.id
                vm.navigateTo(Screen.Monitor)
                vm.activeMonitorTab = 0
            }
            composeRule.waitUntil(60_000) { vm.hostMetrics.memTotalBytes > 0 }
            scrollTo(hasTestTag(MEMORY_GAUGE_TAG))
            composeRule.waitUntil(10_000) { has(hasTestTag(MEMORY_GAUGE_TAG)) }
            composeRule.waitForIdle()
            val percent = vm.hostMetrics.memPercent
            val status = omniStatusColors(OmniThemeKind.Light)
            val want = usageLevelColor(percent, status)
            val gauge = composeRule.onNodeWithTag(MEMORY_GAUGE_TAG).captureToImage().toPixelMap()
            val fill = gauge[(gauge.width * percent / 200f).toInt().coerceIn(1, gauge.width - 1), gauge.height / 2]
            composeRule.saveScreen("colours-monitor-memory-light")
            assertTrue("memory at ${percent.toInt()} %: gauge $fill, its level's colour $want", near(fill, want))
            if (want != status.warn) assertTrue("not the warning amber below 70 %", !near(fill, status.warn))

            // A selected chip: Light's own light cyan.
            composeRule.runOnUiThread { vm.navigateTo(Screen.Snmp) }
            composeRule.waitUntil(15_000) { has(hasTestTag("snmp.add")) }
            composeRule.onNodeWithTag("snmp.add").performClick()
            composeRule.waitUntil(10_000) { has(hasTestTag("snmp.version.2")) }
            val chip = composeRule.onNodeWithTag("snmp.version.2").captureToImage().toPixelMap()
            val chipFill = chip[chip.width / 2, chip.height / 6]
            composeRule.saveScreen("colours-selected-chip-light")
            // The token, not a magic hex: the Light palette's selectedContainer is what the scheme
            // exposes as secondaryContainer (what a selected chip paints). The old hex was the
            // pre-Console Light secondary container, replaced by the Console rehaul (#196).
            val selected = omniPalette(OmniThemeKind.Light).selectedContainer
            assertTrue(
                "selected chip $chipFill is the Light palette's selectedContainer $selected",
                near(chipFill, selected),
            )
            composeRule.onNodeWithText("Cancel").performClick()

            // Settings' sliders.
            composeRule.runOnUiThread { vm.navigateTo(Screen.Settings) }
            composeRule.waitUntil(15_000) { vm.currentScreen == Screen.Settings }
            // The text under the retention slider, so the slider and the next card's are on screen.
            composeRule.waitUntil(10_000) { has(hasText("Persistent terminal display preferences.")) }
            composeRule.onNodeWithText("Persistent terminal display preferences.").performScrollTo()
            composeRule.saveScreen("colours-settings-sliders-light")
        } finally {
            composeRule.runOnUiThread {
                vm.saveDarkModeToggle(dark)
                vm.saveAccessibilityToggle(highContrast)
                vm.navigateTo(Screen.Servers)
            }
            runCatching { composeRule.blockE2eScreenshots(vm, screenshotsBlocked) }
        }
    }

    private companion object {
        const val LAB_HOST = "E2E Foreground Demo"
    }
}
