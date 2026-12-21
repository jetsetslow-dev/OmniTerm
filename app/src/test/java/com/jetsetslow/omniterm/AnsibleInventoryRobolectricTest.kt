package com.jetsetslow.omniterm

import android.app.Application
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.data.AnsiblePlaybookEntity
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.data.ssh.SshCredentials
import com.jetsetslow.omniterm.data.ssh.SshTransport
import com.jetsetslow.omniterm.data.ssh.TerminalSession
import com.jetsetslow.omniterm.ui.AppViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

/**
 * What an Ansible run actually syncs to its control host: the generated inventory, captured
 * from the stdin-fed file writes, so the credential mapping the view model builds (become
 * password, route refusals) is pinned where it is made — not only in the pure generator.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class AnsibleInventoryRobolectricTest {
    @get:Rule val keyStore = TestAndroidKeyStore()

    /**
     * U4-3: a host whose sudo password equals its login password (the usual Linux setup) must
     * still get `ansible_become_password` in the inventory. Ansible never falls back to
     * `ansible_password` for become, so omitting it made every `become: true` task fail with
     * "Missing sudo password" on exactly those hosts.
     */
    @Test
    fun becomePasswordIsSentEvenWhenItEqualsTheLoginPassword() = runBlocking {
        val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        Dispatchers.setMain(main)
        val store = ViewModelStore()
        val transport = CapturingTransport()
        var controlId = 0
        var targetId = 0
        var playbookId = 0
        try {
            val application = ApplicationProvider.getApplicationContext<Application>()
            val repository = AppRepository(AppDatabase.getDatabase(application))
            controlId = repository.insertServer(
                ServerEntity(name = "Control", host = "control.invalid", username = "fixture"),
            ).toInt()
            targetId = repository.insertServer(
                ServerEntity(
                    name = "Target", host = "target.invalid", username = "fixture",
                    authType = "password", authPassword = "same-password", sudoPassword = "same-password",
                ),
            ).toInt()
            playbookId = repository.insertAnsiblePlaybook(
                AnsiblePlaybookEntity(
                    name = "Fixture playbook",
                    controlHostId = controlId,
                    rawYaml = "- hosts: all\n  tasks: []\n",
                ),
            ).toInt()
            val model = withContext(main) { AppViewModel(application, transport) }
            store.put("test", model)
            waitWhileOnMain(main, 10_000) { model.servers.value.none { it.id == targetId } }

            withContext(main) { model.runAnsiblePlaybook(playbookId, checkMode = false) }

            val inventory = transport.writtenFiles.single { it.first.endsWith("/inventory.yml") }.second
            assertTrue(
                "the become password is in the inventory:\n$inventory",
                inventory.contains("ansible_become_password:") && inventory.contains("same-password"),
            )
        } finally {
            clearViewModelsAndAwaitTerminalJobs(store, main)
            // The test DB is shared across classes: leave no hosts behind for the next one
            // (a leftover fleet host would join its Ansible inventory and its pinned-key note).
            runBlocking {
                val repository = AppRepository(AppDatabase.getDatabase(ApplicationProvider.getApplicationContext<Application>()))
                if (playbookId != 0) repository.getAnsiblePlaybook(playbookId)?.let { repository.deleteAnsiblePlaybook(it) }
                listOf(controlId, targetId).filter { it != 0 }.forEach { id ->
                    repository.getServerById(id)?.let { repository.deleteServer(it) }
                }
            }
            Dispatchers.resetMain()
            main.close()
        }
    }

    /**
     * U4-7: a target reached through a jump host or proxy is dialled by this phone through
     * that route, but Ansible runs on the control host, which has none of it. The run must
     * refuse that target up front with a per-host reason and leave it out of the inventory,
     * never dial its saved address directly from the control host.
     */
    @Test
    fun jumpTargetsAreRefusedWithAReasonAndLeftOutOfTheInventory() = runBlocking {
        val (jumpInventory, jumpOutput) = runAnsibleWith(
            ServerEntity(
                name = "Jumped", host = "jumped.invalid", username = "fixture",
                authType = "password", authPassword = "pw-jumped",
                proxyType = "ssh", proxyHost = "jump.invalid", proxyPort = 22, proxyUser = "jumpuser",
            ),
        )
        assertTrue("the refusal names the host and its jump route:\n$jumpOutput", "Jumped" in jumpOutput && "jump" in jumpOutput.lowercase())
        assertTrue("the jumped target is not in the inventory:\n$jumpInventory", "jumped.invalid" !in jumpInventory)
    }

    /**
     * U4-7: a tunnel is this phone's way to a host away from home; the control host on the LAN
     * reaches the saved address itself. Whether the phone uses the tunnel right now depends on
     * its Wi-Fi, so a tunnelled target must stay in the inventory at its saved address, never
     * at the tunnel address and never refused.
     */
    @Test
    fun aTunnelledTargetStaysInTheInventoryAtItsSavedAddress() = runBlocking {
        val (tunnelInventory, tunnelOutput) = runAnsibleWith(
            ServerEntity(
                name = "Tunnels", host = "tunneled.invalid", username = "fixture",
                authType = "password", authPassword = "pw-tunneled",
                tunnelId = 999, tunnelHost = "100.64.0.9",
            ),
        )
        assertTrue("the tunnelled target is in the inventory at its saved address:\n$tunnelInventory", "tunneled.invalid" in tunnelInventory)
        assertTrue("never at the tunnel address:\n$tunnelInventory", "100.64.0.9" !in tunnelInventory)
        assertTrue("nothing is skipped:\n$tunnelOutput", "Skipping Tunnels" !in tunnelOutput)
    }

    /** Runs a blank-group playbook from a fresh control host against [target]; returns (inventory, output). */
    private suspend fun runAnsibleWith(target: ServerEntity): Pair<String, String> {
        val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        Dispatchers.setMain(main)
        val store = ViewModelStore()
        val transport = CapturingTransport()
        var controlId = 0
        var targetId = 0
        var playbookId = 0
        try {
            val application = ApplicationProvider.getApplicationContext<Application>()
            val repository = AppRepository(AppDatabase.getDatabase(application))
            controlId = repository.insertServer(
                ServerEntity(name = "Control", host = "control.invalid", username = "fixture"),
            ).toInt()
            targetId = repository.insertServer(target).toInt()
            playbookId = repository.insertAnsiblePlaybook(
                AnsiblePlaybookEntity(
                    name = "Fixture playbook",
                    controlHostId = controlId,
                    rawYaml = "- hosts: all\n  tasks: []\n",
                ),
            ).toInt()
            val model = withContext(main) { AppViewModel(application, transport) }
            store.put("test", model)
            waitWhileOnMain(main, 10_000) { model.servers.value.none { it.id == targetId } }
            withContext(main) { model.runAnsiblePlaybook(playbookId, checkMode = false) }
            val inventory = transport.writtenFiles.single { it.first.endsWith("/inventory.yml") }.second
            val output = withContext(main) { model.automationOutput }
            return inventory to output
        } finally {
            clearViewModelsAndAwaitTerminalJobs(store, main)
            runBlocking {
                val repository = AppRepository(AppDatabase.getDatabase(ApplicationProvider.getApplicationContext<Application>()))
                if (playbookId != 0) repository.getAnsiblePlaybook(playbookId)?.let { repository.deleteAnsiblePlaybook(it) }
                listOf(controlId, targetId).filter { it != 0 }.forEach { id ->
                    repository.getServerById(id)?.let { repository.deleteServer(it) }
                }
            }
            Dispatchers.resetMain()
            main.close()
        }
    }

    /** Records every stdin-fed file write by path; the playbook stream answers success. */
    private class CapturingTransport : SshTransport {
        val writtenFiles = CopyOnWriteArrayList<Pair<String, String>>()

        override suspend fun exec(creds: SshCredentials, command: String, stdin: String?): String {
            if ("OT-WRITTEN" in command && stdin != null) {
                val path = command.substringAfter("cat > ").substringBefore(" &&").trim().removeSurrounding("'")
                writtenFiles.add(path to stdin)
            }
            return when {
                command == "pwd" -> "/home/fixture\n"
                "OT-WRITTEN" in command -> "OT-WRITTEN\n"
                else -> ""
            }
        }

        override suspend fun execStream(
            creds: SshCredentials,
            command: String,
            stdin: String?,
            onChunk: suspend (String) -> Unit,
        ): String {
            if ("ansible-playbook" in command) {
                onChunk("ok\nOMNITERM_RC=0\n")
                return "ok\nOMNITERM_RC=0\n"
            }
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
