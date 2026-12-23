package com.jetsetslow.omniterm

import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.ViewModelProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.BackupSelection
import com.jetsetslow.omniterm.ui.Screen
import kotlinx.coroutines.*
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

/** Cancels real dialogs and DocumentsUI without creating a backup or touching a server. */
class E2eBackupCancellationFeedbackTest {
    @get:Rule val composeRule = createAndroidComposeRule<MainActivity>()

    @Test fun cancelledBackupStepsExplainTheOutcomeAndRemainUsable() = runBlocking<Unit> {
        assumeTrue(InstrumentationRegistry.getArguments().getString("omniterm_e2e_backup_cancellation") == "yes")
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val vm = ViewModelProvider(composeRule.activity)[AppViewModel::class.java]
        val original = vm.backupExportSelection
        val originalScreen = vm.currentScreen
        val exportCancelled = "Backup cancelled. Nothing was written."
        val restoreCancelled = "Restore cancelled. Nothing was changed."
        fun pickerFocused(): Boolean = instrumentation.uiAutomation.rootInActiveWindow
            ?.packageName?.toString()?.endsWith(".documentsui") == true
        suspend fun cancelPicker() {
            try {
                withTimeout(10_000) { while (!pickerFocused()) delay(50) }
            } catch (failure: TimeoutCancellationException) {
                throw AssertionError(
                    "The native picker must receive focus; active package=" +
                        instrumentation.uiAutomation.rootInActiveWindow?.packageName,
                    failure,
                )
            }
            // One Back can close the keyboard, go up a folder or close the picker. The next is sent only
            // when the picker is still there well after the last: a Back sent while it closes lands on
            // the app and leaves the Backup screen.
            repeat(3) {
                val sent = SystemClock.uptimeMillis()
                DeviceShell.run("input keyevent KEYCODE_BACK")
                if (withTimeoutOrNull(3_000) { while (pickerFocused()) delay(20); true } == true) {
                    println("BACKUP_PICKER closed ${SystemClock.uptimeMillis() - sent} ms after Back ${it + 1}")
                    return
                }
            }
            throw AssertionError("The real document picker must close")
        }
        fun tap(text: String) {
            val node = composeRule.onNodeWithText(text)
            if (!node.isDisplayed()) node.performScrollTo()
            node.performClick()
        }
        fun expectFeedback(message: String) {
            try {
                composeRule.waitUntil(10_000) {
                    composeRule.onAllNodesWithText(message).fetchSemanticsNodes().isNotEmpty()
                }
            } catch (failure: androidx.compose.ui.test.ComposeTimeoutException) {
                throw AssertionError("Cancelling a backup step must visibly explain that no work was completed; on ${vm.currentScreen}, message '${vm.backupFeedback}'", failure)
            }
            composeRule.onNodeWithText(message).performScrollTo().assertIsDisplayed()
            composeRule.onNodeWithText(context.getString(R.string.backup)).assertIsEnabled()
        }
        try {
            composeRule.runOnUiThread {
                vm.isAppLocked = false
                vm.updateBackupExportSelection(BackupSelection())
                vm.navigateTo(Screen.Backup)
            }
            withTimeout(10_000) { while (vm.backupSelectionSaving) delay(20) }
            tap(context.getString(R.string.backup))
            tap(context.getString(R.string.cancel))
            expectFeedback(exportCancelled)

            tap(context.getString(R.string.backup))
            tap(context.getString(R.string.continue_label))
            composeRule.onNodeWithText(context.getString(R.string.encrypt_backup)).assertIsDisplayed()
            tap(context.getString(R.string.cancel))
            expectFeedback(exportCancelled)

            tap(context.getString(R.string.backup))
            tap(context.getString(R.string.continue_label))
            composeRule.onNodeWithText("Passphrase (min 12 chars)").performTextInput("fixture-passphrase")
            tap(context.getString(R.string.choose_location))
            cancelPicker()
            expectFeedback(exportCancelled)

            tap(context.getString(R.string.restore))
            cancelPicker()
            expectFeedback(restoreCancelled)
            composeRule.activityRule.scenario.recreate()
            expectFeedback(restoreCancelled)
        } finally {
            composeRule.runOnUiThread {
                vm.updateBackupExportSelection(original)
                vm.navigateTo(originalScreen)
            }
            withTimeout(10_000) { while (vm.backupSelectionSaving) delay(20) }
        }
    }

