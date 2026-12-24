package com.jetsetslow.omniterm

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.MetricHistoryEntity
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.MetricHistoryCard
import com.jetsetslow.omniterm.ui.localHourStart
import com.jetsetslow.omniterm.ui.theme.MyApplicationTheme
import java.util.TimeZone
import java.util.concurrent.Executors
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
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The history card reloads while it is open. It read the host's history once, when Monitor opened,
 * so a screen left open stopped at that moment. It also needs no connection: the host here is
 * offline, as for history opened from its Servers card.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
@OptIn(ExperimentalCoroutinesApi::class)
class MetricHistoryCardRobolectricTest {

    @get:Rule val composeTestRule = createComposeRule()

    @Test
    fun anOpenCardShowsSamplesStoredAfterItOpened() {
        assumeFalse(
            "Robolectric native runtime is not available on Linux aarch64 hosts.",
            System.getProperty("os.name").equals("Linux", ignoreCase = true) &&
                System.getProperty("os.arch").equals("aarch64", ignoreCase = true),
        )
        val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        Dispatchers.setMain(main)
        val store = ViewModelStore()
        val application = ApplicationProvider.getApplicationContext<Application>()
        val repo = AppRepository(AppDatabase.getDatabase(application))
        var server: ServerEntity? = null
        try {
            val now = System.currentTimeMillis()
            val model = runBlocking {
                val id = repo.insertServer(
                    ServerEntity(name = "History fixture", host = "history.invalid", username = "fixture", status = "offline"),
                ).toInt()
                server = repo.getServerById(id)
                // One sample per hour bucket (60 min apart), so counts are clock-independent.
                repo.insertMetric(sample(id, now - 130 * MINUTE, 20f))
                repo.insertMetric(sample(id, now - 70 * MINUTE, 30f))
                val model = withContext(main) { AppViewModel(application) }
                store.put("test", model)
                model
            }
            val host = checkNotNull(server)

            composeTestRule.setContent {
                MyApplicationTheme {
                    CompositionLocalProvider(LocalLifecycleOwner provides AnyThreadLifecycle) {
                        MetricHistoryCard(model, host, Color.Blue, refreshThrottleMs = 0)
                    }
                }
            }
            awaitText("2 samples")

            runBlocking {
                repo.insertMetric(sample(host.id, now - 10 * MINUTE, 40f))
                withContext(main) { model.noteMetricHistoryChanged(host.id) }
            }
            awaitText("3 samples")
        } finally {
            runBlocking {
                try {
                    clearViewModelsAndAwaitTerminalJobs(store, main)
                    server?.let { repo.deleteServerAndDependents(it.id) }
                } finally {
                    Dispatchers.resetMain()
                    main.close()
                }
            }
        }
    }

