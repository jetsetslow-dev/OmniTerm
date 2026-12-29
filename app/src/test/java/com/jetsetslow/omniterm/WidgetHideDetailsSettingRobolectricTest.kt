package com.jetsetslow.omniterm

import android.app.Application
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.ui.SettingsToolView
import com.jetsetslow.omniterm.ui.theme.MyApplicationTheme
import com.jetsetslow.omniterm.ui.widget.OmniTermWidgetReceiver
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Saving "Hide details on widgets": from its row in Settings, and what the widgets do about it. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class WidgetHideDetailsSettingRobolectricTest {

    @get:Rule val composeTestRule = createComposeRule()

    private val application = ApplicationProvider.getApplicationContext<Application>()
    private val widgets = AppWidgetManager.getInstance(application)

    @Test
    fun widgetsAreDrawnAgainOnlyOnceTheValueIsStored() = withLoadedModel { model, main, repository ->
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        model.settingPersistGate = { key ->
            if (key == KEY) {
                entered.complete(Unit)
                release.await()
            }
        }
        runBlocking {
            addWidget()
            withContext(main) { model.saveHideWidgetDetails(true) }
            assertTrue("shown at once", model.hideWidgetDetails)
            withTimeout(10_000) { entered.await() }
            delay(1_000)
            assertNull("the widget was drawn before the value was stored", shadowOf(widgets).getViewFor(WIDGET))

            release.complete(Unit)
            withTimeout(10_000) { while (shadowOf(widgets).getViewFor(WIDGET) == null) delay(20) }
            assertEquals("true", repository.getSetting(KEY))
        }
    }

    @Test
    fun aFailedSaveLeavesTheWidgetAndPutsTheStoredValueBack() = withLoadedModel { model, main, repository ->
        model.settingPersistGate = { key -> if (key == KEY) error("disk full") }
        // Tests rethrow what the app catches; the app itself says so and keeps running.
        val loud = CrashGuard.loud
        CrashGuard.loud = false
        try {
            runBlocking {
                addWidget()
                withContext(main) { model.saveHideWidgetDetails(true) }
                // As for its neighbours, the next list of settings shows what is really stored.
                repository.insertSetting("metrics_retention", "9")
                waitWhileOnMain(main, 10_000) { model.metricsRetentionDays != 9 }
                assertFalse(withContext(main) { model.hideWidgetDetails })
                assertNull(repository.getSetting(KEY))
                assertNull(shadowOf(widgets).getViewFor(WIDGET))
            }
        } finally {
            CrashGuard.loud = loud
        }
    }

    @Test
    fun theRowIsOffAtFirstKeepsItsDraftThroughRotationAndSaves() = withLoadedModel { model, main, repository ->
        runBlocking {
            repository.insertSetting("hide_sensitive_info", "true")
            waitWhileOnMain(main, 10_000) { !model.hideSensitiveInfo }
        }
        val restoration = StateRestorationTester(composeTestRule)
        restoration.setContent {
            MyApplicationTheme {
                CompositionLocalProvider(LocalLifecycleOwner provides AnyThreadLifecycle) { SettingsToolView(model) }
            }
        }
        composeTestRule.onNodeWithText("Hide details on widgets").assertExists()
        composeTestRule.onNodeWithTag(ROW).performScrollTo().assertIsOff().performClick().assertIsOn()
        composeTestRule.waitForIdle()
        assertTrue("leaving now asks about unsaved changes", model.settingsDirty)

        restoration.emulateSavedInstanceStateRestore()

        composeTestRule.onNodeWithTag(ROW).assertIsOn()
        assertFalse("still a draft", model.hideWidgetDetails)
        composeTestRule.onNodeWithText("Save changes").performClick()
        runBlocking {
            withTimeout(10_000) { while (repository.getSetting(KEY) != "true") delay(20) }
            assertTrue(withContext(main) { model.hideWidgetDetails && model.hideSensitiveInfo })
        }
    }

    private fun addWidget() {
        shadowOf(widgets).setAllowedToBindAppWidgets(true)
        assertTrue(widgets.bindAppWidgetIdIfAllowed(WIDGET, ComponentName(application, OmniTermWidgetReceiver::class.java)))
    }

    private companion object {
        const val KEY = "hide_widget_details"
        const val ROW = "settings.hideWidgetDetails"
        const val WIDGET = 5
    }
}
