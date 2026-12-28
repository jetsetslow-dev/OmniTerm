package com.jetsetslow.omniterm

import android.os.SystemClock
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.lifecycle.ViewModelProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.AutomationGrantEntity
import com.jetsetslow.omniterm.data.CrashLog
import com.jetsetslow.omniterm.data.FleetScheduleEntity
import com.jetsetslow.omniterm.data.FleetTargetSetEntity
import com.jetsetslow.omniterm.data.NetworkShareEntity
import com.jetsetslow.omniterm.data.QuickScriptEntity
import com.jetsetslow.omniterm.data.RemoteCommands
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.data.StackRegistryEntity
import com.jetsetslow.omniterm.data.TerraformConfigEntity
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.FleetTargetMode
import com.jetsetslow.omniterm.ui.INFRA_SECTION_CONTAINERS
import com.jetsetslow.omniterm.ui.INFRA_SECTION_TERRAFORM
import com.jetsetslow.omniterm.ui.Screen
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

/**
 * The questions the app asks before it deletes something, on a device: each names what goes, deletes
 * nothing until the yes, and still lets a real clean-up through. Volumes run against the Podman
 * fixture (2206), whose own `volume rm --force` also removes the containers that use the volume.
 * Everything it adds is removed again; screenshots `ds-*` in the app's files folder. Run with
 * `./scripts/test-hosts.sh suite E2eDataSafetyTest omniterm_e2e_data_safety=yes user pass`.
 */
class E2eDataSafetyTest {
    @get:Rule val composeRule = createAndroidComposeRule<MainActivity>()

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val repository by lazy { AppRepository(AppDatabase.getDatabase(context)) }

    @Test fun aVolumeInUseKeepsItsContainerAndAnUnusedOneIsRemoved() = runBlocking<Unit> {
        val vm = model()
        val blocked = composeRule.allowE2eScreenshots(vm)
        val host = E2eLabHosts.add(vm, HOST, "127.0.0.1", 2206, E2eArgs.require("user"), E2eArgs.require("pass"))
        val clean = "podman rm -f ot-ds-user; podman volume rm ot-ds-used ot-ds-free; podman rmi localhost/ot-ds:1"
        try {
            E2eLabHosts.connectOnce(vm, host)
            vm.executeSshCommand(host, "{ $clean; } >/dev/null 2>&1; true")
            val made = vm.executeSshCommand(
                host,
                "{ tar -cf - -C /etc hostname | podman import - localhost/ot-ds:1 && podman volume create ot-ds-used && podman volume create ot-ds-free && " +
                    "podman create --name ot-ds-user -v ot-ds-used:/data localhost/ot-ds:1 /none; } 2>&1 && echo OT-MADE",
            )
            assertTrue(made, "OT-MADE" in made)
            composeRule.runOnUiThread {
                vm.selectedServerId = host.id
                vm.navigateTo(Screen.Infra)
                vm.infraSection = INFRA_SECTION_CONTAINERS
                vm.activeInfraTab = 3
                vm.loadDocker()
            }
            await("volumes listed", 60_000) { !vm.dockerLoading && vm.dockerVolumes.map { it.name }.containsAll(listOf("ot-ds-used", "ot-ds-free")) }

            tapRemove(vm, "ot-ds-used")
            await("the volume's containers are named") { shows(hasText("ot-ds-user", substring = true) and hasAnyAncestor(isDialog())) }
            save("ds-volume-in-use")
            composeRule.onNode(hasTestTag("volumes.in_use.close")).performClick()

            tapRemove(vm, "ot-ds-free")
            await("the question") { shows(hasTestTag("confirm.ok")) }
            composeRule.onNode(hasTestTag("confirm.ok")).performClick()
            await("the unused volume is gone", 30_000) { !vm.actionStreamRunning && vm.dockerVolumes.none { it.name == "ot-ds-free" } }
            save("ds-volume-removed")
            val left = vm.executeSshCommand(host, "podman ps -a --format '{{.Names}}'; podman volume ls -q")
            assertTrue("the container and its volume are untouched: $left", "ot-ds-user" in left && "ot-ds-used" in left)
            assertTrue(left, "ot-ds-free" !in left)

            // The command itself, sent for a volume in use: Podman refuses, and nothing goes.
            val refused = vm.executeSshCommand(host, RemoteCommands.dockerVolumeRemove("ot-ds-used", "podman") + "; echo rc=\$?")
            assertTrue(refused, "being used" in refused && "rc=0" !in refused)
            val gone = vm.executeSshCommand(host, RemoteCommands.dockerVolumeRemove("ot-ds-free", "podman") + "; echo rc=\$?")
            assertTrue(gone, "already gone" in gone && "rc=0" in gone)
            // Why there is no --force: Podman takes the container too.
            val forced = vm.executeSshCommand(host, "podman volume rm -f ot-ds-used >/dev/null 2>&1; podman ps -a --format '{{.Names}}'")
            println("DS_FORCED container left after volume rm -f: ${"ot-ds-user" in forced}")
        } finally {
            vm.executeSshCommand(host, "{ $clean; } >/dev/null 2>&1; true")
            composeRule.runOnUiThread { vm.selectedServerId = null }
            E2eLabHosts.remove(vm, HOST)
            composeRule.blockE2eScreenshots(vm, blocked)
        }
    }

