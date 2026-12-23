package com.jetsetslow.omniterm

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.PinLockGateway
import com.jetsetslow.omniterm.ui.hashPinForStorage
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
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The lock screen in the space a phone held sideways has left above its keyboard. The column did
 * not scroll, so its last child, Unlock, was squeezed to no height and a tap on it did nothing
 * (2026-12-23, on device). A wrong PIN still stays locked and is still counted.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w914dp-h411dp-land")
@OptIn(ExperimentalCoroutinesApi::class)
class PinLockSmallSpaceRobolectricTest {
    @get:Rule val keyStore = TestAndroidKeyStore()
    @get:Rule val composeRule = createComposeRule()

    private val settingKeys = listOf(
        "app_pin", "app_lock_enabled", "biometrics_enabled", "pin_failed_attempts", "pin_locked_until",
    )

    @Before
    fun skipOnAarch64() {
        assumeFalse(
            "Robolectric native runtime is not available on Linux aarch64 hosts.",
            System.getProperty("os.name").equals("Linux", ignoreCase = true) &&
                System.getProperty("os.arch").equals("aarch64", ignoreCase = true),
        )
    }

    /** Runs [check] on the lock screen of a locked app, shown in a space of [width] x [height]. */
    private fun onLockScreen(width: Dp, height: Dp, check: (AppViewModel, AppRepository, onMain: (() -> Boolean) -> Boolean) -> Unit) {
        val application = ApplicationProvider.getApplicationContext<Application>()
        val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        Dispatchers.setMain(main)
        val store = ViewModelStore()
        val repo = AppRepository(AppDatabase.getDatabase(application))
        try {
            val model = runBlocking {
                settingKeys.forEach { repo.deleteSetting(it) }
                repo.insertSetting("app_pin", hashPinForStorage("482915"))
                repo.insertSetting("app_lock_enabled", "true")
                repo.insertSetting("biometrics_enabled", "false")
                val model = withContext(main) { AppViewModel(application, QuietHosts()).also { store.put("lock", it) } }
                waitWhileOnMain(main, 10_000) { !model.securitySettingsLoaded }
                withContext(main) { model.isAppLocked = true }
                model
            }

            composeRule.setContent {
                MyApplicationTheme {
                    CompositionLocalProvider(LocalLifecycleOwner provides AnyThreadLifecycle) {
                        Box(Modifier.size(width, height)) { PinLockGateway(model) }
                    }
                }
            }

            check(model, repo) { condition -> runBlocking { withContext(main) { condition() } } }
        } finally {
            runBlocking {
                try {
                    clearViewModelsAndAwaitTerminalJobs(store, main)
                } finally {
                    settingKeys.forEach { repo.deleteSetting(it) }
                    Dispatchers.resetMain()
                    main.close()
                }
            }
        }
    }

    @Test
    fun unlockKeepsItsHeightAboveTheKeyboardAndOnlyTheRightPinUnlocks() =
        // 1080 px less a 578 px number pad at 2.625 px per dp, as on the device.
        onLockScreen(width = 914.dp, height = 191.dp) { model, repo, onMain ->
            val unlock = composeRule.onNodeWithText("Unlock")
            val height = unlock.fetchSemanticsNode().size.height
            val normal = with(composeRule.density) { 40.dp.roundToPx() }
            assertTrue("Unlock is $height px high, a button is $normal px", height >= normal)

            fun tryPin(pin: String) {
                composeRule.onNode(hasSetTextAction()).performTextInput(pin)
                composeRule.waitUntil(5_000) { onMain { model.currentPinInput == pin } }
                unlock.performScrollTo().assertIsDisplayed().assertIsEnabled().performClick()
            }

            tryPin("000000")
            // The wrong PIN is cleared from the field once it has been refused.
            composeRule.waitUntil(20_000) { onMain { model.currentPinInput.isEmpty() && !model.pinVerificationBusy } }
            assertTrue("a wrong PIN must stay locked", onMain { model.isAppLocked })
            runBlocking { withTimeout(5_000) { while (repo.getSetting("pin_failed_attempts") != "1") delay(20) } }

            tryPin("482915")
            composeRule.waitUntil(20_000) { onMain { !model.isAppLocked } }
        }

    /** The column scrolls now, and a scroller must not keep the screen drawing while the app waits to be unlocked. */
    @Test
    fun theLockScreenComesToRestSideways() = comesToRest(width = 914.dp, height = 411.dp)

    @Test
    @Config(qualifiers = "w411dp-h914dp-port")
    fun theLockScreenComesToRestUpright() = comesToRest(width = 411.dp, height = 914.dp)

    @Test
    @Config(qualifiers = "w411dp-h914dp-port")
    fun theLockScreenComesToRestUprightAboveTheKeyboard() = comesToRest(width = 411.dp, height = 300.dp)

    private fun comesToRest(width: Dp, height: Dp) = onLockScreen(width, height) { _, _, _ ->
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Unlock").performScrollTo().assertIsDisplayed()
    }
}
