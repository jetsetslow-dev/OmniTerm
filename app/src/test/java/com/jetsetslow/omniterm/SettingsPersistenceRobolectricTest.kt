package com.jetsetslow.omniterm

import android.app.Application
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.Automation
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.data.mcp.McpSettings
import com.jetsetslow.omniterm.ui.AppViewModel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The settings setters that used to write raw inserts and set their state only after the
 * insert landed (so a stale settings emission flickered them back, and a kill between the
 * tap and the insert lost the change): now applied at once through saveSetting's overlay
 * and persisted, with the collector — not a pre-set — as the source for alerts.
 *
 * Kept out of TelemetryReliabilityRobolectricTest on purpose: that class's resume-promptness
 * check is a wall-clock assert over the shared fixture database, and this class's writes
 * (intervals, MCP rows, extra fixture host) shifted its phase alignment.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class SettingsPersistenceRobolectricTest {

    @Test
    fun settingsSettersApplyAtOncePersistAndSurviveStaleEmissions() = runBlocking {
        val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        Dispatchers.setMain(main)
        val store = ViewModelStore()
        try {
            val application = ApplicationProvider.getApplicationContext<Application>()
            val db = AppDatabase.getDatabase(application)
            withContext(Dispatchers.IO) { db.clearAllTables() }
            val repo = AppRepository(db)
            val id = repo.insertServer(
                ServerEntity(name = "Settings fixture", host = "settings-fixture.invalid", username = "fixture"),
            ).toInt()
            // A pre-existing interval row, so a stale emission has an old value to revert to.
            repo.insertSetting("telemetry_interval", "30")
            val model = withContext(main) { AppViewModel(application, QuietHosts()) }
            store.put("test", model)
            waitWhileOnMain(main, 10_000) { !model.securitySettingsLoaded }

            // Hold the interval insert at the persist gate, then let a neighbouring write
            // make the collector apply a list that still holds the old interval row.
            val entered = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val gateUsed = AtomicBoolean(false)
            model.settingPersistGate = { key ->
                if (key == "telemetry_interval" && gateUsed.compareAndSet(false, true)) {
                    entered.complete(Unit)
                    release.await()
                }
            }
            withContext(main) { model.saveTelemetryInterval(17) }
            assertEquals("applied at once, not after the insert", 17_000L, model.telemetryIntervalMs)
            withTimeout(10_000) { entered.await() }
            repo.insertSetting("metrics_retention", "9")
            waitWhileOnMain(main, 10_000) { model.metricsRetentionDays != 9 }
            assertEquals(17_000L, withContext(main) { model.telemetryIntervalMs })
            release.complete(Unit)
            withTimeout(5_000) { while (repo.getSetting("telemetry_interval") != "17") delay(20) }

            withContext(main) { model.saveRetentionSetting(3) }
            assertEquals(3, model.metricsRetentionDays)
            withTimeout(5_000) { while (repo.getSetting("metrics_retention") != "3") delay(20) }

            // Alerts: no in-memory pre-set — the collector applies the overlaid value, and the
            // stored row lands for the next cold start.
            withContext(main) { model.saveAlertsEnabled(false) }
            withTimeout(10_000) { while (repo.getSetting("alerts_enabled") != "false") delay(20) }
            waitWhileOnMain(main, 10_000) { model.alertsEnabled }
            withContext(main) { model.saveAlertsEnabled(true) }
            withTimeout(10_000) { while (repo.getSetting("alerts_enabled") != "true") delay(20) }
            waitWhileOnMain(main, 10_000) { !model.alertsEnabled }

            // App Lock / biometrics toggles ride the same overlay path.
            withContext(main) { model.saveAppLockToggle(false) }
            withTimeout(5_000) { while (repo.getSetting("app_lock_enabled") != "false") delay(20) }
            withContext(main) { model.saveBiometricsToggle(true) }
            withTimeout(5_000) { while (repo.getSetting("biometrics_enabled") != "false") delay(20) }

            // MCP: every setter persists through saveSetting, and mcpConfig (from the overlaid
            // settings) shows the new values once the writes land.
            withContext(main) {
                model.saveMcpHosts(listOf(id))
                model.saveMcpAnyCommand(true)
                model.saveMcpPort(47822)
                model.saveMcpNotify("always")
                model.saveMcpTunnel(id, 47823)
                model.saveMcpEnabled(false)
            }
            withTimeout(10_000) {
                while (repo.getSetting(McpSettings.HOSTS) != id.toString() ||
                    repo.getSetting(McpSettings.ANY_COMMAND) != "true" ||
                    repo.getSetting(McpSettings.PORT) != "47822" ||
                    repo.getSetting(McpSettings.NOTIFY) != "always" ||
                    repo.getSetting(McpSettings.TUNNEL_HOST) != id.toString() ||
                    repo.getSetting(McpSettings.TUNNEL_PORT) != "47823" ||
                    repo.getSetting(McpSettings.ENABLED) != "false"
                ) delay(20)
            }
            waitWhileOnMain(main, 10_000) {
                val config = model.mcpConfig.value
                config.hostIds != setOf(id) || !config.anyCommand || config.port != 47822 ||
                    config.notify != "always" || config.tunnelHostId != id || config.tunnelPort != 47823 || config.enabled
            }
        } finally {
            try {
                clearViewModelsAndAwaitTerminalJobs(store, main)
            } finally {
                withContext(Dispatchers.IO) { AppDatabase.getDatabase(ApplicationProvider.getApplicationContext<Application>()).clearAllTables() }
                Dispatchers.resetMain()
                main.close()
            }
        }
    }

    /**
     * OSC 52 clipboard sync defaults ON (the owner-requested feature; the toggle is the
     * opt-out): with no stored row a fresh model reports it enabled, saving off applies
     * at once and persists, and a recreated model loads the stored opt-out.
     */
    @Test
    fun clipboardSyncFromHostDefaultsOnAndPersistsTheOptOut() = runBlocking {
        val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        Dispatchers.setMain(main)
        val store = ViewModelStore()
        try {
            val application = ApplicationProvider.getApplicationContext<Application>()
            val db = AppDatabase.getDatabase(application)
            withContext(Dispatchers.IO) { db.clearAllTables() }
            val repo = AppRepository(db)
            val model = withContext(main) { AppViewModel(application, QuietHosts()) }
            store.put("test", model)
            waitWhileOnMain(main, 10_000) { !model.securitySettingsLoaded }
            assertTrue("clipboard sync defaults on (opt-out)", model.clipboardSyncFromHost)

            withContext(main) { model.saveClipboardSyncFromHost(false) }
            assertFalse("applied at once", model.clipboardSyncFromHost)
            withTimeout(5_000) { while (repo.getSetting("clipboard_sync_from_host") != "false") delay(20) }

            val restarted = withContext(main) { AppViewModel(application, QuietHosts()) }
            store.put("restarted", restarted)
            waitWhileOnMain(main, 10_000) { restarted.clipboardSyncFromHost }
            assertFalse("the stored opt-out loads on recreation", restarted.clipboardSyncFromHost)
        } finally {
            try {
                clearViewModelsAndAwaitTerminalJobs(store, main)
            } finally {
                withContext(Dispatchers.IO) { AppDatabase.getDatabase(ApplicationProvider.getApplicationContext<Application>()).clearAllTables() }
                Dispatchers.resetMain()
                main.close()
            }
        }
    }

    /**
     * The automation toggle rides saveSetting: queued just before a restore (its write still
     * in flight behind a held database transaction), the restore drains it, so the restored
     * automation_enabled=false is what stands — a raw insert landing late would turn
     * automation back on under restored data.
     */
    @Test
    fun automationToggleDuringARestoreLeavesAutomationOff() = runBlocking {
        val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        Dispatchers.setMain(main)
        val store = ViewModelStore()
        try {
            val application = ApplicationProvider.getApplicationContext<Application>()
            val db = AppDatabase.getDatabase(application)
            withContext(Dispatchers.IO) { db.clearAllTables() }
            val repo = AppRepository(db)
            val model = withContext(main) { AppViewModel(application, QuietHosts()) }
            store.put("test", model)
            waitWhileOnMain(main, 10_000) { !model.securitySettingsLoaded }

            // Hold the toggle's insert open at the persist gate, provably in flight (signal
            // from inside the write, not a delay), while the restore starts and drains
            // pending saveSetting writes over it.
            val entered = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val gateUsed = AtomicBoolean(false)
            model.settingPersistGate = { key ->
                if (key == Automation.SETTING_ENABLED && gateUsed.compareAndSet(false, true)) {
                    entered.complete(Unit)
                    release.await()
                }
            }
            withContext(main) { model.saveAutomationEnabled(true) }
            withTimeout(10_000) { entered.await() }
            val restored = CompletableDeferred<Pair<Boolean, String>>()
            withContext(main) {
                val backup = JSONObject()
                    .put("format", "omniterm-backup").put("schema", 5)
                    .put("automation", JSONObject().put("grants", JSONArray()))
                    .toString()
                model.restoreEncryptedBackup(
                    backup, "", com.jetsetslow.omniterm.ui.BackupSelection.NONE.copy(automation = true),
                ) { ok, message -> restored.complete(ok to message) }
            }
            val (ok, message) = withTimeout(15_000) { restored.await() }
            assertTrue(message, ok)
            release.complete(Unit)
            // With the drain, the cancelled toggle's job has already ended and its insert
            // never lands; without it, the released insert lands "true" over the restore.
            // A bounded poll for that row is the only signal that distinguishes the two.
            try {
                withTimeout(5_000) {
                    while (repo.getSetting(Automation.SETTING_ENABLED) != "true") delay(20)
                }
            } catch (e: TimeoutCancellationException) {
                // Expected with the drain.
            }
            assertEquals(
                "the restored off stands; the queued toggle never landed over it",
                "false",
                repo.getSetting(Automation.SETTING_ENABLED),
            )
            waitWhileOnMain(main, 10_000) { model.automationEnabled }
            assertFalse("and the screen follows the database, not the queued toggle", model.automationEnabled)
        } finally {
            try {
                clearViewModelsAndAwaitTerminalJobs(store, main)
            } finally {
                withContext(Dispatchers.IO) { AppDatabase.getDatabase(ApplicationProvider.getApplicationContext<Application>()).clearAllTables() }
                Dispatchers.resetMain()
                main.close()
            }
        }
    }
}