    /**
     * The "Keeping N days" button sits below the loading text, the empty text and then below
     * some 220px of charts, so loading the history shoved it down under a tap aimed at it. Its
     * position is the same before the charts arrive and after.
     */
    @Test
    fun theRetentionButtonStaysPutWhenTheChartsLoad() {
        assumeFalse(
            "Robolectric native runtime is not available on Linux aarch64 hosts.",
            System.getProperty("os.name").equals("Linux", ignoreCase = true) &&
                System.getProperty("os.arch").equals("aarch64", ignoreCase = true),
        )
        val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        Dispatchers.setMain(main)
        val store = ViewModelStore()
        val application = ApplicationProvider.getApplicationContext<Application>()
        val repo = AppRepository(AppDatabase.getDatabase(application))
        var server: ServerEntity? = null
        try {
            val now = System.currentTimeMillis()
            val model = runBlocking {
                val id = repo.insertServer(
                    ServerEntity(name = "History button fixture", host = "history-button.invalid", username = "fixture", status = "offline"),
                ).toInt()
                server = repo.getServerById(id)
                val model = withContext(main) { AppViewModel(application) }
                store.put("test", model)
                model
            }
            val host = checkNotNull(server)

            composeTestRule.setContent {
                MyApplicationTheme {
                    CompositionLocalProvider(LocalLifecycleOwner provides AnyThreadLifecycle) {
                        MetricHistoryCard(model, host, Color.Blue, refreshThrottleMs = 0)
                    }
                }
            }
            // Loaded and empty: the button's place before any chart exists.
            composeTestRule.waitUntil(10_000) {
                composeTestRule.onAllNodesWithTag("history.none").fetchSemanticsNodes().isNotEmpty()
            }
            val before = composeTestRule.onNodeWithTag("history.retention").getUnclippedBoundsInRoot()

            runBlocking {
                repo.insertMetric(sample(host.id, now - 130 * MINUTE, 20f))
                repo.insertMetric(sample(host.id, now - 70 * MINUTE, 30f))
                repo.insertMetric(sample(host.id, now - 10 * MINUTE, 40f))
                withContext(main) { model.noteMetricHistoryChanged(host.id) }
            }
            awaitText("3 samples")
            composeTestRule.waitForIdle()
            val after = composeTestRule.onNodeWithTag("history.retention").getUnclippedBoundsInRoot()

            assertEquals("the Keeping button moved when the charts loaded", before.top, after.top)
        } finally {
            runBlocking {
                try {
                    clearViewModelsAndAwaitTerminalJobs(store, main)
                    server?.let { repo.deleteServer(it) }
                } finally {
                    Dispatchers.resetMain()
                    main.close()
                }
            }
        }
    }

    @Test
    fun thePruningPopupSavesALongerRetentionAtOnceAndCannotSaveNoChange() = withPruningPopup(savedDays = 5) { saved, tapOnMain ->
        composeTestRule.onNodeWithText("Retention Window: 5 days").assertExists()
        composeTestRule.onNodeWithTag("history.pruningSave").assertIsNotEnabled()

        chooseDays(12)
        tapOnMain("history.pruningSave")
        // A longer window deletes nothing, so it never asks.
        composeTestRule.onNodeWithText("Keep only", substring = true).assertDoesNotExist()
        assertEquals(12, saved())
        composeTestRule.onNodeWithTag("history.pruningSave").assertIsNotEnabled()

        composeTestRule.onNodeWithTag("history.pruningPopup.close").performClick()
        composeTestRule.onNodeWithText("Keeping 12 days", substring = true).assertExists()
    }

    @Test
    fun aShorterRetentionAsksAndCancelKeepsTheSavedValueAndDraft() = withPruningPopup(savedDays = 10) { saved, _ ->
        chooseDays(1)
        composeTestRule.onNodeWithTag("history.pruningSave").performClick()

        composeTestRule.onNodeWithText("Keep only 1 day of history?").assertExists()
        composeTestRule.onNodeWithText("older than 1 day,", substring = true).assertExists()
        composeTestRule.onNodeWithText("once a day and each time it starts", substring = true).assertExists()
        composeTestRule.onNodeWithTag("confirm.cancel").performClick()

        assertEquals(10, saved())
        composeTestRule.onNodeWithText("Retention Window: 1 day").assertExists()
        composeTestRule.onNodeWithTag("history.pruningSave").assertIsEnabled()
    }

    @Test
    fun rotatingWithTheWarningOpenSavesNothingAndKeepsTheDraft() = withPruningPopup(savedDays = 10) { saved, _ ->
        chooseDays(4)
        composeTestRule.onNodeWithTag("history.pruningSave").performClick()
        composeTestRule.onNodeWithText("Keep only 4 days of history?").assertExists()

        restoration.emulateSavedInstanceStateRestore()

        composeTestRule.onNodeWithText("Keep only 4 days of history?").assertDoesNotExist()
        assertEquals(10, saved())
        composeTestRule.onNodeWithText("Retention Window: 4 days").assertExists()
        // The popup that is there now is the one its buttons act on.
        composeTestRule.onNodeWithTag("history.pruningPopup.close").performClick()
        composeTestRule.onNodeWithTag("confirm.ok").performClick()
        composeTestRule.onNodeWithTag("history.pruningPopup").assertDoesNotExist()
        assertEquals(10, saved())
    }

