package com.jetsetslow.omniterm

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.MainAppScreen
import com.jetsetslow.omniterm.ui.theme.MyApplicationTheme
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
 * A Hosts list scrolled down returns to the top when the filter changes (U5-7).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class HostsFilterTopAnchorSourceTest {
    @get:Rule val composeTestRule = createComposeRule()

    @Test
    fun changingFilterAfterScrollingShowsTheTopHost() {
        assumeFalse("Robolectric native runtime is not available on Linux aarch64 hosts.", isLinuxAarch64())
        val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        Dispatchers.setMain(main)
        val store = ViewModelStore()
        var repository: AppRepository? = null
        val ids = mutableListOf<Int>()
        try {
            val application = ApplicationProvider.getApplicationContext<Application>()
            val repo = AppRepository(AppDatabase.getDatabase(application))
            repository = repo
            val model = runBlocking {
                withContext(Dispatchers.IO) { AppDatabase.getDatabase(application).clearAllTables() }
                for (i in 0..29) {
                    ids += repo.insertServer(
                        ServerEntity(name = "host%02d".format(i), host = "h%02d.invalid".format(i), username = "fixture"),
                    ).toInt()
                }
                val viewModel = withContext(main) { AppViewModel(application) }
                store.put("test", viewModel)
                waitWhileOnMain(main, 10_000) { viewModel.servers.value.size < 30 }
                viewModel
            }

            composeTestRule.setContent {
                MyApplicationTheme {
                    CompositionLocalProvider(LocalLifecycleOwner provides AnyThreadLifecycle) {
                        Box(Modifier.width(360.dp).height(640.dp)) { MainAppScreen(model) }
                    }
                }
            }
            composeTestRule.waitUntil(10_000) {
                composeTestRule.onAllNodesWithText("host00").fetchSemanticsNodes().isNotEmpty()
            }

            composeTestRule.onNode(hasTestTag("hosts.list")).performScrollToIndex(20)
            composeTestRule.waitForIdle()

            runBlocking { withContext(main) { model.serversTagsMatchAll = true } }
            composeTestRule.waitForIdle()

            val visible = (0..29).map { "host%02d".format(it) }.mapNotNull { name ->
                composeTestRule.onAllNodesWithText(name).fetchSemanticsNodes()
                    .firstOrNull { it.boundsInRoot.height > 0 }
                    ?.let { name to it.boundsInRoot.top }
            }
            assertEquals(
                "after the filter change the top row is ${visible.minByOrNull { it.second }}",
                "host00",
                visible.minByOrNull { it.second }?.first,
            )
        } finally {
            runBlocking {
                try {
                    clearViewModelsAndAwaitTerminalJobs(store, main)
                    repository?.let { repo -> ids.forEach { repo.getServerById(it)?.let { row -> repo.deleteServer(row) } } }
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
}
