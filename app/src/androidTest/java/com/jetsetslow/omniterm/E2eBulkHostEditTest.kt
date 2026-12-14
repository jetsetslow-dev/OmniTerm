package com.jetsetslow.omniterm

import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.ViewModelProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.Screen
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

/**
 * The Servers tab's bulk actions on the provisioned lab hosts: long-press into multi-select,
 * Edit (colour via the dialog's picker), then Test (a real authentication per
 * host) — the flow a bulk credential or tunnel change is verified with (owner, 2026-12-12).
 * Run with `./scripts/test-hosts.sh suite E2eBulkHostEditTest omniterm_e2e_bulk_edit=yes`
 * (sweep suite: bulk-host-edit).
 */
class E2eBulkHostEditTest {
    @get:Rule val composeRule = createAndroidComposeRule<MainActivity>()

    @Test fun bulkEditColourThenBulkTest() = runBlocking<Unit> {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("omniterm_e2e_bulk_edit") == "yes")
        val vm = ViewModelProvider(composeRule.activity)[AppViewModel::class.java]
        val repository = AppRepository(AppDatabase.getDatabase(composeRule.activity.applicationContext))
        withTimeout(15_000) { while (vm.servers.value.none { it.name == HOST }) delay(20) }
        val lab = vm.servers.value.single { it.name == HOST }
        val originalScreen = vm.currentScreen
        var secondId = 0
        try {
            // A second host sharing the lab host's address and sign-in, so the bulk test can
            // authenticate to both.
            secondId = repository.insertServer(
                lab.copy(id = 0, name = SECOND, serverColor = "Default"),
            ).toInt()
            composeRule.runOnUiThread {
                vm.isAppLocked = false
                vm.navigateTo(Screen.Servers)
            }
            composeRule.waitForIdle()
            // The filter panel opens in place of the old always-on search field and chip rows.
            composeRule.onNodeWithTag("servers.filter").performClick()
            composeRule.onNodeWithTag("servers.filter.search").assertExists()
            composeRule.onNodeWithText("Done").performClick()
            composeRule.onNodeWithText(HOST).performScrollTo().performSemanticsAction(SemanticsActions.OnLongClick)
            composeRule.waitUntil(10_000) { vm.isMultiSelectMode }
            composeRule.onNodeWithTag("bulk.edit").assertExists()
            // The inserted host reaches the ViewModel's list a moment after its row saves;
            // the provisioner may have seeded more rows than these two, so select by card.
            composeRule.waitUntil(10_000) { vm.servers.value.any { it.id == secondId } }
            composeRule.onNodeWithText(SECOND).performScrollTo().performClick()
            composeRule.waitUntil(10_000) {
                vm.selectedServerIdsForBulk.toSet() == setOf(lab.id, secondId)
            }

            composeRule.onNodeWithTag("bulk.edit").performClick()
            composeRule.onNodeWithTag("bulk.color.change").performScrollTo().performClick()
            composeRule.onNodeWithTag("host.color.Violet").performScrollTo().performClick()
            composeRule.onNodeWithTag("bulk.apply").performClick()

            withTimeout(30_000) {
                while (true) {
                    val both = listOf(lab.id, secondId).map { repository.getServerById(it) }
                    if (both.all { it?.serverColor == "Violet" } && vm.selectedServerIdsForBulk.isEmpty()) break
                    delay(50)
                }
            }
            assertEquals("Violet", repository.getServerById(lab.id)?.serverColor)
            assertEquals("Violet", repository.getServerById(secondId)?.serverColor)

            // Re-select both and run the connection test: both fixture hosts authenticate.
            composeRule.onNodeWithText(HOST).performScrollTo().performSemanticsAction(SemanticsActions.OnLongClick)
            composeRule.waitUntil(10_000) { vm.isMultiSelectMode }
            composeRule.onNodeWithText(SECOND).performScrollTo().performClick()
            composeRule.waitUntil(10_000) {
                vm.selectedServerIdsForBulk.toSet() == setOf(lab.id, secondId)
            }
            composeRule.onNodeWithTag("bulk.test").performClick()
            withTimeout(120_000) {
                while (vm.bulkTestRunning || vm.bulkTestResults.size != 2) delay(100)
            }
            assertTrue(
                "both hosts authenticated: ${vm.bulkTestResults.joinToString { "${it.serverName}=${it.error}" }}",
                vm.bulkTestResults.all { it.error == null },
            )
            composeRule.onNodeWithText("Close").performClick()
            composeRule.waitUntil(10_000) { vm.bulkTestResults.isEmpty() }
        } finally {
            if (secondId > 0) repository.getServerById(secondId)?.let { repository.deleteServer(it) }
            repository.getServerById(lab.id)?.let { if (it.serverColor != "Default") repository.updateServer(it.copy(serverColor = "Default")) }
            composeRule.runOnUiThread {
                vm.clearBulkSelect()
                vm.navigateTo(originalScreen)
            }
        }
    }

    private companion object {
        const val HOST = "E2E Foreground Demo"
        const val SECOND = "E2E Bulk Second"
    }
}
