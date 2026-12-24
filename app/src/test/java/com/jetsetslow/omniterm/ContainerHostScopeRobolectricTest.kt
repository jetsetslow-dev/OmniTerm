package com.jetsetslow.omniterm

import android.app.Application
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.ImageUpdates
import com.jetsetslow.omniterm.data.KubeDeployment
import com.jetsetslow.omniterm.data.KubeNode
import com.jetsetslow.omniterm.data.KubePod
import com.jetsetslow.omniterm.data.KubeSetup
import com.jetsetslow.omniterm.data.KubeSnapshot
import com.jetsetslow.omniterm.data.RemoteCommands
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.data.StackRegistryEntity
import com.jetsetslow.omniterm.data.SimContainer
import com.jetsetslow.omniterm.data.SimDockerImage
import com.jetsetslow.omniterm.data.SimDockerVolume
import com.jetsetslow.omniterm.data.TerraformConfigEntity
import com.jetsetslow.omniterm.data.ssh.SshCredentials
import com.jetsetslow.omniterm.data.ssh.SshTransport
import com.jetsetslow.omniterm.data.ssh.TerminalSession
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.ComposeStackDraft
import com.jetsetslow.omniterm.ui.INFRA_TAB_IMAGES
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

/**
 * The Containers tab's state belongs to the host it was made on.
 *
 * Users switch hosts often and do the same or different work on each, and the same names recur
 * across hosts: most have a volume called `data`, and a pulled image has the same id everywhere.
 * So a list, a pick or a batch made on one host must never act on another.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class ContainerHostScopeRobolectricTest {
    private val dataVolume = SimDockerVolume(name = "data", driver = "local", mountpoint = "/var/lib/docker/volumes/data")

    @Test
    fun oneHostsContainerListsAreClearedWhenAnotherIsSelected() = withHosts { model, transport, a, b ->
        transport.volumes = "docker\tdata\tlocal\t/var/lib/docker/volumes/data\t1.2GB\t0"
        withContext(main) { model.loadDocker() }
        waitWhileOnMain(main) { model.dockerLoading || model.dockerVolumes.isEmpty() }

        withContext(main) { model.selectedServerId = b }
        // Until b's own load lands, a's `data` volume sat under b's name beside a live Remove.
        assertTrue(model.dockerVolumes.isEmpty())
        assertTrue(model.dockerContainers.isEmpty() && model.dockerImages.isEmpty() && model.dockerNetworks.isEmpty())

        withContext(main) { model.selectedServerId = a }
        assertTrue("the lists are refetched, not kept", model.dockerVolumes.isEmpty())
    }

    /** One list the host could not give is that list's error: it says so, and the others are kept. */
    @Test
    fun aFailedImagesCommandIsAnErrorOnImagesAlone() = withHosts { model, transport, _, b ->
        transport.psOutput = "docker\tc0ffee000001\tweb-1\tnginx\tUp 1 minute\t—\tweb\tweb\t/srv/web\tdocker-compose.yml\t2026-12-12"
        transport.volumes = "docker\tdata\tlocal\t/var/lib/docker/volumes/data\t1.2GB\t0"
        transport.imagesOutput = "SSH Error: connection lost before the command finished"
        withContext(main) { model.loadDocker() }
        waitWhileOnMain(main, 10_000) { model.dockerLoading || model.dockerVolumes.isEmpty() }
        withContext(main) {
            assertEquals(mapOf(INFRA_TAB_IMAGES to transport.imagesOutput), model.dockerListErrors)
            assertNull("the containers are shown", model.dockerError)
            assertEquals(listOf("web-1"), model.dockerContainers.map { it.name })
        }

        withContext(main) { model.selectedServerId = b }
        assertTrue("another host does not show it", withContext(main) { model.dockerListErrors.isEmpty() })
    }

    /** What an image check found does not outlive an update of the stack that uses the image. */
    @Test
    fun anUpdateClearsTheMarkOfItsOwnImagesOnly() = withHosts { model, transport, a, _ ->
        transport.psOutput = listOf("web" to "nginx", "db" to "redis").joinToString("\n") { (stack, image) ->
            "docker\tc0ffee00000${stack.length}\t$stack-1\t$image\tUp 1 minute\t—\t$stack\t$stack\t/srv/$stack\tdocker-compose.yml\t2026-12-12"
        }
        withContext(main) { model.loadDocker() }
        waitWhileOnMain(main) { model.dockerLoading || model.dockerContainers.size < 2 }
        fun update(image: String) = ImageUpdates.Status("docker", image, "$image:latest", ImageUpdates.State.UPDATE)
        withContext(main) {
            // memcached has no container any more: an earlier update replaced it.
            model.imageUpdateReports[a] = ImageUpdates.Report(1L, listOf(update("nginx"), update("redis"), update("memcached")))
            model.dockerStackAction("web", "/srv/web", "docker-compose.yml", "restart", runtime = "docker", expectedServerId = a)
        }
        waitWhileOnMain(main) { transport.streamed.isEmpty() || model.actionStreamRunning || model.stackProfilesResolving }
        withContext(main) {
            assertEquals("a restart fetches nothing", 3, model.imageUpdateReports.getValue(a).updates.size)
            model.dockerStackAction("web", "/srv/web", "docker-compose.yml", "update", runtime = "docker", expectedServerId = a)
        }
        waitWhileOnMain(main) { !model.imageUpdateReports.getValue(a).outdated }
        withContext(main) {
            val report = model.imageUpdateReports.getValue(a)
            assertEquals(listOf("redis:latest"), ImageUpdates.names(report))
            assertEquals("an update or a pull ran since the last check", report.statusOf("docker", "nginx:latest")?.reason)
        }
    }

    @Test
    fun picksAndOpenStacksStayWithTheirHost() = withHosts { model, _, a, b ->
        withContext(main) {
            model.volumeSelection.toggleSelecting(a)
            model.volumeSelection.toggle(a, "docker:data")
            model.expandedStacks.toggle(a, "docker:web")

            model.selectedServerId = b
            assertFalse(model.volumeSelection.isSelecting(b))
            assertFalse(model.volumeSelection.isPicked(b, "docker:data"))
            assertFalse(model.expandedStacks.isPicked(b, "docker:web"))

            model.selectedServerId = a
            assertTrue(model.volumeSelection.isSelecting(a))
            assertEquals(setOf("docker:data"), model.volumeSelection.picked(a))
            assertTrue(model.expandedStacks.isPicked(a, "docker:web"))
        }
    }

    @Test
    fun aDeletedHostKeepsNothingPicked() = withHosts { model, _, a, _ ->
        withContext(main) {
            model.imageSelection.toggleSelecting(a)
            model.imageSelection.toggle(a, "docker:sha256:1")
            model.deleteServer(model.servers.value.single { it.id == a })
        }
        waitWhileOnMain(main) { model.servers.value.any { it.id == a } }
        waitWhileOnMain(main) { model.imageSelection.isSelecting(a) }
        assertTrue(model.imageSelection.picked(a).isEmpty())
    }

    @Test
    fun aBulkRemovalIsOneCommandOnTheHostItWasConfirmedFor() = withHosts { model, transport, a, b ->
        val hostA = model.servers.value.single { it.id == a }
        transport.imageUsers = "${RemoteCommands.IMAGE_LEFT_MARK}0\n\n${RemoteCommands.IMAGE_LEFT_MARK}1\n"
        withContext(main) {
            model.volumeSelection.toggleSelecting(a)
            model.volumeSelection.toggle(a, "docker:data")
            // The user confirmed on a, then switched to b before the batch ran.
            model.selectedServerId = b
            model.removeDockerVolumes(listOf(dataVolume, dataVolume.copy(name = "db", runtime = "podman")), hostA)
        }
        withTimeout(5_000) { while (transport.streamed.isEmpty()) delay(10) }

        // One action per volume cancelled each other; all but the last could be dropped unrun.
        assertEquals(
            listOf("a.invalid" to "${RemoteCommands.dockerVolumeRemove("data", "docker")}; ${RemoteCommands.dockerVolumeRemove("db", "podman")}"),
            transport.streamed.toList(),
        )
        assertFalse("a's batch has run, so its multi-select ends", model.volumeSelection.isSelecting(a))
    }

    /** `podman volume rm --force` removes the containers that use the volume, then the volume. */
    @Test
    fun noVolumeRemovalIsForced() = withHosts { model, transport, a, _ ->
        val hostA = model.servers.value.single { it.id == a }
        transport.imageUsers = "${RemoteCommands.IMAGE_LEFT_MARK}0\n\n${RemoteCommands.IMAGE_LEFT_MARK}1\n"
        withContext(main) { model.removeDockerVolumes(listOf(dataVolume, dataVolume.copy(name = "db", runtime = "podman")), hostA) }
        withTimeout(5_000) { while (transport.streamed.isEmpty()) delay(10) }
        val sent = transport.streamed.single().second
        assertTrue(sent, "docker volume rm 'data'" in sent && "podman volume rm 'db'" in sent)
        assertFalse(sent, "-f" in sent)
    }

    /** Cancel used to close the dialog over a running destroy, and its failure was then never shown. */
    @Test
    fun aDestroyThatFailsAfterItsDialogWasClosedStillSaysSo() = withHosts { model, transport, a, _ ->
        val repository = AppRepository(AppDatabase.getDatabase(ApplicationProvider.getApplicationContext<Application>()))
        val id = repository.insertTerraformConfig(
            TerraformConfigEntity(name = "t", controlHostId = a, mainTf = "", variablesTf = "", createdAt = 1, updatedAt = 1),
        ).toInt()
        val config = checkNotNull(repository.getTerraformConfig(id))
        transport.pwdHome = "/home/fixture"
        transport.destroyOutput = "Error: fixture refused\nOMNITERM_RC=1\n"
        val gate = CompletableDeferred<Unit>()
        transport.streamGate = gate
        withContext(main) {
            model.beginTerraformDelete(config)
            model.confirmTerraformDestroy()
        }
        withTimeout(10_000) { transport.streamStarted.await() }
        withContext(main) { model.cancelTerraformDelete() }
        gate.complete(Unit)
        waitWhileOnMain(main, 10_000) { model.automationBusy }

        assertTrue("the config is kept", repository.getTerraformConfig(id) != null)
        assertTrue("the failure is shown", clearsOnMainWithin(main, 5_000) { model.terraformDeleteError == null })
        assertTrue(model.terraformDeleteError, "fixture refused" in model.terraformDeleteError.orEmpty())
        assertEquals("the dialog is open again with the reason", id, model.pendingTerraformDelete?.id)
        withContext(main) { model.cancelTerraformDelete() }
        assertEquals(null, model.pendingTerraformDelete)
    }

    /** A destroy can take minutes: it must not hold up the deletion of any other config. */
    @Test
    fun anotherConfigCanBeDeletedWhileOneIsBeingDestroyed() = withHosts { model, transport, a, _ ->
        val repository = AppRepository(AppDatabase.getDatabase(ApplicationProvider.getApplicationContext<Application>()))
        val (slow, other) = listOf("slow", "other").map { name ->
            val id = repository.insertTerraformConfig(TerraformConfigEntity(name = name, controlHostId = a, mainTf = "", variablesTf = "", createdAt = 1, updatedAt = 1)).toInt()
            checkNotNull(repository.getTerraformConfig(id))
        }
        transport.pwdHome = "/home/fixture"
        transport.destroyOutput = "Destroy complete!\nOMNITERM_RC=0\n"
        val gate = CompletableDeferred<Unit>()
        transport.streamGate = gate
        withContext(main) {
            model.beginTerraformDelete(slow)
            model.confirmTerraformDestroy()
        }
        withTimeout(10_000) { transport.streamStarted.await() }
        withContext(main) {
            model.cancelTerraformDelete()
            model.beginTerraformDelete(other)
            model.confirmTerraformDelete()
        }
        withTimeout(5_000) { while (repository.getTerraformConfig(other.id) != null) delay(10) }
        assertEquals("the first is still being destroyed", slow.id, withContext(main) { model.destroyingTerraformId })
        gate.complete(Unit)
        withTimeout(10_000) { while (repository.getTerraformConfig(slow.id) != null) delay(10) }
    }

    /** A failed Forget used to hide the row, which came back at the next refresh. */
    @Test
    fun aStackThatCouldNotBeForgottenStaysListedAndSaysWhy() = withHosts { model, transport, a, _ ->
        val db = AppDatabase.getDatabase(ApplicationProvider.getApplicationContext<Application>())
        val repository = AppRepository(db)
        transport.psOutput = "docker\tc0ffee000001\tweb-1\tnginx\tUp 1 minute\t—\tweb\tweb\t/srv/web\tdocker-compose.yml\t2026-12-12"
        repository.upsertStacks(
            listOf(StackRegistryEntity(serverId = a, runtime = "docker", project = "gone", workingDir = "/srv/gone", configFiles = "docker-compose.yml", lastSeenAt = 1L)),
        )
        withContext(main) { model.loadDocker() }
        waitWhileOnMain(main, 10_000) { model.dockerLoading || model.downedStacks.none { it.project == "gone" } }
        val stack = withContext(main) { model.downedStacks.single { it.project == "gone" } }
        withContext(Dispatchers.IO) {
            db.openHelper.writableDatabase.execSQL("CREATE TRIGGER reject_forget BEFORE DELETE ON stack_registry BEGIN SELECT RAISE(ABORT, 'fixture disk full'); END")
        }
        try {
            withContext(main) { model.forgetDownedStack(stack) }
            waitWhileOnMain(main) { model.downedStacks.any { it.id == stack.id } && "fixture disk full" !in model.actionStreamOutput }
            assertTrue("still in the database, so still listed", withContext(main) { model.downedStacks.any { it.id == stack.id } })
        } finally {
            withContext(Dispatchers.IO) { db.openHelper.writableDatabase.execSQL("DROP TRIGGER IF EXISTS reject_forget") }
        }
        withContext(main) { model.forgetDownedStack(stack) }
        waitWhileOnMain(main) { model.downedStacks.any { it.id == stack.id } }
    }

    @Test
    fun aVolumeAContainerUsesIsKeptAndNamesItsContainers() = withHosts { model, transport, a, _ ->
        val hostA = model.servers.value.single { it.id == a }
        val db = dataVolume.copy(name = "db", runtime = "podman")
        transport.imageUsers = "${RemoteCommands.IMAGE_LEFT_MARK}0\n\n${RemoteCommands.IMAGE_LEFT_MARK}1\npostgres (Exited (0) 2 days ago)\nbackup (Up 3 hours)\n"
        withContext(main) { model.removeDockerVolumes(listOf(dataVolume, db), hostA) }
        waitWhileOnMain(main) { model.volumesInUse == null }

        assertEquals(listOf("db" to listOf("postgres (Exited (0) 2 days ago)", "backup (Up 3 hours)")), model.volumesInUse?.users)
        assertEquals(a, model.volumesInUse?.server?.id)
        assertTrue("nothing was removed: ${transport.streamed}", transport.streamed.isEmpty())
    }

    /** Listed as in use, but the host names no container: still not removed, and the list is read again. */
    @Test
    fun aVolumeListedAsInUseIsNeverRemoved() = withHosts { model, transport, a, _ ->
        val hostA = model.servers.value.single { it.id == a }
        transport.imageUsers = "${RemoteCommands.IMAGE_LEFT_MARK}0\n\n"
        withContext(main) { model.removeDockerVolumes(listOf(dataVolume.copy(inUse = true)), hostA, knownInUse = true) }
        waitWhileOnMain(main) { model.volumesInUse == null }

        assertEquals(null, model.volumesInUse?.users)
        assertTrue("nothing was removed: ${transport.streamed}", transport.streamed.isEmpty())
        withTimeout(5_000) { while (RemoteCommands.DOCKER_VOLUMES !in transport.execs) delay(10) }
    }

    /** A host that cannot say who uses a volume must not make every clean-up impossible: the runtime refuses for itself. */
    @Test
    fun anUnusedVolumeCanBeRemovedWhenTheHostCannotNameUsers() = withHosts { model, transport, a, _ ->
        val hostA = model.servers.value.single { it.id == a }
        transport.imageUsers = ""
        withContext(main) {
            model.removeDockerVolumes(listOf(dataVolume), hostA)
            // A second tap before the host answered must not start a second removal over the first.
            model.removeDockerVolumes(listOf(dataVolume), hostA)
            assertTrue("the Remove buttons wait for the answer", model.volumeUsersAsked)
        }
        withTimeout(5_000) { while (transport.streamed.isEmpty()) delay(10) }
        assertFalse(model.volumeUsersAsked)
        waitWhileOnMain(main) { model.actionStreamRunning }
        assertEquals(listOf(RemoteCommands.dockerVolumeRemove("data", "docker")), transport.streamed.map { it.second })
        assertEquals(null, model.volumesInUse)
    }

    @Test
    fun aBulkImageRemovalNamesEveryPickedImage() = withHosts { model, transport, a, _ ->
        val images = listOf("sha256:1" to "latest", "sha256:2" to "stable").map { (id, tag) ->
            SimDockerImage(id = id, repository = "nginx", tag = tag, size = "", created = "", runtime = "podman")
        }
        withContext(main) { model.removeDockerImages(images, model.servers.value.single { it.id == a }) }
        withTimeout(5_000) { while (transport.streamed.isEmpty()) delay(10) }
        assertEquals("podman rmi 'nginx:latest' 2>&1; podman rmi 'nginx:stable' 2>&1", transport.streamed.single().second)
    }

    /**
     * The owner's rule (2026-12-01): Remove on an Images row removes that tag only, and an image
     * goes with its last tag; an untagged row is removed by its ID. Never forced at first: v0.9.300
     * ran `rmi -f <image ID>`, which deleted every tag, and a container's image with them.
     */
    @Test
    fun aRowRemovesItsOwnTagAndAnUntaggedRowItsImage() = withHosts { model, transport, a, _ ->
        val oneImage = SimDockerImage(id = "38ed9b1a652d", repository = "ot/app", tag = "one", size = "", created = "")
        val rows = listOf(oneImage, oneImage.copy(tag = "two"), SimDockerImage(id = "e4a62ba8eb89", repository = "<none>", tag = "<none>", size = "", created = ""))
        withContext(main) { model.removeDockerImages(listOf(rows[0]), model.servers.value.single { it.id == a }) }
        withTimeout(5_000) { while (transport.streamed.isEmpty()) delay(10) }
        assertEquals("docker rmi 'ot/app:one' 2>&1", transport.streamed.last().second)

        withContext(main) { model.removeDockerImages(rows, model.servers.value.single { it.id == a }) }
        withTimeout(5_000) { while (transport.streamed.size < 2) delay(10) }
        assertEquals(
            "docker rmi 'ot/app:one' 2>&1; docker rmi 'ot/app:two' 2>&1; docker rmi 'e4a62ba8eb89' 2>&1",
            transport.streamed.last().second,
        )
    }

    /** A removal a container blocks is refused; the app names the containers, and forces only when asked again. */
    @Test
    fun anImageAContainerUsesIsForcedOnlyAfterNamingTheContainers() = withHosts { model, transport, a, _ ->
        val hostA = model.servers.value.single { it.id == a }
        val used = SimDockerImage(id = "38ed9b1a652d", repository = "ot/app", tag = "one", size = "", created = "", runtime = "podman")
        val free = used.copy(tag = "two")
        // The runtime refused ot/app:one (a container uses it) and removed ot/app:two.
        transport.imageUsers = "${RemoteCommands.IMAGE_LEFT_MARK}0\nweb (exited)\nworker (running)\n"
        withContext(main) { model.removeDockerImages(listOf(used, free), hostA) }
        waitWhileOnMain(main) { model.imagesInUse == null }

        val refused = checkNotNull(model.imagesInUse)
        assertEquals(listOf(used), refused.images)
        assertEquals(listOf("web (exited)", "worker (running)"), refused.containers)
        assertEquals(a, refused.server.id)
        assertEquals("nothing forced before the second answer", listOf("podman rmi 'ot/app:one' 2>&1; podman rmi 'ot/app:two' 2>&1"), transport.streamed.map { it.second })

        withContext(main) { model.removeDockerImages(refused.images, refused.server, force = true) }
        withTimeout(5_000) { while (transport.streamed.size < 2) delay(10) }
        assertEquals("podman rmi -f 'ot/app:one' 2>&1", transport.streamed.last().second)
    }

    @Test
    fun aContainerShellOpensOnTheContainersHostEvenAfterARename() = withHosts { model, _, a, b ->
        val repository = AppRepository(AppDatabase.getDatabase(ApplicationProvider.getApplicationContext<Application>()))
        val container = SimContainer(
            id = "c0ffee000001", name = "web", image = "nginx", ports = "—", status = "running",
            group = "standalone", serverId = a,
        )
        // Matched by name, a renamed host no longer matched and the shell opened on the selected one.
        repository.updateServer(checkNotNull(repository.getServerById(a)).copy(name = "a renamed"))
        waitWhileOnMain(main) { model.servers.value.none { it.name == "a renamed" } }
        withContext(main) {
            model.selectedServerId = b
            model.dockerExecIntoContainer(container)
        }
        assertEquals(a, model.selectedServerId)
    }

    /**
     * N1: Edit in Builder reads a's compose file, but the user switches to b while the read is
     * still in flight. The read must run on a (captured at the tap) and the delayed seeding must
     * not land on b — nor under a: the tap was overtaken by the switch, so nothing is seeded.
     */
    @Test
    fun editingAStackAfterSwitchingHostsDoesNotSeedTheBuilder() = withHosts { model, transport, a, b ->
        transport.composeReadOutput = "services:\n  web:\n    image: nginx\n"
        transport.composeReadGate = CompletableDeferred()
        val read = withContext(main) {
            CoroutineScope(main).async { model.readComposeFile("/srv/web/docker-compose.yml", expectedServerId = a) }
        }
        withTimeout(5_000) { transport.composeReadStarted.await() }
        withContext(main) { model.selectedServerId = b }
        transport.composeReadGate?.complete(Unit)
        val yaml = withTimeout(5_000) { read.await() }
        assertEquals(transport.composeReadOutput, yaml)
        assertEquals(listOf("a.invalid" to RemoteCommands.composeRead("/srv/web/docker-compose.yml")), transport.streamed.toList())

        val seeded = withContext(main) {
            model.beginComposeDraft(
                ComposeStackDraft(projectName = "web", composeFilePath = "/srv/web/docker-compose.yml"),
                expectedServerId = a,
            )
        }
        assertFalse("seeding for a after switching to b is refused", seeded)
        assertEquals("no draft is seeded on b", null, model.activeComposeDraft)
        withContext(main) { model.selectedServerId = a }
        assertEquals("and none under a either — the edit was abandoned by the switch", null, model.activeComposeDraft)

        // Positive control: the same seed while a is still selected lands, as before.
        val draft = ComposeStackDraft(projectName = "web", composeFilePath = "/srv/web/docker-compose.yml")
        assertTrue(withContext(main) { model.beginComposeDraft(draft, expectedServerId = a) })
        assertEquals(draft, model.activeComposeDraft)
    }

    /** N2: a shell tap with no container behind it used to do nothing at all, silently. */
    @Test
    fun aContainerShellWithNoContainerSaysSo() = withHosts { model, transport, _, _ ->
        withContext(main) { model.openDockerExecShell("", "docker") }
        assertTrue(model.actionStreamOutput, model.actionStreamOutput.contains("no container"))
        assertTrue(transport.openShellHosts.isEmpty())
    }

    /**
     * N2: with a live session on b focused, a Shell tap on a's container must open an a-bound
     * session (selected host switches to a, `docker exec` runs there) — never type the exec
     * command into b's focused terminal.
     */
    @Test
    fun aContainerShellForAOpensOnAWhileBIsFocused() = withHosts { model, transport, a, b ->
        withContext(main) { model.connectTerminalTo(b) }
        waitWhileOnMain(main) { "b.invalid" !in transport.openShellHosts }
        waitWhileOnMain(main) { model.isTerminalConnecting }
        withContext(main) { model.openDockerExecShell("c0ffee000001", "docker", expectedServerId = a) }
        // Await the asserted state itself, on main: openShellHosts flips when the transport
        // opens the shell, which is before connectTerminal registers the session on the main
        // dispatcher (activeSessions.add) — polling the transport list from this thread once
        // raced ahead of that registration under full-suite load and failed on a session that
        // landed a moment later.
        waitWhileOnMain(main) { model.activeSessions.none { it.serverId == a } }
        assertEquals(a, model.selectedServerId)
        assertTrue(model.activeSessions.any { it.serverId == a })
    }

    /** N12: container logs/follow/stats rows belong to host a; after a switch to b they refuse. */
    @Test
    fun containerLogsRefuseAfterAHostSwitch() = withHosts { model, transport, a, b ->
        withContext(main) {
            model.selectedServerId = b
            model.dockerContainerLogs("c0ffee000001", "web", "docker", expectedServerId = a)
            model.dockerContainerFollowLogs("c0ffee000001", "web", "docker", expectedServerId = a)
            model.dockerContainerStats("c0ffee000001", "web", "docker", expectedServerId = a)
        }
        delay(300)
        assertTrue("nothing streamed to either host", transport.streamed.isEmpty())
        assertTrue(model.actionStreamOutput, model.actionStreamOutput.contains("Action skipped"))
    }

    /**
     * IN-5: a container's Stats runs one sample in the action panel, and closing the panel stops
     * the command on the host instead of leaving it running.
     */
    @Test
    fun closingThePanelStopsTheContainerStatsCommand() = withHosts { model, transport, a, _ ->
        val gate = CompletableDeferred<Unit>()
        transport.streamGate = gate
        withContext(main) { model.dockerContainerStats("c0ffee000001", "web", "docker", expectedServerId = a) }
        withTimeout(5_000) { while (!transport.streamStarted.isCompleted) delay(10) }
        assertTrue(model.actionStreamRunning)
        val command = transport.streamed.single().second
        assertTrue(command, command.startsWith("docker stats --no-stream"))
        withContext(main) { model.closeActionStream() }
        withTimeout(5_000) { transport.streamCancelled.await() }
        assertFalse("the panel is closed", model.actionStreamRunning)
        assertEquals("", model.actionStreamOutput)
    }

    /** IN-6: the network rows show at once, their inspect fills them, and a failed inspect leaves the plain list. */
    @Test
    fun networkRowsShowBeforeTheirInspectAndSurviveItsFailure() = withHosts { model, transport, _, _ ->
        transport.networks = "docker\tnet1234567890\tbridge\tbridge\n"
        transport.networkInspect = "netinspect\tdocker\tbridge\t1\t172.17.0.0/16\t172.17.0.1\n"
        val gate = CompletableDeferred<Unit>()
        transport.networkInspectGate = gate
        withContext(main) { model.loadDocker() }
        waitWhileOnMain(main, 10_000) { transport.networkInspects.get() == 0 }
        withContext(main) {
            assertEquals("listed while the inspect still runs", listOf("bridge"), model.dockerNetworks.map { it.name })
            assertEquals("", model.dockerNetworks.single().subnet)
            assertNull("not known yet, so not zero", model.dockerNetworks.single().containerCount)
            assertFalse("the inspect does not hold the spinner", model.dockerLoading)
        }
        gate.complete(Unit)
        waitWhileOnMain(main, 10_000) { model.dockerNetworks.single().subnet != "172.17.0.0/16" }
        withContext(main) {
            assertEquals("172.17.0.1", model.dockerNetworks.single().gateway)
            assertEquals(1, model.dockerNetworks.single().containerCount)
        }

        // The next inspect fails: what the last one said is dropped, the network stays listed.
        transport.networkInspect = "SSH Error: connection lost"
        withContext(main) { model.loadDocker() }
        waitWhileOnMain(main, 10_000) { model.dockerNetworks.singleOrNull()?.subnet != "" }
        withContext(main) {
            assertEquals(listOf("bridge"), model.dockerNetworks.map { it.name })
            assertNull(model.dockerNetworks.single().containerCount)
        }
    }

    /** An inspect still running when the host is switched, or the lists are read again, writes nothing. */
    @Test
    fun anOldNetworkInspectWritesNothing() = withHosts { model, transport, a, b ->
        transport.networks = "docker\tnet1234567890\tbridge\tbridge\n"
        transport.networkInspect = "netinspect\tdocker\tbridge\t1\t10.1.0.0/16\t10.1.0.1\n"
        val old = CompletableDeferred<Unit>()
        transport.networkInspectGate = old
        withContext(main) { model.loadDocker() }
        waitWhileOnMain(main, 10_000) { transport.networkInspects.get() == 0 }

        // Read again: the first inspect is stopped, and only the second one's answer is shown.
        transport.networkInspectGate = null
        transport.networkInspect = "netinspect\tdocker\tbridge\t2\t10.2.0.0/16\t10.2.0.1\n"
        withContext(main) { model.loadDocker() }
        waitWhileOnMain(main, 10_000) { model.dockerNetworks.singleOrNull()?.subnet != "10.2.0.0/16" }
        waitWhileOnMain(main, 10_000) { transport.networkInspectsStopped.get() < 1 }

        // Switch away during an inspect: it is stopped and the new host's list stays empty.
        val away = CompletableDeferred<Unit>()
        transport.networkInspectGate = away
        withContext(main) { model.loadDocker() }
        waitWhileOnMain(main, 10_000) { transport.networkInspects.get() < 3 }
        withContext(main) { model.selectedServerId = b }
        waitWhileOnMain(main, 10_000) { transport.networkInspectsStopped.get() < 2 }
        old.complete(Unit)
        away.complete(Unit)
        withContext(main) { assertEquals(emptyList<Any>(), model.dockerNetworks) }
        withContext(main) { model.selectedServerId = a }
        withContext(main) { assertEquals("nor when the first host is opened again", emptyList<Any>(), model.dockerNetworks) }
    }

    /** No network listed, or a listing that failed: there is nothing to inspect, so nothing is asked. */
    @Test
    fun withoutAListedNetworkNothingIsInspected() = withHosts { model, transport, _, _ ->
        for (answer in listOf("", "SSH Error: connection lost")) {
            transport.networks = answer
            withContext(main) { model.loadDocker() }
            waitWhileOnMain(main, 10_000) { model.dockerLoading }
        }
        assertEquals(0, transport.networkInspects.get())
    }

    /**
     * Every mutating container action carries the host its list belongs to: after a switch to b,
     * an action confirmed for a's list must refuse — with the panel's skipped message — and stream
     * nothing to either host. The same prune aimed at the selected host still runs there.
     */
    @Test
    fun mutatingActionsRefuseAfterAHostSwitch() = withHosts { model, transport, a, b ->
        withContext(main) {
            model.selectedServerId = b
            model.dockerNetworkAction("net1", "remove", "docker", expectedServerId = a)
            model.dockerPruneImages(expectedServerId = a)
            model.dockerPruneVolumes(expectedServerId = a)
            model.dockerPruneNetworks(expectedServerId = a)
            model.dockerStackAction("web", "/srv/web", "docker-compose.yml", "down", runtime = "docker", expectedServerId = a)
            model.dockerStackServiceAction("web", "/srv/web", "docker-compose.yml", "svc", "scale", replicas = 2, runtime = "docker", expectedServerId = a)
            model.dockerStackServiceAction("web", "/srv/web", "docker-compose.yml", "svc", "serviceStop", runtime = "docker", expectedServerId = a)
        }
        assertTrue("nothing streamed to either host", transport.streamed.isEmpty())
        assertTrue(model.actionStreamOutput, model.actionStreamOutput.contains("Action skipped"))

        withContext(main) {
            model.selectedServerId = a
            model.dockerPruneImages(expectedServerId = a)
        }
        withTimeout(5_000) { while (transport.streamed.isEmpty()) delay(10) }
        assertEquals("a.invalid", transport.streamed.single().first)
        assertTrue(transport.streamed.single().second, "image prune" in transport.streamed.single().second)
    }

    /**
     * U4-2 (owner decision): deleting a Terraform config never auto-deletes its remote state.
     * The plain delete keeps the state dir on the control host untouched — no `rm`, no destroy,
     * not even a `pwd` to find it — and only the local row goes. The real resources keep
     * running either way; the dialog says so and offers Destroy first as the explicit choice.
     */
    @Test
    fun terraformDeleteKeepsStateOnHostAndIssuesNoRemoteDelete() = withHosts { model, transport, a, _ ->
        val repository = AppRepository(AppDatabase.getDatabase(ApplicationProvider.getApplicationContext<Application>()))
        val id = repository.insertTerraformConfig(
            TerraformConfigEntity(name = "t", controlHostId = a, mainTf = "", variablesTf = "", createdAt = 1, updatedAt = 1),
        ).toInt()
        val config = checkNotNull(repository.getTerraformConfig(id))
        // The fake answers `pwd` with "" by default; the keep-state delete must not care.
        model.deleteTerraformConfig(config)
        assertTrue("the row goes", repository.getTerraformConfig(id) == null)
        assertTrue(
            "no remote side effect at all: ${transport.execs}",
            transport.execs.none { "rm -rf" in it || "terraform destroy" in it || "pwd" == it },
        )
    }

    /**
     * U4-2: Destroy first runs `terraform destroy` in the config's state dir and deletes the
     * row only after it succeeds; the state dir itself is still never `rm`-ed. A failed
     * destroy keeps the row, so the user can retry or fall back to Keep state on host. The
     * destroy is a streamed run (no 120 s exec cut-off, its output shown), never a plain exec.
     */
    @Test
    fun terraformDestroyFirstRunsDestroyAndOnlyThenDeletesTheRow() = withHosts { model, transport, a, _ ->
        val repository = AppRepository(AppDatabase.getDatabase(ApplicationProvider.getApplicationContext<Application>()))
        val id = repository.insertTerraformConfig(
            TerraformConfigEntity(name = "t", controlHostId = a, mainTf = "", variablesTf = "", createdAt = 1, updatedAt = 1),
        ).toInt()
        val config = checkNotNull(repository.getTerraformConfig(id))
        transport.pwdHome = "/home/fixture"
        transport.destroyOutput = "Destroy complete!\nOMNITERM_RC=0\n"
        withContext(main) { model.deleteTerraformConfig(config, destroyFirst = true) }
        assertTrue("the row goes after a successful destroy", repository.getTerraformConfig(id) == null)
        assertTrue(
            "destroy was streamed: ${transport.streamed}",
            transport.streamed.any { "terraform destroy -auto-approve" in it.second },
        )
        assertTrue("destroy is never a plain exec: ${transport.execs}", transport.execs.none { "terraform destroy" in it })
        assertTrue("the state dir was never rm-ed: ${transport.execs}", transport.execs.none { "rm -rf" in it })

        val secondId = repository.insertTerraformConfig(
            TerraformConfigEntity(name = "t2", controlHostId = a, mainTf = "", variablesTf = "", createdAt = 1, updatedAt = 1),
        ).toInt()
        val second = checkNotNull(repository.getTerraformConfig(secondId))
        transport.destroyOutput = "Error: destroy failed\nOMNITERM_RC=1\n"
        var refused = false
        try {
            withContext(main) { model.deleteTerraformConfig(second, destroyFirst = true) }
        } catch (e: IllegalStateException) {
            refused = true
        }
        assertTrue("a failed destroy refuses loudly", refused)
        assertTrue("the row survives for a retry or Keep state", repository.getTerraformConfig(secondId) != null)
    }

    /**
     * U4-2: Destroy first takes the one-run-at-a-time lock like Plan and Apply. While another
     * run holds it, destroy-first refuses, keeps the row, and sends no destroy at all.
     */
    @Test
    fun destroyFirstRefusesWhileAnotherRunHoldsTheLock() = withHosts { model, transport, a, _ ->
        val repository = AppRepository(AppDatabase.getDatabase(ApplicationProvider.getApplicationContext<Application>()))
        val planId = repository.insertTerraformConfig(
            TerraformConfigEntity(name = "p", controlHostId = a, mainTf = "terraform {}\n", variablesTf = "", createdAt = 1, updatedAt = 1),
        ).toInt()
        val doomedId = repository.insertTerraformConfig(
            TerraformConfigEntity(name = "d", controlHostId = a, mainTf = "", variablesTf = "", createdAt = 1, updatedAt = 1),
        ).toInt()
        val doomed = checkNotNull(repository.getTerraformConfig(doomedId))
        transport.pwdHome = "/home/fixture"
        transport.destroyOutput = "Destroy complete!\nOMNITERM_RC=0\n"
        transport.terraformInitGate = CompletableDeferred()

        withContext(main) { model.runTerraformPlanNow(planId) }
        withTimeout(10_000) { transport.terraformInitStarted.await() }
        try {
            var refused: String? = null
            try {
                withContext(main) { model.deleteTerraformConfig(doomed, destroyFirst = true) }
            } catch (e: IllegalStateException) {
                refused = e.message
            }
            assertTrue("destroy-first refuses while the Plan runs", refused != null)
            assertTrue("the row stays", repository.getTerraformConfig(doomedId) != null)
            assertTrue(
                "no destroy was sent: ${transport.execs} ${transport.streamed}",
                transport.execs.none { "terraform destroy" in it } &&
                    transport.streamed.none { "terraform destroy" in it.second },
            )
        } finally {
            transport.terraformInitGate?.complete(Unit)
            waitWhileOnMain(main, 10_000) { model.automationBusy }
        }
    }

    /**
     * U4-2: a Terraform run never sweeps another config's state dir on its control host.
     * Moving a config to a new control host used to leave its old dir to be `rm -rf`-ed by the
     * next run on the old host, although the editor said the old state stays. Now no run on
     * the control host issues the stale-dir sweep at all.
     */
    @Test
    fun aTerraformRunNeverSweepsAnotherConfigsStateDir() = withHosts { model, transport, a, _ ->
        val repository = AppRepository(AppDatabase.getDatabase(ApplicationProvider.getApplicationContext<Application>()))
        val configId = repository.insertTerraformConfig(
            TerraformConfigEntity(name = "t", controlHostId = a, mainTf = "terraform {}\n", variablesTf = "", createdAt = 1, updatedAt = 1),
        ).toInt()
        transport.pwdHome = "/home/fixture"
        transport.terraformInitGate = CompletableDeferred()

        withContext(main) { model.applyTerraformNow(configId) }
        withTimeout(10_000) { transport.terraformInitStarted.await() }
        transport.terraformInitGate?.complete(Unit)
        waitWhileOnMain(main, 10_000) { model.automationBusy }

        assertTrue(
            "no stale-dir sweep was issued: ${transport.execs}",
            transport.execs.none { "find" in it && ".omniterm-tf" in it },
        )
    }

    /**
     * U4-13: Apply applies the plan Plan saved, never a fresh re-plan. Plan writes its plan
     * to a file in the state dir; Apply sends `terraform apply <that file>` (no
     * `-auto-approve` re-plan) and refuses, sending no apply at all, when no saved plan
     * for the current config is there.
     */
    @Test
    fun applyAppliesTheSavedPlanAndRefusesWithoutOne() = withHosts { model, transport, a, _ ->
        val repository = AppRepository(AppDatabase.getDatabase(ApplicationProvider.getApplicationContext<Application>()))
        val configId = repository.insertTerraformConfig(
            TerraformConfigEntity(name = "t", controlHostId = a, mainTf = "terraform {}\n", variablesTf = "", createdAt = 1, updatedAt = 1),
        ).toInt()
        transport.pwdHome = "/home/fixture"
        transport.terraformInitGate = CompletableDeferred()

        suspend fun runUntilDone(start: () -> Unit) {
            val before = transport.streamed.size
            withContext(main) { start() }
            withTimeout(10_000) { while (transport.streamed.size <= before) delay(10) }
            transport.terraformInitGate?.complete(Unit)
            waitWhileOnMain(main, 10_000) { model.automationBusy }
        }

        runUntilDone { model.runTerraformPlanNow(configId) }
        val planCmd = transport.streamed.map { it.second }.single { "terraform plan" in it }
        assertTrue("plan saves its output to a plan file: $planCmd", "-out=" in planCmd && ".tfplan" in planCmd)
        // The plan file holds sensitive values in plain text: written private, and old ones
        // (from before an edit) removed first instead of piling up.
        val planAt = planCmd.indexOf("terraform plan")
        assertTrue("plan is written under umask 077: $planCmd", planCmd.indexOf("umask 077").let { it in 0 until planAt })
        assertTrue("old plans are removed before planning: $planCmd", planCmd.indexOf("rm -f omniterm-*.tfplan").let { it in 0 until planAt })
        val planFile = checkNotNull(Regex("omniterm-[0-9a-f]+\\.tfplan").find(planCmd.substring(planAt))).value

        transport.planFilePresent = true
        transport.applyOutput = "Apply complete!\nOMNITERM_RC=0\n"
        runUntilDone { model.applyTerraformNow(configId) }
        val applyCmds = transport.streamed.map { it.second }.filter { "terraform apply" in it }
        assertTrue(
            "apply applies the saved plan file, not a re-plan: $applyCmds",
            applyCmds.any { ".tfplan" in it && "-auto-approve" !in it },
        )
        assertTrue(
            "a successful apply removes the applied plan file: ${transport.execs}",
            transport.execs.any { it.startsWith("rm -f ") && planFile in it },
        )

        transport.planFilePresent = false
        val appliesBefore = transport.streamed.count { "terraform apply" in it.second }
        runUntilDone { model.applyTerraformNow(configId) }
        assertEquals(
            "no apply is sent without a saved plan",
            appliesBefore,
            transport.streamed.count { "terraform apply" in it.second },
        )
        val output = withContext(main) { model.automationOutput }
        assertTrue("the refusal is shown: $output", "No saved plan" in output)
    }

    /**
     * A deploy whose `OMNITERM_DEPLOY_OK` sentinel never arrives (lost with the connection)
     * is not a flat failure when the project is in fact running: the read-back finds it and
     * the outcome says so, unconfirmed. A real remote failure (non-zero exit) still reports
     * its own error text and never reaches the read-back.
     */
    @Test
    fun aDeployWhoseSentinelWasLostIsUnconfirmedWhenTheStackRuns() = withHosts { model, transport, a, _ ->
        transport.deployOutput = " Container web-1 Started"
        transport.psOutput = "docker\tc0ffee000001\tweb-1\tnginx\tUp 1 minute\t—\tweb\tweb\t/srv/web\tdocker-compose.yml\t2026-12-12"
        val deployed = CompletableDeferred<Pair<Boolean, String>>()
        model.deployWebFixture(a, deployed)
        val (ok, msg) = withTimeout(5_000) { deployed.await() }
        assertTrue(msg, ok)
        assertTrue(msg, msg.contains("unconfirmed"))
    }

    @Test
    fun aDeployTheRemoteRejectedStillReportsFailure() = withHosts { model, transport, a, _ ->
        transport.deployOutput = "SSH Error: command failed (1): VALIDATION FAILED — stack unchanged:"
        val deployed = CompletableDeferred<Pair<Boolean, String>>()
        model.deployWebFixture(a, deployed)
        val (ok, msg) = withTimeout(5_000) { deployed.await() }
        assertFalse(msg, ok)
        assertTrue(msg, msg.contains("VALIDATION FAILED"))
        assertFalse(msg, msg.contains("unconfirmed"))
    }

    /**
     * A stale-host tap while a mutating stream is running refuses WITHOUT cancelling it:
     * containerHostChanged used showActionMessage, which cancelled the running stream job
     * (and wiped its panel), so a stray tap on a stale list killed a long prune mid-flight.
     */
    @Test
    fun aStaleHostTapRefusesWithoutCancellingTheRunningStream() = withHosts { model, transport, a, b ->
        val gate = CompletableDeferred<Unit>()
        transport.streamGate = gate
        withContext(main) {
            model.selectedServerId = a
            model.dockerPruneImages(expectedServerId = a)
        }
        withTimeout(5_000) { while (!transport.streamStarted.isCompleted) delay(10) }
        assertTrue(model.actionStreamRunning)

        withContext(main) {
            model.selectedServerId = b
            model.dockerPruneImages(expectedServerId = a)
        }
        // The refusal neither cancels the stream nor writes into its output: it lands on the
        // notice channel (Toast), the panel output is exactly what the winner streamed (here
        // nothing yet), and the stale action never streamed.
        assertEquals(
            "Action skipped: the host changed. Refresh and retry.",
            model.actionStreamRefusalNotice,
        )
        assertEquals("winner's output untouched", "", model.actionStreamOutput)
        assertTrue("stream still running after the refusal", model.actionStreamRunning)
        assertEquals(1, transport.streamed.size)
        assertEquals(
            "Action skipped: the host changed. Refresh and retry.",
            model.consumeActionStreamRefusalNotice(),
        )
        assertEquals(null, model.actionStreamRefusalNotice)

        gate.complete(Unit)
        waitWhileOnMain(main, 10_000) { model.actionStreamRunning }
        assertEquals(1, transport.streamed.size)
        assertEquals("Done (no output)", model.actionStreamOutput)
    }

    /**
     * N1: a profiled stack's verbs resolve its profiles host-side once (cached per
     * host+runtime+project+files) and every verb then runs under them.
     */
    @Test
    fun stackVerbsResolveProfilesOnceAndPassThemToEveryVerb() = withHosts { model, transport, a, _ ->
        transport.profilesOutput = "media\n\ndebug\nmedia\n"
        withContext(main) {
            model.dockerStackAction("web", "/srv/web", "docker-compose.yml", "ps", runtime = "docker", expectedServerId = a)
        }
        withTimeout(5_000) { while (transport.streamed.isEmpty()) delay(10) }
        waitWhileOnMain(main, 10_000) { model.actionStreamRunning }
        val ps = transport.streamed.single()
        assertEquals("a.invalid", ps.first)
        assertTrue(ps.second, ps.second.contains("--profile 'media' --profile 'debug'"))
        assertTrue(ps.second, ps.second.contains("ps"))

        transport.streamed.clear()
        withContext(main) {
            model.dockerStackAction("web", "/srv/web", "docker-compose.yml", "logs", runtime = "docker", expectedServerId = a)
        }
        withTimeout(5_000) { while (transport.streamed.isEmpty()) delay(10) }
        waitWhileOnMain(main, 10_000) { model.actionStreamRunning }
        assertTrue(transport.streamed.single().second, transport.streamed.single().second.contains("--profile 'debug'"))
        // The first verb's completion reloads the container lists, which invalidates the
        // reload-scoped cache: the second verb re-resolves rather than trusting it.
        assertEquals("re-resolved after the reload between verbs", 2, transport.profileExecs.get())
    }

    /**
     * U4-1: a start verb (update/up) must not enable every profile the file declares.
     * Profiles are opt-in: a `[gpu]` variant service stays down unless the user asks for
     * that profile, so Update on a cpu/gpu-variant stack must carry no `--profile` at all
     * (none are chosen by default), and must not even resolve them host-side.
     */
    @Test
    fun updateAndUpDoNotEnableEveryDeclaredProfile() = withHosts { model, transport, a, _ ->
        transport.profilesOutput = "cpu\ngpu\n"
        for (action in listOf("update", "up")) {
            transport.streamed.clear()
            withContext(main) {
                model.dockerStackAction("web", "/srv/web", "docker-compose.yml", action, runtime = "docker", expectedServerId = a)
            }
            withTimeout(5_000) { while (transport.streamed.isEmpty()) delay(10) }
            waitWhileOnMain(main, 10_000) { model.actionStreamRunning }
            val cmd = transport.streamed.single().second
            assertTrue("$action ran: $cmd", !cmd.contains("--profile"))
        }
        assertEquals("a start verb never resolves the declared profiles", 0, transport.profileExecs.get())
    }

    /**
     * N2 (DOWN): the dialog target binds its host at open. Switching hosts mid-dialog and
     * confirming refuses — nothing streams to the new host, and the refusal is said.
     */
    @Test
    fun downDialogBoundToItsHostRefusesAfterAHostSwitch() = withHosts { model, transport, a, b ->
        withContext(main) {
            model.beginStackDown("web", "/srv/web", "docker-compose.yml", "docker", a)
            model.selectedServerId = b
            model.confirmStackDown(removeOrphans = false)
        }
        delay(300)
        assertTrue("nothing streamed to either host", transport.streamed.isEmpty())
        assertTrue(
            model.actionStreamOutput + (model.actionStreamRefusalNotice ?: ""),
            model.actionStreamOutput.contains("Action skipped") || model.actionStreamRefusalNotice != null,
        )

        // Positive control: bound and confirmed on the same host, the down runs there.
        withContext(main) {
            model.selectedServerId = a
            model.beginStackDown("web", "/srv/web", "docker-compose.yml", "docker", a)
            model.confirmStackDown(removeOrphans = false)
        }
        withTimeout(5_000) { while (transport.streamed.isEmpty()) delay(10) }
        assertEquals("a.invalid", transport.streamed.single().first)
        assertTrue(transport.streamed.single().second, transport.streamed.single().second.contains("down"))
    }

    /**
     * N2 (kube Scale): the dialog binds serverId+kubeKey at open. A host switch mid-dialog —
     * confirmed for the captured host, or recomposed under the new one — refuses with a
     * notice, and the fake transport receives nothing on the new host.
     */
    @Test
    fun kubeScaleBoundToItsHostAndKeyRefusesAfterAHostSwitch() = withHosts { model, transport, a, b ->
        val deployment = KubeDeployment(
            namespace = "shop", name = "web", desired = 2, ready = 2, upToDate = 2, available = 2,
            images = emptyList(), createdAt = null,
        )
        withContext(main) {
            model.kubeSnapshots[model.kubeKey(a)] = KubeSnapshot(
                setup = KubeSetup(kubectl = "", kubeconfig = null, contexts = emptyList(), currentContext = null, defaultNamespace = null),
                context = null,
                deployments = listOf(deployment),
            )
            model.kubeSnapshots[model.kubeKey(b)] = KubeSnapshot(
                setup = KubeSetup(kubectl = "", kubeconfig = null, contexts = emptyList(), currentContext = null, defaultNamespace = null),
                context = null,
                deployments = listOf(deployment),
            )
        }
        val keyA = model.kubeKey(a)

        // Captured host, selected host moved on: refuses, notice channel, nothing streamed.
        withContext(main) {
            model.selectedServerId = b
            model.kubeScale(a, deployment, 3, expectedServerId = a, expectedKubeKey = keyA)
        }
        assertTrue("nothing streamed", transport.streamed.isEmpty())
        // No stream is running, so the refusal is the panel's static message (the notice
        // channel carries it only over a running stream).
        assertTrue(
            "refusal said: output=${model.actionStreamOutput} notice=${model.actionStreamRefusalNotice}",
            model.actionStreamOutput.contains("changed") || model.actionStreamRefusalNotice?.contains("changed") == true,
        )
        model.consumeActionStreamRefusalNotice()

        // Recomposed under the new host (the old dialog bug): serverId/key mismatch refuses too.
        withContext(main) {
            model.kubeScale(b, deployment, 3, expectedServerId = a, expectedKubeKey = keyA)
        }
        assertTrue("nothing streamed to b", transport.streamed.isEmpty())

        // Positive control: bound values still current, the scale runs on its host.
        withContext(main) {
            model.selectedServerId = a
            model.kubeScale(a, deployment, 3, expectedServerId = a, expectedKubeKey = keyA)
        }
        withTimeout(5_000) { while (transport.streamed.isEmpty()) delay(10) }
        assertEquals("a.invalid", transport.streamed.single().first)
        assertTrue(transport.streamed.single().second, transport.streamed.single().second.contains("web"))
    }

    /**
     * U4-9: the other confirms (Delete pod, Restart, Cordon) bind their host+cluster key at
     * open, exactly as Scale does. A host/source switch meanwhile refuses with a notice and
     * streams nothing; bound values still current run on their host.
     */
    @Test
    fun kubeDeleteRestartAndCordonBoundToTheirHostAndKeyRefuseAfterAChange() = withHosts { model, transport, a, b ->
        val snapshot = KubeSnapshot(
            setup = KubeSetup(kubectl = "", kubeconfig = null, contexts = emptyList(), currentContext = null, defaultNamespace = null),
            context = null,
        )
        withContext(main) {
            model.kubeSnapshots[model.kubeKey(a)] = snapshot
            model.kubeSnapshots[model.kubeKey(b)] = snapshot
        }
        val keyA = model.kubeKey(a)
        val pod = KubePod("shop", "web-1", "Running", 1, 1, 0, "node1", "10.0.0.1", null, listOf("app"))
        val deployment = KubeDeployment("shop", "web", 2, 2, 2, 2, emptyList(), null)
        val node = KubeNode("node1", true, true, emptyList(), "v1", "10.0.0.1", "linux", "", "", null)

        // Recomposed under the new host (serverId b, bound to a): every action refuses.
        withContext(main) {
            model.selectedServerId = b
            model.kubeDeletePod(b, pod, expectedServerId = a, expectedKubeKey = keyA)
            model.kubeRestart(b, deployment, expectedServerId = a, expectedKubeKey = keyA)
            model.kubeCordon(b, node, cordon = true, expectedServerId = a, expectedKubeKey = keyA)
        }
        assertTrue("nothing streamed to b", transport.streamed.isEmpty())

        // Positive controls: bound values current, each action runs on its own host. Each
        // action reloads afterwards; the fake host answers no kubectl setup, so the reload
        // drops the snapshot — wait it out and re-seed before the next positive.
        val srvA = checkNotNull(model.servers.value.firstOrNull { it.id == a })
        suspend fun reseed() {
            waitWhileOnMain(main, 10_000) { model.isKubernetesLoading(srvA) }
            withContext(main) { model.kubeSnapshots[model.kubeKey(a)] = snapshot }
        }
        withContext(main) { model.selectedServerId = a }
        withContext(main) { model.kubeDeletePod(a, pod, expectedServerId = a, expectedKubeKey = keyA) }
        withTimeout(5_000) { while (transport.streamed.isEmpty()) delay(10) }
        waitWhileOnMain(main, 10_000) { model.actionStreamRunning }
        assertTrue(transport.streamed.single().second, transport.streamed.single().second.contains("delete pod"))
        reseed()

        transport.streamed.clear()
        withContext(main) { model.kubeRestart(a, deployment, expectedServerId = a, expectedKubeKey = keyA) }
        withTimeout(5_000) { while (transport.streamed.isEmpty()) delay(10) }
        waitWhileOnMain(main, 10_000) { model.actionStreamRunning }
        assertTrue(transport.streamed.single().second, transport.streamed.single().second.contains("rollout restart"))
        reseed()

        transport.streamed.clear()
        withContext(main) { model.kubeCordon(a, node, cordon = true, expectedServerId = a, expectedKubeKey = keyA) }
        withTimeout(5_000) { while (transport.streamed.isEmpty()) delay(10) }
        waitWhileOnMain(main, 10_000) { model.actionStreamRunning }
        assertTrue(transport.streamed.single().second, transport.streamed.single().second.contains("cordon"))
    }

    /**
     * N5: every refusal path (standalone stack, no containers, missing metadata, shell
     * refusals, downed-stack probe, service host-changed) leaves a running stream, its job
     * and its output untouched — the refusal rides the notice channel instead.
     */
    @Test
    fun refusalsNeverCancelTheRunningStream() = withHosts { model, transport, a, b ->
        val gate = CompletableDeferred<Unit>()
        transport.streamGate = gate
        withContext(main) {
            model.selectedServerId = a
            model.dockerPruneImages(expectedServerId = a)
        }
        withTimeout(5_000) { while (!transport.streamStarted.isCompleted) delay(10) }
        assertTrue(model.actionStreamRunning)

        fun refused(expected: String, trigger: () -> Unit) {
            trigger()
            assertTrue("stream still running after: $expected", model.actionStreamRunning)
            assertEquals("winner output untouched after: $expected", "", model.actionStreamOutput)
            assertEquals("no extra stream after: $expected", 1, transport.streamed.size)
            val notice = model.consumeActionStreamRefusalNotice()
            assertTrue("notice for $expected was: $notice", notice?.contains(expected) == true)
        }

        withContext(main) {
            refused("compose working directory") {
                model.dockerStackAction("standalone", "/srv/web", "docker-compose.yml", "ps", runtime = "docker", expectedServerId = a)
            }
            refused("no current containers") {
                model.dockerStackServiceAction("web", "/srv/web", "docker-compose.yml", "front", "serviceStop", runtime = "docker", expectedServerId = a)
            }
            refused("compose metadata") {
                model.dockerStackServiceAction("web", "", "docker-compose.yml", "front", "scale", replicas = 2, runtime = "docker", expectedServerId = a)
            }
            refused("no container") {
                model.openDockerExecShell("", "docker", expectedServerId = a)
            }
            refused("no longer available") {
                model.openDockerExecShell("c0ffee", "docker", expectedServerId = 999_999)
            }
            model.selectedServerId = b
            refused("selected host changed") {
                model.dockerStackServiceAction("web", "/srv/web", "docker-compose.yml", "front", "scale", replicas = 2, runtime = "docker", expectedServerId = a)
            }
            model.selectedServerId = a
        }
        // The downed-stack probe refusal (async): the fake answers no OMNITERM_COMPOSE_OK.
        withContext(main) {
            model.bringUpDownedStack(
                StackRegistryEntity(serverId = a, runtime = "docker", project = "web", workingDir = "/srv/web", configFiles = "docker-compose.yml", lastSeenAt = 1L),
            )
        }
        waitWhileOnMain(main, 10_000) { model.actionStreamRefusalNotice == null }
        assertTrue(model.actionStreamRunning)
        assertEquals("", model.actionStreamOutput)
        assertEquals(1, transport.streamed.size)
        assertTrue(
            "probe refusal notice: ${model.actionStreamRefusalNotice}",
            model.actionStreamRefusalNotice?.contains("no longer exists") == true,
        )

        gate.complete(Unit)
        waitWhileOnMain(main, 10_000) { model.actionStreamRunning }
        assertEquals(1, transport.streamed.size)
    }

    /** N6: a second deploy anywhere (other file) refuses while one runs, recorded in its slot. */
    @Test
    fun aSecondDeployAnywhereRefusesWhileOneRuns() = withHosts { model, transport, a, _ ->
        transport.deployOutput = " Container web-1 Started\nOMNITERM_DEPLOY_OK\n"
        transport.deployGate = CompletableDeferred()
        val first = CompletableDeferred<Pair<Boolean, String>>()
        model.deployWebFixture(a, first)
        waitWhileOnMain(main, 5_000) { !model.composeDeployRunning }
        // The slot flips synchronously at the tap, but the deploy is only *sent* once the
        // launched coroutine has run its shell check and intent write: wait for the send
        // itself (the gated exec in the fake transport), or under load the counter below
        // still reads 0 while the refusal itself lands correctly.
        withTimeout(5_000) { while (transport.deployExecs.get() < 1) delay(10) }

        val second = CompletableDeferred<Pair<Boolean, String>>()
        withContext(main) {
            model.deployComposeStack(
                "/srv/other/docker-compose.yml", "other", "services: {}\n",
                workingDir = "/srv/other", configFiles = "docker-compose.yml", runtime = "docker", expectedServerId = a,
            ) { ok, out -> second.complete(ok to out) }
        }
        val (ok2, msg2) = withTimeout(5_000) { second.await() }
        assertFalse(msg2, ok2)
        assertTrue(msg2, msg2.contains("Another deploy is already running"))
        assertEquals(
            "the refusal is recorded in the attempted stack's slot",
            false to msg2,
            model.composeDeploySlotFor(a, "/srv/other/docker-compose.yml", "other")?.result,
        )
        assertEquals("only the first deploy was sent", 1, transport.deployExecs.get())
        assertTrue("the first deploy still runs", model.composeDeployRunning)

        transport.deployGate?.complete(Unit)
        val (ok1, msg1) = withTimeout(5_000) { first.await() }
        assertTrue(msg1, ok1)
        assertFalse(model.composeDeployRunning)
    }

    /** N16: a persisted deploy intent is consumed on relaunch, read back, and shown unconfirmed. */
    @Test
    fun aPersistedDeployIntentIsReadBackAsUnconfirmed() = withHosts { model, transport, a, _ ->
        val repository = AppRepository(AppDatabase.getDatabase(ApplicationProvider.getApplicationContext<Application>()))
        transport.psOutput = "docker\tc0ffee000001\tweb-1\tnginx\tUp 1 minute\t—\tweb\tweb\t/srv/web\tdocker-compose.yml\t2026-12-12"
        repository.insertSetting(
            model.DEPLOY_INTENT_SETTING,
            model.encodeDeployIntent(a, "/srv/web/docker-compose.yml", "web", 123L),
        )

        model.checkPersistedDeployIntent()

        val note = model.unconfirmedDeployNote
        assertTrue("note: $note", note != null && note.contains("unconfirmed") && note.contains("web"))
        assertTrue("the project was read back", transport.execs.contains(RemoteCommands.DOCKER_PS))
        assertEquals(null, repository.getSetting(model.DEPLOY_INTENT_SETTING))
        assertEquals(
            false to note,
            model.composeDeploySlotFor(a, "/srv/web/docker-compose.yml", "web")?.result,
        )
        model.dismissUnconfirmedDeployNote()
        assertEquals(null, model.unconfirmedDeployNote)
    }

    /**
     * N8: deleting the control host mid-apply stops the run — the tracked job is cancelled
     * and the init→apply recheck fails stopped, so the apply command is never sent.
     */
    @Test
    fun deletingTheControlHostMidApplyKeepsTheApplyFromBeingSent() = withHosts { model, transport, a, _ ->
        val repository = AppRepository(AppDatabase.getDatabase(ApplicationProvider.getApplicationContext<Application>()))
        val configId = repository.insertTerraformConfig(
            TerraformConfigEntity(name = "t", controlHostId = a, mainTf = "terraform {}\n", variablesTf = "", createdAt = 1, updatedAt = 1),
        ).toInt()
        transport.pwdHome = "/home/fixture"
        transport.terraformInitGate = CompletableDeferred()

        withContext(main) { model.applyTerraformNow(configId) }
        withTimeout(10_000) { transport.terraformInitStarted.await() }
        assertTrue(model.automationBusy)

        withContext(main) { model.deleteServer(checkNotNull(model.servers.value.firstOrNull { it.id == a })) }
        waitWhileOnMain(main, 10_000) { model.servers.value.any { it.id == a } }
        // Even releasing the gated init now, no apply may follow.
        transport.terraformInitGate?.complete(Unit)
        waitWhileOnMain(main, 10_000) { model.automationBusy }

        assertTrue(
            "apply was never sent: ${transport.streamed}",
            transport.streamed.none { it.second.contains("terraform apply") },
        )
    }

    /**
     * N1: an address/identity move (host, port, or username) invalidates everything loaded
     * for the old identity — container lists, downed stacks, the compose draft, and the
     * host-keyed Kubernetes state. A name-only edit keeps all of it.
     */
    @Test
    fun anAddressOrIdentityMoveClearsTheOldHostsStateButARenameDoesNot() = withHosts { model, transport, a, _ ->
        val repository = AppRepository(AppDatabase.getDatabase(ApplicationProvider.getApplicationContext<Application>()))
        transport.psOutput = "docker\tc0ffee000001\tweb-1\tnginx\tUp 1 minute\t—\tweb\tweb\t/srv/web\tdocker-compose.yml\t2026-12-12"
        transport.volumes = "docker\tdata\tlocal\t/var/lib/docker/volumes/data\t1.2GB\t0"

        suspend fun seed() {
            repository.upsertStacks(
                listOf(StackRegistryEntity(serverId = a, runtime = "docker", project = "gone", workingDir = "/srv/gone", configFiles = "docker-compose.yml", lastSeenAt = 1L)),
            )
            withContext(main) { model.loadDocker() }
            waitWhileOnMain(main, 10_000) { model.dockerLoading || model.dockerContainers.isEmpty() || model.downedStacks.none { it.project == "gone" } }
            withContext(main) {
                model.kubeSnapshots[model.kubeKey(a)] = KubeSnapshot(
                    setup = KubeSetup(kubectl = "", kubeconfig = null, contexts = emptyList(), currentContext = null, defaultNamespace = null),
                    context = null,
                )
                model.kubeScopes[model.kubeKey(a)] = AppViewModel.KubeScope(namespace = "shop")
                model.kubeErrors[model.kubeKey(a)] = "boom"
                model.beginComposeDraft(ComposeStackDraft(projectName = "web"))
            }
        }

        suspend fun assertSeeded() {
            assertTrue("containers seeded", withContext(main) { model.dockerContainers.isNotEmpty() })
            assertTrue("volumes seeded", withContext(main) { model.dockerVolumes.isNotEmpty() })
            assertTrue("downed seeded", withContext(main) { model.downedStacks.any { it.project == "gone" } })
            assertEquals(a, withContext(main) { model.activeComposeServerId })
            assertTrue("kube snapshot seeded", withContext(main) { model.kubeSnapshots[model.kubeKey(a)] != null })
        }

        suspend fun assertCleared() {
            assertTrue("containers cleared", withContext(main) { model.dockerContainers.isEmpty() })
            assertTrue("volumes cleared", withContext(main) { model.dockerVolumes.isEmpty() })
            assertTrue("downed cleared", withContext(main) { model.downedStacks.isEmpty() })
            assertEquals("draft gone", null, withContext(main) { model.activeComposeServerId })
            assertEquals("kube snapshot gone", null, withContext(main) { model.kubeSnapshots[model.kubeKey(a)] })
            assertEquals("kube scope gone", null, withContext(main) { model.kubeScopes[model.kubeKey(a)] })
            assertEquals("kube error gone", null, withContext(main) { model.kubeErrors[model.kubeKey(a)] })
        }

        suspend fun move(mutate: (ServerEntity) -> ServerEntity): String? {
            val saved = CompletableDeferred<String?>()
            val server = checkNotNull(repository.getServerById(a))
            withContext(main) { model.updateServer(mutate(server)) { saved.complete(it) } }
            assertEquals(null, withTimeout(10_000) { saved.await() })
            return withContext(main) { model.consumeHostEditNotice() }
        }

        seed()
        assertSeeded()
        val hostNotice = move { it.copy(host = "moved.invalid", port = 2200, name = "Moved host fixture") }
        assertCleared()
        assertTrue("notice names old and new address: $hostNotice", hostNotice != null && "moved.invalid" in hostNotice && "2200" in hostNotice)

        seed()
        assertSeeded()
        val userNotice = move { it.copy(username = "otheruser", name = "Moved user fixture") }
        assertCleared()
        assertTrue("notice names the username change: $userNotice", userNotice != null && "otheruser" in userNotice)

        seed()
        assertSeeded()
        move { it.copy(name = "Renamed fixture") }
        assertSeeded()
    }

    /**
     * U4-6: an identity move also clears the persisted stack registry, not only the in-memory
     * downed list. Otherwise the next loadDocker re-lists the old machine's stacks as downed
     * on the new machine, with a one-tap Bring up that can run `compose up` for the old
     * machine's project there. A name-only edit keeps the registry.
     */
    @Test
    fun anIdentityMoveClearsTheStackRegistrySoOldStacksDoNotResurface() = withHosts { model, transport, a, _ ->
        val repository = AppRepository(AppDatabase.getDatabase(ApplicationProvider.getApplicationContext<Application>()))
        transport.psOutput = "docker\tc0ffee000001\tweb-1\tnginx\tUp 1 minute\t—\tweb\tweb\t/srv/web\tdocker-compose.yml\t2026-12-12"

        repository.upsertStacks(
            listOf(StackRegistryEntity(serverId = a, runtime = "docker", project = "gone", workingDir = "/srv/gone", configFiles = "docker-compose.yml", lastSeenAt = 1L)),
        )
        withContext(main) { model.loadDocker() }
        waitWhileOnMain(main, 10_000) { model.dockerLoading || model.downedStacks.none { it.project == "gone" } }
        assertTrue("seeded downed", withContext(main) { model.downedStacks.any { it.project == "gone" } })

        val saved = CompletableDeferred<String?>()
        val server = checkNotNull(repository.getServerById(a))
        withContext(main) { model.updateServer(server.copy(host = "moved.invalid", name = "Moved registry fixture")) { saved.complete(it) } }
        assertEquals(null, withTimeout(10_000) { saved.await() })

        assertTrue(
            "the registry rows for the old identity are gone",
            repository.getStacksForServer(a).none { it.project == "gone" },
        )
        withContext(main) { model.loadDocker() }
        waitWhileOnMain(main, 10_000) { model.dockerLoading }
        assertTrue(
            "the old machine's stack does not resurface as downed on the new one",
            withContext(main) { model.downedStacks.none { it.project == "gone" } },
        )
    }

    /**
     * U4-12: bringing up a downed stack whose host is gone must not fall back to the selected
     * host. The presence probe running on the selected host reached the wrong machine (the
     * mutating up was refused later, but the read-only probe had already run there).
     */
    @Test
    fun bringingUpAStackWhoseHostIsGoneRunsNothingOnTheSelectedHost() = withHosts { model, transport, _, _ ->
        withContext(main) { model.closeActionStream() }
        withContext(main) {
            model.bringUpDownedStack(
                StackRegistryEntity(serverId = 999_999, runtime = "docker", project = "web", workingDir = "/srv/web", configFiles = "docker-compose.yml", lastSeenAt = 1L),
            )
        }
        waitWhileOnMain(main, 10_000) { model.actionStreamOutput.isBlank() }
        assertTrue(
            "the refusal is shown: ${model.actionStreamOutput}",
            withContext(main) { "no longer" in model.actionStreamOutput },
        )
        assertTrue(
            "no presence probe reached any host: ${transport.execs + transport.streamed.map { it.second }}",
            transport.execs.none { "OMNITERM_COMPOSE_OK" in it } && transport.streamed.none { "OMNITERM_COMPOSE_OK" in it.second },
        )
    }

    /** N3: an external compose edit is picked up after a container reload re-resolves profiles. */
    @Test
    fun profilesReResolveAfterAReloadWhenTheHostFileChanges() = withHosts { model, transport, a, _ ->
        transport.profilesOutput = "debug\n"
        withContext(main) {
            model.dockerStackAction("web", "/srv/web", "docker-compose.yml", "ps", runtime = "docker", expectedServerId = a)
        }
        withTimeout(5_000) { while (transport.streamed.isEmpty()) delay(10) }
        waitWhileOnMain(main, 10_000) { model.actionStreamRunning }

        // The file gains a profile on the host; a reload invalidates the cached set.
        transport.profilesOutput = "debug\ntools\n"
        transport.streamed.clear()
        withContext(main) { model.loadDocker() }
        withContext(main) {
            model.dockerStackAction("web", "/srv/web", "docker-compose.yml", "logs", runtime = "docker", expectedServerId = a)
        }
        withTimeout(5_000) { while (transport.streamed.isEmpty()) delay(10) }
        waitWhileOnMain(main, 10_000) { model.actionStreamRunning }
        val cmd = transport.streamed.single().second
        assertTrue(cmd, cmd.contains("--profile 'debug' --profile 'tools'"))
        assertEquals("asked again after the reload", 2, transport.profileExecs.get())
    }

    /**
     * N5: during the profile-resolution round-trip the resolving flag reads busy (buttons
     * gate on it), a second tap joins the same resolution, and a deploy attempted in the
     * window refuses cleanly into its slot instead of slipping between tap and stream.
     */
    @Test
    fun resolutionIsSingleFlightAndABusyWindowForDeploys() = withHosts { model, transport, a, _ ->
        transport.profilesOutput = "debug\n"
        transport.profilesGate = CompletableDeferred()
        withContext(main) {
            model.beginComposeDraft(ComposeStackDraft(projectName = "web"))
            model.dockerStackAction("web", "/srv/web", "docker-compose.yml", "ps", runtime = "docker", expectedServerId = a)
            model.dockerStackAction("web", "/srv/web", "docker-compose.yml", "ps", runtime = "docker", expectedServerId = a)
        }
        withTimeout(5_000) { transport.profilesStarted.await() }
        assertTrue("resolving reads busy", withContext(main) { model.stackProfilesResolving })
        // The tap owns the panel from the resolution window on, not only from stream start:
        // an observer waiting for `actionStreamRunning` to finish must not exit during
        // resolution and read an empty panel (the device stack-down failure).
        assertTrue("panel busy during resolution", model.actionStreamRunning)

        val deployed = CompletableDeferred<Pair<Boolean, String>>()
        withContext(main) {
            model.deployComposeStack(
                "/srv/web/docker-compose.yml", "web", "services: {}\n",
                workingDir = "/srv/web", configFiles = "docker-compose.yml", runtime = "docker", expectedServerId = a,
            ) { ok, out -> deployed.complete(ok to out) }
        }
        val (ok, msg) = withTimeout(5_000) { deployed.await() }
        assertFalse(msg, ok)
        assertEquals(
            false to msg,
            model.composeDeploySlotFor(a, "/srv/web/docker-compose.yml", "web")?.result,
        )
        assertTrue("nothing streamed yet, panel buffer untouched", transport.streamed.isEmpty())

        transport.profilesGate?.complete(Unit)
        withTimeout(5_000) { while (transport.streamed.isEmpty()) delay(10) }
        waitWhileOnMain(main, 10_000) { model.actionStreamRunning }
        assertEquals("one host resolution for both taps", 1, transport.profileExecs.get())
        assertFalse(withContext(main) { model.stackProfilesResolving })
    }

    /**
     * N9: a second deploy attempt at the same stack records its refusal without disarming
     * the running slot — the first deploy still owns it and its outcome lands intact.
     */
    @Test
    fun aSecondAttemptAtTheSameStackDoesNotDisarmTheRunningDeploy() = withHosts { model, transport, a, _ ->
        transport.deployOutput = " Container web-1 Started\nOMNITERM_DEPLOY_OK\n"
        transport.deployGate = CompletableDeferred()
        val first = CompletableDeferred<Pair<Boolean, String>>()
        model.deployWebFixture(a, first)
        withTimeout(5_000) { while (transport.deployExecs.get() < 1) delay(10) }

        val second = CompletableDeferred<Pair<Boolean, String>>()
        withContext(main) {
            model.deployComposeStack(
                "/srv/web/docker-compose.yml", "web", "services: {}\n",
                workingDir = "/srv/web", configFiles = "docker-compose.yml", runtime = "docker", expectedServerId = a,
            ) { ok, out -> second.complete(ok to out) }
        }
        val (ok2, _) = withTimeout(5_000) { second.await() }
        assertFalse(ok2)
        assertTrue(
            "the first deploy's slot still runs",
            checkNotNull(model.composeDeploySlotFor(a, "/srv/web/docker-compose.yml", "web")).running,
        )

        transport.deployGate?.complete(Unit)
        val (ok1, msg1) = withTimeout(5_000) { first.await() }
        assertTrue(msg1, ok1)
        val slot = checkNotNull(model.composeDeploySlotFor(a, "/srv/web/docker-compose.yml", "web"))
        assertFalse("slot clears when the owner finishes", slot.running)
        assertEquals(true to msg1, slot.result)
    }

    /** N2: deleting the host mid-deploy cancels the tracked deploy; no success is recorded for it. */
    @Test
    fun deletingTheHostMidDeployCancelsItWithoutRecordingSuccess() = withHosts { model, transport, a, _ ->
        transport.deployOutput = " Container web-1 Started\nOMNITERM_DEPLOY_OK\n"
        transport.deployGate = CompletableDeferred()
        val first = CompletableDeferred<Pair<Boolean, String>>()
        model.deployWebFixture(a, first)
        withTimeout(5_000) { while (transport.deployExecs.get() < 1) delay(10) }
        assertTrue(model.composeDeployRunning)

        val host = checkNotNull(model.servers.value.firstOrNull { it.id == a })
        withContext(main) { model.deleteServer(host) }
        waitWhileOnMain(main, 10_000) { model.servers.value.any { it.id == a } }
        transport.deployGate?.complete(Unit)
        waitWhileOnMain(main, 10_000) { model.composeDeployRunning }

        val slot = model.composeDeploySlotFor(a, "/srv/web/docker-compose.yml", "web")
        assertTrue(
            "no success recorded for the deleted host: ${slot?.result}",
            slot?.result?.first != true,
        )
        assertEquals("only the one (cancelled) send happened", 1, transport.deployExecs.get())
    }

    /**
     * N7: the persisted deploy intent is cleared only after its note is recorded — dying
     * during the read-back (gated ps) leaves it for the next launch, which surfaces the note.
     */
    @Test
    fun aDeployIntentSurvivesUntilItsNoteIsRecorded() = withHosts { model, transport, a, _ ->
        val repository = AppRepository(AppDatabase.getDatabase(ApplicationProvider.getApplicationContext<Application>()))
        val application = ApplicationProvider.getApplicationContext<Application>()
        transport.psOutput = "docker\tc0ffee000001\tweb-1\tnginx\tUp 1 minute\t—\tweb\tweb\t/srv/web\tdocker-compose.yml\t2026-12-12"
        transport.psGate = CompletableDeferred()
        repository.insertSetting(
            model.DEPLOY_INTENT_SETTING,
            model.encodeDeployIntent(a, "/srv/web/docker-compose.yml", "web", 123L),
        )

        // First launch: gated in the read-back. The intent must still be there (not yet
        // consumed), or a death here would lose the outcome entirely.
        val first = CoroutineScope(Dispatchers.IO).async { model.checkPersistedDeployIntent() }
        withTimeout(5_000) { transport.psStarted.await() }
        assertTrue(
            "intent survives until its note is recorded",
            repository.getSetting(model.DEPLOY_INTENT_SETTING) != null,
        )

        // Relaunch: a fresh ViewModel whose init re-runs the consume against the same gate.
        val store2 = ViewModelStore()
        val relaunchTransport = HostTransport().apply {
            psOutput = transport.psOutput
            psGate = transport.psGate
        }
        val relaunched = withContext(main) { AppViewModel(application, relaunchTransport) }
        store2.put("relaunched", relaunched)
        try {
            // It has read the intent too: the first launch clears it once the gate opens.
            withTimeout(5_000) { relaunchTransport.psStarted.await() }
            transport.psGate?.complete(Unit)
            first.await()
            waitWhileOnMain(main, 10_000) { relaunched.unconfirmedDeployNote == null }
            assertTrue(
                "the relaunched model surfaces the note: ${relaunched.unconfirmedDeployNote}",
                relaunched.unconfirmedDeployNote?.contains("unconfirmed") == true,
            )
            assertEquals(null, repository.getSetting(model.DEPLOY_INTENT_SETTING))
        } finally {
            clearViewModelsAndAwaitTerminalJobs(store2, main)
        }
    }

    /**
     * The stack-down output-visibility contract (device regression): during the profile
     * resolution window the panel already reads running, so an observer awaiting
     * `!actionStreamRunning` cannot exit early and read an empty panel; when running flips
     * false the finished stream's output is what's there.
     */
    @Test
    fun stackDownReadsBusyThroughResolutionAndShowsItsOutcomeAfter() = withHosts { model, transport, a, _ ->
        transport.profilesOutput = "debug\n"
        transport.profilesGate = CompletableDeferred()
        withContext(main) {
            model.dockerStackAction("web", "/srv/web", "docker-compose.yml", "down", runtime = "docker", expectedServerId = a)
        }
        withTimeout(5_000) { transport.profilesStarted.await() }
        assertTrue("busy through the resolution window", model.actionStreamRunning)
        assertTrue("nothing streamed yet", transport.streamed.isEmpty())

        transport.profilesGate?.complete(Unit)
        withTimeout(5_000) { while (transport.streamed.isEmpty()) delay(10) }
        waitWhileOnMain(main, 10_000) { model.actionStreamRunning }
        val down = transport.streamed.single().second
        assertTrue(down, down.contains("down") && down.contains("--profile 'debug'"))
        assertEquals("finished stream's outcome is visible once not running", "Done (no output)", model.actionStreamOutput)
    }

    /** Begin the `web` draft on [hostId] and deploy it, reporting the outcome into [deployed]. */
    private suspend fun AppViewModel.deployWebFixture(
        hostId: Int,
        deployed: CompletableDeferred<Pair<Boolean, String>>,
    ) {
        withContext(main) { beginComposeDraft(ComposeStackDraft(projectName = "web")) }
        withContext(main) {
            deployComposeStack(
                "/srv/web/docker-compose.yml", "web", "services: {}\n",
                workingDir = "/srv/web", configFiles = "docker-compose.yml", runtime = "docker", expectedServerId = hostId,
            ) { ok, out -> deployed.complete(ok to out) }
        }
    }

    private lateinit var main: CoroutineDispatcher

    private fun withHosts(body: suspend (AppViewModel, HostTransport, Int, Int) -> Unit) = runBlocking {
        // Real time: AppViewModel does its database work on Dispatchers.IO.
        val executor = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        main = executor
        Dispatchers.setMain(executor)
        val store = ViewModelStore()
        val transport = HostTransport()
        try {
            val application = ApplicationProvider.getApplicationContext<Application>()
            val database = AppDatabase.getDatabase(application)
            withContext(Dispatchers.IO) { database.clearAllTables() } // Else every earlier test's hosts are probed too.
            val repository = AppRepository(database)
            val a = repository.insertServer(ServerEntity(name = "a", host = "a.invalid", username = "fixture")).toInt()
            val b = repository.insertServer(ServerEntity(name = "b", host = "b.invalid", username = "fixture")).toInt()
            val model = withContext(executor) { AppViewModel(application, transport) }
            store.put("test", model)
            waitWhileOnMain(main, 10_000) { model.servers.value.count { it.id == a || it.id == b } < 2 }
            withContext(executor) { model.selectedServerId = a }
            body(model, transport, a, b)
        } finally {
            try {
                clearViewModelsAndAwaitTerminalJobs(store, executor)
            } finally {
                Dispatchers.resetMain()
                executor.close()
            }
        }
    }

    /** Answers the container probes, and records each streamed action with the host it ran on. */
    private class HostTransport : SshTransport {
        @Volatile var volumes = ""
        /** What the host answers when asked which removed images are left and who uses them. */
        @Volatile var imageUsers = ""
        /** What `pwd` answers (the control host's home); blank when the host cannot be told apart. */
        @Volatile var pwdHome = ""
        /** What a `terraform destroy` answers (the delete dialog's Destroy first). */
        @Volatile var destroyOutput = ""
        /** What a streamed `terraform apply` answers. */
        @Volatile var applyOutput = ""
        /** Whether the saved-plan probe (`OMNITERM_PLAN_OK`) finds a plan file on the host. */
        @Volatile var planFilePresent = false
        /** What `DOCKER_PS` answers, for the deploy read-back. */
        @Volatile var psOutput = ""
        /** What `DOCKER_NETWORKS` answers, and what the network inspect that follows answers. */
        @Volatile var networks = ""
        @Volatile var networkInspect = ""
        val networkInspects = java.util.concurrent.atomic.AtomicInteger(0)
        /** Gate that can hold an inspect open, and how many were cancelled while held. */
        @Volatile var networkInspectGate: CompletableDeferred<Unit>? = null
        val networkInspectsStopped = java.util.concurrent.atomic.AtomicInteger(0)
        /** What `DOCKER_IMAGES` answers; an SSH error when the listing cannot be read. */
        @Volatile var imagesOutput = ""
        /** What the deploy script answers (its command carries the success sentinel's name). */
        @Volatile var deployOutput = ""
        /** What a compose-file read (`cat …`) answers, and the gate that can hold it open. */
        @Volatile var composeReadOutput = ""
        @Volatile var composeReadGate: CompletableDeferred<Unit>? = null
        val composeReadStarted = CompletableDeferred<Unit>()
        /** Host each opened shell was bound to, in order. */
        val openShellHosts = CopyOnWriteArrayList<String>()
        val streamed = CopyOnWriteArrayList<Pair<String, String>>()
        /** When set, a streamed action waits on it (and signals [streamStarted]) before finishing. */
        @Volatile var streamGate: CompletableDeferred<Unit>? = null
        val streamStarted = CompletableDeferred<Unit>()
        /** Completed when a streamed action was cancelled while held on [streamGate]. */
        val streamCancelled = CompletableDeferred<Unit>()
        /** What `compose config --profiles` answers, and how often it was asked. */
        @Volatile var profilesOutput = ""
        val profileExecs = java.util.concurrent.atomic.AtomicInteger(0)
        /** Gate that can hold a profiles resolution open (single-flight / deploy-mid-window tests). */
        @Volatile var profilesGate: CompletableDeferred<Unit>? = null
        val profilesStarted = CompletableDeferred<Unit>()
        /** Gate that can hold the deploy-intent read-back (`DOCKER_PS`) open. */
        @Volatile var psGate: CompletableDeferred<Unit>? = null
        val psStarted = CompletableDeferred<Unit>()
        /** Every one-shot exec command, in order. */
        val execs = CopyOnWriteArrayList<String>()
        /** Gate that can hold a deploy's exec open (the second-deploy backstop test). */
        @Volatile var deployGate: CompletableDeferred<Unit>? = null
        val deployExecs = java.util.concurrent.atomic.AtomicInteger(0)
        /** Gate that can hold a Terraform init stream open (the delete-mid-apply test). */
        @Volatile var terraformInitGate: CompletableDeferred<Unit>? = null
        val terraformInitStarted = CompletableDeferred<Unit>()

        override suspend fun exec(creds: SshCredentials, command: String, stdin: String?): String {
            execs.add(command)
            if (command == RemoteCommands.DOCKER_VOLUMES) return volumes
            if (command == RemoteCommands.DOCKER_NETWORKS) return networks
            if ("network inspect" in command) {
                val answer = networkInspect
                networkInspects.incrementAndGet()
                try {
                    networkInspectGate?.await()
                } catch (e: CancellationException) {
                    networkInspectsStopped.incrementAndGet()
                    throw e
                }
                return answer
            }
            if (command == RemoteCommands.DOCKER_IMAGES) return imagesOutput
            if (command == RemoteCommands.DOCKER_PS) {
                psStarted.complete(Unit)
                psGate?.await()
                return psOutput
            }
            if (command == "pwd") return pwdHome
            if ("OMNITERM_PLAN_OK" in command) return if (planFilePresent) "OMNITERM_PLAN_OK\n" else "OMNITERM_PLAN_MISSING\n"
            if ("config --profiles" in command) {
                profileExecs.incrementAndGet()
                profilesStarted.complete(Unit)
                profilesGate?.await()
                return profilesOutput
            }
            if ("OT-WRITTEN" in command) return "OT-WRITTEN\n"
            if (RemoteCommands.IMAGE_LEFT_MARK in command) return imageUsers
            if ("OMNITERM_DEPLOY_OK" in command) {
                deployExecs.incrementAndGet()
                deployGate?.await()
                return deployOutput
            }
            return ""
        }

        override suspend fun execStream(
            creds: SshCredentials,
            command: String,
            stdin: String?,
            onChunk: suspend (String) -> Unit,
        ): String {
            streamed.add(creds.host to command)
            streamStarted.complete(Unit)
            if ("terraform init" in command) {
                terraformInitStarted.complete(Unit)
                terraformInitGate?.await()
            }
            try {
                streamGate?.await()
            } catch (e: CancellationException) {
                streamCancelled.complete(Unit)
                throw e
            }
            if ("terraform destroy" in command) {
                onChunk(destroyOutput)
                return destroyOutput
            }
            if ("terraform apply" in command) {
                onChunk(applyOutput)
                return applyOutput
            }
            if (command.startsWith("cat ")) {
                composeReadStarted.complete(Unit)
                composeReadGate?.await()
                onChunk(composeReadOutput)
                return composeReadOutput
            }
            return ""
        }

        override suspend fun testConnection(creds: SshCredentials): String? = null

        override suspend fun openShell(
            creds: SshCredentials,
            cols: Int,
            rows: Int,
            onPhaseChange: ((String) -> Unit)?,
        ): TerminalSession {
            openShellHosts.add(creds.host)
            return IdleShell()
        }
    }
}
