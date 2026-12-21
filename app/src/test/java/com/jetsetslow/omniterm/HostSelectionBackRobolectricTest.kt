package com.jetsetslow.omniterm

import android.app.Application
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.onAllNodesWithText
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.MainAppScreen
import com.jetsetslow.omniterm.ui.theme.MyApplicationTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowToast
import java.util.concurrent.Executors

/**
 * Owner, 2026-12-21: "when long pressing a host selects it pressing the back button should unselect
 * it but currently it prompts to exit the app". Back with hosts selected clears the selection and
 * does not start the press-back-again-to-exit flow.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h800dp")
@OptIn(ExperimentalCoroutinesApi::class)
class HostSelectionBackRobolectricTest {

    @get:Rule val compose = createComposeRule()

    @Before
    fun skipOnAarch64() {
        assumeFalse(
            "Robolectric native runtime is not available on Linux aarch64 hosts.",
            System.getProperty("os.name").equals("Linux", ignoreCase = true) &&
                System.getProperty("os.arch").equals("aarch64", ignoreCase = true),
        )
    }

    @Test
    fun backClearsTheSelectionAndNeverStartsTheExitFlow() = runBlocking {
        val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        Dispatchers.setMain(main)
        val store = ViewModelStore()
        val application = ApplicationProvider.getApplicationContext<Application>()
        val db = AppDatabase.getDatabase(application)
        try {
            withContext(Dispatchers.IO) { db.clearAllTables() }
            val id = AppRepository(db).insertServer(ServerEntity(name = "select-me", host = "sel.invalid", username = "fixture")).toInt()
            val model = withContext(main) { AppViewModel(application, RecordingShellTransport()) }
            store.put("sel", model)
            waitWhileOnMain(main, 10_000) { model.servers.value.none { it.id == id } }
            var dispatcher: androidx.activity.OnBackPressedDispatcher? = null
            compose.setContent {
                dispatcher = LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
                MyApplicationTheme {
                    CompositionLocalProvider(LocalLifecycleOwner provides AnyThreadLifecycle) {
                        Box(Modifier.fillMaxSize()) { MainAppScreen(model) }
                    }
                }
            }
            compose.waitUntil(10_000) { compose.onAllNodesWithText("select-me").fetchSemanticsNodes().isNotEmpty() }
            withContext(main) {
                model.isMultiSelectMode = true
                model.selectedServerIdsForBulk.add(id)
            }
            compose.waitForIdle()
            compose.runOnUiThread { dispatcher!!.onBackPressed() }
            compose.waitForIdle()
            assertFalse("selection mode is still on", model.isMultiSelectMode)
            assertTrue("hosts are still selected", model.selectedServerIdsForBulk.isEmpty())
            assertNull("Back showed the press-again-to-exit toast", ShadowToast.getLatestToast())
            assertEquals("exit dialog shown", 0, compose.onAllNodesWithText("Exit OmniTerm?").fetchSemanticsNodes().size)
        } finally {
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
