package com.jetsetslow.omniterm

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.onAllNodesWithText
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
                    server?.let { repo.deleteServer(it) }
                } finally {
                    Dispatchers.resetMain()
                    main.close()
                }
            }
        }
    }

    @Test
    fun thePruningPopupSavesALongerRetentionAtOnceAndCannotSaveNoChange() {
        assumeFalse(
            "Robolectric native runtime is not available on Linux aarch64 hosts.",
            System.getProperty("os.name").equals("Linux", ignoreCase = true) &&
                System.getProperty("os.arch").equals("aarch64", ignoreCase = true),
        )
        val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        Dispatchers.setMain(main)
        val store = ViewModelStore()
        val application = ApplicationProvider.getApplicationContext<Application>()
        try {
            val model = runBlocking { withContext(main) { AppViewModel(application, QuietHosts()) } }
            store.put("test", model)
            val host = ServerEntity(
                id = 77,
                name = "Retention fixture",
                host = "retention.invalid",
                username = "fixture",
                status = "offline",
            )
            runBlocking { withContext(main) { model.saveRetentionSetting(5) } }

            composeTestRule.setContent {
                MyApplicationTheme {
                    CompositionLocalProvider(LocalLifecycleOwner provides AnyThreadLifecycle) {
                        MetricHistoryCard(model, host, Color.Blue, refreshThrottleMs = 0)
                    }
                }
            }

            composeTestRule.onNodeWithText("Keeping 5 days", substring = true).performClick()
            composeTestRule.onNodeWithTag("history.pruningPopup").assertExists()
            composeTestRule.onNodeWithText("Retention Window: 5 days").assertExists()
            composeTestRule.onNodeWithTag("history.pruningSave").assertIsNotEnabled()

            composeTestRule.onNodeWithTag("metrics.pruning.slider")
                .performSemanticsAction(SemanticsActions.SetProgress) { it(12f) }
            composeTestRule.onNodeWithText("Retention Window: 12 days").assertExists()
            composeTestRule.onNodeWithTag("history.pruningSave").performClick()
            // A longer window deletes nothing, so it never asks.
            composeTestRule.onNodeWithText("Keep only", substring = true).assertDoesNotExist()
            val retentionAfterSave = runBlocking { withContext(main) { model.metricsRetentionDays } }
            assertEquals(12, retentionAfterSave)
            composeTestRule.onNodeWithTag("history.pruningSave").assertIsNotEnabled()

            composeTestRule.onNodeWithTag("history.pruningPopup.close").performClick()
            composeTestRule.onNodeWithText("Keeping 12 days", substring = true).assertExists()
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
    fun aShorterRetentionAsksAndCancelKeepsTheSavedValueAndDraft() {
        assumeFalse(
            "Robolectric native runtime is not available on Linux aarch64 hosts.",
            System.getProperty("os.name").equals("Linux", ignoreCase = true) &&
                System.getProperty("os.arch").equals("aarch64", ignoreCase = true),
        )
        val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        Dispatchers.setMain(main)
        val store = ViewModelStore()
        val application = ApplicationProvider.getApplicationContext<Application>()
        try {
            val model = runBlocking { withContext(main) { AppViewModel(application, QuietHosts()) } }
            store.put("test", model)
            val host = ServerEntity(
                id = 78,
                name = "Shorter retention fixture",
                host = "shorter.invalid",
                username = "fixture",
                status = "offline",
            )
            runBlocking { withContext(main) { model.saveRetentionSetting(10) } }

            composeTestRule.setContent {
                MyApplicationTheme {
                    CompositionLocalProvider(LocalLifecycleOwner provides AnyThreadLifecycle) {
                        MetricHistoryCard(model, host, Color.Blue, refreshThrottleMs = 0)
                    }
                }
            }

            composeTestRule.onNodeWithText("Keeping 10 days", substring = true).performClick()
            composeTestRule.onNodeWithTag("metrics.pruning.slider")
                .performSemanticsAction(SemanticsActions.SetProgress) { it(1f) }
            composeTestRule.onNodeWithTag("history.pruningSave").performClick()

            composeTestRule.onNodeWithText("Keep only 1 day of history?").assertExists()
            composeTestRule.onNodeWithText("older than 1 day", substring = true).assertExists()
            composeTestRule.onNodeWithTag("confirm.cancel").performClick()

            val savedAfterCancel = runBlocking { withContext(main) { model.metricsRetentionDays } }
            assertEquals(10, savedAfterCancel)
            composeTestRule.onNodeWithTag("history.pruningSave").assertIsEnabled()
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
    fun confirmingAShorterRetentionSavesIt() {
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
        try {
            val model = runBlocking { withContext(main) { AppViewModel(application, QuietHosts()) } }
            store.put("test", model)
            val host = ServerEntity(
                id = 79,
                name = "Confirmed retention fixture",
                host = "confirmed.invalid",
                username = "fixture",
                status = "offline",
            )
            runBlocking { withContext(main) { model.saveRetentionSetting(10) } }

            composeTestRule.setContent {
                MyApplicationTheme {
                    CompositionLocalProvider(LocalLifecycleOwner provides AnyThreadLifecycle) {
                        MetricHistoryCard(model, host, Color.Blue, refreshThrottleMs = 0)
                    }
                }
            }

            composeTestRule.onNodeWithText("Keeping 10 days", substring = true).performClick()
            composeTestRule.onNodeWithTag("metrics.pruning.slider")
                .performSemanticsAction(SemanticsActions.SetProgress) { it(4f) }
            composeTestRule.onNodeWithTag("history.pruningSave").performClick()
            composeTestRule.onNodeWithText("Keep only 4 days of history?").assertExists()
            composeTestRule.onNodeWithTag("confirm.ok").performClick()

            val savedAfterConfirm = runBlocking { withContext(main) { model.metricsRetentionDays } }
            assertEquals(4, savedAfterConfirm)
            runBlocking {
                withTimeout(5_000) {
                    while (repo.getSetting("metrics_retention") != "4") delay(20)
                }
            }
            composeTestRule.onNodeWithTag("history.pruningSave").assertIsNotEnabled()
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
    fun closingThePruningPopupWithAnUnsavedDraftAsksFirst() {
        assumeFalse(
            "Robolectric native runtime is not available on Linux aarch64 hosts.",
            System.getProperty("os.name").equals("Linux", ignoreCase = true) &&
                System.getProperty("os.arch").equals("aarch64", ignoreCase = true),
        )
        val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        Dispatchers.setMain(main)
        val store = ViewModelStore()
        val application = ApplicationProvider.getApplicationContext<Application>()
        try {
            val model = runBlocking { withContext(main) { AppViewModel(application, QuietHosts()) } }
            store.put("test", model)
            val host = ServerEntity(
                id = 80,
                name = "Discard retention fixture",
                host = "discard.invalid",
                username = "fixture",
                status = "offline",
            )
            runBlocking { withContext(main) { model.saveRetentionSetting(10) } }

            composeTestRule.setContent {
                MyApplicationTheme {
                    CompositionLocalProvider(LocalLifecycleOwner provides AnyThreadLifecycle) {
                        MetricHistoryCard(model, host, Color.Blue, refreshThrottleMs = 0)
                    }
                }
            }

            composeTestRule.onNodeWithText("Keeping 10 days", substring = true).performClick()
            composeTestRule.onNodeWithTag("metrics.pruning.slider")
                .performSemanticsAction(SemanticsActions.SetProgress) { it(4f) }
            composeTestRule.onNodeWithTag("history.pruningPopup.close").performClick()

            composeTestRule.onNodeWithText("Discard changes?").assertExists()
            composeTestRule.onNodeWithTag("confirm.cancel").performClick()
            composeTestRule.onNodeWithTag("history.pruningPopup").assertExists()
            composeTestRule.onNodeWithText("Retention Window: 4 days").assertExists()

            composeTestRule.onNodeWithTag("history.pruningPopup.close").performClick()
            composeTestRule.onNodeWithTag("confirm.ok").performClick()
            composeTestRule.onNodeWithTag("history.pruningPopup").assertDoesNotExist()
            val savedAfterDiscard = runBlocking { withContext(main) { model.metricsRetentionDays } }
            assertEquals(10, savedAfterDiscard)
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
                    server?.let { repo.deleteServer(it) }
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
