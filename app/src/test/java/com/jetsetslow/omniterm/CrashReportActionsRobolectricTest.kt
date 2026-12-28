package com.jetsetslow.omniterm

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.CrashLog
import com.jetsetslow.omniterm.ui.hashPinForStorage
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import org.robolectric.shadows.ShadowToast
import java.io.ByteArrayOutputStream

/**
 * The crash screen's actions, as the owner used them on v0.9.300:
 * - "Report on GitHub" only copied the link: it asked `resolveActivity` first, which on Android
 *   11+ answers null for a browser the app is not allowed to see. It must open the browser.
 * - The full report must be keepable as a file: "Save report as file" writes all of it (build,
 *   device, thread, every cause) to the file picked in Android's save dialog.
 * - Crashes are recorded from process start, not only once MainActivity has opened.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CrashReportActionsRobolectricTest {
    @get:Rule val mainActivity = MainActivityRule()
    // The app PIN is stored encrypted (SecretStore), which needs a keystore.
    @get:Rule val keyStore = TestAndroidKeyStore()

    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val prefs get() = context.getSharedPreferences("startup_crash_report", Context.MODE_PRIVATE)

    private val report = """
        App version: 0.9.300-main.1 (930001), Open Source
        Device: samsung SM-S918B, Android 17 (API 37)
        Thread: main
        java.lang.IllegalStateException: This input is not added to any dispatcher.
            at c.t(SourceFile:1)
            at tw3.onBackProgressed(SourceFile:70)
        Caused by: java.lang.RuntimeException: the cause
            at c.u(SourceFile:2)
            ... 1 more
    """.trimIndent()

    /** A minute ago: the crash screen shows reports up to 7 days old. */
    private val crashedAt = System.currentTimeMillis() - 60_000

    @Before fun storeACrash() {
        CrashLog.clear(context)
        prefs.edit().putString("last_crash", report).putLong("last_crash_time", crashedAt).commit()
    }

    @After fun clean() {
        prefs.edit().clear().commit()
        CrashLog.clear(context)
    }

    @Test
    fun reportOnGitHubOpensTheBrowserEvenWhenNoBrowserIsVisibleToTheApp() {
        val activity = mainActivity.start()
        val issue = Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/jetsetslow-dev/OmniTerm/issues/new"))
        assertNull("this device answers resolveActivity with null, as the owner's did", issue.resolveActivity(activity.packageManager))

        activity.button("Report on GitHub").performClick()

        val started = shadowOf(activity).nextStartedActivity
        assertNotNull("the browser was asked to open the issue", started)
        assertEquals(Intent.ACTION_VIEW, started.action)
        val url = started.data!!
        assertEquals("/jetsetslow-dev/OmniTerm/issues/new", url.path)
        assertEquals("Crash: java.lang.IllegalStateException: This input is not added to any dispatcher.", url.getQueryParameter("title"))
        val body = url.getQueryParameter("body").orEmpty()
        assertTrue(body, "App version: 0.9.300-main.1 (930001), Open Source" in body)
        assertTrue(body, "Device: samsung SM-S918B, Android 17 (API 37)" in body)
        assertFalse("the link carries no stack frames", "tw3.onBackProgressed" in body)
    }

    @Test
    fun saveReportAsFileWritesTheWholeReportToTheChosenFile() {
        val activity = mainActivity.start()

        activity.button("Save report as file").performClick()

        val dialog = shadowOf(activity).nextStartedActivityForResult
        assertNotNull("Android's save dialog opened", dialog)
        assertEquals(Intent.ACTION_CREATE_DOCUMENT, dialog.intent.action)
        assertEquals("text/plain", dialog.intent.type)
        assertEquals(CrashLog.reportFileName(crashedAt), dialog.intent.getStringExtra(Intent.EXTRA_TITLE))

        val chosen = Uri.parse("content://com.example.documents/document/omniterm-crash.txt")
        val file = ByteArrayOutputStream()
        shadowOf(context.contentResolver).registerOutputStream(chosen, file)
        shadowOf(activity).receiveResult(dialog.intent, Activity.RESULT_OK, Intent().setData(chosen))
        awaitSaved()

        val saved = file.toString(Charsets.UTF_8.name())
        assertEquals("OmniTerm crash report\n\n$report", saved)
        assertEquals("Crash report saved.", ShadowToast.getTextOfLatestToast())
    }

    @Test
    fun aCrashIsRecordedFromProcessStartWithoutMainActivity() {
        // No activity has been created in this test: only the application has started.
        val handler = Thread.getDefaultUncaughtExceptionHandler()
        assertTrue("the app installs its crash recorder when the process starts: $handler", handler is CrashRecorder.Handler)
        val crash = IllegalStateException("from a widget", RuntimeException("the cause"))

        (handler as CrashRecorder.Handler).record(Thread("widget-update"), crash)

        val recorded = CrashLog.all(context).single().report
        assertTrue(recorded, recorded.startsWith("App version: "))
        assertTrue(recorded, "Thread: widget-update" in recorded)
        assertTrue(recorded, "java.lang.IllegalStateException: from a widget" in recorded)
        assertTrue(recorded, "Caused by: java.lang.RuntimeException: the cause" in recorded)
    }

    @Test
    fun withAppLockOnTheReportStaysBehindTheLock() {
        val repository = AppRepository(AppDatabase.getDatabase(context))
        runBlocking {
            repository.insertSetting("app_pin", hashPinForStorage("4826"))
            repository.insertSetting("app_lock_enabled", "true")
        }
        try {
            val activity = mainActivity.start()
            val texts = activity.texts()
            assertFalse("no part of the report shows: $texts", texts.any { "IllegalStateException" in it || "SM-S918B" in it })
            assertEquals(
                "the only action is to try again",
                listOf("Clear and try again"),
                activity.views().filterIsInstance<Button>().map { it.text.toString() },
            )
            assertTrue("it says where the report is", texts.any { "Crash history" in it })
            assertTrue(
                "screenshots and Recents show nothing",
                activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0,
            )
        } finally {
            runBlocking {
                repository.deleteSetting("app_pin")
                repository.deleteSetting("app_lock_enabled")
            }
        }
    }

    private fun awaitSaved() {
        val until = System.currentTimeMillis() + 10_000
        while (ShadowToast.getTextOfLatestToast() == null && System.currentTimeMillis() < until) {
            ShadowLooper.idleMainLooper()
            Thread.sleep(20)
        }
    }

    private fun Activity.views(): List<View> {
        fun below(view: View): List<View> =
            listOf(view) + if (view is ViewGroup) (0 until view.childCount).flatMap { below(view.getChildAt(it)) } else emptyList()
        return below(window.decorView)
    }

    private fun Activity.texts(): List<String> = views().filterIsInstance<TextView>().map { it.text.toString() }

    private fun Activity.button(label: String): Button =
        requireNotNull(views().filterIsInstance<Button>().firstOrNull { it.text.toString() == label }) {
            "no button '$label' on the crash screen"
        }
}