    @Test fun eachDeleteAsksFirstAndSaysWhatGoes() = runBlocking<Unit> {
        val vm = model()
        val blocked = composeRule.allowE2eScreenshots(vm)
        repository.insertScript(QuickScriptEntity(emoji = "", name = "ds script", command = "true", color = "cyan", category = "AAA"))
        val script = repository.getAllScripts().last { it.name == "ds script" }
        repository.insertAutomationGrant(AutomationGrantEntity(scriptId = script.id, serverIds = "1", tokenHash = "00", label = "Tasker", createdAt = 1))
        val schedule = repository.saveFleetSchedule(FleetScheduleEntity(name = "ds schedule", scriptId = script.id, mode = FleetTargetMode.Tags.name, tags = "[\"ds-none\"]"))
        val share = repository.insertNetworkShare(NetworkShareEntity(name = "ds share", protocol = "SFTP", address = "nas.invalid", port = 22)).toInt()
        repository.insertSetting("share_bookmarks_$share", "[\"/a\",\"/b\"]")
        try {
            open(vm, Screen.QuickScripts)
            find(hasContentDescription(string(R.string.delete_script_cd)))
            composeRule.onAllNodes(hasContentDescription(string(R.string.delete_script_cd)))[0].performClick()
            await("the script question") { shows(inDialog("Automation tokens revoked with it: 1")) && shows(inDialog("Fleet schedules switched off: 1")) }
            yes("ds-script-delete")
            await("script deleted") { runBlocking { repository.getAllScripts().none { it.id == script.id } } }
            assertEquals(false, repository.fleetSchedules().single { it.id == schedule }.enabled)

            composeRule.runOnUiThread { vm.activeSftpTab = 2 }
            open(vm, Screen.SFTP)
            find(hasText("ds share"))
            save("ds-shares")
            composeRule.onNode(hasTestTag("share.delete.$share")).performClick()
            await("the share question") { shows(inDialog("Folder bookmarks deleted with it: 2")) }
            yes("ds-share-delete")
            await("share deleted") { runBlocking { repository.getAllNetworkShares().none { it.id == share } } }
            composeRule.runOnUiThread {
                vm.updateShareDialogDraft(AppViewModel.ShareDialogDraft.from(null, vm::defaultNetworkSharePort).copy(name = "ds typed"))
            }
            await("the share editor") { shows(hasText("ds typed")) }
            save("ds-share-editor")
            composeRule.onNode(hasText(string(R.string.cancel)) and hasClickAction() and hasAnyAncestor(isDialog())).performClick()
            await("Cancel closes the editor") { vm.shareDialogDraft == null }

            CrashLog.record(context, "ds fixture crash")
            open(vm, Screen.About)
            composeRule.onNode(hasText(string(R.string.clear_history_2)) and hasClickAction()).performScrollTo().performClick()
            await("the crash question") { shows(hasTestTag("confirm.ok")) }
            assertTrue("not cleared yet", CrashLog.all(context).any { it.report == "ds fixture crash" })
            yes("ds-crash-clear")
            await("crash history cleared") { CrashLog.all(context).isEmpty() }
        } finally {
            repository.getAllScripts().filter { it.name == "ds script" }.forEach { repository.deleteScript(it) }
            repository.fleetSchedules().filter { it.name == "ds schedule" }.forEach { repository.deleteFleetSchedule(it.id) }
            repository.getAllNetworkShares().filter { it.name == "ds share" }.forEach { repository.deleteNetworkShare(it) }
            composeRule.runOnUiThread { vm.selectedServerId = null; vm.navigateTo(Screen.Servers) }
            composeRule.blockE2eScreenshots(vm, blocked)
        }
    }

