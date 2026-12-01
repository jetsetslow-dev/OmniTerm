package com.jetsetslow.omniterm

import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollToNode
import androidx.lifecycle.ViewModelProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.jetsetslow.omniterm.data.RemoteCommands.shellQuote
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.Screen
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

/**
 * v0.9.300 crashed in Containers → Images on a host where one image had two tags: `docker images`
 * lists it once per tag, and the list keyed its rows by image ID ("Key "docker:…" was already
 * used"). On the repository's Docker (2205) and Podman (2206) runtime fixtures, one image gets two
 * more tags, Images opens and scrolls row by row to its end, and every tag's row is there.
 * Run with `./scripts/test-hosts.sh suite E2eImageTagsTest omniterm_e2e_image_tags=yes user pass`.
 */
class E2eImageTagsTest {
    @get:Rule val composeRule = createAndroidComposeRule<MainActivity>()

    @Test fun dockerImageWithThreeTagsListsAndScrolls() = runBlocking { imageWithThreeTags("docker", 2205) }

    @Test fun podmanImageWithThreeTagsListsAndScrolls() = runBlocking { imageWithThreeTags("podman", 2206) }

    private suspend fun imageWithThreeTags(runtime: String, port: Int) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("omniterm_e2e_image_tags") == "yes")
        val vm = model()
        // The seeded lab may already hold a host at this address; the form allows one per address.
        val existing = vm.servers.value.firstOrNull { it.host == "127.0.0.1" && it.port == port }
        val host = existing ?: E2eLabHosts.add(vm, "E2E Image Tags $runtime", "127.0.0.1", port, E2eArgs.require("user"), E2eArgs.require("pass"))
        try {
            E2eLabHosts.connectOnce(vm, host)
            val source = vm.executeSshCommand(host, "$runtime images --format '{{.Repository}}:{{.Tag}}' | grep -v '<none>' | head -n 1").trim()
            assertTrue("the $runtime fixture holds no tagged image: run ./scripts/test-hosts.sh up", source.isNotBlank() && ':' in source)
            val tagged = vm.executeSshCommand(host, "$runtime tag ${shellQuote(source)} $ONE && $runtime tag ${shellQuote(source)} $TWO && echo OT-TAGGED")
            assertTrue(tagged, "OT-TAGGED" in tagged)
            try {
                showImages(vm, host, runtime)
            } finally {
                vm.executeSshCommand(host, "$runtime rmi $ONE $TWO >/dev/null 2>&1; true")
            }
        } finally {
            composeRule.runOnUiThread { vm.selectedServerId = null }
            if (existing == null) E2eLabHosts.remove(vm, host.name)
        }
    }

    private suspend fun showImages(vm: AppViewModel, host: ServerEntity, runtime: String) {
        composeRule.runOnUiThread {
            vm.selectedServerId = host.id
            vm.navigateTo(Screen.Infra)
            vm.activeInfraTab = 2
            vm.loadDocker()
        }
        await("both new tags listed", 60_000) {
            !vm.dockerLoading && vm.dockerImages.count { it.runtime == runtime && it.repository.endsWith(REPOSITORY) } == 2
        }
        val images = vm.dockerImages.toList()
        val id = images.first { it.runtime == runtime && it.repository.endsWith(REPOSITORY) }.id
        assertTrue("one image ID on several rows, as on the owner's host", images.count { it.runtime == runtime && it.id == id } >= 3)
        composeRule.waitForIdle()

        // Row by row, as a finger scrolls: every row passes through the list's look-ahead cache.
        for (img in images) {
            onSettledList(vm) { performScrollToNode(hasText("${img.repository}:${img.tag}")) }
            composeRule.waitForIdle()
        }
        // The list's two header cards come before the images.
        onSettledList(vm) { performScrollToIndex(images.size + 1) }
        composeRule.waitForIdle()
        for (tag in listOf("one", "two")) {
            val row = images.first { it.runtime == runtime && it.repository.endsWith(REPOSITORY) && it.tag == tag }
            onSettledList(vm) { performScrollToNode(hasText("${row.repository}:${row.tag}")) }
            composeRule.onNode(hasText("${row.repository}:${row.tag}")).assertExists()
        }
    }

    /**
     * Runs [action] on the Images list once it is on screen. A host running no containers shows a
     * spinner in its place while the lists reload (opening the screen starts one more load), so a
     * step that finds no list waits for it and tries again. A crash in the list is not an
     * [AssertionError] and is never retried.
     */
    private fun onSettledList(vm: AppViewModel, action: SemanticsNodeInteraction.() -> Unit) {
        repeat(3) { attempt ->
            composeRule.waitUntil(30_000) {
                !vm.dockerLoading && composeRule.onAllNodes(hasScrollToNodeAction()).fetchSemanticsNodes().size == 1
            }
            try {
                composeRule.onNode(hasScrollToNodeAction()).action()
                return
            } catch (e: AssertionError) {
                if (attempt == 2) throw e
            }
        }
    }

    private fun model() = ViewModelProvider(composeRule.activity)[AppViewModel::class.java].also { vm ->
        composeRule.runOnUiThread { vm.isAppLocked = false }
    }

    private suspend fun await(what: String, timeoutMs: Long, predicate: () -> Boolean) {
        try {
            withTimeout(timeoutMs) { while (!predicate()) delay(100) }
        } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
            throw AssertionError("$what: not within ${timeoutMs}ms", e)
        }
    }

    private companion object {
        const val REPOSITORY = "ot-e2e/two-tags"
        const val ONE = "$REPOSITORY:one"
        const val TWO = "$REPOSITORY:two"
    }
}
