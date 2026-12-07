package com.jetsetslow.omniterm

import android.content.Context
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.data.CrashLog
import com.jetsetslow.omniterm.ui.SafeLaunchedEffect
import com.jetsetslow.omniterm.ui.rememberSafeCoroutineScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * A screen's coroutines in a release build: one that fails is recorded in Crash history, and the
 * rest of the screen carries on. A plain `rememberCoroutineScope` with a handler is not enough:
 * the failure still cancels the composition's effect job, and the window stops updating.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SafeEffectsRobolectricTest {
    @get:Rule val rule = createComposeRule()
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val wasLoud = CrashGuard.loud

    @Before
    fun setUp() {
        CrashRecorder.install(context)
        CrashLog.clear(context)
        CrashGuard.loud = false
    }

    @After
    fun tearDown() {
        CrashGuard.loud = wasLoud
        CrashLog.clear(context)
    }

    @Test
    fun aFailingEffectIsRecordedAndTheScreenKeepsUpdating() {
        var count by mutableIntStateOf(0)
        var effectRuns = 0
        rule.setContent {
            SafeLaunchedEffect(Unit) { error("the effect failed") }
            SafeLaunchedEffect(count) { effectRuns++ }
            Text("count $count")
        }
        rule.waitForIdle()
        rule.runOnIdle { count = 1 }
        rule.onNodeWithText("count 1").assertExists()
        rule.runOnIdle { assertEquals("a later effect still runs on a new key", 2, effectRuns) }
        val entries = CrashLog.all(context)
        assertEquals(1, entries.size)
        assertEquals("java.lang.IllegalStateException: the effect failed", entries.single().headline)
        assertTrue(entries.single().report, entries.single().report.contains("(kept running: caught in Screen effect)"))
    }

    @Test
    fun aFailingTapIsRecordedAndTheScopeAndScreenKeepWorking() {
        var count by mutableIntStateOf(0)
        var effectRuns = 0
        lateinit var scope: CoroutineScope
        rule.setContent {
            scope = rememberSafeCoroutineScope("Test screen")
            SafeLaunchedEffect(count) { effectRuns++ }
            Text("count $count")
        }
        rule.runOnIdle { scope.launch { error("the tap's work failed") } }
        rule.waitForIdle()
        // The same scope still runs work, the screen still recomposes and its effects still run.
        rule.runOnIdle { scope.launch { count = 2 } }
        rule.onNodeWithText("count 2").assertExists()
        rule.runOnIdle { assertEquals(2, effectRuns) }
        val entries = CrashLog.all(context)
        assertEquals(1, entries.size)
        assertTrue(entries.single().report, entries.single().report.contains("(kept running: caught in Test screen)"))
    }
}
