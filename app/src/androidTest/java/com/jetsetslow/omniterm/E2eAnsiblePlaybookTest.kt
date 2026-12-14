package com.jetsetslow.omniterm

import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.jetsetslow.omniterm.data.AnsiblePlaybookEntity
import com.jetsetslow.omniterm.data.AnsibleTask
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.PlaybookForm
import com.jetsetslow.omniterm.data.generatePlaybookYaml
import com.jetsetslow.omniterm.ui.AppViewModel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

/**
 * Runs a saved playbook end to end against the repository's runtime fixture: the playbook
 * and a generated inventory sync to the control host (the stub `ansible-playbook` there
 * echoes its args and the synced files), and the streamed output comes back.
 *
 * Run with `./scripts/test-hosts.sh suite E2eAnsiblePlaybookTest
 * omniterm_e2e_ansible=yes host port user pass`.
 */
class E2eAnsiblePlaybookTest {
    @get:Rule val composeRule = createAndroidComposeRule<MainActivity>()

    @Test
    fun playbookSyncsAndRunsOnTheControlHost() = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("omniterm_e2e_ansible") == "yes")
        val vm = ViewModelProvider(composeRule.activity)[AppViewModel::class.java]
        val repository = AppRepository(AppDatabase.getDatabase(composeRule.activity))
        var id: Int? = null
        try {
            // The control host is added inside the try (U7-4): connectOnce failing here
            // must still reach the finally that removes the row, not leak it.
            val control = E2eLabHosts.add(
                vm, CONTROL,
                E2eArgs.require("host"),
                E2eArgs.require("port").toInt(),
                E2eArgs.require("user"),
                E2eArgs.require("pass"),
            ).also { E2eLabHosts.connectOnce(vm, it) }
            val playbook = AnsiblePlaybookEntity(
                name = "E2E Playbook",
                controlHostId = control.id,
                targetGroup = "",
                rawYaml = generatePlaybookYaml(
                    PlaybookForm(
                        name = "E2E Playbook",
                        group = "",
                        tasks = listOf(AnsibleTask.Shell("Say hello", "echo hello-from-playbook")),
                    ),
                ),
                createdAt = 1L,
                updatedAt = 1L,
            )
            val pid = repository.insertAnsiblePlaybook(playbook).toInt()
            id = pid
            val output = vm.runAnsiblePlaybook(pid, checkMode = false)
            // The docker fixture carries real ansible-core; the stub (start.sh) echoes the
            // synced files instead when no real binary is installed. Either way the run must
            // reach ansible-playbook with our playbook and pass its shell task.
            val stubbed = output.contains("E2E-STUB ansible-playbook")
            assertTrue("ansible ran: $output", stubbed || output.contains("PLAY [E2E Playbook]"))
            assertTrue("playbook task ran: $output", output.contains("Say hello"))
            assertTrue(
                "inventory reached ansible: $output",
                stubbed && output.contains("ansible_connection: local") ||
                    output.contains("E2E_Ansible_Control") && output.contains("failed=0"),
            )
        } finally {
            id?.let { pid -> repository.getAnsiblePlaybook(pid)?.let { repository.deleteAnsiblePlaybook(it) } }
            E2eLabHosts.remove(vm, CONTROL)
        }
    }

    private companion object {
        const val CONTROL = "E2E Ansible Control"
    }
}
