package com.jetsetslow.omniterm

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertIsNotSelected
import androidx.test.espresso.Espresso
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.data.AnsiblePlaybookEntity
import com.jetsetslow.omniterm.data.AnsibleTask
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.AutomationGrantEntity
import com.jetsetslow.omniterm.data.PlaybookForm
import com.jetsetslow.omniterm.data.Proxmox
import com.jetsetslow.omniterm.data.ProxmoxServerEntity
import com.jetsetslow.omniterm.data.QuickScriptEntity
import com.jetsetslow.omniterm.data.RunNotify
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.data.generatePlaybookYaml
import com.jetsetslow.omniterm.ui.AnsiblePlaybooksView
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.AutomationToolView
import com.jetsetslow.omniterm.ui.FullScreenEditorHost
import com.jetsetslow.omniterm.ui.LocalFullScreenEditorHost
import com.jetsetslow.omniterm.ui.ProxmoxToolView
import com.jetsetslow.omniterm.ui.theme.MyApplicationTheme
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assume.assumeFalse
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.concurrent.Executors

/**
 * The button audit's per-row menus: BT-47 (the Proxmox guest dialog), BT-48 (an automation
 * token's card) and BT-49 (a task in the playbook editor) keep the frequent action visible, put
 * the rest in the shared ⋮ menu, and still confirm every destructive one.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
// No phone-size qualifier: on a screen wider than 320 dp, Robolectric measures a dialog at 320 dp and
// at full width in turn without end once it holds a full-width text field or a tab row, also with
// plain Material components (robolectric/robolectric#8460). These dialogs have one or the other.
@Config(sdk = [35])
@OptIn(ExperimentalCoroutinesApi::class)
class ButtonAuditRobolectricTest {

    @get:Rule val compose = createComposeRule()

    // A Proxmox token secret is encrypted at rest, as the app does.
    @get:Rule val keyStore = TestAndroidKeyStore()

    @Before
    fun skipOnAarch64() {
        assumeFalse(
            "Robolectric native runtime is not available on Linux aarch64 hosts.",
            System.getProperty("os.name").equals("Linux", ignoreCase = true) &&
                System.getProperty("os.arch").equals("aarch64", ignoreCase = true),
        )
    }

    // ── BT-47: the Proxmox guest dialog ──

    @Test
    fun aRunningGuestKeepsShutDownAndRebootVisibleAndPutsStopInItsMenu() = withModel { model, repository, main ->
        val serverId = runBlocking {
            withContext(Dispatchers.IO) {
                repository.insertProxmoxServer(
                    ProxmoxServerEntity(name = "Lab", host = "127.0.0.1", port = 1, tokenId = "fixture@pve!phone", tokenSecret = "fixture-secret"),
                ).toInt()
            }
        }
        runBlocking { waitWhileOnMain(main) { model.proxmoxServers.value.none { it.id == serverId } } }
        val running = guest(100, "web", running = true)
        val stopped = guest(101, "db", running = false)
        val template = guest(9000, "debian", running = false, template = true)
        runBlocking {
            withContext(main) {
                model.proxmoxViews[serverId] = AppViewModel.ProxmoxView(
                    overview = Proxmox.Overview(
                        version = "8.4.1",
                        nodes = emptyList(),
                        guests = listOf(running, stopped, template),
                        backups = emptyList(),
                    ),
                )
            }
        }
        compose.setContent {
            MyApplicationTheme {
                CompositionLocalProvider(LocalLifecycleOwner provides AnyThreadLifecycle) { ProxmoxToolView(model) }
            }
        }

        awaitTag("proxmox.status.$serverId")
        openGuest(serverId, 100)
        compose.onNodeWithTag("proxmox.power.shutdown").assertExists()
        compose.onNodeWithTag("proxmox.power.start").assertDoesNotExist()
        compose.onNodeWithTag("proxmox.power.reboot").assertExists()
        compose.onNodeWithTag("proxmox.power.stop").assertDoesNotExist()

        compose.onNodeWithTag("proxmox.power.more").performScrollTo().performClick()
        compose.onNodeWithTag("proxmox.power.stop").assertExists()
        compose.onNodeWithTag("proxmox.power.stop").performClick()
        compose.onNodeWithText("Stop VM 100 (web)?").assertExists()
        compose.onNodeWithTag("confirm.cancel").performClick()
        compose.onNodeWithTag("proxmox.guest.close").performClick()

        openGuest(serverId, 101)
        compose.onNodeWithTag("proxmox.power.start").assertExists()
        compose.onNodeWithTag("proxmox.power.shutdown").assertDoesNotExist()
        compose.onNodeWithTag("proxmox.power.more").assertDoesNotExist()
        compose.onNodeWithTag("proxmox.guest.close").performClick()

        openGuest(serverId, 9000)
        compose.onNodeWithTag("proxmox.power.start").assertDoesNotExist()
        compose.onNodeWithTag("proxmox.power.shutdown").assertDoesNotExist()
        compose.onNodeWithTag("proxmox.power.more").assertDoesNotExist()
    }

    /**
     * Opens a guest's dialog. The server and each dialog's snapshots are read as they open, fail
     * here and show an error that moves what is on screen: a tap aimed before that misses.
     */
    private fun openGuest(serverId: Int, vmid: Int) {
        compose.onNodeWithTag("proxmox.guest.$serverId.$vmid").performScrollTo().performClick()
        awaitTag("proxmox.snap.error")
    }

    private fun awaitTag(tag: String) =
        compose.waitUntil(10_000) { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }

    private fun guest(vmid: Int, name: String, running: Boolean, template: Boolean = false) = Proxmox.Guest(
        node = "pve1",
        vmid = vmid,
        type = "qemu",
        name = name,
        status = if (running) "running" else "stopped",
        cpu = null,
        cpus = null,
        memUsed = null,
        memTotal = null,
        uptime = null,
        template = template,
    )

    // ── BT-48: an automation token's card ──

    @Test
    @Config(qualifiers = "w411dp-h891dp")
    fun aGrantShowsItsUsesAndNotificationsAndKeepsEditAndRevokeInItsMenu() = withModel { model, repository, main ->
        val hostId = seedHost(repository)
        val grantId = runBlocking {
            withContext(Dispatchers.IO) {
                repository.insertScript(QuickScriptEntity(emoji = "", name = "Uptime", command = "uptime", color = "cyan"))
                val scriptId = repository.getAllScripts().single { it.name == "Uptime" }.id
                repository.insertAutomationGrant(
                    AutomationGrantEntity(scriptId = scriptId, serverIds = hostId.toString(), tokenHash = "fixture-hash", label = "Fixture token", createdAt = 1),
                )
            }
        }
        compose.setContent {
            MyApplicationTheme {
                CompositionLocalProvider(LocalLifecycleOwner provides AnyThreadLifecycle) { AutomationToolView(model) }
            }
        }
        compose.waitUntil(10_000) {
            compose.onAllNodesWithTag("automation.grant.$grantId").fetchSemanticsNodes().isNotEmpty()
        }

        compose.onNodeWithTag("automation.grant.$grantId.uses").assertExists()
        compose.onNodeWithTag("automation.grant.$grantId.edit").assertDoesNotExist()
        compose.onNodeWithTag("automation.grant.$grantId.revoke").assertDoesNotExist()
        RunNotify.ALL.forEach { choice -> compose.onNodeWithTag("automation.grant.$grantId.notify.$choice").assertDoesNotExist() }

        compose.onNodeWithTag("automation.grant.$grantId.more").performClick()
        compose.onNodeWithTag("automation.grant.$grantId.edit").assertExists()
        compose.onNodeWithTag("automation.grant.$grantId.revoke").assertExists()
        Espresso.pressBack()

        compose.onNodeWithTag("automation.grant.$grantId.notify").assert(hasText("Running and failures")).performClick()
        compose.onNodeWithTag("automation.grant.$grantId.notify.${RunNotify.FAILURES}").assertIsSelected()
        compose.onNodeWithTag("automation.grant.$grantId.notify.${RunNotify.OFF}").assertIsNotSelected()

        compose.onNodeWithTag("automation.grant.$grantId.notify.${RunNotify.ALWAYS}").performClick()
        runBlocking {
            withTimeout(5_000) {
                while (repository.automationGrantById(grantId)?.notify != RunNotify.ALWAYS) delay(20)
            }
        }

        compose.onNodeWithTag("automation.grant.$grantId.more").performClick()
        compose.onNodeWithTag("automation.grant.$grantId.revoke").performClick()
        compose.onNodeWithTag("automation.revoke.confirm").assertExists()
        compose.onNodeWithTag("automation.revoke.confirm").performClick()
        compose.waitUntil(10_000) {
            compose.onAllNodesWithTag("automation.grant.$grantId").fetchSemanticsNodes().isEmpty()
        }
    }

    // ── BT-49: a task in the playbook editor ──

    @Test
    fun theFirstTaskOffersMoveDownButNoMoveUp() = withPlaybookEditor { _, _, _ ->
        compose.onNodeWithTag("automation.playbook.task.0.module").assertExists()
        compose.onNodeWithTag("automation.playbook.task.0.moveUp").assertDoesNotExist()
        compose.onNodeWithTag("automation.playbook.task.0.moveDown").assertDoesNotExist()
        compose.onNodeWithTag("automation.playbook.task.0.delete").assertDoesNotExist()

        compose.onNodeWithTag("automation.playbook.task.0.more").performScrollTo().performClick()
        compose.onNodeWithTag("automation.playbook.task.0.moveUp").assertDoesNotExist()
        compose.onNodeWithTag("automation.playbook.task.0.moveDown").assertExists()
        compose.onNodeWithTag("automation.playbook.task.0.delete").assertExists()
    }

    @Test
    fun theLastTaskOffersMoveUpButNoMoveDown() = withPlaybookEditor { _, _, _ ->
        compose.onNodeWithTag("automation.playbook.task.1.more").performScrollTo().performClick()
        compose.onNodeWithTag("automation.playbook.task.1.moveUp").assertExists()
        compose.onNodeWithTag("automation.playbook.task.1.moveDown").assertDoesNotExist()
    }

    @Test
    fun deletingATaskAsksFirstAndKeepsTheRowUntilConfirmed() = withPlaybookEditor { _, _, _ ->
        compose.onNodeWithTag("automation.playbook.task.0.card").assertExists()
        compose.onNodeWithTag("automation.playbook.task.1.card").assertExists()

        compose.onNodeWithTag("automation.playbook.task.0.more").performScrollTo().performClick()
        compose.onNodeWithTag("automation.playbook.task.0.delete").performClick()
        compose.onNodeWithText("Delete task 1?").assertExists()
        compose.onNodeWithTag("automation.playbook.task.0.card").assertExists()
        compose.onNodeWithTag("automation.playbook.task.1.card").assertExists()

        compose.onNodeWithTag("confirm.ok").performClick()
        compose.onNodeWithTag("automation.playbook.task.1.card").assertDoesNotExist()
        compose.onNodeWithTag("automation.playbook.task.0.card").assertExists()
    }

    private fun withPlaybookEditor(block: (AppViewModel, AppRepository, CoroutineDispatcher) -> Unit) = withModel { model, repository, main ->
        val host = runBlocking {
            withContext(Dispatchers.IO) {
                val hostId = repository.insertServer(ServerEntity(name = "Lab", host = "lab.invalid", username = "fixture")).toInt()
                repository.insertAnsiblePlaybook(
                    AnsiblePlaybookEntity(
                        name = "Play",
                        controlHostId = hostId,
                        rawYaml = generatePlaybookYaml(
                            PlaybookForm(
                                name = "Play",
                                group = "",
                                tasks = listOf(AnsibleTask.Shell("one", "true"), AnsibleTask.Shell("two", "true")),
                            ),
                        ),
                    ),
                )
                checkNotNull(repository.getServerById(hostId))
            }
        }
        val playbook = runBlocking { withContext(Dispatchers.IO) { repository.getAllAnsiblePlaybooks().single() } }
        runBlocking { withContext(main) { model.openAnsiblePlaybookEditor(playbook) } }
        compose.setContent {
            MyApplicationTheme {
                CompositionLocalProvider(
                    LocalLifecycleOwner provides AnyThreadLifecycle,
                    LocalFullScreenEditorHost provides remember { FullScreenEditorHost() },
                ) { AnsiblePlaybooksView(model, host) }
            }
        }
        compose.onNodeWithTag("automation.playbook.tab.tasks").performClick()
        block(model, repository, main)
    }

    // ── The harness ──

    private fun seedHost(repository: AppRepository): Int = runBlocking {
        withContext(Dispatchers.IO) {
            repository.insertServer(ServerEntity(name = "Lab", host = "lab.invalid", username = "fixture")).toInt()
        }
    }

    private fun withModel(block: (AppViewModel, AppRepository, CoroutineDispatcher) -> Unit) {
        val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        Dispatchers.setMain(main)
        val store = ViewModelStore()
        try {
            val application = ApplicationProvider.getApplicationContext<Application>()
            val db = AppDatabase.getDatabase(application)
            runBlocking { withContext(Dispatchers.IO) { db.clearAllTables() } }
            val repository = AppRepository(db)
            val model = runBlocking { withContext(main) { AppViewModel(application, QuietHosts()) } }
            store.put("test", model)
            block(model, repository, main)
        } finally {
            runBlocking {
                try {
                    clearViewModelsAndAwaitTerminalJobs(store, main)
                } finally {
                    Dispatchers.resetMain()
                    main.close()
                }
            }
        }
    }
}