    @Test fun aStackIsForgottenOnlyAfterAYesWithDocker() = runBlocking<Unit> {
        val vm = model()
        val blocked = composeRule.allowE2eScreenshots(vm)
        try {
            forgetsAStackAfterAYes(vm, lab(vm), "docker")
        } finally {
            composeRule.runOnUiThread { vm.selectedServerId = null; vm.navigateTo(Screen.Servers) }
            composeRule.blockE2eScreenshots(vm, blocked)
        }
    }

    @Test fun aStackIsForgottenOnlyAfterAYesWithPodman() = runBlocking<Unit> {
        val vm = model()
        val blocked = composeRule.allowE2eScreenshots(vm)
        val host = E2eLabHosts.add(vm, HOST, "127.0.0.1", 2206, E2eArgs.require("user"), E2eArgs.require("pass"))
        try {
            E2eLabHosts.connectOnce(vm, host)
            forgetsAStackAfterAYes(vm, host, "podman")
        } finally {
            composeRule.runOnUiThread { vm.selectedServerId = null; vm.navigateTo(Screen.Servers) }
            E2eLabHosts.remove(vm, HOST)
            composeRule.blockE2eScreenshots(vm, blocked)
        }
    }

    /** A stack taken down earlier: only the app's own record of it is left, and forgetting it is for good. */
    private suspend fun forgetsAStackAfterAYes(vm: AppViewModel, host: ServerEntity, runtime: String) {
        val stack = "ds-gone-$runtime"
        repository.upsertStacks(listOf(StackRegistryEntity(serverId = host.id, runtime = runtime, project = stack, workingDir = "/srv/$stack", configFiles = "docker-compose.yml")))
        suspend fun recorded() = repository.getStacksForServer(host.id).any { it.project == stack }
        composeRule.runOnUiThread { vm.selectedServerId = host.id; vm.infraSection = INFRA_SECTION_CONTAINERS; vm.activeInfraTab = 0 }
        open(vm, Screen.Infra)
        await("downed stack listed", 60_000, {
            "host ${host.id}, selected ${vm.selectedServerId}, loading ${vm.dockerLoading}, error ${vm.dockerError}, " +
                "containers ${vm.dockerContainers.size}, down ${vm.downedStacks.map { it.project }}, recorded ${runBlocking { recorded() }}, on ${vm.currentScreen}"
        }) { !vm.dockerLoading && vm.downedStacks.any { it.project == stack } }
        val card = "infra.stack.$runtime.$stack"
        find(hasTestTag("$card.more"))
        fromMenu("$card.more", "$card.forget")
        await("the forget question") { shows(hasTestTag("confirm.ok")) }
        assertTrue("nothing is forgotten by the first tap", recorded())
        yes("ds-forget-stack-$runtime")
        await("stack forgotten") { vm.downedStacks.none { it.project == stack } }
        assertTrue("its record is gone", !recorded())
    }

