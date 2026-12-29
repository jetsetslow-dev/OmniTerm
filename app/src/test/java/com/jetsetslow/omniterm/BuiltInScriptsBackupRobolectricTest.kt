package com.jetsetslow.omniterm

import android.app.Application
import android.net.Uri
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.Automation
import com.jetsetslow.omniterm.data.AutomationTokens
import com.jetsetslow.omniterm.data.AutomationGrantEntity
import com.jetsetslow.omniterm.data.FleetScheduleEntity
import com.jetsetslow.omniterm.data.QuickScriptEntity
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.BackupSelection
import com.jetsetslow.omniterm.ui.builtInFleetPresetCommands
import com.jetsetslow.omniterm.ui.homelabPresetScripts
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executors
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.first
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
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * A backup leaves out the built-in scripts nobody edited. A restore must still end with the scripts
 * its switches promise, and with the tokens and schedules that run one of them.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@OptIn(ExperimentalCoroutinesApi::class)
class BuiltInScriptsBackupRobolectricTest {
    @get:Rule val keyStore = TestAndroidKeyStore()

    private val application: Application get() = ApplicationProvider.getApplicationContext()
    private val fleetKeys = builtInFleetPresetCommands.keys
    private val homelabKeys = homelabPresetScripts.mapNotNull { it.presetKey }.toSet()

    @Test
    fun aRestoreOnANewPhoneBringsTheBuiltInScriptsAndWhatRunsThem() = withModel { model, main, repo ->
        switchOn(model, main, repo)
        val edited = repo.script("homelab.disk_usage").copy(command = "df -h /srv")
        repo.insertScript(edited)
        scheduleAndToken(repo, repo.script("fleet.cpu").id)
        val backup = export(model, main)

        clear()
        // Its ids differ from the old phone's.
        repo.insertScript(QuickScriptEntity(emoji = "", name = "Uptime", command = "uptime", color = "cyan"))
        restore(model, main, backup)

        assertEquals("each built-in script once", (fleetKeys + homelabKeys).sorted(), repo.getAllScripts().mapNotNull { it.presetKey }.sorted())
        assertEquals("the edited one as edited", "df -h /srv", repo.script("homelab.disk_usage").command)
        val cpu = repo.script("fleet.cpu")
        assertEquals("the token runs it", listOf(cpu.id), repo.automationGrantsFlow.first().map { it.scriptId })
        assertEquals("and the schedule, paused", listOf(cpu.id to false), repo.fleetSchedules().map { it.scriptId to it.enabled })
        restore(model, main, backup)
        assertEquals("restoring twice adds none twice", fleetKeys.size + homelabKeys.size, repo.getAllScripts().count { it.presetKey != null })
    }

    @Test
    fun aRestoreLeavesThisPhonesBuiltInScriptsAsTheyAre() = withModel { model, main, repo ->
        switchOn(model, main, repo)
        scheduleAndToken(repo, repo.script("fleet.cpu").id)
        val backup = export(model, main)

        clear()
        switchOn(model, main, repo)
        repo.insertScript(repo.script("fleet.cpu").copy(command = "uptime -p"))
        repo.deleteScript(repo.script("fleet.disk"))
        val before = repo.getAllScripts().toSet()
        restore(model, main, backup)

        assertEquals("nothing reset, added or brought back", before, repo.getAllScripts().toSet())
        assertEquals("a script edited here is not what the backup ran", emptyList<Int>(), repo.fleetSchedules().map { it.scriptId })
    }

    @Test
    fun aFamilySwitchedOffHereStaysOffWithoutTheBackupsSettings() = withModel { model, main, repo ->
        switchOn(model, main, repo)
        val backup = export(model, main)
        clear()
        restore(model, main, backup, BackupSelection.NONE.copy(scripts = true))
        assertEquals(emptyList<String>(), repo.getAllScripts().mapNotNull { it.presetKey })
    }

    @Test
    fun aScheduleOfAnOlderBackupFindsARenamedBuiltInScript() = withModel { model, main, repo ->
        val schedule = JSONObject().put("name", "Nightly start").put("mode", "Tags").put("tags", JSONArray().put("prod"))
            .put("script", JSONObject().put("category", "Proxmox").put("name", "PVE: start VM <id>"))
        val backup = JSONObject().put("format", "omniterm-backup").put("schema", 1)
            .put("settings", JSONObject().put("homelab_presets", "true"))
            .put("fleetSchedules", JSONArray().put(schedule))
            .toString()
        restore(model, main, backup)
        assertEquals(listOf(repo.script("homelab.pve_start_vm").id), repo.fleetSchedules().map { it.scriptId })
    }

