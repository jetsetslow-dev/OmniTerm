package com.jetsetslow.omniterm

import android.app.ActivityManager
import android.os.Build
import com.jetsetslow.omniterm.ui.AppLockAwayRecord
import com.jetsetslow.omniterm.ui.AppLockAwayStore
import com.jetsetslow.omniterm.ui.AppLockClock
import com.jetsetslow.omniterm.ui.AppLockGrace
import com.jetsetslow.omniterm.ui.AppLockGraceWindow
import com.jetsetslow.omniterm.ui.SystemPreviousExitReader
import com.jetsetslow.omniterm.ui.hashPinForStorage
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowActivityManager

/**
 * App Lock after the user closes OmniTerm (owner, 2026-11-22): a Back-twice exit or a swipe out of
 * Recents ends the unlocked window, so the next open asks again even inside it, whether or not
 * the process survived and whether or not the keep-alive service ran. An app switch, Home, a
 * rotation and Android closing the process keep the window as before.
 *
 * Runs on Android 7 (API 24), 10 (29) and 15 (35): the Activity callbacks the decision rests on,
 * and the exit reasons a new process reads, differ across that range. The clock and the record
 * store are injected; no real time passes.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [24, 29, 35])
class AppLockUserExitRobolectricTest {

    @get:Rule val keyStore = TestAndroidKeyStore()

    private class FakeClock(var now: Long = 3_600_000L) : AppLockClock {
        override fun elapsedRealtimeMs() = now
        override fun bootCount(): Int? = 12
    }

    private class MemoryStore : AppLockAwayStore {
        var record: AppLockAwayRecord? = null
        override fun read() = record
        override fun write(record: AppLockAwayRecord) { this.record = record }
        override fun clear() { record = null }
    }

    private val clock = FakeClock()
    private val store = MemoryStore()
    private lateinit var app: MainActivityHarness

    @Before
    fun setUp() {
        assumeFalse(
            "Robolectric native runtime is not available on Linux aarch64 hosts.",
            System.getProperty("os.name").equals("Linux", ignoreCase = true) &&
                System.getProperty("os.arch").equals("aarch64", ignoreCase = true),
        )
        AppLockGrace.replaceForTests(AppLockGraceWindow(clock, store, { error("same process") }, pid = 4242, installStamp = 5L))
        app = MainActivityHarness()
        app.setting("app_pin", hashPinForStorage("4826"))
        app.setting("app_lock_enabled", "true")
        app.setting("biometrics_enabled", "false")
        app.setting("app_lock_grace_ms", WINDOW_MS.toString())
    }

    @After
    fun tearDown() {
        if (::app.isInitialized) app.cleanUp()
        AppLockGrace.replaceForTests(null)
    }

    private fun unlockedScreen(): MainActivityHarness.Screen {
        val screen = app.openScreen()
        assertTrue("App Lock is on, so a first open asks", screen.model.isAppLocked)
        runBlocking { screen.model.biometricSuccessUnlock() }
        assertFalse(screen.model.isAppLocked)
        return screen
    }

    @Test
    fun aBackExitAsksAgainOnTheNextOpenInsideTheWindow() {
        unlockedScreen().exitByUser()
        assertNull("a user exit leaves no window on disk", store.record)
        clock.now += 60_000L
        assertTrue("reopened a minute after Back twice", app.openScreen().model.isAppLocked)
    }

    @Test
    fun aSwipeFromRecentsWhileTheServiceRunsAsksAgain() {
        // Recents first stops the screen (the window opens, as for any app switch); the swipe then
        // removes the task. With the keep-alive service running the process lives on, and the
        // service hears of the swipe even when Android dropped the screen beforehand.
        val screen = unlockedScreen()
        screen.leave()
        assertNotNull("leaving for Recents opens the window", store.record)
        screen.destroyedBySystem()
        Robolectric.buildService(SessionService::class.java).create().get().onTaskRemoved(null)
        assertNull("the swipe closes the window", store.record)
        clock.now += 60_000L
        assertTrue("reopened a minute after the swipe", app.openScreen().model.isAppLocked)
    }

    @Test
    fun anAppSwitchKeepsTheWindow() {
        val screen = unlockedScreen()
        screen.leave()
        assertNotNull("leaving for another app opens the window", store.record)
        clock.now += 60_000L
        screen.comeBack()
        assertFalse("back a minute later, inside the window", screen.model.isAppLocked)

        // The same again, but Android drops the stopped screen while the process stays: the next
        // screen takes the window over.
        screen.leave()
        screen.destroyedBySystem()
        clock.now += 60_000L
        assertFalse("a rebuilt screen inside the window", app.openScreen().model.isAppLocked)
    }

    /**
     * With "Immediately", any time away locks, so a rotation counted as leaving would lock the
     * rebuilt screen, and one counted as a user exit would too.
     */
    @Test
    fun aRotationNeitherOpensNorClosesTheWindow() {
        app.setting("app_lock_grace_ms", "0")
        val screen = unlockedScreen()
        val rotated = screen.rotate()
        assertFalse("a rotation is not leaving or closing the app", rotated.model.isAppLocked)
        assertTrue("the ViewModel survives the rotation", rotated.model === screen.model)
        assertNull(store.record)
    }

    /**
     * A new process reads how the last one ended. Android 11 and later say: a swipe out of Recents
     * (or `am kill`) is USER_REQUESTED and locks; a `kill -9` or the low-memory killer is the system
     * and keeps the window. Android 10 and older keep no exit reasons, so every new process locks.
     * Robolectric keeps no start records, so Android 15's "was this start after a force stop" is
     * unknown here; AppLockGraceTest covers each answer to it.
     */
    @Test
    fun aNewProcessAfterASwipeLocksAndAfterASystemKillKeepsTheWindow() {
        for ((reason, label) in listOf(USER_REQUESTED to "a swipe out of Recents", SIGNALED to "kill -9")) {
            val previousPid = 900 + reason
            store.record = AppLockAwayRecord(bootCount = 12, leftAtMs = clock.now, pid = previousPid, installStamp = 5L)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) recordExit(previousPid, reason)
            val newProcess = AppLockGraceWindow(clock, store, SystemPreviousExitReader(app.application), pid = 5000 + reason, installStamp = 5L)
            val unlocked = newProcess.startsUnlocked(timeoutMs = WINDOW_MS, lockEnabled = true, hasPin = true, nowMs = clock.now + 60_000L)
            val expected = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && reason == SIGNALED
            assertEquals("$label on API ${Build.VERSION.SDK_INT}", expected, unlocked)
        }
    }

    /** What Android 11 and later keep about how process [pid] ended. */
    private fun recordExit(pid: Int, reason: Int) {
        val am = app.application.getSystemService(ActivityManager::class.java)
        shadowOf(am).addApplicationExitInfo(
            ShadowActivityManager.ApplicationExitInfoBuilder.newBuilder()
                .setProcessName(app.application.packageName)
                .setPid(pid)
                .setReason(reason)
                .build(),
        )
    }

    private companion object {
        const val WINDOW_MS = 60 * 60_000L

        // ApplicationExitInfo's constants exist from Android 11 only; AppLockGraceTest checks these.
        const val SIGNALED = 2
        const val USER_REQUESTED = 10
    }
}