    @Test
    fun confirmingAShorterRetentionSavesIt() = withPruningPopup(savedDays = 10) { saved, tapOnMain ->
        chooseDays(4)
        composeTestRule.onNodeWithTag("history.pruningSave").performClick()
        composeTestRule.onNodeWithText("Keep only 4 days of history?").assertExists()
        tapOnMain("confirm.ok")

        // Waited for: the tap runs beside the test's Main, so a settings list read before the save
        // can still land after it and show the old value until the save is written.
        composeTestRule.waitUntil(5_000) { saved() == 4 }
        val repo = AppRepository(AppDatabase.getDatabase(ApplicationProvider.getApplicationContext()))
        runBlocking { withTimeout(5_000) { while (repo.getSetting("metrics_retention") != "4") delay(20) } }
        composeTestRule.onNodeWithTag("history.pruningSave").assertIsNotEnabled()
    }

    @Test
    fun closingThePruningPopupWithAnUnsavedDraftAsksFirst() = withPruningPopup(savedDays = 10) { saved, _ ->
        chooseDays(4)
        composeTestRule.onNodeWithTag("history.pruningPopup.close").performClick()

        composeTestRule.onNodeWithText("Discard changes?").assertExists()
        composeTestRule.onNodeWithTag("confirm.cancel").performClick()
        composeTestRule.onNodeWithTag("history.pruningPopup").assertExists()
        composeTestRule.onNodeWithText("Retention Window: 4 days").assertExists()

        composeTestRule.onNodeWithTag("history.pruningPopup.close").performClick()
        composeTestRule.onNodeWithTag("confirm.ok").performClick()
        composeTestRule.onNodeWithTag("history.pruningPopup").assertDoesNotExist()
        assertEquals(10, saved())
    }

    private val restoration by lazy { StateRestorationTester(composeTestRule) }

    private fun chooseDays(days: Int) {
        composeTestRule.onNodeWithTag("metrics.pruning.slider")
            .performSemanticsAction(SemanticsActions.SetProgress) { it(days.toFloat()) }
        composeTestRule.onNodeWithText("Retention Window: $days day", substring = true).assertExists()
    }

    /**
     * Runs [block] with the retention popup open on a phone that keeps [savedDays]. Its arguments read the saved value,
     * and tap a button on the model's Main thread: a tap that saves runs there on a phone, so an older settings list
     * waiting its turn cannot come between the new value and the note that it is being saved.
     */
    private fun withPruningPopup(savedDays: Int, block: (saved: () -> Int, tapOnMain: (tag: String) -> Unit) -> Unit) {
        assumeFalse(
            "Robolectric native runtime is not available on Linux aarch64 hosts.",
            System.getProperty("os.name").equals("Linux", ignoreCase = true) &&
                System.getProperty("os.arch").equals("aarch64", ignoreCase = true),
        )
        val main = PhoneMainDispatcher()
        Dispatchers.setMain(main)
        val store = ViewModelStore()
        val application = ApplicationProvider.getApplicationContext<Application>()
        try {
            val model = runBlocking { withContext(main) { AppViewModel(application, QuietHosts()) } }
            store.put("test", model)
            val host = ServerEntity(id = 77, name = "Retention fixture", host = "retention.invalid", username = "fixture", status = "offline")
            // Saved after the stored settings have loaded, and on disk before the popup opens, so no
            // late read of either puts an older value back.
            val repo = AppRepository(AppDatabase.getDatabase(application))
            runBlocking {
                waitWhileOnMain(main, 10_000) { !model.securitySettingsLoaded }
                withContext(main) { model.saveRetentionSetting(savedDays) }
                withTimeout(5_000) { while (repo.getSetting("metrics_retention") != "$savedDays") delay(20) }
            }
            restoration.setContent {
                MyApplicationTheme {
                    CompositionLocalProvider(LocalLifecycleOwner provides AnyThreadLifecycle) {
                        MetricHistoryCard(model, host, Color.Blue, refreshThrottleMs = 0)
                    }
                }
            }
            // The button moves down when the history has loaded; a tap aimed before that misses it.
            val loading = application.getString(R.string.history_loading)
            composeTestRule.waitUntil(10_000) {
                composeTestRule.onAllNodesWithText(loading).fetchSemanticsNodes().isEmpty()
            }
            composeTestRule.onNodeWithText("Keeping $savedDays days", substring = true).performClick()
            composeTestRule.onNodeWithTag("history.pruningPopup").assertExists()
            block(
                { runBlocking { withContext(main) { model.metricsRetentionDays } } },
                { tag ->
                    val tap = composeTestRule.onNodeWithTag(tag).fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
                    runBlocking { withContext(main) { tap() } }
                    composeTestRule.waitForIdle()
                },
            )
        } finally {
            runBlocking {
                try {
                    clearViewModelsAndAwaitTerminalJobs(store, main)
                } finally {
                    Dispatchers.resetMain()
                    main.close()
                }
            }
        }
    }

