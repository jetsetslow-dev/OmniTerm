package com.jetsetslow.omniterm

import android.app.Application
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppPinRead
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.AppSettingEntity
import com.jetsetslow.omniterm.ui.AppLockAwayRecord
import com.jetsetslow.omniterm.ui.AppLockAwayStore
import com.jetsetslow.omniterm.ui.AppLockClock
import com.jetsetslow.omniterm.ui.AppLockGrace
import com.jetsetslow.omniterm.ui.AppLockGraceWindow
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.PIN_LOCKOUT_BOOT_KEY
import com.jetsetslow.omniterm.ui.PIN_LOCKOUT_ELAPSED_KEY
import com.jetsetslow.omniterm.ui.PIN_LOCKOUT_MS
import com.jetsetslow.omniterm.ui.PIN_MAX_ATTEMPTS
import com.jetsetslow.omniterm.ui.PreviousExit
import com.jetsetslow.omniterm.ui.hashPinForStorage
import com.jetsetslow.omniterm.ui.isPinLockoutActive
import com.jetsetslow.omniterm.ui.pinLockoutAfterFailure
import com.jetsetslow.omniterm.ui.verifyStoredPin
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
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
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.Executors

/**
 * The PIN fixes: changing a PIN needs the current one, the lockout runs on elapsed time (a wall
 * clock rollback cannot shorten it), throttle writes go through the settings overlay, and an
 * undecryptable stored PIN fails closed. The elapsed clock is the fake injected through
 * [AppLockGrace] — the same seam AppLockWindowRobolectricTest uses — so no device time passes and
 * the wall clock (untouched, real) cannot leak into the deadline.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class AppLockPinFixesRobolectricTest {

    @get:Rule val keyStore = TestAndroidKeyStore()

    private class FakeClock(var now: Long = 3_600_000L, var boot: Int? = 12) : AppLockClock {
        override fun elapsedRealtimeMs() = now
        override fun bootCount(): Int? = boot
    }

    private class MemoryStore : AppLockAwayStore {
        var record: AppLockAwayRecord? = null
        override fun read() = record
        override fun write(record: AppLockAwayRecord) { this.record = record }
        override fun clear() { record = null }
    }

    private val clock = FakeClock()
    private val store = MemoryStore()
    private lateinit var main: CoroutineDispatcher

    @Before
    fun skipOnAarch64() {
        assumeFalse(
            "Robolectric native runtime is not available on Linux aarch64 hosts.",
            System.getProperty("os.name").equals("Linux", ignoreCase = true) &&
                System.getProperty("os.arch").equals("aarch64", ignoreCase = true),
        )
        AppLockGrace.replaceForTests(
            AppLockGraceWindow(clock, store, { PreviousExit.CLOSED_BY_SYSTEM }, pid = 1000, installStamp = 5L),
        )
    }

    @After
    fun restoreWindow() {
        AppLockGrace.replaceForTests(null)
    }

    private val settingKeys = listOf(
        "app_pin", "app_lock_enabled", "biometrics_enabled", "app_lock_grace_ms",
        "pin_failed_attempts", "pin_locked_until", PIN_LOCKOUT_ELAPSED_KEY, PIN_LOCKOUT_BOOT_KEY,
        "metrics_retention",
    )

    /** A ViewModel over a database holding [storedPin] (a [hashPinForStorage] value), or none. */
    private inner class Harness(val repository: AppRepository, val store2: ViewModelStore) {
        suspend fun open(): AppViewModel {
            val application = ApplicationProvider.getApplicationContext<Application>()
            lateinit var model: AppViewModel
            withContext(main) {
                model = AppViewModel(application)
                store2.put("vm", model)
            }
            waitWhileOnMain(main, 10_000) { !model.securitySettingsLoaded }
            return model
        }
    }

    private fun withLock(storedPin: String?, block: suspend (Harness) -> Unit) = runBlocking {
        val executor = Executors.newSingleThreadExecutor()
        main = executor.asCoroutineDispatcher()
        Dispatchers.setMain(main)
        val viewModels = ViewModelStore()
        val application = ApplicationProvider.getApplicationContext<Application>()
        val repository = AppRepository(AppDatabase.getDatabase(application))
        try {
            for (key in settingKeys) repository.deleteSetting(key)
            if (storedPin != null) {
                repository.insertSetting("app_pin", storedPin)
                repository.insertSetting("app_lock_enabled", "true")
                repository.insertSetting("biometrics_enabled", "false")
            }
            block(Harness(repository, viewModels))
        } finally {
            try {
                clearViewModelsAndAwaitTerminalJobs(viewModels, main)
            } finally {
                for (key in settingKeys) repository.deleteSetting(key)
                Dispatchers.resetMain()
                executor.shutdown()
            }
        }
    }

    @Test
    fun changePinRequiresCurrentPin() = withLock(hashPinForStorage("4826")) { harness ->
        val repository = harness.repository
        val vm = harness.open()
        assertTrue(vm.verifyPin("4826"))
        val storedBefore = repository.getSetting("app_pin")

        // Wrong current PIN: refused inline, stored PIN untouched.
        val refused = withContext(main) { vm.savePinConfiguration("9374", currentPin = "0000") }
        assertNotNull("a wrong current PIN must be refused", refused)
        assertTrue("the old PIN still verifies", vm.verifyPin("4826"))
        assertFalse(vm.verifyPin("9374"))
        assertEquals(storedBefore, repository.getSetting("app_pin"))

        // No current PIN at all is refused the same way.
        val noCurrent = withContext(main) { vm.savePinConfiguration("9374") }
        assertNotNull(noCurrent)
        assertTrue(vm.verifyPin("4826"))

        // Correct current PIN: the new PIN is stored and verifies.
        val saved = withContext(main) { vm.savePinConfiguration("9374", currentPin = "4826") }
        assertNull(saved)
        assertTrue(vm.verifyPin("9374"))
        assertFalse(vm.verifyPin("4826"))
        withTimeout(5_000) {
            while (!verifyStoredPin(repository.getSetting("app_pin"), "9374")) delay(20)
        }
    }

    @Test
    fun firstPinNeedsNoCurrentPin() = withLock(null) { harness ->
        val vm = harness.open()
        val saved = withContext(main) { vm.savePinConfiguration("4826") }
        assertNull("setting the first PIN keeps the plain flow", saved)
        assertTrue(vm.verifyPin("4826"))
        assertTrue(vm.isAppLockEnabled)
    }

    @Test
    fun lockoutNotBypassedByWallClockRollback() = withLock(hashPinForStorage("4826")) { harness ->
        val repository = harness.repository
        // The policy in elapsed terms: the deadline is elapsedNow + 30s in this boot, whatever the
        // wall clock does (it is not an input), and it lapses only with real elapsed time.
        val lockout = pinLockoutAfterFailure(PIN_MAX_ATTEMPTS, clock.now, clock.boot)
        assertTrue(isPinLockoutActive(lockout, clock.now + PIN_LOCKOUT_MS - 1, clock.boot))
        assertFalse(isPinLockoutActive(lockout, clock.now + PIN_LOCKOUT_MS, clock.boot))
        assertFalse("another boot cannot recompute it", isPinLockoutActive(lockout, clock.now, clock.boot?.plus(1)))

        val vm = harness.open()
        val deadlineElapsed = clock.now + PIN_LOCKOUT_MS
        repeat(PIN_MAX_ATTEMPTS) {
            val error = withContext(main) { vm.verifyPinForSensitiveAction("0000") }
            assertNotNull(error)
        }
        // Persisted in elapsed terms with its boot; the legacy wall key is cleared.
        withTimeout(5_000) {
            while (repository.getSetting(PIN_LOCKOUT_ELAPSED_KEY) != deadlineElapsed.toString()) delay(20)
        }
        assertEquals(clock.boot.toString(), repository.getSetting(PIN_LOCKOUT_BOOT_KEY))
        assertEquals("0", repository.getSetting("pin_locked_until"))

        // Even the correct PIN is refused while the elapsed deadline holds...
        val refused = withContext(main) { vm.verifyPinForSensitiveAction("4826") }
        assertEquals("Too many attempts — wait a moment", refused)
        clock.now += PIN_LOCKOUT_MS - 1
        val stillRefused = withContext(main) { vm.verifyPinForSensitiveAction("4826") }
        assertEquals("Too many attempts — wait a moment", stillRefused)
        // ...and accepted once real elapsed time passes it. The wall clock never moved.
        clock.now += 1
        val accepted = withContext(main) { vm.verifyPinForSensitiveAction("4826") }
        assertNull(accepted)
    }

    @Test
    fun pinThrottleSurvivesViaSaveSettingPath() = withLock(hashPinForStorage("4826")) { harness ->
        val repository = harness.repository
        val vm = harness.open()
        repeat(3) {
            withContext(main) { vm.verifyPinForSensitiveAction("0000") }
        }
        withTimeout(5_000) {
            while (repository.getSetting("pin_failed_attempts") != "3") delay(20)
        }
        // A neighbouring setting written straight to the database (the stale-list shape the
        // SettingWrites overlay guards against) must not resurrect the old count.
        repository.insertSetting("metrics_retention", "9")
        delay(300)
        val fourth = withContext(main) { vm.verifyPinForSensitiveAction("0000") }
        assertEquals("Incorrect PIN", fourth)
        val fifth = withContext(main) { vm.verifyPinForSensitiveAction("0000") }
        assertEquals("Too many attempts — wait 30 seconds", fifth)
        withTimeout(5_000) {
            while (repository.getSetting("pin_failed_attempts") != PIN_MAX_ATTEMPTS.toString()) delay(20)
        }
    }

    @Test
    fun undecryptablePinFailsClosedAndCanBeReset() = withLock(hashPinForStorage("4826")) { harness ->
        val repository = harness.repository
        // Simulate the lost Keystore key: the row stays, its ciphertext no longer decrypts.
        val db = AppDatabase.getDatabase(ApplicationProvider.getApplicationContext<Application>())
        db.appSettingDao().insertSetting(AppSettingEntity("app_pin", "enc:v1:AAAAcorruptAAAA"))
        assertEquals(AppPinRead.Unreadable, repository.readAppPin())

        val vm = harness.open()
        assertTrue("App Lock stays on", vm.isAppLockEnabled)
        assertTrue(vm.pinStorageUnreadable)
        assertTrue("the lock screen is up", vm.isAppLocked)

        // The ordinary change-PIN path refuses while unreadable; only the reset replaces it.
        val refused = withContext(main) { vm.savePinConfiguration("1111") }
        assertNotNull(refused)

        val reset = withContext(main) { vm.replaceUnreadablePin("9374") }
        assertTrue(reset)
        assertFalse(vm.pinStorageUnreadable)
        assertFalse("the reset opens the app", vm.isAppLocked)
        assertTrue(vm.verifyPin("9374"))
        // And the reset is not a second change-PIN door once a readable PIN exists again.
        assertFalse(withContext(main) { vm.replaceUnreadablePin("2222") })
        assertTrue(vm.verifyPin("9374"))
    }
}
