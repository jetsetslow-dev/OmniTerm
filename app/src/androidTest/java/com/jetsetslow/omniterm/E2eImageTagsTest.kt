package com.jetsetslow.omniterm

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollToNode
import androidx.lifecycle.ViewModelProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.jetsetslow.omniterm.data.RemoteCommands
import com.jetsetslow.omniterm.data.RemoteCommands.shellQuote
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.data.SimDockerImage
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
 * Containers → Images with an image under several tags, on the repository's Docker (2205) and
 * Podman (2206) runtime fixtures.
 *
 * - v0.9.300 crashed here: `docker images` lists an image once per tag, and the list keyed its
 *   rows by image ID ("Key "docker:…" was already used"). One image gets two more tags, Images
 *   scrolls row by row to its end, and every tag's row is there.
 * - Remove on a row removes that tag only (the owner's rule, 2026-12-01; v0.9.300 ran
 *   `rmi -f <image ID>`): with two tags the other tag and the image stay, the last tag takes the
 *   image, and an image a container uses is refused, named with its container, and removed only
 *   after a second, explicit answer.
 *
 * Run with `./scripts/test-hosts.sh suite E2eImageTagsTest omniterm_e2e_image_tags=yes user pass`.
 */
class E2eImageTagsTest {
    @get:Rule val composeRule = createAndroidComposeRule<MainActivity>()

    @Test fun dockerImageWithThreeTagsListsAndScrolls() = runBlocking { imageWithThreeTags("docker", 2205) }

    @Test fun podmanImageWithThreeTagsListsAndScrolls() = runBlocking { imageWithThreeTags("podman", 2206) }

    @Test fun dockerRemoveTakesOneTagAndAsksBeforeForcing() = runBlocking { removeOneTagAtATime("docker", 2205) }

    @Test fun podmanRemoveTakesOneTagAndAsksBeforeForcing() = runBlocking { removeOneTagAtATime("podman", 2206) }