    @Test
    fun theFooterCountsSamplesNotHourBuckets() {
        assumeFalse(
            "Robolectric native runtime is not available on Linux aarch64 hosts.",
            System.getProperty("os.name").equals("Linux", ignoreCase = true) &&
                System.getProperty("os.arch").equals("aarch64", ignoreCase = true),
        )
        val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        Dispatchers.setMain(main)
        val store = ViewModelStore()
        val application = ApplicationProvider.getApplicationContext<Application>()
        val repo = AppRepository(AppDatabase.getDatabase(application))
        var server: ServerEntity? = null
        try {
            val now = System.currentTimeMillis()
            val hour = localHourStart(now, TimeZone.getDefault())
            val model = runBlocking {
                val id = repo.insertServer(
                    ServerEntity(name = "History count fixture", host = "history-count.invalid", username = "fixture", status = "offline"),
                ).toInt()
                server = repo.getServerById(id)
                // Two samples in one local hour and one in the hour before: three samples, two hours.
                repo.insertMetric(sample(id, hour - 30 * MINUTE, 20f))
                repo.insertMetric(sample(id, hour + 10 * MINUTE, 30f))
                repo.insertMetric(sample(id, hour + 40 * MINUTE, 40f))
                val model = withContext(main) { AppViewModel(application) }
                store.put("test", model)
                model
            }
            val host = checkNotNull(server)

            composeTestRule.setContent {
                MyApplicationTheme {
                    CompositionLocalProvider(LocalLifecycleOwner provides AnyThreadLifecycle) {
                        MetricHistoryCard(model, host, Color.Blue, refreshThrottleMs = 0)
                    }
                }
            }
            awaitText("3 samples")
            awaitText("2 hours")
        } finally {
            runBlocking {
                try {
                    clearViewModelsAndAwaitTerminalJobs(store, main)
                    server?.let { repo.deleteServerAndDependents(it.id) }
                } finally {
                    Dispatchers.resetMain()
                    main.close()
                }
            }
        }
    }

    private fun awaitText(text: String) {
        composeTestRule.waitUntil(10_000) {
            composeTestRule.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun sample(serverId: Int, timestamp: Long, cpu: Float) = MetricHistoryEntity(
        serverId = serverId,
        timestamp = timestamp,
        cpuUsage = cpu,
        ramUsage = 50f,
        diskUsage = 10f,
        latency = 5,
        networkIn = 0f,
        networkOut = 0f,
    )

    private companion object {
        const val MINUTE = 60_000L
    }
}
