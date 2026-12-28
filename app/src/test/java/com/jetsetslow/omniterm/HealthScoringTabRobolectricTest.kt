package com.jetsetslow.omniterm

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.assertTextContains
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.ui.AlertsToolView
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.Screen
import com.jetsetslow.omniterm.ui.theme.MyApplicationTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import org.junit.After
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
 * Health scoring is a section of Alerts & rules now, not a Tools tile of its own: its old route
 * lands on that tab, swipes reach it, and the tab shows the same editor.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
@OptIn(ExperimentalCoroutinesApi::class)
class HealthScoringTabRobolectricTest {

    @get:Rule val composeTestRule = createComposeRule()

    private val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    private val store = ViewModelStore()
    private lateinit var model: AppViewModel

    @Before
    fun setUp() {
        assumeFalse(
            "Robolectric native runtime is not available on Linux aarch64 hosts.",
            System.getProperty("os.name").equals("Linux", ignoreCase = true) &&
                System.getProperty("os.arch").equals("aarch64", ignoreCase = true),
        )
        Dispatchers.setMain(main)
        val application = ApplicationProvider.getApplicationContext<Application>()
        runBlocking(Dispatchers.IO) {
            AppDatabase.getDatabase(application).clearAllTables()
        }
        model = runBlocking { withContext(main) { AppViewModel(application) } }
        store.put("health-scoring-tab", model)
    }

    @After
    fun tearDown() {
        if (!::model.isInitialized) return
        runBlocking {
            try {
                clearViewModelsAndAwaitTerminalJobs(store, main)
            } finally {
                Dispatchers.resetMain()
                main.close()
            }
        }
    }

    @Test
    fun theOldHealthScoringRouteOpensTheAlertsHealthTab() {
        model.navigateTo(Screen.HealthScoring)
        assertEquals(Screen.Alerts, model.currentScreen)
        assertEquals(3, model.activeAlertsTab)
    }

    @Test
    fun aSwipePastAlertHistoryReachesTheHealthTab() {
        model.navigateTo(Screen.Alerts)
        model.activeAlertsTab = 2
        model.swipeNavigate(forward = true)
        assertEquals(Screen.Alerts, model.currentScreen)
        assertEquals(3, model.activeAlertsTab)
    }

    @Test
    fun theHealthTabShowsTheScoringEditor() {
        model.activeAlertsTab = 3
        composeTestRule.setContent {
            MyApplicationTheme {
                CompositionLocalProvider(LocalLifecycleOwner provides AnyThreadLifecycle) {
                    AlertsToolView(model)
                }
            }
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("Save scoring").assertExists()
    }

    @Test
    fun aTypedThresholdSurvivesAVisitToAnotherTab() {
        model.activeAlertsTab = 3
        lateinit var focus: FocusManager
        composeTestRule.setContent {
            MyApplicationTheme {
                focus = LocalFocusManager.current
                CompositionLocalProvider(LocalLifecycleOwner provides AnyThreadLifecycle) {
                    AlertsToolView(model)
                }
            }
        }
        composeTestRule.waitForIdle()
        composeTestRule.onAllNodes(hasSetTextAction())[0].performTextReplacement("61")
        // A page with the focused field stays composed; without focus it leaves, and the value has to be kept.
        composeTestRule.runOnIdle {
            focus.clearFocus()
            model.activeAlertsTab = 0
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("Save scoring").assertDoesNotExist()
        composeTestRule.runOnIdle { model.activeAlertsTab = 3 }
        composeTestRule.waitForIdle()
        composeTestRule.onAllNodes(hasSetTextAction())[0].assertTextContains("61")
    }
}
