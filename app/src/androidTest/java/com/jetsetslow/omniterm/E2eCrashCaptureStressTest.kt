package com.jetsetslow.omniterm

import android.app.Activity
import android.app.Instrumentation
import android.content.Context
import android.content.Intent
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.jetsetslow.omniterm.data.CrashLog
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicReference

/** Controlled debug startup failure through capture, redacted history display, recovery, and clear. */
class E2eCrashCaptureStressTest {
    @Test
    fun controlledStartupCrashIsRedactedRecoverableAndClearable() = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("omniterm_e2e_crash_capture") == "yes")
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val device = E2eAccessibility(instrumentation)
        val previousHistory = CrashLog.all(context)
        val prefs = context.getSharedPreferences("startup_crash_report", Context.MODE_PRIVATE)
        val previousReport = prefs.getString("last_crash", null)
        val previousTime = prefs.getLong("last_crash_time", 0L)
        prefs.edit().clear().commit()
        CrashLog.clear(context)

        val intent = Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            .putExtra(MainActivity.EXTRA_E2E_FORCE_STARTUP_CRASH, true)
        val scenario = ActivityScenario.launch<MainActivity>(intent)
        try {
            await("startup recovery screen", 10_000) { device.hasText("OmniTerm could not start") }
            val captured = requireNotNull(prefs.getString("last_crash", null))
            assertRedacted(captured)
            val history = CrashLog.all(context)
            assertTrue(history.size == 1)
            assertRedacted(history.single().report)

            // This visible action clears the startup gate and retries the same Activity without
            // replaying the debug-only force-crash extra.
            device.clickText("Clear and try again")
            await("normal app after recovery", 20_000) { !device.hasText("OmniTerm could not start") }
            // Startup recovery clears only the launch gate; history deliberately remains available
            // to About after a successful retry. The broad surface suite renders that card. Here we
            // validate its exact persisted payload and clearing primitive without relying on a
            // device-specific nested-scroll accessibility implementation.
            assertTrue(CrashLog.all(context).single().report.contains("IllegalStateException"))
            CrashLog.clear(context)
            await("crash history cleared", 5_000) { CrashLog.all(context).isEmpty() }
        } finally {
            scenario.close()
            CrashLog.replace(context, previousHistory)
            val editor = prefs.edit().clear()
            if (previousReport != null) editor.putString("last_crash", previousReport).putLong("last_crash_time", previousTime)
            editor.commit()
        }
    }

    /**
     * The crash screen's Report on GitHub asks the browser to open the issue (v0.9.300 only copied
     * the link), and Save report as file keeps the whole report in the file picked in Android's
     * own save dialog. The browser itself is held back, so the test stays in the app.
     */
    @Test
    fun crashScreenOpensTheIssueInTheBrowserAndSavesTheWholeReport() = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("omniterm_e2e_crash_capture") == "yes")
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val device = E2eAccessibility(instrumentation)
        val previousHistory = CrashLog.all(context)
        val prefs = context.getSharedPreferences("startup_crash_report", Context.MODE_PRIVATE)
        val previousReport = prefs.getString("last_crash", null)
        val previousTime = prefs.getLong("last_crash_time", 0L)
        prefs.edit().clear().commit()
        CrashLog.clear(context)
        val opened = AtomicReference<Intent?>(null)
        val browser = object : Instrumentation.ActivityMonitor() {
            override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? =
                if (intent.action == Intent.ACTION_VIEW && intent.data?.host == "github.com") {
                    opened.set(intent)
                    Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null)
                } else {
                    null
                }
        }
        instrumentation.addMonitor(browser)
        var savedFile: String? = null

        val intent = Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            .putExtra(MainActivity.EXTRA_E2E_FORCE_STARTUP_CRASH, true)
        val scenario = ActivityScenario.launch<MainActivity>(intent)
        try {
            await("startup recovery screen", 10_000) { device.hasText("OmniTerm could not start") }
            val report = requireNotNull(prefs.getString("last_crash", null))

            device.clickText("Report on GitHub")
            await("the browser asked to open the issue", 5_000) { opened.get() != null }
            val issue = requireNotNull(opened.get()?.data)
            assertEquals("/jetsetslow-dev/OmniTerm/issues/new", issue.path)
            assertEquals("Crash: " + CrashLog.headlineOf(report).take(120), issue.getQueryParameter("title"))
            val form = issue.getQueryParameter("title").orEmpty() + issue.getQueryParameter("body").orEmpty()
            SECRETS.forEach { assertFalse("Sensitive crash value in the issue link: $it", form.contains(it)) }

            // The save dialog opens wherever it was last used (Downloads on a new phone): the file is
            // looked up by its name in shared storage.
            val name = CrashLog.reportFileName(prefs.getLong("last_crash_time", 0L))
            fun findSaved() = DeviceShell.run("find /sdcard/ -name $name").lineSequence().map { it.trim() }.firstOrNull { it.endsWith(name) }
            findSaved()?.let { DeviceShell.run("rm -f $it") }
            device.clickText("Save report as file")
            await("Android's save dialog", 15_000) { device.hasText(name) }
            device.clickText("Save")
            await("the report saved", 15_000) { findSaved() != null }
            savedFile = findSaved()
            await("the whole report written", 10_000) { DeviceShell.run("cat $savedFile") == "OmniTerm crash report\n\n$report" }
            assertRedacted(DeviceShell.run("cat $savedFile"))
        } finally {
            instrumentation.removeMonitor(browser)
            savedFile?.let { DeviceShell.run("rm -f $it") }
            scenario.close()
            CrashLog.replace(context, previousHistory)
            val editor = prefs.edit().clear()
            if (previousReport != null) editor.putString("last_crash", previousReport).putLong("last_crash_time", previousTime)
            editor.commit()
        }
    }

    private fun assertRedacted(report: String) {
        SECRETS.forEach { assertFalse("Sensitive crash value leaked: $it", report.contains(it)) }
        assertTrue(report.contains("<redacted>"))
        assertTrue(report.contains("IllegalStateException"))
    }

    private companion object {
        /** What the controlled crash's message holds that no report may keep. */
        val SECRETS = listOf("hunter2", "e2e-token", "192.0.2.123", "/home/omnitermlab")
    }

    private suspend fun await(label: String, timeoutMs: Long, predicate: () -> Boolean) {
        try {
            withTimeout(timeoutMs) { while (!predicate()) delay(100) }
        } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
            throw AssertionError("$label did not finish within ${timeoutMs}ms", e)
        }
    }
}
