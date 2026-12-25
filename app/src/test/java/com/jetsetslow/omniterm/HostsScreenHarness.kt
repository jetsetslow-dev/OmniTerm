package com.jetsetslow.omniterm

import android.app.Application
import android.os.Looper
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.data.ssh.SshTransport
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.MainAppScreen
import com.jetsetslow.omniterm.ui.theme.MyApplicationTheme
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import java.util.concurrent.Executors

/** The app open on its Hosts tab with one saved host, over a real view model and database. */
internal class HostsScreen(
    val model: AppViewModel,
    val hostId: Int,
    val main: CoroutineDispatcher,
    val back: OnBackPressedDispatcher,
)

/**
 * Saves [host] (and what [seed] adds), opens the app on Hosts (or [content] instead of the app),
 * runs [body] once the host shows, and cleans up.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal fun withHostsScreen(
    compose: ComposeContentTestRule,
    host: ServerEntity,
    transport: SshTransport,
    seed: suspend (AppRepository) -> Unit = {},
    content: @Composable (AppViewModel) -> Unit = { MainAppScreen(it) },
    body: suspend HostsScreen.() -> Unit,
) = runBlocking {
    val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    Dispatchers.setMain(main)
    // As on a phone: without a looper the app's toasts throw and end the work that shows them.
    withContext(main) { Looper.prepare() }
    val store = ViewModelStore()
    val application = ApplicationProvider.getApplicationContext<Application>()
    val db = AppDatabase.getDatabase(application)
    try {
        withContext(Dispatchers.IO) { db.clearAllTables() }
        val repository = AppRepository(db)
        val id = repository.insertServer(host).toInt()
        seed(repository)
        val model = withContext(main) { AppViewModel(application, transport) }
        store.put("hosts", model)
        // The saved settings too: arriving later, they change the toolbar and the cards under a tap.
        waitWhileOnMain(main, 10_000) { model.servers.value.none { it.id == id } || !model.securitySettingsLoaded }
        var dispatcher: OnBackPressedDispatcher? = null
        compose.setContent {
            dispatcher = LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
            MyApplicationTheme {
                CompositionLocalProvider(LocalLifecycleOwner provides AnyThreadLifecycle) {
                    Box(Modifier.fillMaxSize()) { content(model) }
                }
            }
        }
        compose.waitUntil(10_000) { compose.onAllNodesWithText(host.name).fetchSemanticsNodes().isNotEmpty() }
        HostsScreen(model, id, main, checkNotNull(dispatcher)).body()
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

/**
 * Presses the button tagged [tag] itself, not the place it was at: the first check of a host moves the
 * cards when it ends, and a tap aimed before that lands beside the button.
 */
internal fun ComposeContentTestRule.pressTag(tag: String) {
    onNodeWithTag(tag).performSemanticsAction(SemanticsActions.OnClick)
    waitForIdle()
}
