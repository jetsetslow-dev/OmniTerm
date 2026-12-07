package com.jetsetslow.omniterm

import android.app.ActivityManager
import android.content.Context
import android.os.SystemClock
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Test

/**
 * The background-session service is started with startForegroundService, and Android ends the
 * whole app ("Context.startForegroundService() did not then call Service.startForeground()", which
 * nothing in the app can catch) when such a service stops before it calls startForeground. Two ways
 * did that: an update that lists no sessions (the service stopped at once), and a stop that came
 * before the service had taken its start (a session that connected and dropped at once).
 *
 * A crash ends this test's process too, so the instrumentation run fails rather than passes.
 */
class SessionServiceStopTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext
    private lateinit var screen: ActivityScenario<MainActivity>

    @Before
    fun setUp() {
        TestNotifications.allow()
        // In the foreground, as when the app sends these: Android refuses a foreground service
        // start from the background, which would hide the problem.
        screen = ActivityScenario.launch(MainActivity::class.java)
    }

    @After
    fun tearDown() {
        SessionService.stop(context)
        waitUntilStopped()
        screen.close()
    }

    @Test
    fun anUpdateListingNoSessionsStopsTheServiceAndTheAppKeepsRunning() {
        instrumentation.runOnMainSync { SessionService.update(context, arrayListOf()) }
        // Android ends the app a moment after the service stops without startForeground.
        SystemClock.sleep(CRASH_WINDOW_MS)
        assertFalse("the service is still running", running())
    }

    @Test
    fun aStopRightAfterAStartStopsTheServiceAndTheAppKeepsRunning() {
        instrumentation.runOnMainSync {
            SessionService.update(context, arrayListOf("e2e-session\nE2E host"))
            SessionService.stop(context)
        }
        SystemClock.sleep(CRASH_WINDOW_MS)
        assertFalse("the service is still running", running())
    }

    @Suppress("DEPRECATION") // getRunningServices still lists the app's own services.
    private fun running(): Boolean = context.getSystemService(ActivityManager::class.java)
        .getRunningServices(Int.MAX_VALUE)
        .any { it.service.className == SessionService::class.java.name && it.service.packageName == context.packageName }

    private fun waitUntilStopped() {
        val until = SystemClock.uptimeMillis() + 5_000
        while (running() && SystemClock.uptimeMillis() < until) SystemClock.sleep(100)
    }

    private companion object {
        const val CRASH_WINDOW_MS = 3_000L
    }
}