    @Test
    fun withNoSectionTickedNothingIsWrittenOrRestored() = withModel { model, main, repo ->
        val uri = Uri.parse("content://backup-fixture/nothing.json")
        val bytes = ByteArrayOutputStream()
        shadowOf(application.contentResolver).registerOutputStream(uri, bytes)
        val refusal = false to application.getString(R.string.backup_nothing_selected)
        assertEquals(refusal, outcome(main) { done -> model.exportBackup(uri, PASSPHRASE, application, BackupSelection.NONE, onResult = done) })
        assertEquals("no file", 0, bytes.size())
        val backup = JSONObject().put("format", "omniterm-backup").put("schema", 1).toString()
        assertEquals(refusal, outcome(main) { done -> model.restoreEncryptedBackup(backup, PASSPHRASE, BackupSelection.NONE, onResult = done) })
        assertFalse(withContext(main) { model.backupExportRunning || model.backupRestoreRunning })
        assertEquals(emptyList<String>(), repo.getAllScripts().map { it.name })
    }

    private suspend fun AppRepository.script(presetKey: String): QuickScriptEntity {
        val found = getAllScripts().filter { it.presetKey == presetKey }
        assertEquals(presetKey, 1, found.size)
        return found.single()
    }

    private suspend fun switchOn(model: AppViewModel, main: CoroutineDispatcher, repo: AppRepository) {
        withContext(main) { model.toggleFleetPresets(true); model.toggleHomelabPresets(true) }
        withTimeout(10_000) {
            repo.settingsFlow.first { all -> listOf("fleet_presets", "homelab_presets").all { key -> all.any { it.key == key && it.value == "true" } } }
        }
        assertEquals((fleetKeys + homelabKeys).size, repo.getAllScripts().count { it.presetKey != null })
    }

    private suspend fun scheduleAndToken(repo: AppRepository, scriptId: Int) {
        // A token needs a host.
        val host = repo.insertServer(ServerEntity(name = "web", host = "web.lan", port = 22, username = "admin", authType = "password", authPassword = "pw"))
        repo.insertAutomationGrant(
            AutomationGrantEntity(scriptId = scriptId, serverIds = host.toString(), tokenHash = AutomationTokens.hash(AutomationTokens.newToken()), label = "Tasker", createdAt = 1L),
        )
        repo.saveFleetSchedule(FleetScheduleEntity(name = "Nightly", scriptId = scriptId, mode = "Tags", tags = "[\"prod\"]"))
    }

    private suspend fun clear() = withContext(Dispatchers.IO) { AppDatabase.getDatabase(application).clearAllTables() }

    private suspend fun export(model: AppViewModel, main: CoroutineDispatcher): String {
        val uri = Uri.parse("content://backup-fixture/built-in.json")
        val bytes = ByteArrayOutputStream()
        shadowOf(application.contentResolver).registerOutputStream(uri, bytes)
        val (ok, message) = outcome(main) { done -> model.exportBackup(uri, PASSPHRASE, application, SELECTION, onResult = done) }
        assertTrue(message, ok)
        waitWhileOnMain(main) { model.backupExportRunning }
        return bytes.toString(Charsets.UTF_8)
    }

    private suspend fun restore(model: AppViewModel, main: CoroutineDispatcher, backup: String, selection: BackupSelection = SELECTION) {
        val (ok, message) = outcome(main) { done -> model.restoreEncryptedBackup(backup, PASSPHRASE, selection, onResult = done) }
        assertTrue(message, ok)
        waitWhileOnMain(main) { model.backupRestoreRunning }
    }

    private suspend fun outcome(main: CoroutineDispatcher, start: ((Boolean, String) -> Unit) -> Unit): Pair<Boolean, String> {
        val result = CompletableDeferred<Pair<Boolean, String>>()
        withContext(main) { start { ok, message -> result.complete(ok to message) } }
        return withTimeout(10_000) { result.await() }
    }

    private fun withModel(block: suspend (AppViewModel, CoroutineDispatcher, AppRepository) -> Unit) = runBlocking {
        val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        Dispatchers.setMain(main)
        val store = ViewModelStore()
        try {
            clear()
            val model = withContext(main) { AppViewModel(application) }
            store.put("built-in-scripts", model)
            block(model, main, AppRepository(AppDatabase.getDatabase(application)))
        } finally {
            try {
                clearViewModelsAndAwaitTerminalJobs(store, main)
                clear()
            } finally {
                Dispatchers.resetMain()
                main.close()
            }
        }
    }

    private companion object {
        const val PASSPHRASE = "built-in-scripts-passphrase"
        val SELECTION = BackupSelection.NONE.copy(servers = true, scripts = true, settings = true, automation = true)
    }
}
