package com.jetsetslow.omniterm

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.data.ImageUpdates
import com.jetsetslow.omniterm.data.SimContainer
import com.jetsetslow.omniterm.data.StackRegistryEntity
import com.jetsetslow.omniterm.text.ResourceTexts
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.ConfirmController
import com.jetsetslow.omniterm.ui.ContainerAction
import com.jetsetslow.omniterm.ui.ImageUpdateList
import com.jetsetslow.omniterm.ui.ImageUpdatesBanner
import com.jetsetslow.omniterm.ui.STACK_ACTION_WITH_ITS_OWN_DIALOG
import com.jetsetslow.omniterm.ui.STACK_MUTATING_ACTIONS
import com.jetsetslow.omniterm.ui.STACK_READ_ONLY_ACTIONS
import com.jetsetslow.omniterm.ui.StackCard
import com.jetsetslow.omniterm.ui.StackCardCallbacks
import com.jetsetslow.omniterm.ui.StackServiceCallbacks
import com.jetsetslow.omniterm.ui.StackServiceRows
import com.jetsetslow.omniterm.ui.StackState
import com.jetsetslow.omniterm.ui.StackSummary
import com.jetsetslow.omniterm.ui.containerActions
import com.jetsetslow.omniterm.ui.runStackAction
import com.jetsetslow.omniterm.ui.serviceCallbacks
import com.jetsetslow.omniterm.ui.stackSummaries
import com.jetsetslow.omniterm.ui.theme.MyApplicationTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The Stacks cards: every action can be reached in every state, it still asks first, and no text is cut on a narrow phone. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w320dp-h800dp")
class StackCardsRobolectricTest {
    @get:Rule val compose = createComposeRule()

    @Before
    fun skipOnAarch64() = assumeFalse("Robolectric native runtime is not available on Linux aarch64 hosts.", isLinuxAarch64())

    private fun isLinuxAarch64(): Boolean =
        System.getProperty("os.name").equals("Linux", ignoreCase = true) &&
            System.getProperty("os.arch").equals("aarch64", ignoreCase = true)

    private fun container(name: String, status: String = "running", health: String = "none", service: String = name, image: String = "ghcr.io/example/$name:latest") = SimContainer(
        id = "id-$name", name = name, image = image, ports = "0.0.0.0:8080->80/tcp", status = status, group = "media", serverId = 1,
        composeWorkingDir = "/srv/media", composeConfigFiles = "/srv/media/compose.yml", composeService = service, health = health,
        exitCode = if (status == "exited") 137 else null, restartCount = 12,
    )

    private fun stackOf(vararg containers: SimContainer) = stackSummaries(containers.toList(), emptyList()).single()

    private val states = mapOf(
        StackState.RUNNING to stackOf(container("a")),
        StackState.PARTLY to stackOf(container("a"), container("b", "exited")),
        StackState.UNHEALTHY to stackOf(container("a", health = "unhealthy")),
        StackState.RESTARTING to stackOf(container("a", "restarting")),
        StackState.PAUSED to stackOf(container("a", "paused")),
        StackState.STOPPED to stackOf(container("a", "exited")),
    )
    private val downed = stackSummaries(
        emptyList(), listOf(StackRegistryEntity(serverId = 1, runtime = "docker", project = "media", workingDir = "/srv/media", configFiles = "")),
    ).single()

    private fun SemanticsNodeInteraction.tap() = performSemanticsAction(SemanticsActions.OnClick)

    /** Taps [tag] where it is on the card, or in the menu [opener] opens. */
    private fun reach(tag: String, opener: String) {
        if (compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isEmpty()) {
            compose.onNodeWithTag(opener).tap()
            compose.waitForIdle()
        }
        compose.onNodeWithTag(tag).tap()
        compose.waitForIdle()
    }

    @Test
    fun everyStackActionIsReachableInEveryState() {
        assertEquals(StackState.entries.toSet(), states.keys + downed.state)
        val done = mutableListOf<String>()
        val callbacks = StackCardCallbacks({ done += it }, { done += "edit" }, { done += "forget" }, { done += "ports" }, {}, { done += "images" })
        var stack by mutableStateOf(downed)
        compose.setContent { MyApplicationTheme { StackCard(stack, false, true, true, false, callbacks, updates = listOf(LONG_IMAGE)) } }
        val tag = "infra.stack.docker.media"
        for (action in listOf("up", "edit", "forget")) reach("$tag.$action", "$tag.more")
        assertEquals("a stack taken down", listOf("up", "edit", "forget"), done)
        val all = (STACK_READ_ONLY_ACTIONS + STACK_MUTATING_ACTIONS).map { it.first }
        for ((state, shown) in states) {
            assertEquals(state, shown.state)
            done.clear()
            stack = shown
            compose.waitForIdle()
            for (action in all + "edit") reach("$tag.$action", "$tag.more")
            reach("$tag.ports", "$tag.more")
            reach("$tag.imageUpdate", "$tag.more")
            assertEquals("$state", all + "edit" + "ports" + "images", done)
        }
    }

