package com.jetsetslow.omniterm

import com.jetsetslow.omniterm.data.SimContainer
import com.jetsetslow.omniterm.data.StackRegistryEntity
import com.jetsetslow.omniterm.ui.ContainerAction
import com.jetsetslow.omniterm.ui.STACK_MUTATING_ACTIONS
import com.jetsetslow.omniterm.ui.STACK_READ_ONLY_ACTIONS
import com.jetsetslow.omniterm.ui.StackActionGroup
import com.jetsetslow.omniterm.ui.StackState
import com.jetsetslow.omniterm.ui.containerActions
import com.jetsetslow.omniterm.ui.problemsFirst
import com.jetsetslow.omniterm.ui.publishedPorts
import com.jetsetslow.omniterm.ui.stackActionGroup
import com.jetsetslow.omniterm.ui.stackCardActions
import com.jetsetslow.omniterm.ui.stackState
import com.jetsetslow.omniterm.ui.stackSummaries
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the Stacks list shows and offers, decided from the parsed containers alone. */
class StackModelTest {
    private fun container(
        name: String, status: String = "running", group: String = "media", service: String = name,
        health: String = "none", exitCode: Int? = null, ports: String = "—",
    ) = SimContainer(
        id = "id-$name", name = name, image = "img/$name:1", ports = ports, status = status, group = group, serverId = 1,
        composeWorkingDir = if (group == "standalone") "" else "/srv/$group", composeService = if (group == "standalone") "" else service,
        health = health, exitCode = exitCode,
    )

    @Test
    fun aStacksStateTellsPartlyRunningFromStopped() {
        val up = container("a")
        val off = container("b", status = "exited", exitCode = 0)
        assertEquals(StackState.RUNNING, stackState(listOf(up)))
        assertEquals(StackState.PARTLY, stackState(listOf(up, off)))
        assertEquals(StackState.STOPPED, stackState(listOf(off)))
        assertEquals(StackState.UNHEALTHY, stackState(listOf(container("c", health = "unhealthy"), off)))
        assertEquals(StackState.RESTARTING, stackState(listOf(up, container("d", status = "restarting"))))
        assertEquals(StackState.PAUSED, stackState(listOf(off, container("e", status = "paused"))))
        assertEquals(StackState.DOWN, stackState(emptyList()))
    }

    @Test
    fun everyStackActionHasAGroupAndTheCardShowsOnlyKnownOnes() {
        val all = (STACK_READ_ONLY_ACTIONS + STACK_MUTATING_ACTIONS).map { it.first }
        assertEquals(setOf("down", "removeOrphans"), all.filter { stackActionGroup(it) == StackActionGroup.REMOVE }.toSet())
        STACK_READ_ONLY_ACTIONS.forEach { assertEquals(StackActionGroup.VIEW, stackActionGroup(it.first)) }
        StackState.entries.forEach { state ->
            val shown = stackCardActions(state)
            assertTrue("$state shows $shown", shown.size in 1..2 && all.containsAll(shown))
            assertTrue("nothing that removes sits on the card", shown.none { stackActionGroup(it) == StackActionGroup.REMOVE })
        }
        assertEquals("up", stackCardActions(StackState.STOPPED).first())
    }

    @Test
    fun aContainerIsOfferedOnlyWhatItsStateAllows() {
        assertFalse(ContainerAction.START in containerActions("running"))
        assertFalse(ContainerAction.UNPAUSE in containerActions("running"))
        assertEquals(listOf(ContainerAction.START, ContainerAction.REMOVE), containerActions("exited"))
        assertTrue(ContainerAction.UNPAUSE in containerActions("paused"))
        assertEquals("an unknown state hides nothing", ContainerAction.entries, containerActions("removing"))
        val reachable = listOf("running", "paused", "exited").flatMap(::containerActions).toSet()
        assertEquals("every action is offered in some state", ContainerAction.entries.toSet(), reachable)
    }

    @Test
    fun stacksKeepTheirPlaceWhateverOrderTheHostListsThemIn() {
        val containers = listOf(container("z", group = "web"), container("one", group = "standalone"), container("a", group = "db"))
        val downed = listOf(StackRegistryEntity(serverId = 1, runtime = "docker", project = "media", workingDir = "/srv/media", configFiles = ""))
        val names = stackSummaries(containers, downed).map { it.name }
        assertEquals(listOf("db", "media", "web", "standalone"), names)
        assertEquals(names, stackSummaries(containers.reversed(), downed).map { it.name })
        assertEquals("a stack that is back up is listed once", 1,
            stackSummaries(listOf(container("a")), downed).count { it.name == "media" })
    }

    @Test
    fun standaloneContainersWithTheSamePrefixAreNotOneService() {
        val stack = stackSummaries(listOf(container("app_web", group = "standalone"), container("app_db", group = "standalone")), emptyList()).single()
        assertEquals(listOf("app_db", "app_web"), stack.services.map { it.name })
        assertFalse(stack.canCompose)
    }

    @Test
    fun servicesWithProblemsComeFirstAndCanBeFoundByName() {
        val stack = stackSummaries(
            listOf(container("a"), container("b"), container("y", status = "exited", exitCode = 1), container("z", status = "exited", exitCode = 0)), emptyList(),
        ).single()
        assertEquals(listOf("y", "a", "b", "z"), problemsFirst(stack.services).map { it.name })
        assertTrue(stack.needsAttention)
        assertEquals(listOf("b"), stack.services.filter { it.matches(" IMG/B ") }.map { it.name })
    }

    @Test
    fun publishedPortsAreTheHostsOwnOnceEach() {
        assertEquals(listOf("8080"), publishedPorts("0.0.0.0:8080->80/tcp, [::]:8080->80/tcp"))
        assertEquals(listOf("9000-9001"), publishedPorts("0.0.0.0:9000-9001->9000-9001/tcp, 53/udp"))
        assertEquals(emptyList<String>(), publishedPorts("—"))
    }
}
