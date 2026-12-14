package com.jetsetslow.omniterm

import android.app.Application
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.term.TerminalEmulator
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.ShellSession
import com.jetsetslow.omniterm.ui.TerminalSessionManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.Executors

/**
 * One keep-alive eligibility rule everywhere: a reconnecting session counts
 * alongside a connected one in the notification payload, in backgrounding,
 * and in the service's own stop check — otherwise the foreground service is
 * neither started nor kept for the sessions still trying to reconnect.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@OptIn(ExperimentalCoroutinesApi::class)
class SessionServiceRobolectricTest {

    @Test
    fun disconnectingOneKeepsTheServiceForARemainingReconnectingSession() {
        TerminalSessionManager.clearAll()
        try {
            val app = ApplicationProvider.getApplicationContext<Application>()
            val connected = ShellSession(1, "Alpha", IdleShell(), TerminalEmulator())
            val reconnecting = ShellSession(2, "Beta", IdleShell(), TerminalEmulator()).apply {
                isConnected = false
                this.reconnecting = true
            }
            TerminalSessionManager.addSession(connected)
            TerminalSessionManager.addSession(reconnecting)

            val service = Robolectric.buildService(SessionService::class.java).create().get()
            val intent = Intent(app, SessionService::class.java)
                .setAction(SessionService.ACTION_DISCONNECT_SESSION)
                .putExtra(SessionService.EXTRA_SESSION_ID, connected.id)
            service.onStartCommand(intent, 0, 1)

            assertFalse(
                "the service stays for the reconnecting session",
                shadowOf(service).isStoppedBySelf,
            )
            val notifications = shadowOf(
                app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager,
            )
            assertNotNull(
                "Beta's row survives",
                notifications.getNotification(reconnecting.id.hashCode()),
            )
        } finally {
            TerminalSessionManager.clearAll()
        }
    }

    /** The re-posted rows follow the same rule: an ended session gets no Disconnect row. */
    @Test
    fun disconnectingOneRepostsRowsOnlyForSessionsWorthKeeping() {
        TerminalSessionManager.clearAll()
        try {
            val app = ApplicationProvider.getApplicationContext<Application>()
            val tapped = ShellSession(1, "Alpha", IdleShell(), TerminalEmulator()).apply { isConnected = true }
            val live = ShellSession(2, "Beta", IdleShell(), TerminalEmulator()).apply { isConnected = true }
            val ended = ShellSession(3, "Gamma", IdleShell(), TerminalEmulator()).apply {
                isConnected = false
                reconnecting = false
            }
            TerminalSessionManager.addSession(tapped)
            TerminalSessionManager.addSession(live)
            TerminalSessionManager.addSession(ended)

            val service = Robolectric.buildService(SessionService::class.java).create().get()
            service.onStartCommand(
                Intent(app, SessionService::class.java)
                    .setAction(SessionService.ACTION_DISCONNECT_SESSION)
                    .putExtra(SessionService.EXTRA_SESSION_ID, tapped.id),
                0,
                1,
            )

            val notifications = shadowOf(
                app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager,
            )
            assertNotNull("Beta's row stays", notifications.getNotification(live.id.hashCode()))
            assertNull("an ended session gets no row", notifications.getNotification(ended.id.hashCode()))
        } finally {
            TerminalSessionManager.clearAll()
        }
    }

    @Test
    fun backgroundingStartsTheServiceWhenOnlyAReconnectingSessionRemains() = runBlocking {
        val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        Dispatchers.setMain(main)
        val store = ViewModelStore()
        try {
            val application = ApplicationProvider.getApplicationContext<Application>()
            withContext(Dispatchers.IO) {
                AppDatabase.getDatabase(application).clearAllTables()
            }
            TerminalSessionManager.clearAll()
            val model = withContext(main) { AppViewModel(application, QuietHosts()) }
            store.put("keepalive", model)
            val shell = withContext(main) {
                ShellSession(1, "Beta", IdleShell(), TerminalEmulator()).apply {
                    isConnected = false
                    reconnecting = true
                    TerminalSessionManager.addSession(this)
                    model.currentSessionId = id
                }
            }
            withContext(main) { model.sendSessionToBackground(shell.id) }

            val started = mutableListOf<Intent>()
            val shadowApp = shadowOf(application)
            while (true) {
                val intent = shadowApp.nextStartedService ?: break
                started.add(intent)
            }
            val update = started.lastOrNull {
                it.component?.className == SessionService::class.java.name &&
                    it.getStringArrayListExtra(SessionService.EXTRA_SESSIONS)
                        ?.contains("${shell.id}\nBeta") == true
            }
            assertNotNull(
                "backgrounding a reconnecting-only set starts the service with its row: $started",
                update,
            )
            assertTrue((shell.backgroundedAtMs ?: 0L) > 0)
        } finally {
            try {
                clearViewModelsAndAwaitTerminalJobs(store, main)
                withContext(Dispatchers.IO) {
                    AppDatabase.getDatabase(ApplicationProvider.getApplicationContext<Application>()).clearAllTables()
                }
            } finally {
                Dispatchers.resetMain()
                main.close()
            }
        }
    }
}