    @Test fun aSavedTargetSetIsDeletedOnlyAfterAYes() = runBlocking<Unit> {
        val vm = model()
        val blocked = composeRule.allowE2eScreenshots(vm)
        val set = repository.saveFleetTargetSet(FleetTargetSetEntity(name = "ds set", mode = FleetTargetMode.Tags.name, tags = "[\"web\"]"))
        suspend fun left() = repository.fleetTargetSets().count { it.id == set }
        try {
            composeRule.runOnUiThread { vm.fleetTabIndex = 1 }
            open(vm, Screen.Fleet)
            composeRule.onNode(hasTestTag("broadcast.targets.saved")).performScrollTo().performClick()
            await("saved targets") { shows(hasTestTag("saved_targets.$set.delete")) }
            composeRule.onNode(hasTestTag("saved_targets.$set.delete")).performClick()
            // A delete without a question would have finished by now.
            SystemClock.sleep(1_000)
            assertEquals("nothing is deleted by the first tap", 1, left())
            yes("ds-saved-targets-delete")
            await("set deleted") { runBlocking { left() == 0 } }
        } finally {
            repository.fleetTargetSets().filter { it.name == "ds set" }.forEach { repository.deleteFleetTargetSet(it.id) }
            composeRule.runOnUiThread { vm.navigateTo(Screen.Servers) }
            composeRule.blockE2eScreenshots(vm, blocked)
        }
    }

    @Test fun theNewTokenAndTheTerraformQuestionStayUpWhenTheScreenIsRebuilt() = runBlocking<Unit> {
        val vm = model()
        val blocked = composeRule.allowE2eScreenshots(vm)
        val lab = lab(vm)
        val config = repository.insertTerraformConfig(TerraformConfigEntity(name = "ds terraform", controlHostId = lab.id, mainTf = "resource \"ds_broken\" {", createdAt = 1, updatedAt = 1)).toInt()
        try {
            open(vm, Screen.Mcp)
            composeRule.onNode(hasTestTag("mcp.token.make")).performScrollTo().performClick()
            await("the token question") { shows(hasTestTag("mcp.confirm")) }
            composeRule.onNode(hasTestTag("mcp.confirm")).performClick()
            await("the token") { shows(hasTestTag("mcp.token")) }
            composeRule.activityRule.scenario.recreate()
            await("the token after the rebuild") { shows(hasTestTag("mcp.token")) }
            // No picture of it: a token never goes into a screenshot, not even a throwaway one.
            composeRule.onNode(hasTestTag("mcp.token.done")).performClick()
            await("Done closes it") { !shows(hasTestTag("mcp.token")) }
            save("ds-mcp-token-done")

            composeRule.runOnUiThread { vm.selectedServerId = lab.id; vm.infraSection = INFRA_SECTION_TERRAFORM }
            open(vm, Screen.Infra)
            val saved = checkNotNull(repository.getTerraformConfig(config))
            composeRule.runOnUiThread { vm.beginTerraformDelete(saved) }
            await("the Terraform question") { shows(hasTestTag("automation.terraform.delete.warning")) }
            save("ds-terraform-delete")
            // The config does not parse, so the destroy fails and has to say so.
            composeRule.onNode(hasTestTag("automation.terraform.delete.destroy")).performClick()
            save("ds-terraform-delete-ticked")
            composeRule.onNode(hasTestTag("automation.terraform.delete.confirm")).performClick()
            await("the destroy's failure", 90_000, {
                "busy ${vm.automationBusy}, error ${vm.terraformDeleteError}, asked ${vm.pendingTerraformDelete != null}, " +
                    "config kept ${runBlocking { repository.getTerraformConfig(config) != null }}, output ${vm.automationOutput.takeLast(400)}"
            }) { shows(hasTestTag("automation.terraform.delete.error")) }
            save("ds-terraform-destroy-failed")
            assertTrue("the config is kept", repository.getTerraformConfig(config) != null)
            composeRule.onNode(hasTestTag("automation.terraform.delete.destroy")).performClick()
            composeRule.onNode(hasTestTag("automation.terraform.delete.confirm")).performClick()
            await("the unticked delete removes the config") { runBlocking { repository.getTerraformConfig(config) == null } }
        } finally {
            repository.getTerraformConfig(config)?.let { repository.deleteTerraformConfig(it) }
            vm.executeSshCommand(lab, "rm -rf \"\$HOME/.omniterm-tf/config-$config\"")
            composeRule.runOnUiThread { vm.revokeMcpToken(); vm.selectedServerId = null; vm.navigateTo(Screen.Servers) }
            composeRule.blockE2eScreenshots(vm, blocked)
        }
    }

