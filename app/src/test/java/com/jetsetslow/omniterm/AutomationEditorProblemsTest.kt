package com.jetsetslow.omniterm

import com.jetsetslow.omniterm.data.AnsibleTask
import com.jetsetslow.omniterm.data.PlaybookForm
import com.jetsetslow.omniterm.data.TfVariable
import com.jetsetslow.omniterm.data.generatePlaybookYaml
import com.jetsetslow.omniterm.ui.TaskProblem
import com.jetsetslow.omniterm.ui.ansibleEffectivePlaybookName
import com.jetsetslow.omniterm.ui.ansibleTasksProblems
import com.jetsetslow.omniterm.ui.automationTargetMatchesGroup
import com.jetsetslow.omniterm.ui.isValidTerraformVarName
import com.jetsetslow.omniterm.ui.terraformBlankNameVarRows
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The editor problems the Ansible and Terraform dialogs count and mark, without a screen. */
class AutomationEditorProblemsTest {

    @Test
    fun later_duplicate_task_names_are_flagged_first_occurrence_is_not() {
        val problems = ansibleTasksProblems(
            listOf(
                AnsibleTask.Shell("install", "apt update"),
                AnsibleTask.Shell("configure", "echo hi"),
                AnsibleTask.Shell(" install ", "apt upgrade"),
                AnsibleTask.Shell("install", "echo again"),
            ),
        )
        assertEquals(emptyList<TaskProblem>(), problems[0])
        assertEquals(emptyList<TaskProblem>(), problems[1])
        assertEquals(listOf(TaskProblem.DUPLICATE_NAME), problems[2])
        assertEquals(listOf(TaskProblem.DUPLICATE_NAME), problems[3])
        // The dialog's summary is the sum of these lists, so a duplicate counts there too.
        assertEquals(2, problems.sumOf { it.size })
    }

    @Test
    fun blank_task_names_are_missing_not_duplicates() {
        val problems = ansibleTasksProblems(
            listOf(AnsibleTask.Shell("", "true"), AnsibleTask.Shell(" ", "true")),
        )
        assertTrue(problems.all { it == listOf(TaskProblem.NAME) })
    }

    @Test
    fun terraform_variable_names_follow_the_identifier_rule() {
        for (valid in listOf("region", "_private", "A1", "a_b_C_9")) {
            assertTrue(valid, isValidTerraformVarName(valid))
        }
        for (invalid in listOf("1region", "my-var", "my var", "var.name", "region!", "")) {
            assertFalse(invalid, isValidTerraformVarName(invalid))
        }
    }

    @Test
    fun raw_mode_counts_the_yaml_name_not_the_disabled_field() {
        // A new playbook written raw-first: the (disabled) name field is still blank,
        // the YAML names the play — validation must count the YAML, as the save does,
        // or the playbook could never be saved.
        val rawYaml = generatePlaybookYaml(
            PlaybookForm(name = "From the YAML", group = "", tasks = listOf(AnsibleTask.Shell("t", "true"))),
        )
        assertEquals("From the YAML", ansibleEffectivePlaybookName(rawMode = true, stateName = "", rawText = rawYaml))
        // A YAML with no play name is still nameless, however the field reads.
        assertEquals("", ansibleEffectivePlaybookName(rawMode = true, stateName = "Stale field", rawText = "- hosts: all\n"))
        // Visual mode keeps counting the form's own field.
        assertEquals("Form name", ansibleEffectivePlaybookName(rawMode = false, stateName = "Form name", rawText = rawYaml))
        assertEquals("", ansibleEffectivePlaybookName(rawMode = false, stateName = "", rawText = rawYaml))
    }

    @Test
    fun blank_terraform_variable_names_are_problems_with_or_without_a_default() {
        // Generation drops blank-named rows, so every one must count in the editor —
        // including a row carrying no default, which used to vanish silently on save.
        assertEquals(
            listOf(true, false, true, false),
            terraformBlankNameVarRows(
                listOf(
                    TfVariable("", ""),
                    TfVariable("region", ""),
                    TfVariable("  ", "eu-west-1"),
                    TfVariable(" zone ", "eu-west-1"),
                ),
            ),
        )
    }

    @Test
    fun literal_all_targets_every_host_like_the_runner() {
        assertTrue(automationTargetMatchesGroup("all", "prod"))
        assertTrue(automationTargetMatchesGroup("all", null))
        assertTrue(automationTargetMatchesGroup("", "prod"))
        assertTrue(automationTargetMatchesGroup("", null))
        assertTrue(automationTargetMatchesGroup("prod", "prod"))
        assertFalse(automationTargetMatchesGroup("prod", "dev"))
        assertFalse(automationTargetMatchesGroup("prod", null))
    }
}
