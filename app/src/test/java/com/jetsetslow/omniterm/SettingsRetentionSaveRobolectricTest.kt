package com.jetsetslow.omniterm

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.SettingsToolView
import com.jetsetslow.omniterm.ui.theme.MyApplicationTheme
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
 * Settings applies every draft with one Save, but a shorter metrics retention or alert history
 * limit deletes stored history. The warning comes before anything is saved; cancelling it keeps
 * every other draft and saves none of them.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
@OptIn(ExperimentalCoroutinesApi::class)
class SettingsRetentionSaveRobolectricTest {

    @get:Rule val composeTestRule = createComposeRule()

    @Test
    fun cancellingTheShrinkWarningKeepsEveryDraftAndSavesNothing() {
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
            val model = runBlocking {
                val model = withContext(main) { AppViewModel(application, QuietHosts()) }
                waitWhileOnMain(main, 10_000) { !model.securitySettingsLoaded }
                withContext(main) {
                    model.saveRetentionSetting(10)
                    model.saveAlertHistoryLimit(80)
                }
                withTimeout(5_000) {
                    while (repo.getSetting("metrics_retention") != "10" || repo.getSetting("alert_history_limit") != "80") delay(20)
                }
                model
            }
            store.put("test", model)

            composeTestRule.setContent {
                MyApplicationTheme {
                    CompositionLocalProvider(LocalLifecycleOwner provides AnyThreadLifecycle) {
                        SettingsToolView(model)
                    }
                }
            }

            composeTestRule.onNodeWithTag("metrics.pruning.slider").performScrollTo()
                .performSemanticsAction(SemanticsActions.SetProgress) { it(3f) }
            composeTestRule.onNodeWithTag("alert.history.slider").performScrollTo()
                .performSemanticsAction(SemanticsActions.SetProgress) { it(50f) }

            composeTestRule.onNodeWithText("Save changes").performClick()
            composeTestRule.onNodeWithText("Keep only 3 days of history?").assertExists()
            composeTestRule.onNodeWithText("Monitoring history older than 3 days", substring = true).assertExists()
            composeTestRule.onNodeWithText("Alert history beyond the newest 50 incidents per host", substring = true).assertExists()
            composeTestRule.onNodeWithTag("confirm.cancel").performClick()

            runBlocking {
                withContext(main) {
                    assertEquals(10, model.metricsRetentionDays)
                    assertEquals(80, model.alertHistoryLimit)
                }
            }
            composeTestRule.onNodeWithText("Retention Window: 3 days").assertExists()
            composeTestRule.onNodeWithText("History entries per host: 50").assertExists()
            composeTestRule.onNodeWithText("Save changes").assertIsEnabled()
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
    fun confirmingTheShrinkWarningSavesBothLimits() {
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
            val model = runBlocking {
                val model = withContext(main) { AppViewModel(application, QuietHosts()) }
                waitWhileOnMain(main, 10_000) { !model.securitySettingsLoaded }
                withContext(main) {
                    model.saveRetentionSetting(10)
                    model.saveAlertHistoryLimit(80)
                }
                withTimeout(5_000) {
                    while (repo.getSetting("metrics_retention") != "10" || repo.getSetting("alert_history_limit") != "80") delay(20)
                }
                model
            }
            store.put("test", model)

            composeTestRule.setContent {
                MyApplicationTheme {
                    CompositionLocalProvider(LocalLifecycleOwner provides AnyThreadLifecycle) {
                        SettingsToolView(model)
                    }
                }
            }

            composeTestRule.onNodeWithTag("metrics.pruning.slider").performScrollTo()
                .performSemanticsAction(SemanticsActions.SetProgress) { it(3f) }
            composeTestRule.onNodeWithTag("alert.history.slider").performScrollTo()
                .performSemanticsAction(SemanticsActions.SetProgress) { it(50f) }

            composeTestRule.onNodeWithText("Save changes").performClick()
            composeTestRule.onNodeWithTag("confirm.ok").performClick()

            runBlocking {
                // Waited for: this tap runs beside the test's Main, not on it as on a phone, so the
                // settings list the first save sends can land before the second save is registered
                // and show the old alert limit until that save is written.
                waitWhileOnMain(main) { model.metricsRetentionDays != 3 || model.alertHistoryLimit != 50 }
                withTimeout(5_000) {
                    while (repo.getSetting("metrics_retention") != "3" || repo.getSetting("alert_history_limit") != "50") delay(20)
                }
            }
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
}
