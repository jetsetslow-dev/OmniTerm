package com.jetsetslow.omniterm

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.Density
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.HostListDensity
import com.jetsetslow.omniterm.ui.SettingsToolView
import com.jetsetslow.omniterm.ui.theme.MyApplicationTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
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
 * BT-32: Settings keeps one screen, but each option group is one row showing its current value
 * that opens the choices, instead of a row of chips per setting. Rendered at the narrow width
 * and doubled font scale the layout must survive.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w320dp-h640dp")
@OptIn(ExperimentalCoroutinesApi::class)
class SettingsChoiceRowsRobolectricTest {
    @get:Rule val keyStore = TestAndroidKeyStore()
    @get:Rule val composeRule = createComposeRule()

    @Before
    fun skipOnAarch64() {
        assumeFalse(
            "Robolectric native runtime is not available on Linux aarch64 hosts.",
            System.getProperty("os.name").equals("Linux", ignoreCase = true) &&
                System.getProperty("os.arch").equals("aarch64", ignoreCase = true),
        )
    }

    @Test
    fun eachOptionGroupIsOneRowThatOpensItsChoices() {
        val application = ApplicationProvider.getApplicationContext<Application>()
        val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        Dispatchers.setMain(main)
        val store = ViewModelStore()
        val db = AppDatabase.getDatabase(application)
        try {
            val model = runBlocking {
                withContext(Dispatchers.IO) { db.clearAllTables() }
                withContext(main) {
                    AppViewModel(application, QuietHosts()).also { store.put("settings-rows", it) }
                }
            }
            runBlocking { waitWhileOnMain(main, 10_000) { !model.securitySettingsLoaded } }
            composeRule.setContent {
                MyApplicationTheme {
                    CompositionLocalProvider(
                        LocalLifecycleOwner provides AnyThreadLifecycle,
                        LocalDensity provides Density(density = 2f, fontScale = 2f),
                    ) { SettingsToolView(model) }
                }
            }

            // Each group is one control; its options are not on screen until it is opened.
            composeRule.onNodeWithTag("settings.measurementSystem").performScrollTo().assertTextEquals("Metric")
            check(composeRule.onAllNodesWithText("Imperial").fetchSemanticsNodes().isEmpty()) { "the measurement chips are still shown" }
            composeRule.onNodeWithTag("settings.measurementSystem").performSemanticsAction(SemanticsActions.OnClick)
            composeRule.waitUntil(5_000) { composeRule.onAllNodesWithText("Imperial").fetchSemanticsNodes().isNotEmpty() }
            composeRule.onNodeWithText("Imperial").performSemanticsAction(SemanticsActions.OnClick)
            composeRule.onNodeWithTag("settings.measurementSystem").assertTextEquals("Imperial")

            composeRule.onNodeWithTag("settings.textScale").performScrollTo().assertTextEquals("Default")
            composeRule.onNodeWithTag("settings.textScale").performSemanticsAction(SemanticsActions.OnClick)
            composeRule.waitUntil(5_000) { composeRule.onAllNodesWithText("Large").fetchSemanticsNodes().isNotEmpty() }
            composeRule.onNodeWithText("Large").performSemanticsAction(SemanticsActions.OnClick)
            composeRule.onNodeWithTag("settings.textScale").assertTextEquals("Large")

            composeRule.onNodeWithTag("settings.highlightLimit").performScrollTo().assertTextEquals("100 KB")
            composeRule.onNodeWithTag("settings.highlightLimit").performSemanticsAction(SemanticsActions.OnClick)
            composeRule.waitUntil(5_000) { composeRule.onAllNodesWithText("Max").fetchSemanticsNodes().isNotEmpty() }
            composeRule.onNodeWithText("Max").performSemanticsAction(SemanticsActions.OnClick)
            composeRule.onNodeWithTag("settings.highlightLimit").assertTextEquals("Max")

            composeRule.onNodeWithTag("settings.terminalTheme").performScrollTo().assertTextEquals("App theme")
            composeRule.onNodeWithTag("settings.terminalTheme").performSemanticsAction(SemanticsActions.OnClick)
            composeRule.waitUntil(5_000) { composeRule.onAllNodesWithText("Matrix").fetchSemanticsNodes().isNotEmpty() }
            composeRule.onNodeWithText("Matrix").performSemanticsAction(SemanticsActions.OnClick)
            composeRule.onNodeWithTag("settings.terminalTheme").assertTextEquals("Matrix")

            composeRule.onNodeWithTag("settings.hostDensity").performScrollTo().assertTextEquals("Comfortable")
            composeRule.onNodeWithTag("settings.hostDensity").performSemanticsAction(SemanticsActions.OnClick)
            composeRule.waitUntil(5_000) { composeRule.onAllNodes(hasTestTag("settings.hostDensity.compact")).fetchSemanticsNodes().isNotEmpty() }
            composeRule.onNodeWithTag("settings.hostDensity.compact").performSemanticsAction(SemanticsActions.OnClick)
            composeRule.onNodeWithTag("settings.hostDensity").assertTextEquals("Compact")
            check(model.hostDensity == HostListDensity.Comfortable) { "the density choice applied before Save" }
            composeRule.onNodeWithTag("settings.save").performSemanticsAction(SemanticsActions.OnClick)
            composeRule.waitUntil(5_000) { model.hostDensity == HostListDensity.Compact }
        } finally {
            runBlocking {
                try {
                    clearViewModelsAndAwaitTerminalJobs(store, main)
                    withContext(Dispatchers.IO) { db.clearAllTables() }
                } finally {
                    Dispatchers.resetMain()
                    main.close()
                }
            }
        }
    }
}
