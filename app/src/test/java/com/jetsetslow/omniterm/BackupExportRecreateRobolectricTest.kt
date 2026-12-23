package com.jetsetslow.omniterm

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import com.jetsetslow.omniterm.ui.BackupContents
import com.jetsetslow.omniterm.ui.BackupSelection
import com.jetsetslow.omniterm.ui.Screen
import java.io.ByteArrayOutputStream
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * An app backup export whose screen Android rebuilds while the system file picker is open: the
 * file holds what the user asked for, encrypted, or nothing at all.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class BackupExportRecreateRobolectricTest {

    @get:Rule val compose = createEmptyComposeRule()
    @get:Rule val keyStore = TestAndroidKeyStore()

    private lateinit var app: MainActivityHarness
    private val uri = Uri.parse("content://backup-fixture/recreate.json")
    private val file = ByteArrayOutputStream()

    @Before
    fun setUp() {
        assumeFalse(
            "Robolectric native runtime is not available on Linux aarch64 hosts.",
            System.getProperty("os.name").equals("Linux", ignoreCase = true) &&
                System.getProperty("os.arch").equals("aarch64", ignoreCase = true),
        )
        app = MainActivityHarness()
        app.setting("app_lock_enabled", "false")
        shadowOf(app.application.contentResolver).registerOutputStream(uri, file)
    }

    @After
    fun tearDown() {
        if (::app.isInitialized) app.cleanUp()
    }

    @Test
    fun aRotationBehindThePickerStillWritesTheChosenSectionsEncrypted() {
        val screen = app.openScreen()
        val requestCode = openPicker(screen)

        val rotated = screen.rotate()
        answerPicker(rotated, requestCode)

        val feedback = rotated.model.backupFeedback
        assertTrue("wrote ${file.size()} bytes: $feedback", file.size() > 0)
        val text = file.toString("UTF-8")
        assertTrue("the file must be encrypted", rotated.model.backupNeedsPassword(text))
        var read: Pair<BackupContents?, String>? = null
        rotated.model.inspectBackupContents(text, PASSPHRASE) { _, contents, message -> read = contents to message }
        app.idleUntil("the backup was read back") { read != null }
        val contents = checkNotNull(read?.first) { read?.second.orEmpty() }
        assertEquals("only the chosen section", 0, contents.settings)
    }

    @Test
    fun aScreenRestoredWithoutTheChoicesWritesNothingAndSaysToStartAgain() {
        val screen = app.openScreen()
        val requestCode = openPicker(screen)

        val restored = screen.restoredAfterSystemKill()
        assertFalse("a new ViewModel", restored.model === screen.model)
        answerPicker(restored, requestCode)

        assertEquals("bytes written; ${restored.model.backupFeedback}", 0, file.size())
        assertEquals(app.application.getString(R.string.backup_export_start_again), restored.model.backupFeedback)
    }

    @Test
    fun backFromTheReopenedBackupScreenReturnsToWhereTheUserWas() {
        val screen = app.openScreen()
        screen.model.navigateTo(Screen.Fleet)
        screen.model.fleetTabIndex = 1
        screen.model.navigateTo(Screen.Tools)
        val requestCode = openPicker(screen)
        val walked = listOf(Screen.Fleet, Screen.Tools, Screen.Backup)
        assertEquals("the way to Backup", walked, screen.model.screenHistory.takeLast(3))

        val restored = screen.restoredAfterSystemKill()
        answerPicker(restored, requestCode)

        assertEquals(app.application.getString(R.string.backup_export_start_again), restored.model.backupFeedback)
        assertEquals("the way to Backup, after the restart", walked, restored.model.screenHistory.takeLast(3))
        assertTrue(restored.model.navigateBack())
        assertEquals(Screen.Tools, restored.model.currentScreen)
        assertTrue(restored.model.navigateBack())
        assertEquals(Screen.Fleet to 1, restored.model.currentScreen to restored.model.fleetTabIndex)
    }

    @Test
    fun backupReopensEvenWhenNoPlacesWereSaved() {
        val restored = app.openScreen(Bundle().apply { putBoolean(MainActivity.STATE_BACKUP_PICKER_OPEN, true) })
        compose.waitForIdle()
        assertEquals(listOf(Screen.Servers, Screen.Backup), restored.model.screenHistory)
        assertEquals(Screen.Backup, restored.model.currentScreen)
    }

    /** Asks for an encrypted backup of the Wake-on-LAN section only, up to the open picker. */
    private fun openPicker(screen: MainActivityHarness.Screen): Int {
        screen.model.updateBackupExportSelection(BackupSelection.NONE.copy(wolTargets = true))
        screen.model.navigateTo(Screen.Backup)
        app.idleUntil("the selection was saved") { !screen.model.backupSelectionSaving }
        compose.waitForIdle()
        compose.onNodeWithText(text(R.string.backup)).performScrollTo().performClick()
        compose.onNodeWithText(text(R.string.continue_label)).performClick()
        compose.onNode(hasSetTextAction()).performTextInput(PASSPHRASE)
        compose.onNodeWithText(text(R.string.choose_location)).performClick()
        compose.waitForIdle()
        while (true) {
            val started = checkNotNull(shadowOf(screen.activity).nextStartedActivityForResult) { "no picker opened" }
            if (started.intent.action == Intent.ACTION_CREATE_DOCUMENT) return started.requestCode
        }
    }

    private fun answerPicker(screen: MainActivityHarness.Screen, requestCode: Int) {
        screen.model.reportBackupFeedback("")
        screen.activity.activityResultRegistry.dispatchResult(requestCode, Activity.RESULT_OK, Intent().setData(uri))
        compose.waitForIdle()
        app.idleUntil("the app, on ${screen.model.currentScreen}, says what became of the backup (${file.size()} bytes)") { screen.model.backupFeedback.isNotEmpty() && !screen.model.backupExportRunning }
    }

    private fun text(id: Int) = app.application.getString(id)

    private companion object {
        const val PASSPHRASE = "fixture-backup-passphrase"
    }
}
