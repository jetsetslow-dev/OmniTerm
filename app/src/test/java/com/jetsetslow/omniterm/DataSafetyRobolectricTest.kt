package com.jetsetslow.omniterm

import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.jetsetslow.omniterm.data.AlertRuleEntity
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AutomationGrantEntity
import com.jetsetslow.omniterm.data.CrashLog
import com.jetsetslow.omniterm.data.FleetScheduleEntity
import com.jetsetslow.omniterm.data.HostChecks
import com.jetsetslow.omniterm.data.NetworkShareEntity
import com.jetsetslow.omniterm.data.QuickScriptEntity
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.FleetTargetMode
import com.jetsetslow.omniterm.ui.Screen
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * One tap, a rotation or a closed dialog must not cost the user data without a word. Dialogs with a
 * text field never become idle here, so Fleet's saved targets are in `E2eDataSafetyTest` instead.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp")
class DataSafetyRobolectricTest {

    @get:Rule val compose = createEmptyComposeRule()
    @get:Rule val keyStore = TestAndroidKeyStore()

    private lateinit var app: MainActivityHarness
    private val db get() = AppDatabase.getDatabase(app.application).openHelper.writableDatabase

    @Before
    fun setUp() {
        assumeFalse(
            "Robolectric native runtime is not available on Linux aarch64 hosts.",
            System.getProperty("os.name").equals("Linux", ignoreCase = true) &&
                System.getProperty("os.arch").equals("aarch64", ignoreCase = true),
        )
        app = MainActivityHarness()
        app.setting("app_lock_enabled", "false")
    }

    @After
    fun tearDown() {
        if (!::app.isInitialized) return
        db.execSQL("DROP TRIGGER IF EXISTS reject_share")
        app.cleanUp()
        runBlocking { withContext(Dispatchers.IO) { AppDatabase.getDatabase(app.application).clearAllTables() } }
        CrashLog.clear(app.application)
    }

    @Test
    fun aRotationKeepsTheNewAssistantTokenOnShow() {
        val screen = app.openScreen()
        screen.model.navigateTo(Screen.Mcp)
        compose.waitForIdle()
        compose.onNodeWithTag("mcp.token.make").performScrollTo().performClick()
        compose.onNodeWithTag("mcp.confirm").performClick()
        waitForTag("mcp.token")

        screen.rotate()
        compose.waitForIdle()

        // Only the token's hash is stored: gone from the screen is gone for good.
        compose.onAllNodesWithTag("mcp.token").assertCountEquals(1)
        compose.onNodeWithTag("mcp.token.done").performClick()
        compose.onAllNodesWithTag("mcp.token").assertCountEquals(0)
    }

    @Test
    fun crashHistoryIsClearedOnlyAfterAYes() {
        CrashLog.record(app.application, "java.lang.IllegalStateException: fixture")
        val screen = app.openScreen()
        screen.model.navigateTo(Screen.About)
        compose.waitForIdle()
        compose.onNode(hasText(text(R.string.clear_history_2)) and hasClickAction()).performScrollTo().performClick()
        compose.waitForIdle()

        assertEquals("nothing is deleted by the first tap", 1, CrashLog.all(app.application).size)
        compose.onNodeWithTag("confirm.cancel").performClick()
        assertEquals("No keeps it", 1, CrashLog.all(app.application).size)

        compose.onNode(hasText(text(R.string.clear_history_2)) and hasClickAction()).performScrollTo().performClick()
        compose.onNodeWithTag("confirm.ok").performClick()
        assertTrue("Yes clears it", CrashLog.all(app.application).isEmpty())
    }

