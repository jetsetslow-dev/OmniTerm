package com.jetsetslow.omniterm

import android.accessibilityservice.AccessibilityServiceInfo
import android.graphics.Rect
import android.view.accessibility.AccessibilityWindowInfo
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.lifecycle.ViewModelProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.INFRA_SECTION_ANSIBLE
import com.jetsetslow.omniterm.ui.INFRA_SECTION_CONTAINERS
import com.jetsetslow.omniterm.ui.INFRA_SECTION_TERRAFORM
import com.jetsetslow.omniterm.ui.Screen
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

/**
 * The Ansible playbook and Terraform config editors themselves (no other suite opens them; the
 * ansible-playbook/terraform-plan suites drive the ViewModel/YAML paths directly): a blank save
 * surfaces the problems summary and stays open, a shell task and a variable save through the
 * editors onto the lab host as control host, and each saved entry reopens through its card's
 * overflow Edit with its fields repopulated. Run with
 * `./scripts/test-hosts.sh suite E2eAutomationEditorsTest omniterm_e2e_automation_editors=yes`
 * (the sweep provisions the "E2E Foreground Demo" lab host as control host).
 */
class E2eAutomationEditorsTest {
    @get:Rule val composeRule = createAndroidComposeRule<MainActivity>()

    private fun shows(tag: String) = composeRule.showsNode(hasTestTag(tag))

    private fun awaitTag(tag: String, timeoutMs: Long = 15_000) =
        composeRule.waitUntil(timeoutMs) { shows(tag) }

    private fun awaitGone(tag: String, timeoutMs: Long = 15_000) =
        composeRule.waitUntil(timeoutMs) { !shows(tag) }

    /** The text a text field currently holds, read from its editable-text semantics. */
    private fun editableText(interaction: SemanticsNodeInteraction): String =
        interaction.fetchSemanticsNode().config.getOrNull(SemanticsProperties.EditableText)?.text.orEmpty()

    private fun editableText(tag: String): String = editableText(composeRule.onNodeWithTag(tag))

    /** Selects an editor tab by its test tag and waits for the tab change to settle. */
    private fun tapTab(tag: String) {
        composeRule.onNodeWithTag(tag).performScrollTo().performClick()
        composeRule.waitForIdle()
    }

    /** Re-picks [hostId] in a control-host picker (the editors pre-select the current host). */
    private fun pickControlHost(tag: String, hostId: Int) {
        composeRule.onNodeWithTag(tag).performClick()
        awaitTag("$tag.host.$hostId", 10_000)
        composeRule.onNodeWithTag("$tag.host.$hostId").performClick()
        composeRule.waitForIdle()
    }

    /** Edit is on the card where it fits; a narrow screen or large text puts it behind the card's ⋮. */
    private fun openEdit(actionsTag: String, editTag: String) {
        if (composeRule.onAllNodes(hasTestTag(editTag)).fetchSemanticsNodes().isEmpty()) {
            composeRule.onNodeWithTag(actionsTag).performScrollTo().performClick()
            awaitTag(editTag, 10_000)
            composeRule.onNodeWithTag(editTag).performClick()
        } else {
            composeRule.onNodeWithTag(editTag).performScrollTo().performClick()
        }
    }

    /** The editable field inside a tagged CodeEditor (its inner BasicTextField). */
    private fun codeInputUnder(containerTag: String): SemanticsNodeInteraction {
        val descendant = hasTestTag("code-editor-input") and hasAnyAncestor(hasTestTag(containerTag))
        val found = composeRule.onAllNodes(descendant, useUnmergedTree = true).fetchSemanticsNodes()
        return if (found.isNotEmpty()) {
            composeRule.onNode(descendant, useUnmergedTree = true)
        } else {
            composeRule.onNodeWithTag("code-editor-input", useUnmergedTree = true)
        }
    }

    private fun mainTfInput(): SemanticsNodeInteraction = codeInputUnder("automation.terraform.mainTf")

    /** Where on the screen the keyboard starts, or null while it is hidden. */
    private fun keyboardTop(): Int? = InstrumentationRegistry.getInstrumentation().uiAutomation.windows
        .firstOrNull { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }
        ?.let { window -> Rect().also(window::getBoundsInScreen).top }

