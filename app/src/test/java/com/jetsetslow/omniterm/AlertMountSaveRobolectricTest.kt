package com.jetsetslow.omniterm

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextReplacement
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.data.AlertRuleEntity
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.DiskUsage
import com.jetsetslow.omniterm.data.HostMetrics
import com.jetsetslow.omniterm.ui.AlertRuleEditorDialog
import com.jetsetslow.omniterm.ui.AlertsToolView
import com.jetsetslow.omniterm.ui.AppViewModel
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
import org.junit.Assert.assertEquals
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
 * A Disk Usage rule's mount is what the rule watches: the editor offers the host's last-seen
 * mounts, a blank mount saves "/", and both adding and editing save the chosen mount rather than
 * the hard-coded root.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
@OptIn(ExperimentalCoroutinesApi::class)
class AlertMountSaveRobolectricTest {

    @get:Rule val composeTestRule = createComposeRule()

    @Before
    fun skipOnAarch64() {
        assumeFalse(
            "Robolectric native runtime is not available on Linux aarch64 hosts.",
            System.getProperty("os.name").equals("Linux", ignoreCase = true) &&
                System.getProperty("os.arch").equals("aarch64", ignoreCase = true),
        )
    }

    @Test
    fun theDiskRuleEditorOffersTheHostsMountsAndSavesThePickedOne() = withModel { repository, model, main ->
        withContext(main) {
            model.hostMetricsById[1] = HostMetrics(
                cpuPercent = 1f, memUsedBytes = 0, memTotalBytes = 0, diskUsedBytes = 0, diskTotalBytes = 0,
                load1 = 0f, load5 = 0f, load15 = 0f, uptimeSeconds = 0, procCount = 0,
                disks = listOf(DiskUsage("/srv", "/dev/sdb1", 100, 50)),
            )
        }
        showAlerts(model)
        composeTestRule.onNodeWithContentDescription("Add").performClick()
        assertEquals(
            "a CPU rule has no mount field",
            0,
            composeTestRule.onAllNodesWithTag("alertRule.mount").fetchSemanticsNodes().size,
        )
        composeTestRule.onNodeWithTag("alertRule.metric").performScrollTo().performClick()
        composeTestRule.waitUntil(10_000) {
            composeTestRule.onAllNodesWithTag("alertRule.metric.option.Disk Usage").fetchSemanticsNodes().isNotEmpty()
        }
        composeTestRule.onNodeWithTag("alertRule.metric.option.Disk Usage").performScrollTo().performClick()
        composeTestRule.onNodeWithTag("alertRule.mount").performScrollTo().assertTextContains("/")
        composeTestRule.onNodeWithTag("alertRule.mount.pick", useUnmergedTree = true).performClick()
        composeTestRule.onNodeWithText("/srv").performClick()
        composeTestRule.onNodeWithTag("alertRule.mount").assertTextContains("/srv")
        composeTestRule.onNodeWithText("Confirm").performClick()
        val rule = awaitRule(repository) { it.metricName == "Disk Usage" }
        assertEquals("/srv", rule.mountPoint)
    }

    @Test
    fun editingADiskRuleShowsAndSavesItsMount() = withModel { repository, model, main ->
        withContext(Dispatchers.IO) {
            repository.insertRule(
                AlertRuleEntity(serverId = 0, metricName = "Disk Usage", mountPoint = "/data", thresholdValue = 90f, severity = "CRITICAL"),
            )
        }
        showAlerts(model)
        waitWhileOnMain(main, 10_000) { model.alertRules.value.isEmpty() }
        composeTestRule.onNode(hasScrollToIndexAction()).performScrollToNode(hasContentDescription("Edit rule"))
        composeTestRule.onNodeWithContentDescription("Edit rule").performClick()
        composeTestRule.onNodeWithTag("alertRule.mount").performScrollTo().assertTextContains("/data")
        composeTestRule.onNodeWithTag("alertRule.mount").performTextReplacement("/srv")
        composeTestRule.onNodeWithText("Confirm").performClick()
        val rule = awaitRule(repository) { it.mountPoint == "/srv" }
        assertEquals("/srv", rule.mountPoint)
    }

    private fun showAlerts(model: AppViewModel) {
        composeTestRule.setContent {
            MyApplicationTheme {
                CompositionLocalProvider(LocalLifecycleOwner provides AnyThreadLifecycle) {
                    AlertsToolView(model)
                    AlertRuleEditorDialog(model)
                }
            }
        }
    }

    private suspend fun awaitRule(repository: AppRepository, predicate: (AlertRuleEntity) -> Boolean): AlertRuleEntity =
        withTimeout(10_000) {
            var found: AlertRuleEntity? = null
            while (found == null) {
                found = repository.getAllRules().firstOrNull(predicate)
                if (found == null) delay(50)
            }
            found
        }

    private fun withModel(body: suspend (AppRepository, AppViewModel, CoroutineDispatcher) -> Unit) = runBlocking {
        val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        Dispatchers.setMain(main)
        val store = ViewModelStore()
        try {
            val application = ApplicationProvider.getApplicationContext<Application>()
            val db = AppDatabase.getDatabase(application)
            withContext(Dispatchers.IO) { db.clearAllTables() }
            val repository = AppRepository(db)
            val model = withContext(main) { AppViewModel(application, QuietHosts()) }
            store.put("test", model)
            withContext(main) { model.activeAlertsTab = 1 }
            body(repository, model, main)
        } finally {
            try {
                clearViewModelsAndAwaitTerminalJobs(store, main)
            } finally {
                Dispatchers.resetMain()
                main.close()
            }
        }
    }
}
