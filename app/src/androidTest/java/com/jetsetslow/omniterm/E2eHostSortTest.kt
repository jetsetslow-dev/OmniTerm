package com.jetsetslow.omniterm

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.ViewModelProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.HostSort
import com.jetsetslow.omniterm.ui.Screen
import com.jetsetslow.omniterm.ui.SortDirection
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

/**
 * Servers' sort by CPU use and by memory use, as the phone shows it, on fixture hosts reporting real
 * readings. Three fixture hosts answer; a fourth, at a port nothing listens on, never has a reading
 * and comes last. The expected order is worked out from the readings themselves, so it holds
 * whatever the machine running the fixtures is doing. Run with
 * `./scripts/test-hosts.sh suite E2eHostSortTest omniterm_e2e_sort=yes host port user pass second_port third_port=2206`.
 * Pictures of the sort menu and both orders, in Light and Dark.
 */
class E2eHostSortTest {
    @get:Rule val composeRule = createAndroidComposeRule<MainActivity>()

    private fun has(text: String) = composeRule.onAllNodes(hasText(text), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    private fun hasTag(tag: String) = composeRule.onAllNodes(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    /** The hosts in [ids] in the order the list holds their cards (a lazy list: not all are on screen). */
    private fun shownOrder(ids: Collection<Int>): List<Int> {
        val indexOf = composeRule.onNodeWithTag("hosts.list").fetchSemanticsNode().config[SemanticsProperties.IndexForKey]
        return ids.sortedBy { id -> indexOf(id).also { check(it >= 0) { "host $id is not in the list" } } }
    }

    /**
     * What the sort should show: highest [reading] first, or [lowestFirst]; ties and hosts without
     * one in name order, the hosts without one last either way.
     */
    private fun expected(hosts: List<ServerEntity>, lowestFirst: Boolean, reading: (ServerEntity) -> Float?): List<Int> {
        val (read, unread) = hosts.sortedBy { it.name.lowercase() }.partition { reading(it) != null }
        val ordered = if (lowestFirst) read.sortedBy { reading(it)!! } else read.sortedByDescending { reading(it)!! }
        return (ordered + unread).map { it.id }
    }

    /** Checks the cards against the readings; readings move, so both are taken together, up to 3 times. */
    private fun assertSorted(what: String, hosts: List<ServerEntity>, lowestFirst: Boolean = false, reading: (ServerEntity) -> Float?) {
        var last = ""
        repeat(3) {
            composeRule.waitForIdle()
            val want = composeRule.runOnIdle { expected(hosts, lowestFirst, reading) }
            val shown = shownOrder(hosts.map { it.id })
            if (shown == want) return
            last = "readings ${hosts.map { it.name to reading(it) }}: want $want, shown $shown"
            Thread.sleep(1_000)
        }
        throw AssertionError("$what: $last")
    }

    @Test fun cpuAndMemorySortsPutTheBusiestHostFirstAndHostsWithoutAReadingLast() = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("omniterm_e2e_sort") == "yes")
        val vm = ViewModelProvider(composeRule.activity)[AppViewModel::class.java]
        composeRule.runOnUiThread { vm.isAppLocked = false }
        val address = E2eArgs.require("host")
        val user = E2eArgs.require("user")
        val pass = E2eArgs.require("pass")
        val ports = listOf("port", "second_port", "third_port").map { E2eArgs.require(it).toInt() }
        val sort = vm.hostSort
        val direction = vm.hostSortDirection
        val dark = vm.isDarkModeEnabled
        val search = vm.serverSearchText
        val names = listOf("E2E Sort A", "E2E Sort B", "E2E Sort C")
        val screenshotsBlocked = composeRule.allowE2eScreenshots(vm)
        try {
            val answering = names.zip(ports).map { (name, port) ->
                E2eLabHosts.add(vm, name, address, port, user, pass).also { E2eLabHosts.connectOnce(vm, it) }
            }
            val silent = E2eLabHosts.save(vm, ServerEntity(name = "E2E Sort D", host = address, port = CLOSED_PORT, username = user))
            val hosts = answering + silent
            composeRule.runOnUiThread {
                vm.updateHostSort(HostSort.Name)
                vm.serverSearchText = "E2E Sort"
                vm.navigateTo(Screen.Servers)
            }
            composeRule.waitUntil(180_000) { answering.all { vm.currentMetricsForServer(it.id) != null } }
            composeRule.waitUntil(60_000) { vm.servers.value.single { it.id == silent.id }.status != "online" }

            for (darkTheme in listOf(false, true)) {
                composeRule.runOnUiThread { vm.saveDarkModeToggle(darkTheme) }
                composeRule.waitUntil(5_000) { vm.isDarkModeEnabled == darkTheme }
                val theme = if (darkTheme) "dark" else "light"

                composeRule.onNodeWithContentDescription("Sort hosts").performClick()
                // One entry per order (owner, 2026-12-08): no direction words, an arrow on the one in use.
                composeRule.waitUntil(5_000) { has("CPU use") && has("Memory use") && hasTag("hosts.sort.name.up") }
                assertFalse("no entry names a direction", has("CPU use (highest first)") || has("CPU use (lowest first)"))
                composeRule.saveScreen("sort-menu-$theme")
                composeRule.onNodeWithText("CPU use").performClick()
                composeRule.waitUntil(5_000) { vm.hostSort == HostSort.Cpu && vm.hostSortDirection == SortDirection.Natural }
                assertSorted("CPU use", hosts) { vm.currentMetricsForServer(it.id)?.cpuPercent }
                composeRule.saveScreen("sorted-by-cpu-$theme")

                // The other way round (owner, 2026-12-01: "cpu high or low first"): the host that
                // never answered stays last.
                composeRule.onNodeWithContentDescription("Sort hosts").performClick()
                // A second tap on the order in use turns it round; its arrow says which way.
                composeRule.waitUntil(5_000) { hasTag("hosts.sort.cpu.down") }
                composeRule.saveScreen("sort-menu-both-ways-$theme")
                composeRule.onNodeWithTag("hosts.sort.cpu.down", useUnmergedTree = true).performScrollTo().performClick()
                composeRule.waitUntil(5_000) { vm.hostSort == HostSort.Cpu && vm.hostSortDirection == SortDirection.Reversed }
                assertSorted("CPU use, lowest first", hosts, lowestFirst = true) { vm.currentMetricsForServer(it.id)?.cpuPercent }
                composeRule.saveScreen("sorted-by-cpu-lowest-first-$theme")
                assertEquals("the host that never answered is last either way", silent.id, shownOrder(hosts.map { it.id }).last())

                composeRule.onNodeWithContentDescription("Sort hosts").performClick()
                composeRule.waitUntil(5_000) { hasTag("hosts.sort.cpu.up") && has("Memory use") }
                composeRule.saveScreen("sort-menu-cpu-up-$theme")
                composeRule.onNodeWithText("Memory use").performScrollTo().performClick()
                composeRule.waitUntil(5_000) { vm.hostSort == HostSort.Memory && vm.hostSortDirection == SortDirection.Natural }
                assertSorted("Memory use", hosts) { host -> vm.currentMetricsForServer(host.id)?.takeIf { it.memTotalBytes > 0 }?.memPercent }
                composeRule.saveScreen("sorted-by-memory-$theme")
                assertEquals("the host that never answered is last", silent.id, shownOrder(hosts.map { it.id }).last())
                composeRule.runOnUiThread { vm.updateHostSort(HostSort.Name) }
            }
            // Remembered like the list's other choices: saved as soon as it is picked.
            composeRule.runOnUiThread { vm.updateHostSort(HostSort.Memory) }
            composeRule.onNodeWithContentDescription("Sort hosts").performClick()
            composeRule.onNodeWithTag("hosts.sort.memory.down", useUnmergedTree = true).performScrollTo().performClick()
            composeRule.waitUntil(5_000) { vm.hostSort == HostSort.Memory && vm.hostSortDirection == SortDirection.Reversed }
            val repository = AppRepository(AppDatabase.getDatabase(composeRule.activity))
            var stored: Pair<String?, String?>? = null
            repeat(50) {
                if (stored != ("memory" to "reversed")) {
                    stored = repository.getSetting("host_sort") to repository.getSetting("host_sort_direction")
                    Thread.sleep(100)
                }
            }
            assertEquals("memory" to "reversed", stored)
        } finally {
            composeRule.runOnUiThread {
                vm.updateHostSort(sort, direction)
                vm.saveDarkModeToggle(dark)
                vm.serverSearchText = search
            }
            (names + "E2E Sort D").forEach { runCatching { E2eLabHosts.remove(vm, it) } }
            runCatching { composeRule.blockE2eScreenshots(vm, screenshotsBlocked) }
        }
    }

    private companion object {
        /** Nothing listens here: the fixtures' ports are 2201 to 2207 and 2299. */
        const val CLOSED_PORT = 2298
    }
}
