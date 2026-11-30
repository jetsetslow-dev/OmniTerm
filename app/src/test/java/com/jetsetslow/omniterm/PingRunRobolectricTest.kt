package com.jetsetslow.omniterm

import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.CompositionLocalProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.jetsetslow.omniterm.data.tunnel.CurrentWifi
import com.jetsetslow.omniterm.ui.PingEnd
import com.jetsetslow.omniterm.ui.PingRun
import com.jetsetslow.omniterm.ui.PingStop
import com.jetsetslow.omniterm.ui.StopPingWhenLeft
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assume.assumeFalse
import org.junit.Before
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.concurrent.Executors

/**
 * An interactive ping from the phone (owner, 2026-11-23, item 2): it sends the count asked for, or
 * runs until stopped with 0, and stops, saying why, when the user taps Stop, leaves its screen,
 * sends OmniTerm to the background or the phone's network changes. Nothing is left running.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class PingRunRobolectricTest {
    @get:Rule val composeRule = createComposeRule()

    // A real main thread of its own, as the app's view model has: PingRun runs on Dispatchers.Main.
    private val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + main)
    private val engine = FakePingEngine()
    private val run = PingRun(scope) { engine }

    @Before
    fun realMain() {
        assumeFalse(
            "Robolectric native runtime is not available on Linux aarch64 hosts.",
            System.getProperty("os.name").equals("Linux", ignoreCase = true) &&
                System.getProperty("os.arch").equals("aarch64", ignoreCase = true),
        )
        Dispatchers.setMain(main)
    }

    @After
    fun tearDown() {
        scope.cancel()
        Dispatchers.resetMain()
        main.close()
        CurrentWifi.set(CurrentWifi.State())
    }

    private fun onMain(block: () -> Unit) = runBlocking { withContext(main) { block() } }

    private fun waitFor(condition: () -> Boolean) = runBlocking { waitWhileOnMain(main, 5_000) { !condition() } }

    @Test
    fun aCountSendsThatManyAndEnds() {
        onMain { run.start("192.0.2.5", 3) }
        waitFor { !run.running }
        assertEquals(PingEnd.Done, run.end)
        assertEquals(listOf("192.0.2.5" to 3), engine.asked)
        assertEquals(3, run.tally?.received)
        assertEquals(4, run.lines.size)
        assertTrue(run.lines[1], run.lines[1].startsWith("64 bytes from 192.0.2.5: icmp_seq=1"))
    }

    @Test
    fun zeroRunsUntilStopped() {
        onMain { run.start("192.0.2.5", 0) }
        waitFor { (run.tally?.received ?: 0) >= 5 }
        assertTrue("still going after five", run.running)
        onMain { run.stop() }
        waitFor { !run.running }
        assertEquals(PingEnd.Stopped(PingStop.User), run.end)
        assertEquals("nothing left running", 0, engine.running.get())
    }

    /** Home Wi-Fi to mobile data turns a tunnel host's direct ping into one it must never send. */
    @Test
    fun aNetworkChangeStopsIt() {
        CurrentWifi.set(CurrentWifi.State(onWifi = true, name = "Home"))
        onMain { run.start("192.0.2.5", 0) }
        waitFor { (run.tally?.received ?: 0) >= 1 }
        CurrentWifi.set(CurrentWifi.State(onWifi = false))
        waitFor { !run.running }
        assertEquals(PingEnd.Stopped(PingStop.NetworkChanged), run.end)
        assertEquals(0, engine.running.get())
    }

    @Test
    fun aRefusedPingSendsNothing() {
        onMain { run.start("192.0.2.5", 3) { "Ping through home-wg isn't available yet." } }
        waitFor { !run.running }
        assertEquals(listOf("Ping through home-wg isn't available yet."), run.lines)
        assertEquals(PingEnd.Failed, run.end)
        assertTrue("nothing was pinged", engine.asked.isEmpty())
    }

    @Test
    fun anOptionIsNeverPinged() {
        onMain { run.start("-f", 0) }
        assertEquals(listOf(PingRun.INVALID_TARGET), run.lines)
        assertTrue(engine.asked.isEmpty())
    }

    /** Leaving the screen stops its ping, and so does OmniTerm going to the background. */
    @Test
    fun leavingTheScreenOrTheAppStopsIt() {
        val owner = object : LifecycleOwner {
            val registry = LifecycleRegistry.createUnsafe(this).apply { currentState = Lifecycle.State.RESUMED }
            override val lifecycle: Lifecycle get() = registry
        }
        var onScreen by mutableStateOf(true)
        composeRule.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides owner) {
                if (onScreen) {
                    StopPingWhenLeft { why -> run.stop(why) }
                    Text("Ping")
                }
            }
        }
        onMain { run.start("192.0.2.5", 0) }
        waitFor { (run.tally?.received ?: 0) >= 1 }
        composeRule.runOnIdle { onScreen = false }
        composeRule.waitForIdle(); waitFor { !run.running }
        assertEquals(PingEnd.Stopped(PingStop.LeftScreen), run.end)
        assertEquals(0, engine.running.get())

        composeRule.runOnIdle { onScreen = true }
        onMain { run.start("192.0.2.5", 0) }
        waitFor { (run.tally?.received ?: 0) >= 1 }
        composeRule.runOnIdle { owner.registry.currentState = Lifecycle.State.CREATED }
        composeRule.waitForIdle(); waitFor { !run.running }
        assertEquals(PingEnd.Stopped(PingStop.Background), run.end)
        assertEquals(0, engine.running.get())
    }
}