    private fun bottomOnScreen(tag: String): Float =
        composeRule.onNodeWithTag(tag).fetchSemanticsNode().let { it.positionOnScreen.y + it.size.height }

    /** Typing in a tall editor covered Save and Cancel with the keyboard. */
    @Test fun saveStaysAboveTheKeyboard() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("omniterm_e2e_automation_editors") == "yes")
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        automation.serviceInfo = automation.serviceInfo.apply { flags = flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS }
        val vm = ViewModelProvider(composeRule.activity)[AppViewModel::class.java]
        composeRule.waitUntil(15_000) { vm.servers.value.any { it.name == HOST } }
        val originalScreen = vm.currentScreen
        val originalSelectedServerId = vm.selectedServerId
        try {
            composeRule.runOnUiThread {
                vm.isAppLocked = false
                vm.selectedServerId = vm.servers.value.single { it.name == HOST }.id
                vm.infraSection = INFRA_SECTION_TERRAFORM
                vm.navigateTo(Screen.Infra)
            }
            awaitTag("automation.terraform.add")
            composeRule.onNodeWithTag("automation.terraform.add").performClick()
            awaitTag("automation.terraform.tab.mainTf")
            tapTab("automation.terraform.tab.mainTf")
            mainTfInput().performClick()
            composeRule.waitUntil(15_000) { keyboardTop() != null }
            // The keyboard slides in, and the dialog moves with it.
            composeRule.waitUntil(10_000) { keyboardTop()?.let { bottomOnScreen("automation.terraform.save") <= it } == true }
        } finally {
            composeRule.runOnUiThread {
                vm.terraformConfigEditorDrafts.current?.let(vm::closeTerraformConfigEditor)
                vm.selectedServerId = originalSelectedServerId
                vm.navigateTo(originalScreen)
            }
        }
    }

    @Test fun ansibleAndTerraformEditorsSaveEditAndReopen() {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("omniterm_e2e_automation_editors") == "yes")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val repository = AppRepository(AppDatabase.getDatabase(context))
        val vm = ViewModelProvider(composeRule.activity)[AppViewModel::class.java]
        composeRule.waitUntil(15_000) { vm.servers.value.any { it.name == HOST } }
        val host = vm.servers.value.single { it.name == HOST }
        val originalScreen = vm.currentScreen
        val originalSelectedServerId = vm.selectedServerId

        fun playbookByName(name: String) =
            runBlocking { repository.getAllAnsiblePlaybooks().singleOrNull { it.name == name } }

        fun configByName(name: String) =
            runBlocking { repository.getAllTerraformConfigs().singleOrNull { it.name == name } }

        fun awaitPlaybook(name: String) {
            composeRule.waitUntil(10_000) { playbookByName(name) != null }
        }

        fun awaitConfig(name: String) {
            composeRule.waitUntil(10_000) { configByName(name) != null }
        }

        fun cleanUp() = runBlocking {
            repository.getAllAnsiblePlaybooks()
                .filter { it.name == PLAYBOOK_NAME || it.name == PLAYBOOK_RENAMED }
                .forEach { repository.deleteAnsiblePlaybook(it) }
            repository.getAllTerraformConfigs()
                .filter { it.name == TF_NAME }
                .forEach { repository.deleteTerraformConfig(it) }
        }

        var failure: Throwable? = null
        try {
            cleanUp()
            composeRule.runOnUiThread {
                vm.isAppLocked = false
                vm.selectedServerId = host.id
                vm.infraSection = INFRA_SECTION_ANSIBLE
                vm.navigateTo(Screen.Infra)
            }
            composeRule.waitUntil(15_000) {
                vm.currentScreen == Screen.Infra && vm.infraSection == INFRA_SECTION_ANSIBLE
            }
            composeRule.waitForIdle()

            // ── Ansible: a blank save shows the problems and keeps the dialog ──
            awaitTag("automation.playbook.add")
            composeRule.onNodeWithTag("automation.playbook.add").performClick()
            awaitTag("automation.playbook.name")
            composeRule.onNodeWithTag("automation.playbook.name").assertExists()
            composeRule.onNodeWithTag("automation.playbook.save").performClick()
            awaitTag("automation.playbook.problems")
            composeRule.onNodeWithTag("automation.playbook.problems").assertExists()
            composeRule.onNodeWithTag("automation.playbook.name").assertExists()

            // Fill the name, pick the control host, add one shell task, and save.
            composeRule.onNodeWithTag("automation.playbook.name").performScrollTo()
                .performTextReplacement(PLAYBOOK_NAME)
            pickControlHost("automation.playbook.control", host.id)
            tapTab("automation.playbook.tab.tasks")
            composeRule.onNodeWithTag("automation.playbook.addTask").performScrollTo().performClick()
            awaitTag("automation.playbook.task.0.name")
            // A new task is a shell task by default.
            val moduleText = composeRule.onNodeWithTag("automation.playbook.task.0.module")
                .fetchSemanticsNode().config[SemanticsProperties.Text].joinToString("") { it.text }
            assertEquals("Module: shell", moduleText.trim())
            composeRule.onNodeWithTag("automation.playbook.task.0.name").performScrollTo()
                .performTextReplacement(TASK_NAME)
            composeRule.onNodeWithTag("automation.playbook.task.0.command").performScrollTo()
                .performTextReplacement(TASK_COMMAND)
            composeRule.onNodeWithTag("automation.playbook.save").performClick()
            awaitPlaybook(PLAYBOOK_NAME)
            val savedPlaybook = playbookByName(PLAYBOOK_NAME)!!
            assertEquals(host.id, savedPlaybook.controlHostId)
            assertTrue(savedPlaybook.rawYaml, savedPlaybook.rawYaml.contains("\"$TASK_NAME\""))
            assertTrue(savedPlaybook.rawYaml, savedPlaybook.rawYaml.contains("\"$TASK_COMMAND\""))
            awaitGone("automation.playbook.name")

            // Reopen it from its card, rename it, and save again.
            openEdit(
                "automation.playbook.actions.${savedPlaybook.id}",
                "automation.playbook.edit.${savedPlaybook.id}",
            )
            awaitTag("automation.playbook.name")
            assertEquals(PLAYBOOK_NAME, editableText("automation.playbook.name"))
            tapTab("automation.playbook.tab.tasks")
            // A reopened existing task starts collapsed; expand it to read its fields.
            composeRule.onNodeWithTag("automation.playbook.task.0.header")
                .performScrollTo().performClick()
            awaitTag("automation.playbook.task.0.name")
            composeRule.onNodeWithTag("automation.playbook.task.0.name").performScrollTo()
            assertEquals(TASK_NAME, editableText("automation.playbook.task.0.name"))
            assertEquals(TASK_COMMAND, editableText("automation.playbook.task.0.command"))
            tapTab("automation.playbook.tab.setup")
            composeRule.onNodeWithTag("automation.playbook.name").performScrollTo()
                .performTextReplacement(PLAYBOOK_RENAMED)
            composeRule.onNodeWithTag("automation.playbook.save").performClick()
            awaitPlaybook(PLAYBOOK_RENAMED)
            val editedPlaybook = runBlocking { repository.getAnsiblePlaybook(savedPlaybook.id) }
            assertNotNull(editedPlaybook)
            assertEquals(PLAYBOOK_RENAMED, editedPlaybook!!.name)
            assertTrue(editedPlaybook.rawYaml, editedPlaybook.rawYaml.contains("\"$TASK_COMMAND\""))
            awaitGone("automation.playbook.name")

            // ── Terraform: a blank main.tf is flagged inline, then the config saves ──
            composeRule.runOnUiThread { vm.infraSection = INFRA_SECTION_TERRAFORM }
            composeRule.waitUntil(15_000) { vm.infraSection == INFRA_SECTION_TERRAFORM }
            composeRule.waitForIdle()
            awaitTag("automation.terraform.add")
            composeRule.onNodeWithTag("automation.terraform.add").performClick()
            awaitTag("automation.terraform.name")
            tapTab("automation.terraform.tab.config")
            composeRule.onNodeWithTag("automation.terraform.name").assertExists()
            composeRule.onNodeWithTag("automation.terraform.name").performTextReplacement(TF_NAME)
            composeRule.onNodeWithTag("automation.terraform.save").performClick()
            // The blank save jumps to the first flagged tab; the main.tf problem is on its tab.
            tapTab("automation.terraform.tab.mainTf")
            awaitTag("automation.terraform.mainTf.problem")
            composeRule.onNodeWithTag("automation.terraform.mainTf.problem").assertExists()
            tapTab("automation.terraform.tab.config")
            composeRule.onNodeWithTag("automation.terraform.name").assertExists()

            pickControlHost("automation.terraform.control", host.id)
            tapTab("automation.terraform.tab.variables")
            composeRule.onNodeWithTag("automation.terraform.addVariable").performScrollTo().performClick()
            awaitTag("automation.terraform.var.0.name")
            composeRule.onNodeWithTag("automation.terraform.var.0.name").performScrollTo()
                .performTextReplacement(VAR_NAME)
            composeRule.onNodeWithTag("automation.terraform.var.0.value").performScrollTo()
                .performTextReplacement(VAR_VALUE)
            tapTab("automation.terraform.tab.mainTf")
            composeRule.onNodeWithTag("automation.terraform.mainTf").performScrollTo().assertExists()
            mainTfInput().performTextReplacement(MAIN_TF)
            assertEquals(MAIN_TF, editableText(mainTfInput()))
            composeRule.onNodeWithTag("automation.terraform.save").performClick()
            awaitConfig(TF_NAME)
            val savedConfig = configByName(TF_NAME)!!
            assertEquals(host.id, savedConfig.controlHostId)
            assertTrue(savedConfig.mainTf, savedConfig.mainTf.contains("output \"x\""))
            assertTrue(savedConfig.mainTf, savedConfig.mainTf.contains("value = 1"))
            assertTrue(savedConfig.variablesTf, savedConfig.variablesTf.contains("\"$VAR_NAME\""))
            assertTrue(savedConfig.variablesTf, savedConfig.variablesTf.contains("\"$VAR_VALUE\""))
            awaitGone("automation.terraform.name")

            // Reopen it from its card, check it repopulated, cancel untouched.
            openEdit(
                "automation.terraform.actions.${savedConfig.id}",
                "automation.terraform.edit.${savedConfig.id}",
            )
            awaitTag("automation.terraform.name")
            tapTab("automation.terraform.tab.config")
            assertEquals(TF_NAME, editableText("automation.terraform.name"))
            tapTab("automation.terraform.tab.variables")
            composeRule.onNodeWithTag("automation.terraform.var.0.name").performScrollTo()
            assertEquals(VAR_NAME, editableText("automation.terraform.var.0.name"))
            assertEquals(VAR_VALUE, editableText("automation.terraform.var.0.value"))
            tapTab("automation.terraform.tab.mainTf")
            composeRule.onNodeWithTag("automation.terraform.mainTf").performScrollTo()
            assertEquals(MAIN_TF, editableText(mainTfInput()))
            composeRule.onNodeWithTag("editor.cancel").performClick()
            awaitGone("automation.terraform.name")
            val afterCancel = runBlocking { repository.getTerraformConfig(savedConfig.id) }
            assertNotNull(afterCancel)
            assertEquals(TF_NAME, afterCancel!!.name)
            assertEquals(savedConfig.mainTf, afterCancel.mainTf)
        } catch (t: Throwable) {
            failure = t
            throw t
        } finally {
            try {
                cleanUp()
                composeRule.runOnUiThread {
                    vm.selectedServerId = originalSelectedServerId
                    vm.infraSection = INFRA_SECTION_CONTAINERS
                    vm.navigateTo(originalScreen)
                }
            } catch (cleanup: Throwable) {
                failure?.addSuppressed(cleanup) ?: throw cleanup
            }
        }
    }

    private companion object {
        const val HOST = "E2E Foreground Demo"
        const val PLAYBOOK_NAME = "E2E editors playbook"
        const val PLAYBOOK_RENAMED = "E2E editors playbook edited"
        const val TASK_NAME = "e2e-true"
        const val TASK_COMMAND = "true"
        const val TF_NAME = "E2E editors terraform"
        const val MAIN_TF = "output \"x\" { value = 1 }"
        const val VAR_NAME = "region"
        const val VAR_VALUE = "us-east-1"
    }
}
