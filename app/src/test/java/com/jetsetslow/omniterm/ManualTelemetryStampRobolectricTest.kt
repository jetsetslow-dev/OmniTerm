package com.jetsetslow.omniterm

import android.app.Application
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.RemoteCommands
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.MonitorTab
import com.jetsetslow.omniterm.ui.Screen
import com.jetsetslow.omniterm.ui.TerminalSessionManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExecutorCoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.Executors

/**
 * The "Updated N s ago" label reads [AppViewModel.lastTelemetryStartMs], stamped at each
 * automatic cycle start. A manual telemetry probe (pull-to-refresh) must move it too, or the
 * label looks like the refresh never happened; a non-telemetry load (Monitor › Processes)
 * must not, or the label would claim a telemetry refresh that never ran.
 *
 * Each test stops automatic probing first, so the automatic cycle cannot stamp: any stamp
 * movement after that point is the manual path's alone.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@OptIn(ExperimentalCoroutinesApi::class)
class ManualTelemetryStampRobolectricTest {
    @get:Rule val keyStore = TestAndroidKeyStore()

    @Test
    fun manualRefreshServerStampsTelemetryStart() = withModel { model, main, _, transport, id ->
        val before = stopAndCapture(model, main)
        val contactedBefore = transport.contacted.size
        val pullStart = System.currentTimeMillis()
        withContext(main) { model.refreshServer(id) }
        waitWhileOnMain(main, 10_000) { transport.contacted.size <= contactedBefore }
        waitWhileOnMain(main, 10_000) { model.lastTelemetryStartMs == before }
        val stamped = withContext(main) { model.lastTelemetryStartMs }
        assertTrue(
            "manual probe stamps its start fresh ($stamped, pull at $pullStart, was $before)",
            stamped >= pullStart - 2_000 && stamped != before,
        )
    }

    @Test
    fun pullRefreshAllStampsTelemetryStartAtPull() = withModel { model, main, _, _, _ ->
        val before = stopAndCapture(model, main)
        val pullStart = System.currentTimeMillis()
        withContext(main) { model.refreshAllServers() }
        waitWhileOnMain(main, 10_000) { model.lastTelemetryStartMs == before }
        waitWhileOnMain(main, 40_000) { model.isRefreshing }
        val stamped = withContext(main) { model.lastTelemetryStartMs }
        assertTrue(
            "the pull itself stamps, without waiting for the restarted poller's first cycle ($stamped, pull at $pullStart, was $before)",
            stamped >= pullStart - 2_000 && stamped != before,
        )
    }

    @Test
    fun monitorProcessesPullDoesNotStampTelemetryStart() = withModel { model, main, _, transport, _ ->
        waitWhileOnMain(main, 10_000) { model.selectedServer == null }
        val before = stopAndCapture(model, main)
        val contactedBefore = transport.contacted.size
        withContext(main) {
            model.navigateTo(Screen.Monitor)
            model.activeMonitorTab = MonitorTab.Processes.ordinal
        }
        withContext(main) { model.refreshCurrentScreen() }
        waitWhileOnMain(main, 15_000) { model.isRefreshing }
        assertTrue("the Processes loader itself ran", transport.contacted.size > contactedBefore)
        assertEquals(
            "a non-telemetry pull leaves the telemetry label alone",
            before,
            withContext(main) { model.lastTelemetryStartMs },
        )
    }

    /** Stops the automatic loop (so it cannot stamp), lets any in-flight cycle land, then reads the stamp. */
    private suspend fun stopAndCapture(model: AppViewModel, main: ExecutorCoroutineDispatcher): Long {
        withContext(main) { model.setTelemetryProbingStopped(true) }
        delay(500)
        return withContext(main) { model.lastTelemetryStartMs }
    }

    private fun withModel(
        block: suspend (AppViewModel, ExecutorCoroutineDispatcher, AppRepository, RecordingShellTransport, Int) -> Unit,
    ) = runBlocking<Unit> {
        // Real time: AppViewModel deliberately does database work on Dispatchers.IO.
        val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        Dispatchers.setMain(main)
        val store = ViewModelStore()
        val application = ApplicationProvider.getApplicationContext<Application>()
        val db = AppDatabase.getDatabase(application)
        try {
            TerminalSessionManager.clearAll()
            withContext(Dispatchers.IO) { db.clearAllTables() }
            val repo = AppRepository(db)
            val transport = RecordingShellTransport { _, command ->
                if (command == RemoteCommands.OS_PROBE) "Linux" else validMetrics
            }
            // Inserted before the ViewModel starts (as in TelemetryReliabilityRobolectricTest),
            // so the first automatic cycle probes it at once. The complete proxy keeps the fake
            // route authoritative: no real TCP socket is opened.
            val id = repo.insertServer(
                ServerEntity(
                    name = "stamp fixture", host = "stamp-fixture.invalid", username = "fixture",
                    proxyType = "http", proxyHost = "fixture-proxy.invalid", proxyPort = 8080,
                ),
            ).toInt()
            val model = withContext(main) { AppViewModel(application, transport) }
            store.put("test", model)
            waitWhileOnMain(main, 15_000) { !model.probedServerIds.containsKey(id) }
            block(model, main, repo, transport, id)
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
        const val validMetrics = """@OS
Linux
@CPU
%Cpu(s): 100.0 id
@MEM
Mem: 1000 200 800 0 0 800
@DISK
/dev/sda 1000 100 900 10% /
@DISKS
Filesystem 1K-blocks Used Available Use% Mounted on
/dev/sda 1000 100 900 10% /
"""
    }
}
