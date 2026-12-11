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
 * Plans (and applies, against the stub) a saved Terraform config on the repository's
 * runtime fixture: files sync to the control host's persistent config dir, the stub
 * `terraform` there echoes them, and streamed output comes back.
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
        val control = E2eLabHosts.add(
            vm, CONTROL,
            E2eArgs.require("host"),
            E2eArgs.require("port").toInt(),
            E2eArgs.require("user"),
            E2eArgs.require("pass"),
        ).also { E2eLabHosts.connectOnce(vm, it) }
        val id = repository.insertTerraformConfig(
            TerraformConfigEntity(
                name = "E2E Config",
                controlHostId = control.id,
                mainTf = "# e2e marker\nresource \"null_resource\" \"e2e\" {}\n",
                variablesTf = generateVariablesTf(listOf(TfVariable("region", "test-region"))),
                createdAt = 1L,
                updatedAt = 1L,
            ),
        ).toInt()
        try {
            val plan = vm.runTerraformPlan(id)
            assertTrue("stub planned: $plan", plan.contains("E2E-STUB terraform plan"))
            assertTrue("main.tf synced: $plan", plan.contains("e2e marker"))
            assertTrue("variables.tf synced: $plan", plan.contains("test-region"))
            val apply = vm.applyTerraform(id)
            assertTrue("stub applied: $apply", apply.contains("E2E-STUB terraform apply"))
        } finally {
            repository.getTerraformConfig(id)?.let { repository.deleteTerraformConfig(it) }
            E2eLabHosts.remove(vm, CONTROL)
        }
    }

    private companion object {
        const val CONTROL = "E2E Terraform Control"
    }
}
