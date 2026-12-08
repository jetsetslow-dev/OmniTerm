package com.jetsetslow.omniterm

import android.content.ActivityNotFoundException
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.ui.launchOrTell
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast

/**
 * A phone with no documents app (some TV, car and work-profile builds) has nothing to answer
 * Android's file picker or save dialog: opening one threw ActivityNotFoundException and ended the
 * app. launchOrTell says so instead.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SafeLaunchRobolectricTest {
    private val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()

    init {
        // Robolectric otherwise pretends every intent has an app; this phone has none for these.
        shadowOf(ApplicationProvider.getApplicationContext<android.app.Application>()).checkActivities(true)
    }

    @Test
    fun aPickerWithNoAppToOpenItSaysSoInsteadOfEndingTheApp() {
        val picker = activity.activityResultRegistry.register("pick", ActivityResultContracts.OpenDocument()) { _: Uri? -> }
        // What every picker did before: the exception reached the tap and ended the app.
        assertThrows(ActivityNotFoundException::class.java) { picker.launch(arrayOf("*/*")) }

        assertFalse(picker.launchOrTell(arrayOf("*/*"), activity))
        assertEquals("No app on this device can pick files.", ShadowToast.getTextOfLatestToast())
    }

    @Test
    fun aSaveDialogWithNoAppSaysThatNothingCanSaveFiles() {
        val save = activity.activityResultRegistry.register("save", ActivityResultContracts.CreateDocument("text/plain")) { _: Uri? -> }
        assertFalse(save.launchOrTell("report.txt", activity, R.string.no_app_saves_files))
        assertEquals("No app on this device can save files.", ShadowToast.getTextOfLatestToast())
    }
}
