package com.jetsetslow.omniterm

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.InfraScreen
import com.jetsetslow.omniterm.ui.TerminalSessionManager
import com.jetsetslow.omniterm.ui.theme.MyApplicationTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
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
 * The top of Infra names the host once. The host switcher above the title already shows the name
 * and its status, and the title repeated it ("Infrastructure · <name>") on a second, wrapping line
 * that took almost half the screen at font 1.8.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h800dp")
@OptIn(ExperimentalCoroutinesApi::class)
class InfraHeaderHostNameRobolectricTest {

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
    fun theHostIsNamedOnceAtTheTopOfInfra() = runBlocking {
        val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        Dispatchers.setMain(main)
        val store = ViewModelStore()
        val application = ApplicationProvider.getApplicationContext<Application>()
        val db = AppDatabase.getDatabase(application)
        try {
            TerminalSessionManager.clearAll()
            withContext(Dispatchers.IO) { db.clearAllTables() }
            val id = AppRepository(db).insertServer(ServerEntity(name = NAME, host = "infra.invalid", username = "fixture")).toInt()
            val model = withContext(main) { AppViewModel(application, RecordingShellTransport()) }
            store.put("infra", model)
            waitWhileOnMain(main, 10_000) { model.servers.value.none { it.id == id && it.status == "online" } }
            withContext(main) { model.selectedServerId = id }
            compose.setContent {
                val density = LocalDensity.current
                MyApplicationTheme {
                    CompositionLocalProvider(
                        LocalLifecycleOwner provides AnyThreadLifecycle,
                        LocalDensity provides Density(density.density, fontScale = 1.8f),
                    ) {
                        Box(Modifier.width(360.dp).height(720.dp)) { InfraScreen(model) }
                    }
                }
            }
            compose.waitForIdle()
            val texts = compose.onRoot(useUnmergedTree = true).fetchSemanticsNode().textLayouts().map { it.layoutInput.text.text }
            assertEquals("the host is named once: $texts", 1, texts.count { NAME in it })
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

    private companion object {
        const val NAME = "nas-tailscale1"
    }
}
