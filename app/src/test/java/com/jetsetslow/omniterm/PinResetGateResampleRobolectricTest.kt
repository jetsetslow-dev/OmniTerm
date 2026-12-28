package com.jetsetslow.omniterm

import android.app.Application
import android.app.KeyguardManager
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.ssh.SshCredentials
import com.jetsetslow.omniterm.data.ssh.SshTransport
import com.jetsetslow.omniterm.data.ssh.TerminalSession
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.SettingsToolView
import com.jetsetslow.omniterm.ui.theme.MyApplicationTheme
import java.util.concurrent.Executors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The PIN reset question asks for the screen lock again when the app comes back (OC-U5-ui-8). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class PinResetGateResampleRobolectricTest {
    @get:Rule val composeRule = createComposeRule()
    @get:Rule val keyStore = TestAndroidKeyStore()

    @Test
    fun availabilityIsResampledAfterReturningToTheApp() {
        val application = ApplicationProvider.getApplicationContext<Application>()
        val keyguard = application.getSystemService(KeyguardManager::class.java)!!
        shadowOf(keyguard).setIsDeviceSecure(false)
        val database = AppDatabase.getDatabase(application)
        val repository = AppRepository(database)
        val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        Dispatchers.setMain(main)
        val store = ViewModelStore()
        val owner = object : LifecycleOwner {
            val registry = LifecycleRegistry.createUnsafe(this).apply { currentState = Lifecycle.State.RESUMED }
            override val lifecycle: Lifecycle get() = registry
        }
        try {
            val model = runBlocking {
                withContext(Dispatchers.IO) { database.clearAllTables() }
                repository.insertSetting("app_pin", "enc:v1:AAAAcorruptAAAA")
                repository.insertSetting("app_lock_enabled", "true")
                repository.insertSetting("biometrics_enabled", "false")
                withContext(main) { AppViewModel(application, SilentTransport()) }.also { store.put("test", it) }
            }
            runBlocking {
                waitWhileOnMain(main, 10_000) { !model.securitySettingsLoaded }
            }
            composeRule.setContent {
                MyApplicationTheme {
                    CompositionLocalProvider(LocalLifecycleOwner provides owner) {
                        SettingsToolView(model)
                    }
                }
            }
            composeRule.waitForIdle()
            val unavailable = application.getString(R.string.pin_reset_no_screen_lock)
            composeRule.onNodeWithText(application.getString(R.string.change_pin)).performClick()
            composeRule.onNodeWithText(unavailable).assertExists()

            composeRule.runOnUiThread {
                owner.registry.currentState = Lifecycle.State.STARTED
                shadowOf(keyguard).setIsDeviceSecure(true)
                owner.registry.currentState = Lifecycle.State.RESUMED
            }
            composeRule.waitUntil(10_000) {
                composeRule.onAllNodesWithText(unavailable).fetchSemanticsNodes().isEmpty()
            }
        } finally {
            runBlocking {
                try {
                    clearViewModelsAndAwaitTerminalJobs(store, main)
                } finally {
                    withContext(Dispatchers.IO) { database.clearAllTables() }
                    Dispatchers.resetMain()
                    main.close()
                }
            }
        }
    }

    private class SilentTransport : SshTransport {
        override suspend fun exec(creds: SshCredentials, command: String, stdin: String?): String = ""
        override suspend fun execStream(
            creds: SshCredentials,
            command: String,
            stdin: String?,
            onChunk: suspend (String) -> Unit,
        ): String = ""
        override suspend fun testConnection(creds: SshCredentials): String? = null
        override suspend fun openShell(
            creds: SshCredentials,
            cols: Int,
            rows: Int,
            onPhaseChange: ((String) -> Unit)?,
        ): TerminalSession = IdleShell()
    }
}