    @Test
    fun aShareWhoseSaveFailsIsStillInTheEditorEvenIfCancelWasTapped() {
        db.execSQL("CREATE TRIGGER reject_share BEFORE INSERT ON network_shares BEGIN SELECT RAISE(ABORT, 'fixture disk full'); END")
        val model = app.openScreen().model
        val typed = NetworkShareEntity(name = "fixture nas", protocol = "SFTP", address = "nas.invalid", port = 22, username = "u", password = "typed-by-hand", anonymous = false)
        model.updateShareDialogDraft(AppViewModel.ShareDialogDraft.from(typed, model::defaultNetworkSharePort))

        // Another write holds the database, so the save stays under way until it lets go.
        val held = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val holder = CoroutineScope(Dispatchers.IO).launch {
            app.repository.inTransaction { held.complete(Unit); release.await() }
        }
        try {
            runBlocking { held.await() }
            model.saveShareDialogDraft { }
            assertTrue("the save started", model.shareDialogSaving)
            model.dismissShareDialogDraft()
        } finally {
            release.complete(Unit)
            runBlocking { holder.join() }
        }
        app.idleUntil("the save ended") { !model.shareDialogSaving }

        assertEquals("the typed share is still there to retry", "typed-by-hand", model.shareDialogDraft?.password)
        assertNotNull("and the reason is shown", model.shareDialogSaveError)
        model.dismissShareDialogDraft()
        assertEquals("Cancel works again once the save has ended", null, model.shareDialogDraft)
    }

    @Test
    fun deletingAShareSaysItsBookmarksGoToo() {
        val id = runBlocking { app.repository.insertNetworkShare(NetworkShareEntity(name = "fixture nas", protocol = "SFTP", address = "nas.invalid", port = 22)) }
        app.setting("share_bookmarks_$id", "[\"/a\",\"/b\"]")
        // Straight to Shares, as after a restart on that tab: the Bookmarks tab never loaded.
        val model = app.openScreen().model
        model.navigateTo(Screen.SFTP)
        model.activeSftpTab = 2
        waitForTag("share.more.$id")
        compose.onNodeWithTag("share.more.$id").performClick()
        compose.onNodeWithTag("share.delete.$id").performClick()
        waitForTag("confirm.ok")

        compose.onAllNodesWithText("Folder bookmarks deleted with it: 2", substring = true).assertCountEquals(1)
        compose.onNodeWithTag("confirm.ok").performClick()
        app.idleUntil("the share was deleted") { runBlocking { app.repository.getAllNetworkShares().isEmpty() } }
    }

    @Test
    fun deletingAScriptSaysWhatGoesWithIt() {
        val script = runBlocking {
            app.repository.insertScript(QuickScriptEntity(emoji = "", name = "fixture script", command = "true", color = "cyan", category = "AAA"))
            app.repository.getAllScripts().single { it.name == "fixture script" }
        }
        runBlocking {
            app.repository.insertAutomationGrant(AutomationGrantEntity(scriptId = script.id, serverIds = "1", tokenHash = "00", label = "Tasker", createdAt = 1))
            app.repository.insertRule(AlertRuleEntity(serverId = 1, metricName = HostChecks.SCRIPT_CHECK, thresholdValue = 1f, severity = "WARNING", target = script.id.toString()))
            app.repository.saveFleetSchedule(FleetScheduleEntity(name = "on", scriptId = script.id, mode = FleetTargetMode.Servers.name))
            app.repository.saveFleetSchedule(FleetScheduleEntity(name = "off", scriptId = script.id, mode = FleetTargetMode.Servers.name, enabled = false))
        }
        val screen = app.openScreen()
        screen.model.navigateTo(Screen.QuickScripts)
        waitFor(hasContentDescription(text(R.string.delete_script_cd)))
        compose.onAllNodes(hasContentDescription(text(R.string.delete_script_cd)))[0].performClick()
        waitForTag("confirm.ok")

        compose.onAllNodes(hasText("fixture script", substring = true) and hasAnyAncestor(isDialog())).assertCountEquals(1)
        listOf("Automation tokens revoked with it: 1", "their open alerts: 1", "Fleet schedules switched off: 1").forEach {
            compose.onAllNodesWithText(it, substring = true).assertCountEquals(1)
        }
        compose.onNodeWithTag("confirm.ok").performClick()
        app.idleUntil("the script was deleted") { runBlocking { app.repository.getAllScripts().none { it.id == script.id } } }
    }

    private fun waitForTag(tag: String) = app.idleUntil("$tag is shown") {
        compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
    }

    private fun waitFor(matcher: SemanticsMatcher) = app.idleUntil("${matcher.description} is shown") {
        compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty()
    }

    private fun text(id: Int) = app.application.getString(id)
}
