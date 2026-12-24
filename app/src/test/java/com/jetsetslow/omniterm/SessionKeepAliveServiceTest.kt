package com.jetsetslow.omniterm

import android.app.Application
import android.content.Intent
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.TerminalSessionManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExecutorCoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.Executors

/**
 * The background-session service, and so its wake lock, runs only while a session is connected or
 * reconnecting. Driven through the app's own terminal and its connection-drop path: a drop that
 * waits for the user's Reconnect ends the service, and a drop that reconnects by itself keeps it
 * (stopping it there would leave the reconnect to restart it from the background, which Android
 * refuses).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@OptIn(ExperimentalCoroutinesApi::class)
class SessionKeepAliveServiceTest {
    @get:Rule val keyStore = TestAndroidKeyStore()

    private val application = ApplicationProvider.getApplicationContext<Application>()
    private val shadow = shadowOf(application)

    @Test
    fun aDropThatWaitsForReconnectEndsTheService() = withModel { model, main, repo, transport ->
        val id = repo.insertServer(ServerEntity(name = "nas", host = "nas.invalid", username = "fixture", autoRefresh = false)).toInt()
        val shell = connect(model, main, transport, id)
        val session = withContext(main) { model.activeSessions.single { it.serverId == id } }

        shell.drop()
        waitWhileOnMain(main, 10_000) { session.disconnectError == null }

        assertTrue("nothing live is left, so the service ends", withContext(main) { drain().stops } > 0)
    }

    @Test
    fun aDropThatReconnectsKeepsTheService() = withModel { model, main, repo, transport ->
        val id = repo.insertServer(ServerEntity(name = "web", host = "web.invalid", username = "fixture")).toInt()
        connect(model, main, transport, id).drop()

        val (_, second) = withTimeout(15_000) { transport.shells.receive() }
        withTimeout(10_000) { second.reading.await() }
        waitWhileOnMain(main, 10_000) { model.activeSessions.none { it.isConnected } }

        assertEquals("the service runs through the reconnect", 0, withContext(main) { drain().stops })
    }

    /** Connects a terminal to [id] and waits until the service has been started for it. */
    private suspend fun connect(
        model: AppViewModel,
        main: ExecutorCoroutineDispatcher,
        transport: RecordingShellTransport,
        id: Int,
    ): RecordedShell {
        waitWhileOnMain(main, 10_000) { model.servers.value.none { it.id == id } || !TerminalSessionManager.isBackgroundKeepAlive }
        withContext(main) {
            model.selectedServerId = id
            model.connectTerminal()
        }
        val (_, shell) = withTimeout(10_000) { transport.shells.receive() }
        withTimeout(10_000) { shell.reading.await() }
        waitWhileOnMain(main, 10_000) { drain().starts == 0 }
        withContext(main) { drain() }
        return shell
    }

    private class Recorded(val starts: Int, val stops: Int)

    /**
     * Takes what was sent to [SessionService] since the last call. A stop is either stopService or,
     * while a foreground start is still on its way, the queued [SessionService.ACTION_STOP].
     */
    private fun drain(): Recorded {
        var starts = 0
        var stops = 0
        generateSequence { shadow.nextStartedService }.filter(::isSessionService).forEach {
            if (it.action == SessionService.ACTION_STOP) stops++ else starts++
        }
        stops += generateSequence { shadow.nextStoppedService }.count(::isSessionService)
        return Recorded(starts, stops)
    }

    private fun isSessionService(intent: Intent) = intent.component?.className == SessionService::class.java.name

    private fun withModel(
        block: suspend (AppViewModel, ExecutorCoroutineDispatcher, AppRepository, RecordingShellTransport) -> Unit,
    ) = runBlocking<Unit> {
        // Real time: AppViewModel deliberately does database work on Dispatchers.IO.
        val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        Dispatchers.setMain(main)
        val store = ViewModelStore()
        val db = AppDatabase.getDatabase(application)
        val transport = RecordingShellTransport()
        try {
            TerminalSessionManager.clearAll()
            withContext(Dispatchers.IO) { db.clearAllTables() }
            val repo = AppRepository(db)
            repo.insertSetting("background_keep_alive", "true")
            val model = withContext(main) { AppViewModel(application, transport) }
            store.put("test", model)
            block(model, main, repo, transport)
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
