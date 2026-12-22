package com.jetsetslow.omniterm.data

import android.app.ActivityManager
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.Stage
import com.jetsetslow.omniterm.MainActivity
import com.jetsetslow.omniterm.MainActivityStages
import com.jetsetslow.omniterm.resumedMainActivity
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.hashPinForStorage
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Device/emulator coverage for the lifecycle boundary that plain JVM policy tests cannot exercise.
 * It intentionally lives in the data test package so the required PR Android gate runs it beside
 * the Room matrix on every build-affecting change.
 */
@RunWith(AndroidJUnit4::class)
class AppLockLifecycleIntegrationTest {
    private val touchedKeys = listOf(
        "app_pin",
        "app_lock_enabled",
        "biometrics_enabled",
        "app_lock_grace_ms",
        "pin_failed_attempts",
        "pin_locked_until",
        "first_run_complete",
    )

    private fun wakeScreen(instrumentation: android.app.Instrumentation) {
        listOf("input keyevent KEYCODE_WAKEUP", "wm dismiss-keyguard").forEach { command ->
            runCatching { instrumentation.uiAutomation.executeShellCommand(command).close() }
        }
        SystemClock.sleep(1_000L)
    }

    @Test
    fun zeroTimeoutRelocksAfterBackgroundButNotConfigurationChange() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        wakeScreen(instrumentation)
        val context = instrumentation.targetContext
        val repository = AppRepository(AppDatabase.getDatabase(context))
        val before = repository.getAllSettings()
            .filter { it.key in touchedKeys }
            .associateBy { it.key }
        var scenario: ActivityScenario<MainActivity>? = null
        // A covered Activity never reaches RESUMED. CI emulators have no lockscreen, but a real
        // test device usually does, and when it is secured with a PIN/pattern `wm dismiss-keyguard`
        // cannot clear it. MainActivityStages shows every MainActivity instance over the keyguard,
        // including the ones recreate() and Android build later, and needs no credential.
        val stages = MainActivityStages()

        try {
            repository.insertSetting("app_pin", hashPinForStorage("4826"))
            repository.insertSetting("app_lock_enabled", "true")
            repository.insertSetting("biometrics_enabled", "false")
            repository.insertSetting("app_lock_grace_ms", "0")
            repository.insertSetting("pin_failed_attempts", "0")
            repository.insertSetting("pin_locked_until", "0")
            repository.insertSetting("first_run_complete", "true")

            scenario = ActivityScenario.launch(MainActivity::class.java)
            lateinit var viewModel: AppViewModel
            scenario.onActivity { activity ->
                viewModel = ViewModelProvider(activity)[AppViewModel::class.java]
            }
            await("cold-start lock") { viewModel.isAppLocked }

            scenario.onActivity {
                "4826".forEach { digit -> viewModel.handlePinTyping(digit.toString()) }
            }
            await("PIN unlock") { !viewModel.isAppLocked }

            // Activity recreation invokes onStop, but isChangingConfigurations must prevent it
            // from starting the background timer.
            scenario.recreate()
            // Synchronize on the lifecycle itself, not main-thread idleness: recreate() can
            // return while the new instance is still below RESUMED on a loaded emulator, and the
            // screen this test leaves below must be the resumed one. Re-fetching the ViewModel
            // also guards the instance swap recreate() performs.
            scenario.moveToState(Lifecycle.State.RESUMED)
            scenario.onActivity { activity ->
                viewModel = ViewModelProvider(activity)[AppViewModel::class.java]
            }
            instrumentation.waitForIdleSync()
            assertFalse("configuration change re-locked the app", viewModel.isAppLocked)

            // Leave the app for the launcher and come back from Recents, as a user does. While the
            // screen is stopped Android may destroy it to free memory (ActivityThread releases
            // stopped activities once the heap passes 3/4 of its limit, which a long instrumentation
            // run in this one process reaches) and build a new instance with a new ViewModel on the
            // way back. Both are real returns and both must be locked, so the check follows
            // whichever instance is on screen, not the one this test started with.
            val left = requireNotNull(resumedMainActivity()) { "no MainActivity on screen" }
            val taskId = left.taskId
            context.startActivity(
                Intent(Intent.ACTION_MAIN)
                    .addCategory(Intent.CATEGORY_HOME)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
            await("app left for the launcher") {
                stages.stageOf(left) == Stage.STOPPED || stages.stageOf(left) == Stage.DESTROYED
            }
            val task = context.getSystemService(ActivityManager::class.java).appTasks
                .single { it.taskInfo?.idOf() == taskId }
            task.moveToFront()
            lateinit var returned: MainActivity
            await("return from Recents") {
                resumedMainActivity()?.also { returned = it } != null
            }
            Log.i(TAG, "returned to ${if (returned === left) "the same" else "a rebuilt"} screen")
            lateinit var returnedViewModel: AppViewModel
            instrumentation.runOnMainSync {
                returnedViewModel = ViewModelProvider(returned)[AppViewModel::class.java]
            }
            await("zero-timeout warm relock") { returnedViewModel.isAppLocked }
            assertTrue(returnedViewModel.isAppLocked)
        } finally {
            stages.close()
            scenario?.close()
            for (key in touchedKeys) {
                val original = before[key]
                if (original == null) repository.deleteSetting(key)
                else repository.insertSetting(key, original.value)
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun ActivityManager.RecentTaskInfo.idOf(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) taskId else id

    private fun await(label: String, timeoutMs: Long = 10_000L, condition: () -> Boolean) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < deadline) {
            instrumentation.waitForIdleSync()
            if (condition()) return
            SystemClock.sleep(50L)
        }
        throw AssertionError("Timed out waiting for $label")
    }

    private companion object {
        const val TAG = "AppLockLifecycleTest"
    }
}
