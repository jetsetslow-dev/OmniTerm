package com.jetsetslow.omniterm

import android.app.Application
import android.net.Uri
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.data.ActiveAlertEntity
import com.jetsetslow.omniterm.data.AlertRuleEntity
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.AutomationGrantEntity
import com.jetsetslow.omniterm.data.FleetScheduleEntity
import com.jetsetslow.omniterm.data.HostChecks
import com.jetsetslow.omniterm.data.QuickScriptEntity
import com.jetsetslow.omniterm.data.RunNotify
import com.jetsetslow.omniterm.data.ScriptChecks
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.BackupSelection
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executors

/**
 * A Script Check's script and a rule's runbook survive a backup restored on another device, where
 * the same scripts have other ids: the backup names them by category and name, not by id.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@OptIn(ExperimentalCoroutinesApi::class)
class ScriptRefsBackupRobolectricTest {
    @Test
    fun aRuleKeepsItsScriptsAcrossABackupRestoredWithOtherIds() = runBlocking {
        val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        Dispatchers.setMain(main)
        val store = ViewModelStore()
        val application = ApplicationProvider.getApplicationContext<Application>()
        val db = AppDatabase.getDatabase(application)
        val repo = AppRepository(db)
        try {
            withContext(Dispatchers.IO) { db.clearAllTables() }
            val model = withContext(main) { AppViewModel(application) }
            store.put("backup", model)
            val check = save(repo, "Backups fresh", "test -n \"\$(find /srv/backup -mtime -1)\"")
            val runbook = save(repo, "Restart backups", "systemctl restart backup.service")
            repo.insertRule(
                AlertRuleEntity(
                    serverId = 0, metricName = HostChecks.SCRIPT_CHECK, thresholdValue = 0f, severity = "WARNING",
                    triggerWindow = "2m", target = check.id.toString(), runbookScriptId = runbook.id,
                    runbookAuto = true, runbookNotify = RunNotify.ALWAYS,
                ),
            )
            val selection = BackupSelection.NONE.copy(scripts = true, alertRules = true)

            val uri = Uri.parse("content://backup-fixture/scripts.json")
            val bytes = ByteArrayOutputStream()
            shadowOf(application.contentResolver).registerOutputStream(uri, bytes)
            val exported = CompletableDeferred<Pair<Boolean, String>>()
            withContext(main) { model.exportBackup(uri, PASSPHRASE, application, selection) { ok, message -> exported.complete(ok to message) } }
            val (exportOk, exportMessage) = withTimeout(10_000) { exported.await() }
            assertTrue(exportMessage, exportOk)
            waitWhileOnMain(main) { model.backupExportRunning }
            val backup = bytes.toString(Charsets.UTF_8)
            assertTrue("scripts and rules are exported encrypted", JSONObject(backup).has("data"))

            // Another device: the same scripts arrive after one of its own, so their ids differ.
            withContext(Dispatchers.IO) { db.clearAllTables() }
            val other = save(repo, "Uptime", "uptime")
            val restored = CompletableDeferred<Pair<Boolean, String>>()
            withContext(main) { model.restoreEncryptedBackup(backup, PASSPHRASE, selection) { ok, message -> restored.complete(ok to message) } }
            val (restoreOk, restoreMessage) = withTimeout(10_000) { restored.await() }
            assertTrue(restoreMessage, restoreOk)

            val scripts = repo.getAllScripts()
            val newCheck = scripts.single { it.name == "Backups fresh" }
            val newRunbook = scripts.single { it.name == "Restart backups" }
            assertNotEquals("the restore really did give the scripts other ids", check.id, newCheck.id)
            // Had the backup carried the old id, the rule would point at no script, or another one.
            val rule = repo.getAllRules().single { it.metricName == HostChecks.SCRIPT_CHECK }
            assertEquals(newCheck.id, ScriptChecks.scriptId(rule))
            assertEquals(newRunbook.id, rule.runbookScriptId)
            assertFalse("a restored rule only offers its runbook until it is set to run it again", rule.runbookAuto)
            assertEquals("and keeps how that run would notify", RunNotify.ALWAYS, rule.runbookNotify)
            assertTrue(other.id != newCheck.id && other.id != newRunbook.id)
            waitWhileOnMain(main) { model.backupRestoreRunning }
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
     * Deleting a script takes its Script Checks (and their open incidents) with it, switches
     * off the schedules that ran it without deleting them, and keeps the runbook and grant
     * cascades it always had.
     */
    @Test
    fun deletingAScriptClearsItsChecksAndSchedules() = runBlocking {
        val application = ApplicationProvider.getApplicationContext<Application>()
        val db = AppDatabase.getDatabase(application)
        val repo = AppRepository(db)
        try {
            withContext(Dispatchers.IO) { db.clearAllTables() }
            val check = save(repo, "Backups fresh", "test -n \"\$(find /srv/backup -mtime -1)\"")
            val other = save(repo, "Uptime", "uptime")

            repo.insertRule(
                AlertRuleEntity(
                    serverId = 0, metricName = HostChecks.SCRIPT_CHECK, thresholdValue = 0f, severity = "WARNING",
                    triggerWindow = "0m", target = check.id.toString(),
                ),
            )
            repo.insertRule(
                AlertRuleEntity(
                    serverId = 42, metricName = HostChecks.SCRIPT_CHECK, thresholdValue = 0f, severity = "WARNING",
                    triggerWindow = "0m", target = check.id.toString(), runbookScriptId = check.id,
                ),
            )
            repo.insertRule(
                AlertRuleEntity(
                    serverId = 0, metricName = HostChecks.SCRIPT_CHECK, thresholdValue = 0f, severity = "WARNING",
                    triggerWindow = "0m", target = other.id.toString(),
                ),
            )
            // A rule that only offered the script as a runbook keeps existing, its offer cleared.
            repo.insertRule(
                AlertRuleEntity(
                    serverId = 0, metricName = HostChecks.FAILED_SERVICES, thresholdValue = 0f, severity = "WARNING",
                    runbookScriptId = check.id,
                ),
            )

            val doomedRule = repo.getAllRules().single {
                it.serverId == 0 && it.metricName == HostChecks.SCRIPT_CHECK && it.target == check.id.toString()
            }
            val survivingRule = repo.getAllRules().single {
                it.metricName == HostChecks.SCRIPT_CHECK && it.target == other.id.toString()
            }
            fun incident(ruleId: Int) = ActiveAlertEntity(
                ruleId = ruleId, serverId = 7, metricName = HostChecks.SCRIPT_CHECK, currentValue = 2f,
                thresholdValue = 0f, severity = "WARNING", triggeredTime = 1L,
            )
            repo.insertAlert(incident(doomedRule.id))
            repo.insertAlert(incident(survivingRule.id))

            val doomedSchedule = repo.saveFleetSchedule(
                FleetScheduleEntity(name = "Nightly check", scriptId = check.id, mode = "Servers", enabled = true, nextRunAt = 123_456L),
            )
            val survivingSchedule = repo.saveFleetSchedule(
                FleetScheduleEntity(name = "Hourly uptime", scriptId = other.id, mode = "Servers", enabled = true, nextRunAt = 234_567L),
            )
            repo.insertAutomationGrant(
                AutomationGrantEntity(scriptId = check.id, serverIds = "7", tokenHash = "check-script-hash", label = "Tasker", createdAt = 1L),
            )
            repo.insertAutomationGrant(
                AutomationGrantEntity(scriptId = other.id, serverIds = "7", tokenHash = "other-script-hash", label = "Tasker", createdAt = 1L),
            )

            repo.deleteScript(check)

            assertTrue(repo.getAllScripts().none { it.id == check.id })
            val rules = repo.getAllRules()
            assertTrue(
                "its script checks are gone",
                rules.none { it.metricName == HostChecks.SCRIPT_CHECK && ScriptChecks.scriptId(it) == check.id },
            )
            assertEquals(
                listOf(survivingRule.id),
                rules.filter { it.metricName == HostChecks.SCRIPT_CHECK }.map { it.id },
            )
            assertNull(
                "a runbook offer is cleared, not deleted with its rule",
                rules.single { it.metricName == HostChecks.FAILED_SERVICES }.runbookScriptId,
            )
            assertEquals("its open incident goes with its rule", listOf(survivingRule.id), repo.getActiveAlerts().map { it.ruleId })

            val schedule = repo.fleetSchedule(doomedSchedule)
            assertNotNull("the schedule itself is kept", schedule)
            assertFalse("switched off", schedule!!.enabled)
            assertNull("with nothing next due", schedule.nextRunAt)
            assertTrue(repo.fleetSchedule(survivingSchedule)!!.enabled)
            assertEquals(234_567L, repo.fleetSchedule(survivingSchedule)!!.nextRunAt)

            assertEquals(listOf(other.id), repo.getAutomationGrants().map { it.scriptId })
        } finally {
            withContext(Dispatchers.IO) { db.clearAllTables() }
        }
    }

    /**
     * A backup script whose name this phone already has, with a different command, is skipped and
     * named in the restore message (the saved command wins); a new script still comes in.
     */
    @Test
    fun aScriptNameWithADifferentCommandIsReportedOnRestore() = runBlocking {
        val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        Dispatchers.setMain(main)
        val store = ViewModelStore()
        val application = ApplicationProvider.getApplicationContext<Application>()
        val db = AppDatabase.getDatabase(application)
        val repo = AppRepository(db)
        try {
            withContext(Dispatchers.IO) { db.clearAllTables() }
            val model = withContext(main) { AppViewModel(application) }
            store.put("backup", model)
            save(repo, "RefCheck", "old-command")

            fun script(name: String, command: String) = JSONObject()
                .put("name", name).put("command", command).put("category", "General")
            val backup = JSONObject()
                .put("format", "omniterm-backup").put("schema", 5)
                .put("quickScripts", JSONArray().put(script("RefCheck", "new-command")).put(script("BrandNew", "fresh-command")))
                .toString()
            val selection = BackupSelection.NONE.copy(scripts = true)
            val restored = CompletableDeferred<Pair<Boolean, String>>()
            withContext(main) { model.restoreEncryptedBackup(backup, "", selection) { ok, message -> restored.complete(ok to message) } }
            val (restoreOk, restoreMessage) = withTimeout(10_000) { restored.await() }
            assertTrue(restoreMessage, restoreOk)
            assertTrue(restoreMessage, "Skipped script \"RefCheck\"" in restoreMessage)

            val scripts = repo.getAllScripts()
            assertEquals("the saved command is unchanged", "old-command", scripts.single { it.name == "RefCheck" }.command)
            assertEquals("fresh-command", scripts.single { it.name == "BrandNew" }.command)
            waitWhileOnMain(main) { model.backupRestoreRunning }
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
     * Deleting a script through the ViewModel cancels the open incidents' notifications (the
     * repository cascade alone deletes their rows and leaves the notifications standing) and
     * resolves their history, exactly as deleting the rule itself does.
     */
    @Test
    fun deletingAScriptCancelsItsIncidentsNotifications() = runBlocking {
        val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        Dispatchers.setMain(main)
        val store = ViewModelStore()
        val application = ApplicationProvider.getApplicationContext<Application>()
        val db = AppDatabase.getDatabase(application)
        val repo = AppRepository(db)
        try {
            withContext(Dispatchers.IO) { db.clearAllTables() }
            shadowOf(application).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
            val model = withContext(main) { AppViewModel(application) }
            store.put("delete", model)
            val check = save(repo, "Backups fresh", "test -n \"\$(find /srv/backup -mtime -1)\"")
            repo.insertRule(
                AlertRuleEntity(
                    serverId = 0, metricName = HostChecks.SCRIPT_CHECK, thresholdValue = 0f, severity = "WARNING",
                    triggerWindow = "0m", target = check.id.toString(),
                ),
            )
            val rule = repo.getAllRules().single { it.metricName == HostChecks.SCRIPT_CHECK }
            repo.insertAlert(
                ActiveAlertEntity(
                    ruleId = rule.id, serverId = 7, metricName = HostChecks.SCRIPT_CHECK, currentValue = 2f,
                    thresholdValue = 0f, severity = "WARNING", triggeredTime = 1L,
                ),
            )
            val manager = application.getSystemService(android.app.NotificationManager::class.java)
            val notificationId = com.jetsetslow.omniterm.ui.alertNotificationId(rule.id, 7)
            manager.notify(
                notificationId,
                androidx.core.app.NotificationCompat.Builder(application, "alerts")
                    .setSmallIcon(android.R.drawable.ic_dialog_info)
                    .setContentTitle("Backups fresh")
                    .setContentText("exit 2")
                    .build(),
            )
            assertNotNull("the incident is showing", shadowOf(manager).getNotification(notificationId))

            withContext(main) { model.deleteQuickScript(check) }
            withTimeout(10_000) { while (repo.getAllScripts().any { it.id == check.id }) delay(50) }
            delay(500)

            assertNull("its notification goes with the delete", shadowOf(manager).getNotification(notificationId))
            assertTrue(repo.getAllRules().none { it.metricName == HostChecks.SCRIPT_CHECK })
            assertTrue(repo.getActiveAlerts().isEmpty())
            assertTrue(
                "the incident's history says resolved",
                repo.getAlertHistory().any { it.metricName == HostChecks.SCRIPT_CHECK && it.status == "resolved" },
            )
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
     * A backup script whose name this phone already has with a different command binds
     * nothing: a Script Check rule restored from it keeps an unknown target, its runbook
     * offer clears, and a grant naming it is dropped and named — never silently repointed at
     * the local script sharing the name. The identical script binds silently, as before.
     */
    @Test
    fun aDivergentScriptBindsNoRuleRunbookOrGrantButAnIdenticalOneDoes() = runBlocking {
        val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        Dispatchers.setMain(main)
        val store = ViewModelStore()
        val application = ApplicationProvider.getApplicationContext<Application>()
        val db = AppDatabase.getDatabase(application)
        val repo = AppRepository(db)
        try {
            withContext(Dispatchers.IO) { db.clearAllTables() }
            val model = withContext(main) { AppViewModel(application) }
            store.put("backup", model)
            save(repo, "RefCheck", "old-command")
            val same = save(repo, "SameCheck", "same-command")

            fun scriptRef(name: String) = JSONObject().put("category", "General").put("name", name)
            fun scriptRow(name: String, command: String) = JSONObject()
                .put("name", name).put("command", command).put("category", "General")
            fun ruleRow(notes: String, scriptName: String) = JSONObject()
                .put("id", if (notes == "divergent") 21 else 22)
                .put("serverId", 0).put("metricName", HostChecks.SCRIPT_CHECK)
                .put("thresholdValue", 0).put("severity", "WARNING").put("triggerWindow", "2m")
                .put("notes", notes)
                .put("targetScript", scriptRef(scriptName))
                .put("runbookScript", scriptRef(scriptName))
            fun grantRow(label: String, scriptName: String, tokenHash: String) = JSONObject()
                .put("script", scriptRef(scriptName)).put("serverIds", JSONArray().put(7))
                .put("tokenHash", tokenHash).put("label", label).put("createdAt", 1L)
            val backup = JSONObject()
                .put("format", "omniterm-backup").put("schema", 5)
                .put(
                    "servers", JSONArray().put(
                        JSONObject().put("id", 7).put("name", "web").put("host", "web.lan").put("port", 22)
                            .put("username", "admin").put("authType", "password"),
                    ),
                )
                .put(
                    "quickScripts", JSONArray()
                        .put(scriptRow("RefCheck", "new-command"))
                        .put(scriptRow("SameCheck", "same-command")),
                )
                .put(
                    "alertRules", JSONArray()
                        .put(ruleRow("divergent", "RefCheck"))
                        .put(ruleRow("identical", "SameCheck")),
                )
                .put(
                    "automation", JSONObject().put(
                        "grants", JSONArray()
                            .put(grantRow("Divergent token", "RefCheck", "a".repeat(64)))
                            .put(grantRow("Identical token", "SameCheck", "b".repeat(64))),
                    ),
                )
                .toString()
            val selection = BackupSelection.NONE.copy(servers = true, scripts = true, alertRules = true, automation = true)
            val restored = CompletableDeferred<Pair<Boolean, String>>()
            withContext(main) { model.restoreEncryptedBackup(backup, "", selection) { ok, message -> restored.complete(ok to message) } }
            val (restoreOk, restoreMessage) = withTimeout(15_000) { restored.await() }
            assertTrue(restoreMessage, restoreOk)
            assertTrue(restoreMessage, "Skipped script \"RefCheck\"" in restoreMessage)
            assertFalse("an identical script is a silent skip", "Skipped script \"SameCheck\"" in restoreMessage)
            assertTrue(restoreMessage, "Divergent token" in restoreMessage)

            val scripts = repo.getAllScripts()
            assertEquals("the divergent local script is unchanged", "old-command", scripts.single { it.name == "RefCheck" }.command)

            val rules = repo.getAllRules().filter { it.metricName == HostChecks.SCRIPT_CHECK }
            val divergentRule = rules.single { it.notes == "divergent" }
            assertNull("a divergent Script Check keeps an unknown target", ScriptChecks.scriptId(divergentRule))
            assertNull("and its runbook offer clears", divergentRule.runbookScriptId)
            val identicalRule = rules.single { it.notes == "identical" }
            assertEquals("an identical script still binds its rule", same.id, ScriptChecks.scriptId(identicalRule))
            assertEquals(same.id, identicalRule.runbookScriptId)

            val grants = repo.getAutomationGrants()
            assertTrue("the divergent grant was dropped, not rebound", grants.none { it.label == "Divergent token" })
            assertEquals(same.id, grants.single { it.label == "Identical token" }.scriptId)
            waitWhileOnMain(main) { model.backupRestoreRunning }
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
     * This phone may hold duplicate scripts under one category+name with different
     * commands. The binding a rule, runbook, grant and schedule get is the row whose
     * command matched the backup's — whichever duplicate that is — recorded during the
     * script loop; when no duplicate matches, all four stay unbound (the grant dropped
     * and named, the schedule left out and named).
     */
    @Test
    fun duplicateLocalScriptsBindToTheCommandThatMatchesOnly() = runBlocking {
        val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        Dispatchers.setMain(main)
        val store = ViewModelStore()
        val application = ApplicationProvider.getApplicationContext<Application>()
        val db = AppDatabase.getDatabase(application)
        val repo = AppRepository(db)
        try {
            withContext(Dispatchers.IO) { db.clearAllTables() }
            val model = withContext(main) { AppViewModel(application) }
            store.put("backup", model)

            fun scriptRef(name: String) = JSONObject().put("category", "General").put("name", name)
            fun scriptRow(name: String, command: String) = JSONObject()
                .put("name", name).put("command", command).put("category", "General")
            val backup = JSONObject()
                .put("format", "omniterm-backup").put("schema", 5)
                .put(
                    "servers", JSONArray().put(
                        JSONObject().put("id", 7).put("name", "web").put("host", "web.lan").put("port", 22)
                            .put("username", "admin").put("authType", "password"),
                    ),
                )
                .put("quickScripts", JSONArray().put(scriptRow("RefCheck", "backup-cmd")))
                .put(
                    "alertRules", JSONArray().put(
                        JSONObject()
                            .put("id", 21).put("serverId", 0).put("metricName", HostChecks.SCRIPT_CHECK)
                            .put("thresholdValue", 0).put("severity", "WARNING").put("triggerWindow", "2m")
                            .put("targetScript", scriptRef("RefCheck"))
                            .put("runbookScript", scriptRef("RefCheck")),
                    ),
                )
                .put(
                    "automation", JSONObject().put(
                        "grants", JSONArray().put(
                            JSONObject()
                                .put("script", scriptRef("RefCheck")).put("serverIds", JSONArray().put(7))
                                .put("tokenHash", "c".repeat(64)).put("label", "Case token").put("createdAt", 1L),
                        ),
                    ),
                )
                .put(
                    "fleetSchedules", JSONArray().put(
                        JSONObject()
                            .put("name", "Nightly case").put("script", scriptRef("RefCheck"))
                            .put("mode", "Servers").put("serverIds", JSONArray().put(7))
                            .put("groups", JSONArray()).put("tags", JSONArray()),
                    ),
                )
                .toString()
            val selection = BackupSelection.NONE.copy(servers = true, scripts = true, alertRules = true, automation = true)

            suspend fun restoreOnce(): Pair<Boolean, String> {
                val restored = CompletableDeferred<Pair<Boolean, String>>()
                withContext(main) { model.restoreEncryptedBackup(backup, "", selection) { ok, message -> restored.complete(ok to message) } }
                val outcome = withTimeout(15_000) { restored.await() }
                waitWhileOnMain(main) { model.backupRestoreRunning }
                return outcome
            }

            // (label, seeded (command, sortOrder) duplicates, which seed the backup command matches)
            val scenarios = listOf(
                Triple("matching-first", listOf("backup-cmd" to 0, "wrong-cmd" to 1), 0),
                Triple("matching-second", listOf("wrong-cmd" to 0, "backup-cmd" to 1), 1),
                Triple("matching-neither", listOf("wrong-a" to 0, "wrong-b" to 1), -1),
            )
            for ((label, seeds, matchingIndex) in scenarios) {
                withContext(Dispatchers.IO) { db.clearAllTables() }
                seeds.forEach { (command, sortOrder) ->
                    repo.insertScript(
                        QuickScriptEntity(
                            emoji = "LIN", name = "RefCheck", command = command, color = "cyan",
                            category = "General", sortOrder = sortOrder,
                        ),
                    )
                }
                val seeded = seeds.map { (command, _) ->
                    repo.getAllScripts().single { it.name == "RefCheck" && it.command == command }
                }
                val expectedId: Int? = matchingIndex.takeIf { it >= 0 }?.let { seeded[it].id }

                val (ok, message) = restoreOnce()
                assertTrue("$label: $message", ok)

                val rule = repo.getAllRules().single { it.metricName == HostChecks.SCRIPT_CHECK }
                assertEquals("$label: the rule's check binds the matching duplicate", expectedId, ScriptChecks.scriptId(rule))
                assertEquals("$label: the runbook binds the matching duplicate", expectedId, rule.runbookScriptId)

                val grant = repo.getAutomationGrants().singleOrNull { it.label == "Case token" }
                if (expectedId == null) {
                    assertNull("$label: a grant with no matching duplicate is dropped", grant)
                    assertTrue("$label: and named", "Case token" in message)
                } else {
                    assertEquals("$label: the grant binds the matching duplicate", expectedId, grant!!.scriptId)
                }

                val schedule = repo.fleetSchedules().singleOrNull { it.name == "Nightly case" }
                if (expectedId == null) {
                    assertNull("$label: a schedule with no matching duplicate is left out", schedule)
                    assertTrue(
                        "$label: and named in the report",
                        "Fleet schedule not restored because its script was not restored: Nightly case" in message,
                    )
                    assertTrue("$label: the divergent duplicates are unchanged", "Skipped script \"RefCheck\"" in message)
                } else {
                    assertEquals("$label: the schedule binds the matching duplicate", expectedId, schedule!!.scriptId)
                    assertFalse("$label: a matched duplicate is no divergence", "Skipped script \"RefCheck\"" in message)
                }
            }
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
        const val PASSPHRASE = "script-refs-passphrase"
    }

    private suspend fun save(repo: AppRepository, name: String, command: String): QuickScriptEntity {
        repo.insertScript(QuickScriptEntity(emoji = "LIN", name = name, command = command, color = "cyan"))
        return repo.getAllScripts().single { it.name == name }
    }
}
