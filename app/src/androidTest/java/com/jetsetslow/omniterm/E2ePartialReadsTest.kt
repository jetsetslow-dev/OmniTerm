package com.jetsetslow.omniterm

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollToNode
import androidx.lifecycle.ViewModelProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.jetsetslow.omniterm.data.RemoteCommands
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.data.SpecKind
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.Screen
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

/**
 * A host where one part hangs still shows the rest, and says what is missing. On the repository's
 * Docker runtime fixture (2205) only: a `df` that hangs unless it is given a path stands for the
 * one blocked by a dead network mount, and a `podman` that never answers sits beside the working
 * Docker. Both stand-ins are removed at the end, and stop hanging by themselves after 15 minutes.
 * The fixture has no containers of its own, so the test creates one there and removes it again.
 */
class E2ePartialReadsTest {
    @get:Rule val composeRule = createAndroidComposeRule<MainActivity>()

    @Test fun aHangingPartIsNamedBesideWhatTheHostCouldRead() = runBlocking {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("omniterm_e2e_partial_reads") == "yes")
        val vm = ViewModelProvider(composeRule.activity)[AppViewModel::class.java]
        await("lab host loaded", 15_000) { vm.servers.value.any { it.name == HOST } }
        val host = vm.servers.value.single { it.name == HOST }
        assertEquals("Use the Docker runtime fixture", 2205, host.port)
        assertTrue("Use the repository fixture", host.host in listOf("127.0.0.1", "10.0.2.2"))
        composeRule.runOnUiThread { vm.selectedServerId = host.id }
        val screenshotsBlocked = composeRule.allowE2eScreenshots(vm)
        try {
            standIn(vm, host, "df", "case \" \$* \" in *\" /\"*) exec /bin/df \"\$@\";; esac; $FRESH && exec sleep 600; exec /bin/df \"\$@\"")
            standIn(vm, host, "podman", "$FRESH && exec sleep 600; exit 127")

            val made = vm.executeSshCommand(
                host,
                "tar -cf - -C /etc hostname | docker import - $THROWAWAY:e2e >/dev/null && docker create --name $THROWAWAY $THROWAWAY:e2e true",
            )
            assertTrue("a container to list: $made", made.trim().matches(Regex("[0-9a-f]{64}")))

            // Monitor: the local disk with its figures, and the reason for the rest. The fixture's
            // own / is a container's overlay, which the disk list leaves out on every host.
            vm.refreshServer(host.id).join()
            await("partial storage", 60_000) { vm.hostMetricsById[host.id]?.partial?.get("DISKS") != null }
            val metrics = vm.hostMetricsById.getValue(host.id)
            assertTrue("$metrics", metrics.partial.getValue("DISKS").startsWith("df did not answer within 5s"))
            assertTrue("local storage is read: ${metrics.disks}", metrics.disks.any { it.filesystem.startsWith("/dev/") && it.totalBytes > 0 && it.usedBytes > 0 })
            open { vm.navigateTo(Screen.Monitor); vm.activeMonitorTab = 0 }
            composeRule.waitUntil(20_000) { vm.currentScreen == Screen.Monitor && vm.hostMetrics.partial["DISKS"] != null }
            composeRule.onAllNodes(hasScrollToNodeAction()).onFirst().performScrollToNode(hasTestTag("monitor.disks.partial"))
            composeRule.onNodeWithTag("monitor.disks.partial").assertIsDisplayed()
            composeRule.saveScreen("partial-monitor")

            // System specs: the same fallback in its own probe. Its pop-up belongs to the Hosts tab.
            open { vm.navigateTo(Screen.Servers); vm.openSystemSpecs(host) }
            await("specs read", 90_000) { vm.systemSpecs[host.id]?.let { !it.loading } == true }
            val specs = vm.systemSpecs.getValue(host.id)
            assertNull(specs.error)
            val storage = requireNotNull(specs.specs).sections.single { it.kind == SpecKind.Storage }
            assertTrue("$storage", storage.problem.orEmpty().startsWith("df did not answer within 5s"))
            composeRule.waitUntil(10_000) { composeRule.onAllNodesWithTag("specs.list").fetchSemanticsNodes().isNotEmpty() }
            composeRule.onNodeWithTag("specs.list").performScrollToNode(hasTestTag(SPECS_NOTE))
            composeRule.onNodeWithTag(SPECS_NOTE).assertIsDisplayed()
            composeRule.saveScreen("partial-specs")
            open { vm.closeSystemSpecs() }

            // Containers: Docker's, with a note that names Podman.
            open { vm.navigateTo(Screen.Infra); vm.activeInfraTab = 0; vm.loadDocker() }
            await("containers read", 90_000, { containersState(vm) }) { !vm.dockerLoading && vm.dockerNotes[0] != null }
            assertTrue("${vm.dockerNotes}", vm.dockerNotes.getValue(0).contains("podman", ignoreCase = true))
            assertTrue("Docker's containers are listed", vm.dockerContainers.any { it.runtime == "docker" && it.name == THROWAWAY })
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("infra.partial.0").assertIsDisplayed()
            composeRule.saveScreen("partial-containers")
        } finally {
            runCatching { composeRule.blockE2eScreenshots(vm, screenshotsBlocked) }
            vm.executeSshCommand(
                host,
                "sudo -n rm -f /usr/local/bin/df /usr/local/bin/podman; docker rm -f $THROWAWAY; docker rmi $THROWAWAY:e2e",
            )
        }

        // The part answers again: the notes go.
        vm.refreshServer(host.id).join()
        await("storage whole again", 60_000) { vm.hostMetricsById[host.id]?.let { "DISKS" !in it.partial && it.disks.isNotEmpty() } == true }
        open { vm.loadDocker() }
        await("containers whole again", 60_000, { containersState(vm) }) { !vm.dockerLoading && vm.dockerNotes[0] == null }
        composeRule.onNodeWithTag("infra.partial.0").assertDoesNotExist()
    }

    /** Puts [body] in front of [tool] on the fixture's PATH; [FRESH] limits how long it hangs. */
    private suspend fun standIn(vm: AppViewModel, host: ServerEntity, tool: String, body: String) {
        val path = "/usr/local/bin/$tool"
        val out = vm.executeSshCommand(
            host,
            "printf '%s\\n' '#!/bin/sh' \"made=\$(date +%s)\" ${RemoteCommands.shellQuote(body)} | sudo -n tee $path >/dev/null && " +
                "sudo -n chmod 755 $path && command -v $tool",
        )
        assertEquals("the stand-in comes first", path, out.trim())
    }

    private fun open(action: () -> Unit) {
        composeRule.runOnUiThread(action)
        composeRule.waitForIdle()
    }

    private fun containersState(vm: AppViewModel) =
        "loading ${vm.dockerLoading}, error ${vm.dockerError}, notes ${vm.dockerNotes}, lists ${vm.dockerListErrors}, host ${vm.selectedServerId}"

    private suspend fun await(what: String, timeoutMs: Long, state: () -> String = { "" }, ready: () -> Boolean) {
        val until = System.currentTimeMillis() + timeoutMs
        while (!ready()) {
            assertTrue("$what: not within ${timeoutMs}ms; ${state()}", System.currentTimeMillis() < until)
            delay(100)
        }
    }

    private companion object {
        const val HOST = "E2E Foreground Demo"
        const val THROWAWAY = "omniterm-partial-reads"
        const val SPECS_NOTE = "specs.problem.Storage"
        const val FRESH = "[ \$((\$(date +%s) - made)) -lt 900 ]"
    }
}
