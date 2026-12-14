package com.jetsetslow.omniterm

import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.TerraformConfigEntity
import com.jetsetslow.omniterm.data.TfVariable
import com.jetsetslow.omniterm.data.generateVariablesTf
import com.jetsetslow.omniterm.ui.AppViewModel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

/**
 * Plans (and applies) a saved Terraform config on the repository's runtime fixture: files
 * sync to the control host's persistent config dir and `terraform` runs there — the real
 * pinned binary in the docker-host image, or the echoing stub (start.sh) where absent.
 * The config declares only an output over a variable, so the real binary needs no
 * provider downloads.
 *
 * Run with `./scripts/test-hosts.sh suite E2eTerraformRunTest
 * omniterm_e2e_terraform=yes host port user pass`.
 */
class E2eTerraformRunTest {
    @get:Rule val composeRule = createAndroidComposeRule<MainActivity>()

    @Test
    fun configSyncsAndPlansThenAppliesOnTheControlHost() = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("omniterm_e2e_terraform") == "yes")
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
            val pid = repository.insertTerraformConfig(
                TerraformConfigEntity(
                    name = "E2E Config",
                    controlHostId = control.id,
                    mainTf = "# e2e marker\noutput \"e2e_region\" {\n  value = var.region\n}\n",
                    variablesTf = generateVariablesTf(listOf(TfVariable("region", "test-region"))),
                    createdAt = 1L,
                    updatedAt = 1L,
                ),
            ).toInt()
            id = pid
            val plan = vm.runTerraformPlan(pid)
            val stubbed = plan.contains("E2E-STUB terraform plan")
            // "No changes" is also a successful plan: the persistent remote state from an
            // earlier run of this suite (same config id on a fresh DB) already holds the output.
            assertTrue(
                "plan ran: $plan",
                stubbed || plan.contains("e2e_region") && plan.contains("test-region") || plan.contains("No changes"),
            )
            // Real terraform resolving var.region to the variables.tf default proves both
            // files synced; the stub proves it by echoing them.
            assertTrue(
                "both files synced: $plan",
                stubbed && plan.contains("e2e marker") && plan.contains("variable \"region\"") ||
                    !stubbed && (plan.contains("e2e_region") || plan.contains("No changes")),
            )
            val apply = vm.applyTerraform(pid)
            assertTrue(
                "apply ran: $apply",
                apply.contains("E2E-STUB terraform apply") || apply.contains("Apply complete"),
            )
        } finally {
            // Via the ViewModel so the remote state dir is removed too (next run starts clean).
            id?.let { pid -> repository.getTerraformConfig(pid)?.let { vm.deleteTerraformConfig(it) } }
            E2eLabHosts.remove(vm, CONTROL)
        }
    }

    private companion object {
        const val CONTROL = "E2E Terraform Control"
    }
}