    /** Android rebuilds the screen behind the picker (a rotation, dark mode at sunset): the backup is written, encrypted. */
    @Test fun aScreenRebuiltBehindThePickerStillWritesTheEncryptedBackup() {
        val saved = exportWhile { it.runOnUiThread { it.recreate() } }
        assertTrue("saved ${saved.bytes} bytes; the app said: ${saved.message}", saved.bytes > 0)
        assertTrue("the file must be encrypted: ${saved.content.take(80)}", saved.vm.backupNeedsPassword(saved.content))
    }

    /** "Don't keep activities": the choices are gone with the screen, so nothing is written and the app says why. */
    @Test fun aScreenAndroidDroppedBehindThePickerWritesNothingAndSaysWhy() {
        val saved = exportWhile { before ->
            // What Android does to a stopped activity when it needs the memory; refused until it has stopped.
            var dropped = false
            repeat(50) {
                if (!dropped) { SystemClock.sleep(100); InstrumentationRegistry.getInstrumentation().runOnMainSync { dropped = before.releaseInstance() } }
            }
            check(dropped) { "Android did not drop the screen behind the picker" }
        }
        assertTrue("saved ${saved.bytes} bytes", saved.bytes == 0)
        assertTrue("the app said: ${saved.message}", "Start the backup again" in saved.message)
        composeRule.onNodeWithText(saved.message).performScrollTo().assertIsDisplayed()
        SystemClock.sleep(500) // until the display shows it
        saveE2eScreen("ds-backup-start-again")
    }

    private class Saved(val bytes: Int, val content: String, val message: String, val vm: AppViewModel)

    /** An encrypted backup of the settings, saved with the real picker while [meanwhile] happens to the screen behind it. */
    private fun exportWhile(meanwhile: (MainActivity) -> Unit): Saved {
        assumeTrue(InstrumentationRegistry.getArguments().getString("omniterm_e2e_backup_cancellation") == "yes")
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val before = composeRule.activity
        val vm = ViewModelProvider(before)[AppViewModel::class.java]
        fun await(what: String, done: () -> Boolean) {
            val deadline = SystemClock.uptimeMillis() + 20_000
            while (!done()) {
                check(SystemClock.uptimeMillis() < deadline) { "$what: not within 20 s" }
                SystemClock.sleep(100)
            }
        }
        composeRule.runOnUiThread {
            vm.isAppLocked = false
            vm.updateBackupExportSelection(BackupSelection.NONE.copy(settings = true))
            vm.navigateTo(Screen.Backup)
        }
        await("selection saved") { !vm.backupSelectionSaving }
        composeRule.onNodeWithText(context.getString(R.string.backup)).performScrollTo().performClick()
        composeRule.onNodeWithText(context.getString(R.string.continue_label)).performClick()
        composeRule.onNodeWithText("Passphrase (min 12 chars)").performTextInput("fixture-passphrase")
        val files = DeviceShell.run("ls $DOWNLOADS").lines().toSet()
        composeRule.onNodeWithText(context.getString(R.string.choose_location)).performClick()
        // From here on the rule's activity is not used: that screen is replaced.
        fun save() = automation.rootInActiveWindow?.takeIf { it.packageName?.endsWith(".documentsui") == true }
            ?.findAccessibilityNodeInfosByViewId("android:id/button1")?.firstOrNull { it.isEnabled }
        await("the picker's Save") { save() != null }
        meanwhile(before)
        SystemClock.sleep(2_000)
        checkNotNull(save()) { "the picker closed" }.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        await("a rebuilt screen") { resumedMainActivity().let { it != null && it !== before } }
        val after = ViewModelProvider(checkNotNull(resumedMainActivity()))[AppViewModel::class.java]
        await("the app, on ${after.currentScreen}, says what became of the backup") {
            // The rule's clock draws every screen: a new one stays on its loading circle until it moves.
            composeRule.mainClock.advanceTimeBy(100)
            after.backupFeedback.isNotEmpty() && !after.backupExportRunning
        }
        val name = DeviceShell.run("ls $DOWNLOADS").lines().single { it.startsWith("omniterm_backup_") && it !in files }
        val content = DeviceShell.run("cat $DOWNLOADS/$name")
        DeviceShell.run("rm $DOWNLOADS/$name")
        return Saved(content.toByteArray().size, content, after.backupFeedback, after)
    }

    private companion object {
        const val DOWNLOADS = "/sdcard/Download"
    }
}
