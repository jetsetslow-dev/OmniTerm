package com.jetsetslow.omniterm

import android.app.Application
import android.content.Intent
import android.os.Looper
import android.os.PowerManager
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowPowerManager
import java.time.Duration

/**
 * The session wake lock follows the "Keep the CPU awake for sessions" setting (off by default):
 * off never takes it, and while on it is released after the idle window with the screen off and
 * no output, then taken again when output arrives.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SessionWakeLockRobolectricTest {
    private val application = ApplicationProvider.getApplicationContext<Application>()
    private val power = application.getSystemService(PowerManager::class.java)

    @Before
    fun setUp() {
        ShadowPowerManager.clearWakeLocks()
        shadowOf(power).setIsInteractive(true)
        SessionService.keepAwakeEnabled = false
        SessionService.noteSessionOutput()
    }

    @After
    fun tearDown() {
        SessionService.keepAwakeEnabled = false
        ShadowPowerManager.clearWakeLocks()
    }

    @Test
    fun theSettingDefaultsFromTheOneConstant() {
        assertFalse("off by default", SessionService.KEEP_AWAKE_DEFAULT)
        assertFalse("never set", keepAwakeSetting(null))
        assertTrue(keepAwakeSetting("true"))
        assertFalse(keepAwakeSetting("false"))
    }

    @Test
    fun offNeverTakesTheWakeLock() {
        SessionService.keepAwakeEnabled = false
        withService {
            it.onStartCommand(update(), 0, 1)
            assertFalse("the CPU is not held awake", held())
        }
    }

    /** Output arrives with every terminal frame (up to 60 a second): with the setting off it queues no work. */
    @Test
    fun offOutputQueuesNoWakeLockWork() {
        SessionService.keepAwakeEnabled = false
        withService {
            it.onStartCommand(update(), 0, 1)
            val main = shadowOf(Looper.getMainLooper())
            main.idle()
            repeat(60) { SessionService.noteSessionOutput() }
            assertTrue("nothing posted to the main thread", main.isIdle)
            assertFalse("the CPU is not held awake", held())
        }
    }

    @Test
    fun onTakesTheWakeLock() {
        SessionService.keepAwakeEnabled = true
        withService {
            it.onStartCommand(update(), 0, 1)
            assertTrue("the CPU is held awake", held())
        }
    }

    @Test
    fun anIdleSessionReleasesTheWakeLockAndOutputTakesItBack() {
        SessionService.keepAwakeEnabled = true
        shadowOf(power).setIsInteractive(false)
        val controller = Robolectric.buildService(SessionService::class.java).create()
        try {
            controller.get().onStartCommand(update(), 0, 1)
            assertTrue("screen off, but the session just produced output", held())

            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMinutes(16))
            assertFalse("no output for longer than the idle window", held())

            SessionService.noteSessionOutput()
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMinutes(1))
            assertTrue("output takes it back", held())
        } finally {
            controller.destroy()
        }
    }

    private fun held(): Boolean = ShadowPowerManager.getLatestWakeLock()?.isHeld ?: false

    private fun update(): Intent = Intent(application, SessionService::class.java)
        .setAction(SessionService.ACTION_UPDATE_SESSIONS)
        .putStringArrayListExtra(SessionService.EXTRA_SESSIONS, arrayListOf("e2e-session\nE2E host"))

    private fun withService(block: (SessionService) -> Unit) {
        val controller = Robolectric.buildService(SessionService::class.java).create()
        try {
            block(controller.get())
        } finally {
            controller.destroy()
        }
    }
}
