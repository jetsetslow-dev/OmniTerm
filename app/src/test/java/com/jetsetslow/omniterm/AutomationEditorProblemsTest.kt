package com.jetsetslow.omniterm

import com.jetsetslow.omniterm.data.AnsibleTask
import com.jetsetslow.omniterm.ui.TaskProblem
import com.jetsetslow.omniterm.ui.ansibleTasksProblems
import com.jetsetslow.omniterm.ui.automationTargetMatchesGroup
import com.jetsetslow.omniterm.ui.isValidTerraformVarName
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
    fun literal_all_targets_every_host_like_the_runner() {
        assertTrue(automationTargetMatchesGroup("all", "prod"))
        assertTrue(automationTargetMatchesGroup("all", null))
        assertTrue(automationTargetMatchesGroup("", "prod"))
        assertTrue(automationTargetMatchesGroup("prod", "prod"))
        assertFalse(automationTargetMatchesGroup("prod", "dev"))
        assertFalse(automationTargetMatchesGroup("prod", null))
    }
}