    private fun model(): AppViewModel {
        assumeTrue(E2eArgs.on("omniterm_e2e_data_safety"))
        return ViewModelProvider(composeRule.activity)[AppViewModel::class.java].also { vm -> composeRule.runOnUiThread { vm.isAppLocked = false } }
    }

    private suspend fun lab(vm: AppViewModel): ServerEntity {
        await("the lab host", 15_000) { vm.servers.value.any { it.name == LAB } }
        return vm.servers.value.single { it.name == LAB }
    }

    private fun open(vm: AppViewModel, screen: Screen) {
        composeRule.runOnUiThread { vm.navigateTo(screen) }
        composeRule.waitForIdle()
    }

    private fun string(id: Int) = context.getString(id)

    private fun shows(matcher: SemanticsMatcher) = composeRule.showsNode(matcher)

    private fun inDialog(text: String) = hasText(text, substring = true) and hasAnyAncestor(isDialog())

    /** Scrolls the list on screen to [matcher], once the list has it. */
    private suspend fun find(matcher: SemanticsMatcher) = await("${matcher.description} in the list", 20_000) {
        composeRule.waitForIdle()
        shows(matcher) || runCatching { composeRule.onNode(hasScrollToNodeAction()).performScrollToNode(matcher) }.isSuccess
    }

    /** Opens the More menu [more] and taps its entry [entry]. */
    private suspend fun fromMenu(more: String, entry: String) {
        composeRule.onNode(hasTestTag(more)).performClick()
        await("$entry in the menu") { shows(hasTestTag(entry)) }
        composeRule.onNode(hasTestTag(entry)).performClick()
    }

    private suspend fun tapRemove(vm: AppViewModel, volume: String) {
        find(hasText(volume))
        // The list's rows are in the order of the ViewModel's list: scroll to the volume's own Remove.
        val row = composeRule.onNode(hasText(volume)).fetchSemanticsNode().boundsInRoot
        val remove = hasText(string(R.string.remove)) and hasClickAction()
        val nodes = composeRule.onAllNodes(remove)
        val index = nodes.fetchSemanticsNodes().withIndex().filter { it.value.boundsInRoot.top >= row.top }.minBy { it.value.boundsInRoot.top }.index
        nodes[index].performClick()
        composeRule.waitForIdle()
    }

    private fun save(name: String) {
        SystemClock.sleep(400)
        composeRule.saveScreen(name)
    }

    private fun yes(picture: String) {
        save(picture)
        composeRule.onNode(hasTestTag("confirm.ok")).performClick()
    }

    private suspend fun await(what: String, timeoutMs: Long = 10_000, state: () -> String = { "" }, done: () -> Boolean) {
        val came = withTimeoutOrNull(timeoutMs) { while (!done()) delay(100); true } == true
        if (!came) runCatching { composeRule.saveScreen("ds-timeout") }
        assertTrue("$what: not within $timeoutMs ms; ${if (came) "" else state()}", came)
    }

    private companion object {
        const val HOST = "E2E data safety podman"
        const val LAB = "E2E Foreground Demo"
    }
}
