package com.jetsetslow.omniterm

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.jetsetslow.omniterm.background.BackgroundChecks
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.RunNotify
import com.jetsetslow.omniterm.data.mcp.McpSettings
import com.jetsetslow.omniterm.ui.McpToolView
import com.jetsetslow.omniterm.ui.Screen
import com.jetsetslow.omniterm.ui.SettingsToolView
import com.jetsetslow.omniterm.ui.theme.MyApplicationTheme
import kotlinx.coroutines.CoroutineDispatcher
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
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Owner, Dec 29: a setting changes only on Save, and Cancel or leaving puts it back. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class SettingsWaitForSaveRobolectricTest {

    @get:Rule val compose = createComposeRule()

    @Test
    fun backgroundChecksAsksThenWaitsForSave() = withLoadedModel { model, main, repository ->
        show { SettingsToolView(model) }
        val row = compose.onNodeWithTag("settings.backgroundChecks")

        row.performScrollTo().assertIsOff().performClick()
        compose.onNodeWithText("Turn on").assertExists()
        row.assertIsOff()
        compose.onNodeWithText("Turn on").performClick()
        row.assertIsOn()
        compose.waitForIdle()
        assertTrue("leaving now asks about unsaved changes", model.settingsDirty)
        assertFalse("still a draft", model.backgroundChecksEnabled)

        compose.onNodeWithTag("settings.cancel").performClick()
        row.assertIsOff()
        compose.waitForIdle()
        assertFalse(model.settingsDirty)
        assertNull(stored(repository, BACKGROUND))

        row.performScrollTo().performClick()
        compose.onNodeWithText("Turn on").performClick()
        compose.onNodeWithTag("settings.save").performClick()
        awaitStored(repository, BACKGROUND, "true")
        assertTrue(onMain(main) { model.backgroundChecksEnabled })

        row.performScrollTo().performClick().assertIsOff()
        compose.waitForIdle()
        assertTrue("off is a draft too", model.backgroundChecksEnabled)
        compose.onNodeWithTag("settings.save").performClick()
        awaitStored(repository, BACKGROUND, "false")
    }

    @Test
    fun theAssistantsOptionsWaitForSaveAndKeepTheirDraftsThroughRotation() = withLoadedModel { model, main, repository ->
        val restoration = StateRestorationTester(compose)
        restoration.setContent { Shown { McpToolView(model) } }
        compose.onNodeWithTag("settings.save").assertIsNotEnabled()

        compose.onNodeWithTag("mcp.notify.${RunNotify.ALWAYS}").performScrollTo().performClick().assertIsSelected()
        compose.onNodeWithTag("mcp.port").performScrollTo().performTextReplacement("80")
        compose.onNodeWithTag("settings.save").assertIsNotEnabled()
        compose.onNodeWithTag("mcp.port").performTextReplacement("47822")
        restoration.emulateSavedInstanceStateRestore()
        compose.onNodeWithTag("mcp.port").assertTextContains("47822")
        compose.waitForIdle()
        assertTrue(model.settingsDirty)
        assertNull(stored(repository, McpSettings.PORT))
        assertNull(stored(repository, McpSettings.NOTIFY))

        compose.onNodeWithTag("settings.save").assertIsEnabled().performClick()
        awaitStored(repository, McpSettings.PORT, "47822")
        awaitStored(repository, McpSettings.NOTIFY, RunNotify.ALWAYS)
        compose.waitUntil(10_000) { !model.settingsDirty }
        assertNull("nothing widened, so nothing asked", onMain(main) { model.pendingMcpScope })
    }

    /** Refusing the check stores nothing and keeps what was picked, to save again or cancel. */
    @Test
    fun aRefusedCheckKeepsTheDraft() = withLoadedModel { model, main, repository ->
        show { McpToolView(model) }
        val row = compose.onNodeWithTag("mcp.any_command")
        row.performScrollTo().assertIsOff().performClick().assertIsOn()
        assertNull("not asked before Save", onMain(main) { model.pendingMcpScope })

        compose.onNodeWithTag("settings.save").performClick()
        compose.waitUntil(10_000) { model.pendingMcpScope != null }
        onMain(main) { model.cancelPendingMcpScope() }
        compose.onNodeWithTag("mcp.scope.notice").assertExists()
        row.assertIsOn()
        assertNull(stored(repository, McpSettings.ANY_COMMAND))

        compose.onNodeWithTag("settings.save").performClick()
        compose.waitUntil(10_000) { model.pendingMcpScope != null }
        onMain(main) { model.confirmPendingMcpScope() }
        awaitStored(repository, McpSettings.ANY_COMMAND, "true")
        row.assertIsOn()
        compose.waitUntil(10_000) { !model.settingsDirty }
    }

    @Test
    fun leavingTheAssistantsScreenWithUnsavedChangesAsks() = withLoadedModel { model, main, repository ->
        onMain(main) { model.navigateTo(Screen.Tools); model.navigateTo(Screen.Mcp) }
        show { McpToolView(model) }
        compose.onNodeWithTag("mcp.any_command").performScrollTo().performClick()
        compose.waitUntil(10_000) { model.settingsDirty }

        onMain(main) { model.closeTool() }
        assertEquals(Screen.Mcp, onMain(main) { model.currentScreen })
        compose.onNodeWithText("Keep editing").performClick()
        compose.onNodeWithTag("mcp.any_command").assertIsOn()

        onMain(main) { model.closeTool() }
        compose.onNodeWithText("Discard").performClick()
        compose.waitUntil(10_000) { model.currentScreen == Screen.Tools }
        assertNull(stored(repository, McpSettings.ANY_COMMAND))
    }

    private fun show(content: @Composable () -> Unit) = compose.setContent { Shown(content) }

    @Composable
    private fun Shown(content: @Composable () -> Unit) = MyApplicationTheme {
        CompositionLocalProvider(LocalLifecycleOwner provides AnyThreadLifecycle, content = content)
    }

    private fun <T> onMain(main: CoroutineDispatcher, read: () -> T): T = runBlocking { withContext(main) { read() } }

    private fun stored(repository: AppRepository, key: String) = runBlocking { repository.getSetting(key) }

    private fun awaitStored(repository: AppRepository, key: String, value: String) = runBlocking {
        withTimeout(10_000) { while (repository.getSetting(key) != value) delay(20) }
    }

    private companion object {
        const val BACKGROUND = BackgroundChecks.SETTING_KEY
    }
}