    /** A restored backup can hold a stack without its folder: Compose can do nothing there, but it can be forgotten. */
    @Test
    fun aStackTakenDownWithoutItsFolderCanBeForgotten() {
        val folderless = stackSummaries(
            emptyList(), listOf(StackRegistryEntity(serverId = 1, runtime = "docker", project = "media", workingDir = "", configFiles = "")),
        ).single()
        val done = mutableListOf<String>()
        val callbacks = StackCardCallbacks({ done += it }, { done += "edit" }, { done += "forget" }, {}, {}, {})
        compose.setContent { MyApplicationTheme { StackCard(folderless, false, true, true, false, callbacks) } }
        compose.onNodeWithTag("infra.stack.docker.media.forget").tap()
        compose.waitForIdle()
        assertEquals(listOf("forget"), done)
    }

    private fun recording(done: MutableList<String>) = StackServiceCallbacks(
        onContainerAction = { _, action -> done += action.verb },
        onContainerLogs = { done += "logs" },
        onContainerFollow = { done += "follow" },
        onContainerStats = { done += "stats" },
        onShell = { done += "shell" },
        onLogs = { done += if (it) "follow" else "logs" },
        onScale = { done += "scale" },
        onRestartAll = { done += "restart" },
        onStopAll = { done += "stop" },
        onRemoveAll = { done += "remove" },
    )

    @Test
    fun everyContainerAndServiceActionIsReachable() {
        val done = mutableListOf<String>()
        var stack by mutableStateOf(stackOf(container("a")))
        compose.setContent { MyApplicationTheme { Column { StackServiceRows(stack.services.single(), "docker", true, true, recording(done)) } } }
        val tag = "infra.container.docker.id-a"
        for (status in listOf("running", "restarting", "paused", "exited", "created", "dead", "removing")) {
            stack = stackOf(container("a", status))
            done.clear()
            compose.waitForIdle()
            val expected = containerActions(status).map(ContainerAction::verb) + listOf("logs", "follow") + if (status == "running") listOf("stats", "shell") else emptyList()
            for (action in expected) reach("$tag.$action", "$tag.row")
            reach("infra.service.docker.a.scale", "$tag.row")
            assertEquals(status, expected + "scale", done)
        }
        // Two containers of one service: what acts on both is on the service's own row.
        stack = stackOf(container("a", service = "web"), container("b", service = "web"))
        done.clear()
        compose.waitForIdle()
        val all = listOf("logs", "follow", "shell", "restart", "stop", "scale", "remove")
        for (action in all) reach("infra.service.docker.web.$action", "infra.service.docker.web.row")
        assertEquals(all, done)
    }

    /** IN-5: a container's row menu offers Stats, which streams one sample to the action panel. */
    @Test
    fun aContainersMenuOffersStats() {
        val done = mutableListOf<String>()
        val stack = stackOf(container("a"))
        compose.setContent { MyApplicationTheme { Column { StackServiceRows(stack.services.single(), "docker", true, true, recording(done)) } } }
        val tag = "infra.container.docker.id-a"
        compose.onNodeWithTag("$tag.row").tap()
        compose.onNodeWithTag("$tag.stats").tap()
        assertEquals(listOf("stats"), done)
    }

    /** A container that is not running has no figures to sample, so its menu offers no Stats, like Shell. */
    @Test
    fun aStoppedContainersMenuOffersNoStats() {
        val stack = stackOf(container("a", "exited"))
        compose.setContent { MyApplicationTheme { Column { StackServiceRows(stack.services.single(), "docker", true, true, recording(mutableListOf())) } } }
        val tag = "infra.container.docker.id-a"
        compose.onNodeWithTag("$tag.row").tap()
        compose.onNodeWithTag("$tag.follow").assertExists()
        compose.onNodeWithTag("$tag.stats").assertDoesNotExist()
    }

