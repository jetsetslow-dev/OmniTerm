package com.jetsetslow.omniterm

import android.app.Application
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.data.AlertRuleEntity
import com.jetsetslow.omniterm.data.AnsiblePlaybookEntity
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.AppSettingDao
import com.jetsetslow.omniterm.data.AppSettingEntity
import com.jetsetslow.omniterm.data.HostDependentCounts
import com.jetsetslow.omniterm.data.MetricHistoryEntity
import com.jetsetslow.omniterm.data.PersistentSessionEntity
import com.jetsetslow.omniterm.data.PortForwardEntity
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.data.StackRegistryEntity
import com.jetsetslow.omniterm.data.TerraformConfigEntity
import com.jetsetslow.omniterm.data.decodeBookmarkPaths
import com.jetsetslow.omniterm.text.ResourceTexts
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.ConfirmController
import com.jetsetslow.omniterm.ui.hostDeleteMessage
import io.mockk.every
import io.mockk.spyk
import java.util.concurrent.Executors
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExecutorCoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Deleting a host deletes everything stored for it, and the dialog says what that is.
 *
 * A bookmark seemed to move to another host after its own was deleted. An empty star list was
 * filled with five suggested folders, and the first star on a host saved all five as its
 * bookmarks, so the list a deleted host had shown came back on the next host starred.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class HostDeleteCascadeRobolectricTest {

    @Test
    fun aStarOnAHostWithNothingSavedSavesOnlyThatFolder() = withHosts { model, repository, kept, other ->
        // Seeded in the legacy "|||"-joined format on purpose: older installs wrote that, and
        // the decode path must still load it (assertions below go through that decode).
        repository.insertSetting("sftp_bookmarks_$kept", "/srv/kept")
        onMain {
            model.selectedServerId = kept
            model.ensureSftpLoadedForSelectedServer()
        }
        awaitTrue { onMain { model.sftpBookmarks.toList() } == listOf("/srv/kept") }

        onMain {
            model.selectedServerId = other
            model.ensureSftpLoadedForSelectedServer()
        }
        awaitTrue { model.sftpError != null }
        assertEquals("Nothing is starred on a host with nothing saved", emptyList<String>(), onMain { model.sftpBookmarks.toList() })

        onMain { model.addSftpBookmark("/srv/other") }
        awaitTrue { repository.getSetting("sftp_bookmarks_$other") != null }
        // Asserted through the production decode, not the raw stored string: the on-disk format
        // (formerly "|||"-joined, now a JSON string array) is an implementation detail — what
        // must hold is that each host's stored bookmarks decode to exactly its own folders.
        assertEquals(listOf("/srv/other"), decodeBookmarkPaths(repository.getSetting("sftp_bookmarks_$other")))
        assertEquals(listOf("/srv/kept"), decodeBookmarkPaths(repository.getSetting("sftp_bookmarks_$kept")))
        awaitTrue { onMain { model.sftpBookmarks.toList() } == listOf("/srv/other") }
    }

    @Test
    fun aFolderStarredWhileTheListIsReadStaysStarred() {
        val read = LateRead()
        withHosts(read) { model, repository, _, other ->
            val key = "sftp_bookmarks_$other"
            read.key = key
            onMain {
                model.selectedServerId = other
                model.ensureSftpLoadedForSelectedServer()
            }
            read.answered.await()
            onMain { model.addSftpBookmark("/srv/other") }
            // The edit either waits for that read or is saved before its answer arrives.
            withTimeoutOrNull(500) { awaitTrue { repository.getSetting(key) != null } }
            read.deliver.complete(Unit)
            awaitTrue { onMain { model.sftpStatus != null } }
            awaitTrue { onMain { model.sftpBookmarks.toList() } == listOf("/srv/other") }
        }
    }

    @Test
    fun aBookmarkRemovedWhileTheListIsReadStaysRemoved() {
        val read = LateRead()
        withHosts(read) { model, repository, kept, _ ->
            val key = "sftp_bookmarks_$kept"
            repository.insertSetting(key, "/srv/kept")
            read.key = key
            onMain { model.loadAllBookmarks() }
            read.answered.await()
            onMain { model.removeEndpointBookmark(AppViewModel.EndpointBookmark(kept, null, "Kept", "/srv/kept")) }
            withTimeoutOrNull(500) { awaitTrue { decodeBookmarkPaths(repository.getSetting(key)).isEmpty() } }
            read.deliver.complete(Unit)
            awaitTrue { decodeBookmarkPaths(repository.getSetting(key)).isEmpty() && onMain { !model.allBookmarksLoading } }
            awaitTrue { onMain { model.allBookmarks.isEmpty() } }
        }
    }

    @Test
    fun deletingAHostListsAndRemovesEverythingStoredForIt() = withHosts { model, repository, kept, doomed ->
        repository.insertSetting("sftp_bookmarks_$doomed", "/srv/a|||/srv/b")
        repository.insertSetting("sftp_bookmarks_$kept", "/srv/kept")
        repository.insertPortForward(PortForwardEntity(serverId = doomed, name = "Web", bindPort = 18080))
        repository.insertRule(AlertRuleEntity(serverId = doomed, metricName = "CPU Usage", thresholdValue = 90f, severity = "WARNING"))
        repository.upsertPersistentSession(PersistentSessionEntity("omniterm-1", doomed, "Doomed"))
        repository.upsertStacks(listOf(StackRegistryEntity(serverId = doomed, runtime = "docker", project = "web", workingDir = "/srv", configFiles = "/srv/compose.yml")))

        val counts = model.hostDeletionCounts(setOf(doomed))
        assertEquals(HostDependentCounts(bookmarks = 2, tunnels = 1, alertRules = 1, savedTmuxSessions = 1, composeStacks = 1), counts)
        val confirm = ConfirmController().apply { texts = ResourceTexts(ApplicationProvider.getApplicationContext<Application>().resources) }
        assertEquals(
            "Lead.\n\nAlso deleted from OmniTerm:\n" +
                "• 2 Files bookmarks\n• 1 port forward\n• 1 alert rule\n• 1 saved tmux session\n" +
                "• 1 recorded Compose stack\n• Monitoring and alert history, and launcher shortcuts",
            hostDeleteMessage(confirm, "Lead.", counts),
        )
        assertEquals(
            "Only what is there is listed",
            "Lead.\n\nAlso deleted from OmniTerm:\n• 1 trusted host key\n• Monitoring and alert history, and launcher shortcuts",
            hostDeleteMessage(confirm, "Lead.", HostDependentCounts(trustedHostKeys = 1)),
        )

        onMain {
            model.selectedServerId = doomed
            model.ensureSftpLoadedForSelectedServer()
            model.loadAllBookmarks()
        }
        awaitTrue { onMain { model.allBookmarks.size } == 3 && onMain { model.sftpBookmarks.size } == 2 }

        onMain { model.deleteServer(checkNotNull(model.servers.value.first { it.id == doomed })) }
        awaitTrue { repository.getServerById(doomed) == null }
        assertNull(repository.getSetting("sftp_bookmarks_$doomed"))
        assertTrue(repository.getAllPortForwards().none { it.serverId == doomed })
        assertTrue(repository.getAllRules().none { it.serverId == doomed })
        assertTrue(repository.getPersistentSessions().none { it.serverId == doomed })
        assertTrue(repository.getStacksForServer(doomed).isEmpty())
        assertEquals(HostDependentCounts(), model.hostDeletionCounts(setOf(doomed)))
        onMain {
            assertEquals(listOf("/srv/kept"), model.allBookmarks.map { it.path })
            assertEquals(emptyList<String>(), model.sftpBookmarks.toList())
        }

        // The host left selected gets its own list, and a star adds to it alone.
        onMain {
            model.selectedServerId = kept
            model.ensureSftpLoadedForSelectedServer()
        }
        awaitTrue { onMain { model.sftpBookmarks.toList() } == listOf("/srv/kept") }
        onMain { model.addSftpBookmark("/srv/new") }
        // Through the production decode: the legacy-seeded "/srv/kept" plus the new star decode
        // to exactly the two folders, whatever wire format the write used.
        awaitTrue {
            decodeBookmarkPaths(repository.getSetting("sftp_bookmarks_$kept")) == listOf("/srv/kept", "/srv/new")
        }
    }

    @Test
    fun deletingAHostListsItsPlaybooksAndTerraformAndKeepsTheirStateOnTheHost() = withHosts { model, repository, _, doomed ->
        repository.insertAnsiblePlaybook(
            AnsiblePlaybookEntity(name = "web", controlHostId = doomed, targetGroup = "", rawYaml = "- hosts: all", createdAt = 1, updatedAt = 1),
        )
        val tfId = repository.insertTerraformConfig(
            TerraformConfigEntity(name = "t", controlHostId = doomed, mainTf = "", variablesTf = "", createdAt = 1, updatedAt = 1),
        ).toInt()

        val counts = model.hostDeletionCounts(setOf(doomed))
        assertEquals(1, counts.ansiblePlaybooks)
        assertEquals(1, counts.terraformConfigs)
        val confirm = ConfirmController().apply { texts = ResourceTexts(ApplicationProvider.getApplicationContext<Application>().resources) }
        val message = hostDeleteMessage(confirm, "Lead.", counts)
        assertTrue(message, "• 1 Ansible playbook" in message)
        assertTrue(message, "• 1 Terraform config" in message)

        // U4-2 (owner decision: never auto-delete state): the rows go, the Terraform state dir on
        // the control host is left alone even when the host answers.
        hosts.pwdReply = "/home/fixture"
        onMain { model.deleteServer(checkNotNull(model.servers.value.first { it.id == doomed })) }
        awaitTrue { repository.getServerById(doomed) == null }
        assertTrue(hosts.commands.toString(), hosts.commands.none { it.contains("rm -rf") || it.contains("config-$tfId") })
        assertTrue(repository.getAllAnsiblePlaybooks().isEmpty())
        assertTrue(repository.getAllTerraformConfigs().isEmpty())
        assertFalse(onMain { model.terminalConnectError }.orEmpty().contains("Terraform state"))
    }

    @Test
    fun aJumpHostsDeleteDialogNamesTheHostsBehindItAndWarnsAboutItsTunnelAddress() = withHosts { model, repository, _, _ ->
        val confirm = ConfirmController().apply { texts = ResourceTexts(ApplicationProvider.getApplicationContext<Application>().resources) }
        suspend fun messageFor(vararg dependents: String): String {
            val host = "bastion-${dependents.size}.invalid"
            val jump = repository.insertServer(ServerEntity(name = "Bastion ${dependents.size}", host = host, username = "fixture")).toInt()
            dependents.forEach { name ->
                repository.insertServer(
                    ServerEntity(
                        name = name, host = "$name.invalid", username = "fixture",
                        proxyType = "ssh", proxyHost = host, proxyPort = 22, jumpHostId = jump,
                    ),
                )
            }
            return hostDeleteMessage(confirm, "Lead.", model.hostDeletionCounts(setOf(jump)))
        }

        val four = messageFor("alpha", "bravo", "charlie", "delta")
        assertTrue(four, "alpha, bravo, charlie and 1 more" in four)
        assertTrue(four, "VPN tunnel address" in four)
        val one = messageFor("solo")
        assertTrue(one, "1 other host goes through it as its jump host: solo." in one)
        val two = messageFor("one", "two")
        assertTrue(two, "2 other hosts go through it as their jump host: one and two." in two)
    }

    @Test
    fun aMetricsBatchStoredAfterItsHostIsDeletedKeepsOnlyLiveHosts() = withHosts { _, repository, kept, doomed ->
        // A flush can snapshot its batch before the delete and store it after it commits.
        repository.deleteServerAndDependents(doomed)
        // Current, so the view model's own first-cycle prune cannot remove the live host's row.
        val now = System.currentTimeMillis()
        fun sample(serverId: Int) = MetricHistoryEntity(
            serverId = serverId, timestamp = now, cpuUsage = 1f, ramUsage = 1f, diskUsage = 1f,
            latency = 1, networkIn = 0f, networkOut = 0f,
        )
        repository.insertMetrics(listOf(sample(doomed), sample(kept)))
        assertTrue("A deleted host's sample must not land as an orphan", repository.getMetricsForServer(doomed).isEmpty())
        assertEquals("A live host's sample in the same batch is still stored", 1, repository.getMetricsForServer(kept).size)
    }

    private val hosts = QuietHosts()

    /** Holds back the answer of the ViewModel's first read of [key], once the database has given it. */
    private class LateRead {
        @Volatile var key: String? = null
        val answered = CompletableDeferred<Unit>()
        val deliver = CompletableDeferred<Unit>()

        fun over(db: AppDatabase): AppDatabase {
            val settings = db.appSettingDao()
            val late = object : AppSettingDao by settings {
                override suspend fun getSetting(key: String): AppSettingEntity? {
                    val row = settings.getSetting(key)
                    if (key == this@LateRead.key && answered.complete(Unit)) deliver.await()
                    return row
                }
            }
            return spyk(db) { every { appSettingDao() } returns late }
        }
    }

    private lateinit var main: ExecutorCoroutineDispatcher

    private suspend fun <T> onMain(block: () -> T): T = withContext(main) { block() }

    private suspend fun awaitTrue(condition: suspend () -> Boolean) = withTimeout(10_000) {
        while (!condition()) delay(10)
    }

    private fun withHosts(read: LateRead? = null, block: suspend (AppViewModel, AppRepository, Int, Int) -> Unit) = runBlocking {
        // Real time: AppViewModel deliberately does database work on Dispatchers.IO.
        main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        Dispatchers.setMain(main)
        val store = ViewModelStore()
        try {
            val application = ApplicationProvider.getApplicationContext<Application>()
            val db = AppDatabase.getDatabase(application)
            withContext(Dispatchers.IO) { db.clearAllTables() }
            val repository = AppRepository(db)
            // Port 1 on this machine refuses at once, so opening Files fails without a wait.
            val ids = listOf("Kept", "Doomed").map { name ->
                repository.insertServer(ServerEntity(name = name, host = "127.0.0.1", port = 1, username = "fixture")).toInt()
            }
            read?.let { AppDatabase.replaceForTests(it.over(db)) }
            val model = try {
                withContext(main) { AppViewModel(application, hosts) }
            } finally {
                AppDatabase.replaceForTests(db)
            }
            store.put("test", model)
            awaitTrue { model.servers.value.count { it.id in ids } == 2 }
            block(model, repository, ids[0], ids[1])
        } finally {
            try {
                clearViewModelsAndAwaitTerminalJobs(store, main)
            } finally {
                Dispatchers.resetMain()
                main.close()
            }
        }
    }
}
