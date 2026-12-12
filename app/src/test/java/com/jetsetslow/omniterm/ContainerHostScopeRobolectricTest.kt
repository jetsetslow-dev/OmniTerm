package com.jetsetslow.omniterm

import android.app.Application
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.RemoteCommands
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.data.SimContainer
import com.jetsetslow.omniterm.data.SimDockerImage
import com.jetsetslow.omniterm.data.SimDockerVolume
import com.jetsetslow.omniterm.data.TerraformConfigEntity
import com.jetsetslow.omniterm.data.ssh.SshCredentials
import com.jetsetslow.omniterm.data.ssh.SshTransport
import com.jetsetslow.omniterm.data.ssh.TerminalSession
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.ComposeStackDraft
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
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
            listOf("a.invalid" to "docker volume rm -f 'data' 2>&1; podman volume rm -f 'db' 2>&1"),
            transport.streamed.toList(),
        )
        assertFalse("a's batch has run, so its multi-select ends", model.volumeSelection.isSelecting(a))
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
     * Every mutating container action carries the host its list belongs to: after a switch to b,
     * an action confirmed for a's list must refuse — with the panel's skipped message — and stream
     * nothing to either host. The same prune aimed at the selected host still runs there.
     */
    @Test
    fun mutatingActionsRefuseAfterAHostSwitch() = withHosts { model, transport, a, b ->
        withContext(main) {
            model.selectedServerId = b
            model.dockerVolumeAction("data", "remove", "docker", expectedServerId = a)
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
     * Deleting a Terraform config removes its state dir on the control host first: when that
     * cleanup cannot run, the delete is refused with a message and the row stays, so a retry
     * once the host answers can still remove the state instead of orphaning it. With the host
     * answering, both the dir (via `rm -rf`) and the row go.
     */
    @Test
    fun terraformDeleteKeepsItsRowWhenTheRemoteCleanupFails() = withHosts { model, transport, a, _ ->
        val repository = AppRepository(AppDatabase.getDatabase(ApplicationProvider.getApplicationContext<Application>()))
        val id = repository.insertTerraformConfig(
            TerraformConfigEntity(name = "t", controlHostId = a, mainTf = "", variablesTf = "", createdAt = 1, updatedAt = 1),
        ).toInt()
        val config = checkNotNull(repository.getTerraformConfig(id))
        // The fake answers `pwd` with "" by default: no home, so the cleanup cannot run.
        var refused = false
        try {
            model.deleteTerraformConfig(config)
        } catch (e: IllegalStateException) {
            refused = true
        }
        assertTrue("the delete was refused where the UI can surface it", refused)
        assertTrue("the row survives for a retry", repository.getTerraformConfig(id) != null)

        transport.pwdHome = "/home/fixture"
        model.deleteTerraformConfig(config)
        assertTrue("the row goes once the state dir was removed", repository.getTerraformConfig(id) == null)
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
        withContext(main) { model.beginComposeDraft(ComposeStackDraft(projectName = "web")) }
        val deployed = CompletableDeferred<Pair<Boolean, String>>()
        withContext(main) {
            model.deployComposeStack(
                "/srv/web/docker-compose.yml", "web", "services: {}\n",
                workingDir = "/srv/web", configFiles = "docker-compose.yml", runtime = "docker", expectedServerId = a,
            ) { ok, out -> deployed.complete(ok to out) }
        }
        val (ok, msg) = withTimeout(5_000) { deployed.await() }
        assertTrue(msg, ok)
        assertTrue(msg, msg.contains("unconfirmed"))
    }

    @Test
    fun aDeployTheRemoteRejectedStillReportsFailure() = withHosts { model, transport, a, _ ->
        transport.deployOutput = "SSH Error: command failed (1): VALIDATION FAILED — stack unchanged:"
        withContext(main) { model.beginComposeDraft(ComposeStackDraft(projectName = "web")) }
        val deployed = CompletableDeferred<Pair<Boolean, String>>()
        withContext(main) {
            model.deployComposeStack(
                "/srv/web/docker-compose.yml", "web", "services: {}\n",
                workingDir = "/srv/web", configFiles = "docker-compose.yml", runtime = "docker", expectedServerId = a,
            ) { ok, out -> deployed.complete(ok to out) }
        }
        val (ok, msg) = withTimeout(5_000) { deployed.await() }
        assertFalse(msg, ok)
        assertTrue(msg, msg.contains("VALIDATION FAILED"))
        assertFalse(msg, msg.contains("unconfirmed"))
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
            val repository = AppRepository(AppDatabase.getDatabase(application))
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
        /** What `DOCKER_PS` answers, for the deploy read-back. */
        @Volatile var psOutput = ""
        /** What the deploy script answers (its command carries the success sentinel's name). */
        @Volatile var deployOutput = ""
        val streamed = CopyOnWriteArrayList<Pair<String, String>>()

        override suspend fun exec(creds: SshCredentials, command: String, stdin: String?): String = when {
            command == RemoteCommands.DOCKER_VOLUMES -> volumes
            command == RemoteCommands.DOCKER_PS -> psOutput
            command == "pwd" -> pwdHome
            RemoteCommands.IMAGE_LEFT_MARK in command -> imageUsers
            "OMNITERM_DEPLOY_OK" in command -> deployOutput
            else -> ""
        }

        override suspend fun execStream(
            creds: SshCredentials,
            command: String,
            stdin: String?,
            onChunk: suspend (String) -> Unit,
        ): String {
            streamed.add(creds.host to command)
            return ""
        }

        override suspend fun testConnection(creds: SshCredentials): String? = null

        override suspend fun openShell(
            creds: SshCredentials,
            cols: Int,
            rows: Int,
            onPhaseChange: ((String) -> Unit)?,
        ): TerminalSession = IdleShell()
    }
}