    /** Whatever changes the host asks first; what only reads does not. */
    @Test
    fun everyActionThatChangesTheHostStillAsksFirst() {
        val application = ApplicationProvider.getApplicationContext<Application>()
        val store = ViewModelStore()
        val model = AppViewModel(application).also { store.put("test", it) }
        try {
            fun controller() = ConfirmController().also { it.texts = ResourceTexts(application.resources) }
            val confirm = controller()
            val containerConfirm = controller()
            fun asks(what: String, controller: ConfirmController, run: () -> Unit) {
                run()
                assertNotNull("$what asks first", controller.pending)
                controller.dismiss()
            }
            val stack = states.getValue(StackState.RUNNING)
            for ((action, _) in STACK_MUTATING_ACTIONS - STACK_MUTATING_ACTIONS.filter { it.first == STACK_ACTION_WITH_ITS_OWN_DIALOG }.toSet()) {
                asks(action, confirm) { runStackAction(model, confirm, stack, action, null) }
            }
            runStackAction(model, confirm, stack, STACK_ACTION_WITH_ITS_OWN_DIALOG, null)
            assertNotNull("down opens its own dialog", model.pendingStackDown)
            asks("bringing a stack up", confirm) { runStackAction(model, confirm, downed, "up", null) }
            for ((action, _) in STACK_READ_ONLY_ACTIONS) runStackAction(model, confirm, stack, action, null)
            assertNull("reading asks nothing", confirm.pending)

            val callbacks = serviceCallbacks(model, stack, stack.services.single(), null, confirm, containerConfirm)
            asks("restart all", confirm, callbacks.onRestartAll)
            asks("stop all", confirm, callbacks.onStopAll)
            asks("remove all", confirm, callbacks.onRemoveAll)
            for (action in ContainerAction.entries) {
                asks(action.verb, containerConfirm) { callbacks.onContainerAction(stack.containers.single(), action) }
            }
        } finally {
            store.clear()
        }
    }

    /** Names long enough to need several lines, with every fact a card can show. */
    private fun long(): StackSummary = stackOf(
        container("monitoring-and-alerting-gateway", health = "unhealthy", image = LONG_IMAGE),
        container("database-migration-runner", "exited", image = LONG_IMAGE),
        container("queue-worker-1", service = "queue-worker", image = LONG_IMAGE),
        container("queue-worker-2", service = "queue-worker", image = LONG_IMAGE),
    )

    private fun assertNothingCut(what: String, atLeast: Int) {
        compose.waitForIdle()
        val layouts = compose.onAllNodes(isRoot(), useUnmergedTree = true).fetchSemanticsNodes().flatMap { it.textLayouts() }
        assertTrue("$what: only ${layouts.size} texts", layouts.size >= atLeast)
        assertEquals(what, emptyList<String>(), layouts.filter { it.isCut() || it.runsPastItsWidth() }.map { it.layoutInput.text.text })
    }

    private fun nothingIsCut() {
        val report = ImageUpdates.Report(1L, listOf(ImageUpdates.Status("docker", LONG_IMAGE, LONG_IMAGE, ImageUpdates.State.UPDATE)), overLimit = 3, outdated = true)
        val none = recording(mutableListOf())
        var shown by mutableStateOf(long())
        var list by mutableStateOf(false)
        compose.setContent {
            MyApplicationTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    ImageUpdatesBanner(report) {}
                    StackCard(shown, true, true, true, false, StackCardCallbacks({}, {}, {}, {}, {}), updates = listOf(LONG_IMAGE)) {
                        shown.services.forEach { StackServiceRows(it, "docker", true, true, none, listOf(LONG_IMAGE)) }
                    }
                }
                if (list) ImageUpdateList(report, listOf(shown), false, false, actionsEnabled = true, {}, {}, { list = false })
            }
        }
        for (stack in states.values + downed + long()) {
            shown = stack
            assertNothingCut("${stack.state} card", 6)
        }
        compose.onNodeWithTag("infra.stack.docker.media.more").tap()
        assertNothingCut("More", 20)
        compose.onNodeWithTag("infra.stack.docker.media.config").tap()
        compose.onNodeWithTag("infra.service.docker.queue-worker.row").tap()
        assertNothingCut("a service's menu", 20)
        compose.onNodeWithTag("infra.service.docker.queue-worker.logs").tap()
        list = true
        assertNothingCut("the image list", 20)
    }

    /** The check above finds each way a text is cut, and only those: a short text in a wide row "overflows its width" for Compose. */
    @Test fun theCutCheckFindsCutTextOnly() {
        compose.setContent {
            Column(Modifier.width(120.dp)) {
                Text("short")
                Text("wraps onto a second line when it has to")
                Text("ends in an ellipsis because it is long", maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("runs past the edge because it may not wrap", softWrap = false)
                Text("shows its first line and loses the others", Modifier.height(20.dp))
            }
        }
        val layouts = compose.onAllNodes(isRoot()).fetchSemanticsNodes().flatMap { it.textLayouts() }
        assertTrue("Compose's own flag is set on a text that fits", layouts.first { it.layoutInput.text.text == "short" }.didOverflowWidth)
        assertEquals(listOf("ends", "runs", "shows"), layouts.filter { it.isCut() || it.runsPastItsWidth() }.map { it.layoutInput.text.text.substringBefore(' ') })
    }

    @Test @Config(fontScale = 1.0f) fun nothingIsCutAtNormalScale() = nothingIsCut()

    @Test @Config(fontScale = 1.3f) fun nothingIsCutAtLargeScale() = nothingIsCut()

    @Test @Config(fontScale = 2.0f) fun nothingIsCutAtTheLargestScale() = nothingIsCut()

    private companion object {
        const val LONG_IMAGE = "registry.example.org:5000/platform/monitoring-and-alerting-gateway:2026.12-bookworm"
    }
}
