package com.jetsetslow.omniterm

import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextReplacement
import androidx.lifecycle.ViewModelProvider
import androidx.test.espresso.Espresso
import androidx.test.platform.app.InstrumentationRegistry
import com.jetsetslow.omniterm.data.SnmpDevices
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.AppViewModel.LanScanOutcome
import com.jetsetslow.omniterm.ui.Screen
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

/**
 * Host Scan's discovery on the emulator's own network (10.0.2.0/24), against the repository's
 * fixtures on the machine running it, which the emulator reaches at 10.0.2.2: the SNMP device
 * (`./scripts/test-hosts.sh snmp`, UDP 1161, "public" limited to the system group), the Proxmox VE
 * API fake (`./scripts/test-hosts.sh proxmox`, 8006) and the SSH hosts (`up`, 2201). Run with
 * `./scripts/test-hosts.sh suite E2eHostScanDiscoveryTest omniterm_e2e_discovery=yes`.
 * - SNMP devices' "Find devices" opens Host Scan.
 * - 0 pings per address is refused with the reason, and Scan cannot start.
 * - A scan shows its progress, and Cancel stops it at once with where it stopped.
 * - With the fixtures' ports under advanced options, a scan finds 10.0.2.2 with SNMP v2c (the
 *   fixture's name and description), its v3 engine ID (net-snmp's), SSH and Proxmox VE.
 * - "Add as SNMP device" opens the Add dialog filled in, nothing saved until Save; saved, the
 *   device is polled with "public". "Add as Proxmox VE server" opens its dialog filled in.
 */
class E2eHostScanDiscoveryTest {
    @get:Rule val composeRule = createAndroidComposeRule<MainActivity>()

    /** Scrolls Host Scan's list to [tag] and taps it. */
    private fun tap(tag: String) {
        composeRule.onNodeWithTag(tag, useUnmergedTree = true).performScrollTo().performClick()
    }