    private suspend fun removeOneTagAtATime(runtime: String, port: Int) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("omniterm_e2e_image_tags") == "yes")
        val vm = model()
        val existing = vm.servers.value.firstOrNull { it.host == "127.0.0.1" && it.port == port }
        val host = existing ?: E2eLabHosts.add(vm, "E2E Image Remove $runtime", "127.0.0.1", port, E2eArgs.require("user"), E2eArgs.require("pass"))
        val rt = runtime
        suspend fun sh(command: String) = vm.executeSshCommand(host, command)
        suspend fun exists(ref: String) = sh("$rt image inspect ${shellQuote(ref)} >/dev/null 2>&1 && echo OT-YES || echo OT-NO").contains("OT-YES")
        // A new image of its own (committed from a fixture image), so its tags are its only ones.
        suspend fun newImage(vararg tags: String): String {
            val source = sh("$rt images --format '{{.Repository}}:{{.Tag}}' | grep -v -e '<none>' -e ot-e2e/ | head -n 1").trim()
            assertTrue("the $rt fixture holds no tagged image: run ./scripts/test-hosts.sh up", ':' in source)
            // Podman's commit reports its progress, and the output carries stderr: only the last line counts.
            val out = sh(
                "$rt rm -f $SOURCE_CONTAINER >/dev/null 2>&1; $rt create --name $SOURCE_CONTAINER ${shellQuote(source)} true >/dev/null 2>&1 && " +
                    "$rt commit $SOURCE_CONTAINER ${tags.first()} >/dev/null 2>&1 && $rt rm $SOURCE_CONTAINER >/dev/null 2>&1 && " +
                    tags.drop(1).joinToString("") { "$rt tag ${tags.first()} $it >/dev/null 2>&1 && " } +
                    "$rt image inspect --format '{{.Id}}' ${tags.first()}",
            )
            val made = out.trim().lines().last().trim()
            assertTrue(out, made.startsWith("sha256:") || made.matches(Regex("[0-9a-f]{64}")))
            return made
        }
        val ids = mutableListOf<String>()
        try {
            E2eLabHosts.connectOnce(vm, host)
            sh(cleanUp(rt, emptyList()))
            ids += newImage(REMOVE_ONE, REMOVE_TWO)
            showImageList(vm, host) { images -> images.count { it.runtime == rt && it.repository.endsWith(REMOVE_REPOSITORY) } == 2 }

            // Two tags: removing one leaves the other, and the image.
            removeRow(vm, rt, "one", expect = "Only this tag is removed")
            closeOutput(vm)
            assertTrue("$REMOVE_ONE removed", !exists(REMOVE_ONE))
            assertTrue("the other tag stays", exists(REMOVE_TWO))
            assertTrue("the image stays", exists(ids[0]))
            awaitRows(vm, rt) { "one" !in it && "two" in it }
            onSettledList(vm) { performScrollToNode(hasText(rowText(vm, rt, "two"))) }
            assertTrue("the removed tag's row is gone", composeRule.onAllNodes(hasText(":one", substring = true) and hasText(REMOVE_REPOSITORY, substring = true)).fetchSemanticsNodes().isEmpty())

            // Its last tag: the image goes with it.
            removeRow(vm, rt, "two", expect = "Only this tag is removed")
            closeOutput(vm)
            assertTrue("the image removed with its last tag", !exists(ids[0]))
            awaitRows(vm, rt) { it.isEmpty() }
            assertTrue("no second question for an image no container uses", composeRule.onAllNodes(hasText("Remove anyway")).fetchSemanticsNodes().isEmpty())

            // An image a container uses: refused, the container named, forced only when asked again.
            ids += newImage(REMOVE_USED)
            val made = sh("$rt create --name $USER_CONTAINER $REMOVE_USED true >/dev/null && echo OT-MADE")
            assertTrue(made, made.contains("OT-MADE"))
            composeRule.runOnUiThread { vm.loadDocker() }
            awaitRows(vm, rt) { "used" in it }
            removeRow(vm, rt, "used", expect = "Only this tag is removed")
            try {
                composeRule.waitUntil(60_000) { composeRule.onAllNodes(hasText("Remove anyway")).fetchSemanticsNodes().isNotEmpty() }
            } catch (e: androidx.compose.ui.test.ComposeTimeoutException) {
                val users = sh(RemoteCommands.dockerImageUsers(vm.dockerImages.filter { it.runtime == rt && it.repository.endsWith(REMOVE_REPOSITORY) }))
                throw AssertionError("no second question; the removal said: ${vm.actionStreamOutput}; the users check said: $users", e)
            }
            // The runtime's refusal stays on screen beneath the question.
            val refusal = vm.actionStreamOutput
            assertTrue(refusal, Regex("is using|in use|used by").containsMatchIn(refusal))
            val question = composeRule.onNode(hasText("Containers use", substring = true)).fetchSemanticsNode()
                .config.getOrNull(SemanticsProperties.Text)?.joinToString(" ").orEmpty()
            assertTrue(question, "$USER_CONTAINER (" in question && REMOVE_USED_SHORT in question)
            assertTrue("refused, not forced, before the second answer", exists(REMOVE_USED))
            composeRule.onNode(hasText("Remove anyway")).performClick()
            closeOutput(vm)
            assertTrue("$REMOVE_USED removed after the second answer", !exists(REMOVE_USED))
            val userLeft = sh("$rt ps -a --filter name=$USER_CONTAINER --format '{{.Names}}'").contains(USER_CONTAINER)
            if (rt == "podman") {
                assertTrue("Podman removed its container", !userLeft)
                assertTrue(question, "Podman deletes these containers too." in question)
            } else {
                assertTrue("Docker kept its container", userLeft)
                assertTrue(question, "Docker keeps these containers." in question)
            }
        } finally {
            sh(cleanUp(rt, ids))
            composeRule.runOnUiThread { vm.selectedServerId = null }
            if (existing == null) E2eLabHosts.remove(vm, host.name)
        }
    }

    /** Removes what [removeOneTagAtATime] makes, one name per call: a name already gone must not keep the rest. */
    private fun cleanUp(runtime: String, ids: List<String>) =
        (listOf(USER_CONTAINER, SOURCE_CONTAINER).map { "$runtime rm -f $it" } +
            (listOf(REMOVE_ONE, REMOVE_TWO, REMOVE_USED) + ids).map { "$runtime rmi -f ${shellQuote(it)}" })
            .joinToString("; ") { "$it >/dev/null 2>&1" } + "; true"

    /** Opens Containers → Images on [host] and waits until [ready] holds for its images. */
    private suspend fun showImageList(vm: AppViewModel, host: ServerEntity, ready: (List<SimDockerImage>) -> Boolean) {
        composeRule.runOnUiThread {
            vm.selectedServerId = host.id
            vm.navigateTo(Screen.Infra)
            vm.activeInfraTab = 2
            vm.loadDocker()
        }
        await("the images listed", 60_000) { !vm.dockerLoading && ready(vm.dockerImages.toList()) }
        composeRule.waitForIdle()
    }

    /** Waits for the removal's output to finish and closes it, as a user does before the next step. */
    private fun closeOutput(vm: AppViewModel) {
        composeRule.waitUntil(60_000) { !vm.actionStreamRunning && vm.actionStreamOutput.isNotBlank() }
        composeRule.onNode(hasText("Close") and hasAnyAncestor(isDialog())).performClick()
        composeRule.waitUntil(10_000) { vm.actionStreamOutput.isBlank() }
    }

    /**
     * Waits until the loaded list's [REMOVE_REPOSITORY] tags satisfy [ready]. After a removal that
     * is its reload landing: on a host running no containers the list gives way to a spinner while
     * it reloads, taking an open question with it.
     */
    private suspend fun awaitRows(vm: AppViewModel, runtime: String, ready: (Set<String>) -> Boolean) {
        await("the $REMOVE_REPOSITORY rows", 60_000) {
            !vm.dockerLoading && ready(vm.dockerImages.filter { it.runtime == runtime && it.repository.endsWith(REMOVE_REPOSITORY) }.map { it.tag }.toSet())
        }
        composeRule.waitForIdle()
    }

    private fun rowText(vm: AppViewModel, runtime: String, tag: String) =
        vm.dockerImages.first { it.runtime == runtime && it.repository.endsWith(REMOVE_REPOSITORY) && it.tag == tag }.let { "${it.repository}:${it.tag}" }

    /** Taps Remove on the row of [REMOVE_REPOSITORY]:[tag], checks the question says [expect], and confirms. */
    private fun removeRow(vm: AppViewModel, runtime: String, tag: String, expect: String) {
        val row = vm.dockerImages.first { it.runtime == runtime && it.repository.endsWith(REMOVE_REPOSITORY) && it.tag == tag }
        val button = "images.remove.$runtime.${row.repository}:${row.tag}"
        onSettledList(vm) { performScrollToNode(hasTestTag(button)) }
        composeRule.onNodeWithTag(button).performClick()
        composeRule.onNode(hasText(expect, substring = true)).assertExists()
        composeRule.onNode(hasText("Remove") and hasAnyAncestor(isDialog())).performClick()
        composeRule.waitForIdle()
    }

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
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        for (img in images) {
            // An image with no tag is named by its repository, or by its short ID when it has neither.
            val name = if (img.tag != "<none>") "${img.repository}:${img.tag}"
            else context.getString(R.string.untagged_image, img.repository.takeIf { it != "<none>" } ?: img.id.take(12))
            onSettledList(vm) { performScrollToNode(hasText(name)) }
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
        const val REMOVE_REPOSITORY = "ot-e2e/remove"
        const val REMOVE_ONE = "$REMOVE_REPOSITORY:one"
        const val REMOVE_TWO = "$REMOVE_REPOSITORY:two"
        const val REMOVE_USED = "$REMOVE_REPOSITORY:used"
        const val REMOVE_USED_SHORT = "remove:used"
        const val SOURCE_CONTAINER = "ot-e2e-remove-source"
        const val USER_CONTAINER = "ot-e2e-remove-user"
    }
}
