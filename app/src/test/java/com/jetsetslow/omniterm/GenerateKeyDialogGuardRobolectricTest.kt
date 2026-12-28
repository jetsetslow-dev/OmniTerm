package com.jetsetslow.omniterm

import android.app.Application
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.ssh.SshCredentials
import com.jetsetslow.omniterm.data.ssh.SshTransport
import com.jetsetslow.omniterm.data.ssh.TerminalSession
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.GenerateKeyDialog
import com.jetsetslow.omniterm.ui.theme.MyApplicationTheme
import org.robolectric.shadows.ShadowDialog
import java.util.concurrent.Executors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Key generation cannot be dismissed out from under its caller (U5-3): while
 * RSA generation runs (seconds), Back/tap-outside are refused, so the finished
 * key cannot be routed by flags the dismissal already cleared.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class GenerateKeyDialogGuardRobolectricTest {
    @get:Rule val composeTestRule = createComposeRule()

    @Test
    fun backIsRefusedWhileGenerating() {
        assumeFalse("Robolectric native runtime is not available on Linux aarch64 hosts.", isLinuxAarch64())
        val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        Dispatchers.setMain(main)
        val store = ViewModelStore()
        try {
            val application = ApplicationProvider.getApplicationContext<Application>()
            val model = runBlocking {
                withContext(Dispatchers.IO) { AppDatabase.getDatabase(application).clearAllTables() }
                val viewModel = withContext(main) { AppViewModel(application, SilentTransport()) }
                store.put("test", viewModel)
                viewModel
            }
            var dismissed = 0
            composeTestRule.setContent {
                MyApplicationTheme {
                    GenerateKeyDialog(
                        viewModel = model,
                        onDismiss = { dismissed++ },
                    )
                }
            }
            composeTestRule.waitForIdle()
            composeTestRule.onAllNodesWithText("Key Alias Name").fetchSemanticsNodes().single()
            composeTestRule.onAllNodes(hasSetTextAction())[0].performTextInput("jump-key")
            composeTestRule.onNodeWithText("Generate Keys").performClick()
            composeTestRule.waitUntil(10_000) { model.sshKeygenRunning }
            val dialog = ShadowDialog.getLatestDialog()
            composeTestRule.runOnUiThread { dialog?.onBackPressed() }
            composeTestRule.waitForIdle()
            assertEquals("Back dismissed the dialog mid-generation", 0, dismissed)
            runBlocking { waitWhileOnMain(main, 30_000) { model.sshKeygenRunning } }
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

    private fun isLinuxAarch64(): Boolean =
        System.getProperty("os.name").equals("Linux", ignoreCase = true) &&
            System.getProperty("os.arch").equals("aarch64", ignoreCase = true)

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