    private fun has(tag: String) = composeRule.onAllNodes(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    private fun <T> onUi(read: AppViewModel.() -> T, vm: AppViewModel): T {
        var value: Result<T>? = null
        composeRule.runOnUiThread { value = runCatching { vm.read() } }
        return value!!.getOrThrow()
    }

    @Test fun hostScanFindsTheFixturesSnmpSshAndProxmox() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("omniterm_e2e_discovery") == "yes")
        val vm = ViewModelProvider(composeRule.activity)[AppViewModel::class.java]
        composeRule.runOnUiThread { vm.isAppLocked = false }
        val kept = onUi({ listOf(hostScanPings, hostScanSnmp.toString(), hostScanSnmpPort, hostScanSshPort, hostScanProxmoxPort) }, vm)
        val screenshotsBlocked = composeRule.allowE2eScreenshots(vm)
        try {
            forgetAdded(vm)
            // SNMP devices' "Find devices" opens Host Scan over SNMP devices (owner, 2026-12-08: no
            // jump to Network tools), without the network tools a found device offers there.
            composeRule.runOnUiThread { vm.navigateTo(Screen.Snmp) }
            composeRule.waitUntil(15_000) { has("snmp.find") }
            composeRule.onNodeWithTag("snmp.find").performClick()
            composeRule.waitUntil(15_000) { has("hostScan.pings") && has("snmp.findPopup") }
            assertEquals(Screen.Snmp, onUi({ currentScreen }, vm))

            // A scan has to finish: 0 pings is refused.
            composeRule.onNodeWithTag("hostScan.pings").performTextReplacement("0")
            composeRule.waitUntil(5_000) { composeRule.onAllNodes(hasText("A scan has to finish", substring = true), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
            composeRule.onNodeWithTag("hostScan.scan").performScrollTo().assertIsNotEnabled()
            Espresso.closeSoftKeyboard()
            composeRule.saveScreen("hostscan-pings-refused")
            composeRule.onNodeWithTag("hostScan.pings").performTextReplacement("1")

            // The fixtures' ports.
            tap("hostScan.advanced")
            composeRule.waitUntil(5_000) { has("hostScan.port.snmp") }
            composeRule.onNodeWithTag("hostScan.port.snmp").performScrollTo().performTextReplacement("1161")
            composeRule.onNodeWithTag("hostScan.port.ssh").performScrollTo().performTextReplacement("2201")
            composeRule.onNodeWithTag("hostScan.port.proxmox").performScrollTo().performTextReplacement("8006")
            Espresso.closeSoftKeyboard()
            composeRule.onNodeWithTag("hostScan.port.snmp").performScrollTo()
            composeRule.saveScreen("hostscan-advanced")

            // Progress, and Cancel at once.
            tap("hostScan.scan")
            composeRule.waitUntil(30_000) { (onUi({ lanScanProgress }, vm)?.done ?: 0) > 0 && has("hostScan.progress") }
            composeRule.onNodeWithTag("hostScan.progress").performScrollTo()
            composeRule.saveScreen("hostscan-progress")
            tap("hostScan.cancel")
            composeRule.waitUntil(1_000) { !onUi({ isLanScanInProgress }, vm) }
            val cancelled = onUi({ lanScanOutcome }, vm) as LanScanOutcome.Cancelled
            assertEquals("the emulator's Wi-Fi, at its own prefix", "10.0.2.0/24", cancelled.cidr)
            assertEquals(254, cancelled.total)
            composeRule.waitUntil(5_000) { has("hostScan.result") }
            composeRule.onNodeWithTag("hostScan.result").performScrollTo().assert(hasText("Cancelled after", substring = true))
            composeRule.saveScreen("hostscan-cancelled")

            // The whole network.
            tap("hostScan.scan")
            composeRule.waitUntil(240_000) { onUi({ !isLanScanInProgress && lanScanOutcome != null }, vm) }
            val outcome = onUi({ lanScanOutcome }, vm)
            assertTrue(outcome.toString(), outcome is LanScanOutcome.Found && outcome.cidr == "10.0.2.0/24")
            val host = onUi({ hostScanResults }, vm).single { it.ip == HOST }
            val snmp = requireNotNull(host.snmp) { "no SNMP answer from $HOST" }
            assertEquals("omniterm-snmp-fixture", snmp.system?.name)
            assertTrue(snmp.system?.description.orEmpty(), snmp.system?.description.orEmpty().isNotBlank())
            assertEquals("Net-SNMP (enterprise 8072)", snmp.engineId?.madeBy)
            assertEquals(2201, host.sshPort)
            assertEquals(8006, host.proxmoxPort)
            composeRule.onNodeWithTag("hostScan.result").assert(hasText("on 10.0.2.0/24", substring = true))
            composeRule.onNodeWithTag("hostScan.list").performScrollToNode(hasTestTag("hostScan.host.$HOST"))
            for (badge in listOf("snmp.v2c", "snmp.v3", "ssh", "proxmox")) {
                assertTrue(badge, has("hostScan.badge.$HOST.$badge"))
            }
            assertTrue(has("hostScan.engine.$HOST"))
            composeRule.saveScreen("hostscan-found")

            // Proxmox VE: its dialog, filled in, over the scan; left without saving.
            tap("hostScan.host.$HOST")
            composeRule.waitUntil(10_000) { has("hostScan.more") }
            assertFalse("no network tools over SNMP devices", has("hostScan.tool.ping"))
            composeRule.saveScreen("hostscan-actions")
            tap("hostScan.more")
            composeRule.waitUntil(10_000) { has("hostScan.add.proxmox") }
            tap("hostScan.add.proxmox")
            composeRule.waitUntil(15_000) { has("proxmox.field.host") }
            composeRule.onNodeWithTag("proxmox.field.host").assert(hasText(HOST))
            composeRule.onNodeWithTag("proxmox.field.port").assert(hasText("8006"))
            composeRule.saveScreen("hostscan-proxmox-prefilled")
            assertEquals("still on SNMP devices", Screen.Snmp, onUi({ currentScreen }, vm))
            composeRule.onNodeWithText("Cancel").performClick()
            assertTrue("nothing saved", onUi({ proxmoxServers.value.none { it.host == HOST && it.port == 8006 && it.name == HOST } }, vm))

            // SNMP: its dialog, filled in over the same scan, saved by the user, and polled with "public".
            composeRule.waitUntil(15_000) { has("hostScan.list") }
            composeRule.onNodeWithTag("hostScan.list").performScrollToNode(hasTestTag("hostScan.host.$HOST"))
            // The card is the same one tapped before (the scan stays open now); the test's taps carry
            // its clock's times, and two taps close together on the card's copyable text are a
            // double tap, which selects a word instead of opening the actions.
            composeRule.mainClock.advanceTimeBy(1_000)
            tap("hostScan.host.$HOST")
            composeRule.waitUntil(10_000) { has("hostScan.more") }
            tap("hostScan.more")
            composeRule.waitUntil(10_000) { has("hostScan.add.snmp") }
            tap("hostScan.add.snmp")
            composeRule.waitUntil(15_000) { has("snmp.field.host") }
            composeRule.onNodeWithTag("snmp.field.name").assert(hasText(NAME))
            composeRule.onNodeWithTag("snmp.field.host").assert(hasText(HOST))
            composeRule.onNodeWithTag("snmp.field.port").assert(hasText("1161"))
            assertTrue("nothing saved before Save", onUi({ snmpDevices.value.none { it.name == NAME } }, vm))
            Espresso.closeSoftKeyboard()
            composeRule.saveScreen("hostscan-snmp-prefilled")
            composeRule.onNodeWithTag("snmp.save").performClick()
            composeRule.waitUntil(15_000) { onUi({ snmpDevices.value.any { it.name == NAME } }, vm) }
            val device = onUi({ snmpDevices.value.single { it.name == NAME } }, vm)
            assertEquals(listOf(HOST, 1161, 2), listOf(device.host, device.port, device.version))
            composeRule.waitUntil(30_000) { onUi({ snmpReadings[device.id]?.outcome }, vm) is SnmpDevices.Outcome.Answered }
            val read = (onUi({ snmpReadings.getValue(device.id).outcome }, vm) as SnmpDevices.Outcome.Answered).snapshot
            assertEquals(NAME, read.name)
            assertEquals("still on SNMP devices", Screen.Snmp, onUi({ currentScreen }, vm))
            composeRule.saveScreen("hostscan-snmp-added")
        } finally {
            composeRule.runOnUiThread {
                vm.cancelLanScan()
                vm.hostScanPings = kept[0]
                vm.hostScanSnmp = kept[1].toBoolean()
                vm.hostScanSnmpPort = kept[2]
                vm.hostScanSshPort = kept[3]
                vm.hostScanProxmoxPort = kept[4]
            }
            forgetAdded(vm)
            runCatching { composeRule.blockE2eScreenshots(vm, screenshotsBlocked) }
        }
    }

    /** Removes the device this suite adds. */
    private fun forgetAdded(vm: AppViewModel) {
        val mine = onUi({ snmpDevices.value.filter { it.name == NAME && it.host == HOST } }, vm)
        composeRule.runOnUiThread { mine.forEach(vm::deleteSnmpDevice) }
        composeRule.waitUntil(15_000) { onUi({ snmpDevices.value.none { it.name == NAME && it.host == HOST } }, vm) }
    }

    private companion object {
        const val HOST = "10.0.2.2"
        const val NAME = "omniterm-snmp-fixture"
    }
}
