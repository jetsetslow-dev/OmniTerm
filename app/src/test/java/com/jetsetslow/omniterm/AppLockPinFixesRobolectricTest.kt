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
import com.jetsetslow.omniterm.ui.BackupSelection
import com.jetsetslow.omniterm.ui.PIN_LOCKOUT_BOOT_KEY
import com.jetsetslow.omniterm.ui.PIN_LOCKOUT_ELAPSED_KEY
import com.jetsetslow.omniterm.ui.PIN_LOCKOUT_MS
import com.jetsetslow.omniterm.ui.PIN_MAX_ATTEMPTS
import com.jetsetslow.omniterm.ui.PreviousExit
import com.jetsetslow.omniterm.ui.UNREADABLE_PIN_MESSAGE
import com.jetsetslow.omniterm.ui.hashPinForStorage
import com.jetsetslow.omniterm.ui.isPinLockoutActive
import com.jetsetslow.omniterm.ui.pinLockoutAfterFailure
import com.jetsetslow.omniterm.ui.verifyStoredPin
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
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
import org.json.JSONObject
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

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
        assertFalse("another boot, up longer than the wait", isPinLockoutActive(lockout, clock.now, clock.boot?.plus(1)))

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
        assertEquals("Too many attempts — wait 30 seconds", refused)
        clock.now += PIN_LOCKOUT_MS - 1
        val stillRefused = withContext(main) { vm.verifyPinForSensitiveAction("4826") }
        assertEquals("Too many attempts — wait 1 second", stillRefused)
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
        assertEquals("Incorrect PIN", withContext(main) { vm.verifyPinForSensitiveAction("0000") })
        withTimeout(5_000) {
            while (repository.getSetting("pin_failed_attempts") != "4") delay(20)
        }
        // Hold the locking failure's first throttle insert at the persist gate: the count and
        // its lockout are recorded in memory and registered in the overlay, while every stored
        // row still shows the fourth failure. A neighbouring setting written straight to the
        // database then makes the collector apply that stale list in this window; wait until
        // it has applied it (the retention day it carries), then let the persist land.
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val gateUsed = AtomicBoolean(false)
        vm.settingPersistGate = { key ->
            if (key == "pin_failed_attempts" && gateUsed.compareAndSet(false, true)) {
                entered.complete(Unit)
                release.await()
            }
        }
        val fifth = CoroutineScope(main).async { vm.verifyPinForSensitiveAction("0000") }
        withTimeout(10_000) { entered.await() }
        repository.insertSetting("metrics_retention", "9")
        waitWhileOnMain(main, 10_000) { vm.metricsRetentionDays != 9 }
        // The stale list has been applied: the overlay must still hold the armed lockout.
        assertTrue("the stale list must not lapse the lockout", withContext(main) { vm.pinThrottledForTest })
        release.complete(Unit)
        assertEquals("Too many attempts — wait 30 seconds", withTimeout(10_000) { fifth.await() })
        withTimeout(5_000) {
            while (repository.getSetting("pin_failed_attempts") != PIN_MAX_ATTEMPTS.toString()) delay(20)
        }
        // And the lockout the stale list lacked is still in memory: the next attempt is
        // refused before it can count another failure, which would lock for a minute.
        assertEquals(
            "Too many attempts — wait 30 seconds",
            withContext(main) { vm.verifyPinForSensitiveAction("0000") },
        )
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

    @Test
    fun lockoutDeadlineLapsesWhenEitherBootCountIsNull() {
        val deadline = clock.now + PIN_LOCKOUT_MS
        val stored = pinLockoutAfterFailure(PIN_MAX_ATTEMPTS, clock.now, clock.boot)
        val storedNullBoot = pinLockoutAfterFailure(PIN_MAX_ATTEMPTS, clock.now, null)
        // Both present and matching: holds until the deadline, then lapses.
        assertTrue(isPinLockoutActive(stored, deadline - 1, clock.boot))
        assertFalse(isPinLockoutActive(stored, deadline, clock.boot))
        // Either side null: lapses at once (the count still stands), even both null — plain
        // equality used to call null == null "the same boot" and hold the deadline.
        assertFalse("now side null lapses", isPinLockoutActive(stored, clock.now, null))
        assertFalse("stored side null lapses", isPinLockoutActive(storedNullBoot, clock.now, clock.boot))
        assertFalse("both null lapses", isPinLockoutActive(storedNullBoot, clock.now, null))
    }

    @Test
    fun restartingThePhoneStartsTheWaitAgain() {
        val stored = pinLockoutAfterFailure(PIN_MAX_ATTEMPTS + 2, clock.now, clock.boot)
        val nextBoot = clock.boot?.plus(1)
        assertTrue("just restarted", isPinLockoutActive(stored, 40_000L, nextBoot))
        assertTrue(isPinLockoutActive(stored, 5 * 60_000L - 1, nextBoot))
        assertFalse("over once the phone has been up that long", isPinLockoutActive(stored, 5 * 60_000L, nextBoot))
    }

    @Test
    fun eachFurtherWrongPinWaitsLongerAndARestartOfTheAppOrPhoneDoesNotShortenIt() = withLock(hashPinForStorage("4826")) { harness ->
        val repository = harness.repository
        val vm = harness.open()
        repeat(PIN_MAX_ATTEMPTS - 1) {
            assertEquals("Incorrect PIN", withContext(main) { vm.verifyPinForSensitiveAction("0000") })
        }
        val waits = listOf("30 seconds", "1 minute", "5 minutes", "15 minutes", "30 minutes", "60 minutes", "60 minutes")
        waits.forEachIndexed { index, wait ->
            assertEquals("Too many attempts — wait $wait", withContext(main) { vm.verifyPinForSensitiveAction("0000") })
            if (index < waits.lastIndex) clock.now += 60 * 60_000L
        }
        assertEquals((PIN_MAX_ATTEMPTS + waits.lastIndex).toString(), repository.getSetting("pin_failed_attempts"))

        // The phone restarts: its clock starts at zero, in another boot. The app starts with it.
        clock.boot = clock.boot?.plus(1)
        clock.now = 60_000L
        val store = ViewModelStore()
        val application = ApplicationProvider.getApplicationContext<Application>()
        try {
            val restarted = withContext(main) { AppViewModel(application).also { store.put("restarted", it) } }
            waitWhileOnMain(main, 10_000) { !restarted.securitySettingsLoaded }
            assertEquals(
                "Too many attempts — wait 59 minutes",
                withContext(main) { restarted.verifyPinForSensitiveAction("4826") },
            )
            clock.now = 60 * 60_000L
            assertNull(withContext(main) { restarted.verifyPinForSensitiveAction("4826") })
        } finally {
            clearViewModelsAndAwaitTerminalJobs(store, main)
        }
    }

    @Test
    fun fifthFailureIsDurableBeforeTheVerifyReturnsAndSurvivesARestart() = withLock(hashPinForStorage("4826")) { harness ->
        val repository = harness.repository
        val vm = harness.open()
        repeat(PIN_MAX_ATTEMPTS) {
            withContext(main) { vm.verifyPinForSensitiveAction("0000") }
        }
        // No polling: the failure path awaits its writes, so the count and lockout are in the
        // database the moment the fifth verify returns — a kill here loses nothing.
        assertEquals(PIN_MAX_ATTEMPTS.toString(), repository.getSetting("pin_failed_attempts"))
        assertEquals((clock.now + PIN_LOCKOUT_MS).toString(), repository.getSetting(PIN_LOCKOUT_ELAPSED_KEY))
        assertEquals(clock.boot.toString(), repository.getSetting(PIN_LOCKOUT_BOOT_KEY))

        // A fresh ViewModel over the same database (the restart) is still throttled.
        val store2 = ViewModelStore()
        val application = ApplicationProvider.getApplicationContext<Application>()
        try {
            val restarted = withContext(main) { AppViewModel(application).also { store2.put("vm2", it) } }
            waitWhileOnMain(main, 10_000) { !restarted.securitySettingsLoaded }
            val refused = withContext(main) { restarted.verifyPinForSensitiveAction("4826") }
            assertEquals("Too many attempts — wait 30 seconds", refused)
        } finally {
            runBlocking { clearViewModelsAndAwaitTerminalJobs(store2, main) }
        }
    }

    @Test
    fun biometricSuccessResetsTheThrottle() = withLock(hashPinForStorage("4826")) { harness ->
        val repository = harness.repository
        val vm = harness.open()
        repeat(3) { withContext(main) { vm.verifyPinForSensitiveAction("0000") } }
        withContext(main) { vm.biometricSuccessUnlock() }
        // The count is cleared in memory at once and persisted: the correct PIN verifies, and
        // two more failures after it do not reach the lockout the old count would have armed.
        val accepted = withContext(main) { vm.verifyPinForSensitiveAction("4826") }
        assertNull(accepted)
        withTimeout(5_000) {
            while (repository.getSetting("pin_failed_attempts")?.toIntOrNull()?.let { it > 2 } == true) delay(20)
        }
        assertNotNull(withContext(main) { vm.verifyPinForSensitiveAction("0000") })
        val second = withContext(main) { vm.verifyPinForSensitiveAction("0000") }
        assertEquals("Incorrect PIN", second)
    }

    /**
     * Engaging a restored lock over an unreadable stored PIN: the readable restored PIN
     * clears the unreadable classification (so it verifies), biometrics reseats from this
     * phone's stored preference, and the throttle reseats from this phone's stored count —
     * none of which the settings collector had applied yet when the lock engaged.
     */
    @Test
    fun aRestoredLockClearsUnreadableAndReseatsBiometricsAndThrottle() = withLock(hashPinForStorage("4826")) { harness ->
        val repository = harness.repository
        corruptStoredPin()
        repository.insertSetting("biometrics_enabled", "true")
        val vm = harness.open()
        assertTrue(vm.pinStorageUnreadable)
        assertFalse("biometrics stay off while the PIN is unreadable", vm.useBiometrics)

        // The list the collector has applied before the restore commits (the retention day
        // proves it was applied): biometrics off and no stored count, so a reseat from this
        // list supplies neither of what the restore commits below.
        repository.insertSetting("biometrics_enabled", "false")
        repository.insertSetting("metrics_retention", "11")
        waitWhileOnMain(main, 10_000) { vm.metricsRetentionDays != 11 }

        val restoredPin = hashPinForStorage("2468")
        withContext(main) {
            // The restore's committed rows, then the lock engaged, in one main turn: no
            // settings emission is applied in between. Biometrics is asserted on that turn
            // too, since the collector's next emission would heal it right after and hide a
            // reseat from the stale list.
            runBlocking {
                repository.insertSetting("app_pin", restoredPin)
                repository.insertSetting("biometrics_enabled", "true")
                repository.insertSetting("pin_failed_attempts", "2")
            }
            vm.applyRestoredLock(
                mapOf(
                    "app_pin" to restoredPin,
                    "app_lock_enabled" to "true",
                ),
            )
            assertFalse("the readable restored PIN clears the unreadable flag", vm.pinStorageUnreadable)
            assertTrue("biometrics reseat from this phone's preference", vm.useBiometrics)
        }
        assertTrue(vm.isAppLocked)
        assertTrue("and the restored PIN verifies", vm.verifyPin("2468"))

        // The throttle reseated to the stored 2: one more wrong attempt records 3, not 1.
        val refused = withContext(main) { vm.verifyPinForSensitiveAction("0000") }
        assertEquals("Incorrect PIN", refused)
        assertEquals("3", repository.getSetting("pin_failed_attempts"))
    }

    /**
     * U3-1: a restore carrying a different App Lock PIN must not replace this phone's PIN
     * unless App Lock was authenticated first (the same check as changing the PIN). Without
     * that check the whole restore is refused and rolls back; with it, the backup's PIN
     * takes over exactly as a restore always has.
     */
    @Test
    fun restoreCarryingADifferentPinDoesNotReplaceTheLocalPinWithoutAppLockCheck() = withLock(hashPinForStorage("1111")) { harness ->
        val repository = harness.repository
        val vm = harness.open()
        assertTrue(vm.hasUsablePin)
        assertTrue("the local PIN verifies before the restore", vm.verifyPin("1111"))
        repository.insertSetting("term_session_scope", "host")
        val backup = JSONObject()
            .put("format", "omniterm-backup").put("schema", 5)
            .put(
                "settings", JSONObject()
                    .put("app_pin", hashPinForStorage("2222")).put("app_lock_enabled", "true")
                    .put("term_session_scope", "all"),
            )
            .toString()
        val selection = BackupSelection.NONE.copy(settings = true)

        val refused = CompletableDeferred<Pair<Boolean, String>>()
        withContext(main) {
            vm.restoreEncryptedBackup(backup, "", selection) { ok, message -> refused.complete(ok to message) }
        }
        val (refusedOk, refusedMessage) = withTimeout(20_000) { refused.await() }
        waitWhileOnMain(main) { vm.backupRestoreRunning }
        assertEquals(appString(R.string.backup_restore_replaces_pin), refusedMessage)
        assertFalse("a restore replacing the local PIN without App Lock must be refused: $refusedMessage", refusedOk)
        assertTrue("the local PIN still verifies", vm.verifyPin("1111"))
        assertFalse("the backup's PIN was not installed", vm.verifyPin("2222"))
        assertEquals("nothing from the refused restore was applied", "host", repository.getSetting("term_session_scope"))

        val accepted = CompletableDeferred<Pair<Boolean, String>>()
        withContext(main) {
            vm.restoreEncryptedBackup(backup, "", selection, sensitiveActionAuthenticated = true) { ok, message ->
                accepted.complete(ok to message)
            }
        }
        val (acceptedOk, acceptedMessage) = withTimeout(20_000) { accepted.await() }
        waitWhileOnMain(main) { vm.backupRestoreRunning }
        assertTrue(acceptedMessage, acceptedOk)
        assertTrue("after App Lock authentication the backup's PIN takes over", vm.verifyPin("2222"))
        assertEquals("all", repository.getSetting("term_session_scope"))
    }

    /**
     * U3-1: an unreadable stored PIN has no usable PIN to check, but the backup's PIN must not
     * quietly take the lock over — the device-lock check stands in for the PIN check here.
     */
    @Test
    fun unreadableStoredPinRestoreIsRefusedWithoutTheDeviceCheck() = withLock(hashPinForStorage("4826")) { harness ->
        corruptStoredPin()
        assertEquals(AppPinRead.Unreadable, harness.repository.readAppPin())
        val vm = harness.open()
        withContext(main) { vm.isAppLocked = false }
        val backup = JSONObject()
            .put("format", "omniterm-backup").put("schema", 5)
            .put(
                "settings", JSONObject()
                    .put("app_pin", hashPinForStorage("2222")).put("app_lock_enabled", "true"),
            )
            .toString()
        val selection = BackupSelection.NONE.copy(settings = true)

        val refused = CompletableDeferred<Pair<Boolean, String>>()
        withContext(main) {
            vm.restoreEncryptedBackup(backup, "", selection) { ok, message -> refused.complete(ok to message) }
        }
        val (refusedOk, refusedMessage) = withTimeout(20_000) { refused.await() }
        waitWhileOnMain(main) { vm.backupRestoreRunning }
        assertFalse("a restore replacing an unreadable PIN must be refused: $refusedMessage", refusedOk)
        assertTrue("the unreadable PIN is still unreadable", vm.pinStorageUnreadable)
        assertFalse("the backup's PIN was not installed", vm.verifyPin("2222"))

        val accepted = CompletableDeferred<Pair<Boolean, String>>()
        withContext(main) {
            vm.restoreEncryptedBackup(backup, "", selection, sensitiveActionAuthenticated = true) { ok, message ->
                accepted.complete(ok to message)
            }
        }
        val (acceptedOk, acceptedMessage) = withTimeout(20_000) { accepted.await() }
        waitWhileOnMain(main) { vm.backupRestoreRunning }
        assertTrue(acceptedMessage, acceptedOk)
        assertTrue("after the device check the backup's PIN takes over", vm.verifyPin("2222"))
    }

    /**
     * Backup export: while App Lock is on, exporting (which writes keys and passwords to a
     * file) asks for App Lock / the device lock first. An unauthenticated export writes
     * nothing; an authenticated one writes as before.
     */
    @Test
    fun exportWhileAppLockIsOnDoesNotWriteWithoutAuthentication() = withLock(hashPinForStorage("1111")) { harness ->
        val repository = harness.repository
        val vm = harness.open()
        assertTrue(vm.isAppLockEnabled)
        val application = ApplicationProvider.getApplicationContext<Application>()
        val uri = android.net.Uri.parse("content://backup-fixture/export-lock-${System.nanoTime()}.json")
        val bytes = ByteArrayOutputStream()
        shadowOf(application.contentResolver).registerOutputStream(uri, bytes)

        val refused = CompletableDeferred<Pair<Boolean, String>>()
        withContext(main) {
            vm.exportBackup(uri, "backup-export-fixture-passphrase", application, BackupSelection()) { ok, message ->
                refused.complete(ok to message)
            }
        }
        val (refusedOk, refusedMessage) = withTimeout(20_000) { refused.await() }
        waitWhileOnMain(main) { vm.backupExportRunning }
        assertEquals(appString(R.string.backup_export_needs_app_lock), refusedMessage)
        assertFalse("an unauthenticated export while App Lock is on must be refused: $refusedMessage", refusedOk)
        assertEquals("nothing was written", 0, bytes.size())

        val accepted = CompletableDeferred<Pair<Boolean, String>>()
        withContext(main) {
            vm.exportBackup(
                uri, "backup-export-fixture-passphrase", application, BackupSelection(),
                sensitiveActionAuthenticated = true,
            ) { ok, message ->
                accepted.complete(ok to message)
            }
        }
        val (acceptedOk, acceptedMessage) = withTimeout(20_000) { accepted.await() }
        waitWhileOnMain(main) { vm.backupExportRunning }
        assertTrue(acceptedMessage, acceptedOk)
        assertTrue("an authenticated export writes as before", bytes.size() > 0)
    }

    /**
     * A biometric unlock cancelled right after it starts still clears the throttle in the
     * database: the reset is awaited through NonCancellable writes, so the cancellation
     * cannot lose the cleared count the way a fire-and-forget save could.
     */
    @Test
    fun cancellingBiometricUnlockRightAfterStillClearsTheThrottleInTheDatabase() = withLock(hashPinForStorage("4826")) { harness ->
        val repository = harness.repository
        val vm = harness.open()
        repeat(3) { withContext(main) { vm.verifyPinForSensitiveAction("0000") } }
        assertEquals("3", repository.getSetting("pin_failed_attempts"))

        // Hold the first throttle insert open at the persist gate, provably inside the
        // NonCancellable writes, so the cancel below lands mid-write on any host speed.
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val gateUsed = AtomicBoolean(false)
        vm.settingPersistGate = { key ->
            if (key == "pin_failed_attempts" && gateUsed.compareAndSet(false, true)) {
                entered.complete(Unit)
                release.await()
            }
        }
        val unlocking = CoroutineScope(main).async { vm.biometricSuccessUnlock() }
        withTimeout(10_000) { entered.await() }
        unlocking.cancel()
        release.complete(Unit)
        // The caller was cancelled; its NonCancellable writes still land (bounded, never a hang).
        withTimeout(10_000) { unlocking.join() }
        assertFalse(vm.isAppLocked)
        withTimeout(10_000) {
            while (repository.getSetting("pin_failed_attempts") != "0") delay(20)
        }
    }

    /** The same awaited guarantee for the unreadable-PIN reset: new PIN stored, throttle cleared, despite cancellation. */
    @Test
    fun cancellingReplaceUnreadablePinRightAfterStillPersistsTheNewPin() = withLock(hashPinForStorage("4826")) { harness ->
        val repository = harness.repository
        corruptStoredPin()
        repository.insertSetting("pin_failed_attempts", "3")
        val vm = harness.open()
        assertTrue(vm.pinStorageUnreadable)

        // As above: cancel provably inside the awaited throttle writes, not after a delay
        // whose phase depends on how long the PIN hash took on this host.
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val gateUsed = AtomicBoolean(false)
        vm.settingPersistGate = { key ->
            if (key == "pin_failed_attempts" && gateUsed.compareAndSet(false, true)) {
                entered.complete(Unit)
                release.await()
            }
        }
        val replacing = CoroutineScope(main).async { vm.replaceUnreadablePin("9374") }
        withTimeout(10_000) { entered.await() }
        replacing.cancel()
        release.complete(Unit)
        withTimeout(10_000) { replacing.join() }
        withTimeout(10_000) {
            while (repository.readAppPin() !is AppPinRead.Present) delay(20)
        }
        assertFalse(vm.pinStorageUnreadable)
        assertTrue(vm.verifyPin("9374"))
        withTimeout(10_000) {
            while (repository.getSetting("pin_failed_attempts") != "0") delay(20)
        }
    }

    @Test
    fun doubleSubmitRecordsOneFailure() = withLock(hashPinForStorage("4826")) { harness ->
        val repository = harness.repository
        val vm = harness.open()
        // Two fast taps on Confirm queue two verifies: busy is claimed synchronously by
        // the first, so the loser is refused without verifying or counting again.
        val (first, second) = withContext(main) {
            val firstAsync = async { vm.verifyPinForSensitiveAction("0000") }
            val secondAsync = async { vm.verifyPinForSensitiveAction("0000") }
            firstAsync.await() to secondAsync.await()
        }
        assertEquals("Incorrect PIN", first)
        assertNotNull("the loser is refused, never authenticated", second)
        withTimeout(5_000) {
            while (repository.getSetting("pin_failed_attempts") != "1") delay(20)
        }
        assertFalse(vm.pinVerificationBusy)
        // And the PIN-setup save path claims busy the same way: a second concurrent save
        // is refused rather than verifying (and counting) again. The wrong current PIN
        // here is the one counted failure; the concurrent loser must add none.
        val (saveFirst, saveSecond) = withContext(main) {
            val a = async { vm.savePinConfiguration("9374", currentPin = "0000") }
            val b = async { vm.savePinConfiguration("9374", currentPin = "0000") }
            a.await() to b.await()
        }
        assertNotNull(saveFirst)
        assertNotNull(saveSecond)
        withTimeout(5_000) {
            while (repository.getSetting("pin_failed_attempts") != "2") delay(20)
        }
        assertFalse(vm.pinVerificationBusy)
    }

    @Test
    fun unreadablePinWithLockOnRoutesSudoToDeviceCredentialAndCountsNothing() = withLock(hashPinForStorage("4826")) { harness ->
        val repository = harness.repository
        corruptStoredPin()
        val vm = harness.open()
        assertTrue(vm.pinStorageUnreadable)
        assertTrue(vm.isAppLockEnabled)
        assertFalse(
            "sudo must offer the device credential, not a PIN entry that can never match",
            vm.sudoAuthUsesAppLock,
        )
        val refusal = withContext(main) { vm.verifyPinForSensitiveAction("4826") }
        assertEquals(UNREADABLE_PIN_MESSAGE, refusal)
        delay(300)
        assertNull("an unreadable attempt must not increment the throttle", repository.getSetting("pin_failed_attempts"))
        assertFalse(vm.verifyPin("4826"))
    }

    @Test
    fun unreadablePinWithLockOffIsClassifiedAndCannotBeArmedByTheToggle() = withLock(null) { harness ->
        val repository = harness.repository
        corruptStoredPin()
        val vm = harness.open()
        assertTrue("the unreadable row is classified even with App Lock off", vm.pinStorageUnreadable)
        assertFalse(vm.isAppLockEnabled)
        assertEquals("", vm.savedPin)

        val refusal = withContext(main) { vm.verifyPinForSensitiveAction("1234") }
        assertEquals(UNREADABLE_PIN_MESSAGE, refusal)
        delay(300)
        assertNull("no throttle increment for an unreadable attempt", repository.getSetting("pin_failed_attempts"))

        // Toggling App Lock on must not arm the fail-closed lockout: the reset flow owns it.
        withContext(main) { vm.saveAppLockToggle(true) }
        delay(300)
        assertFalse(vm.isAppLockEnabled)
        assertNull(repository.getSetting("app_lock_enabled"))
    }

    @Test
    fun lockScreenPinEntryVerifiesOffTheMainThread() = withLock(hashPinForStorage("4826")) { harness ->
        val vm = harness.open()
        assertTrue(vm.isAppLocked)
        withContext(main) {
            vm.currentPinInput = "0000"
            vm.submitPinCode()
        }
        waitWhileOnMain(main, 10_000) { vm.lockScreenError != "Incorrect PIN — try again" }
        assertTrue(vm.isAppLocked)
        // The failure path clears the input after its red flash: let it, so the clear cannot
        // wipe the correct PIN typed next.
        waitWhileOnMain(main, 10_000) { vm.dotsFlashRed }

        withContext(main) {
            vm.currentPinInput = "4826"
            vm.submitPinCode()
        }
        waitWhileOnMain(main, 10_000) { vm.isAppLocked }
    }

    /**
     * A legacy v1 stored PIN verifies and is upgraded to v2 in place; a PIN change made
     * through savePinConfiguration afterwards still wins (the upgrade's generation check
     * must not resurrect the old PIN over the new one).
     */
    @Test
    fun legacyPinUpgradesToV2AndAPinChangeStillWins() {
        val salt = ByteArray(16) { it.toByte() }
        val hash = java.security.MessageDigest.getInstance("SHA-256")
            .digest(salt + "4826".toByteArray())
        val flags = android.util.Base64.NO_WRAP
        val v1 = "pin:v1:${android.util.Base64.encodeToString(salt, flags)}:" +
            "${android.util.Base64.encodeToString(hash, flags)}:4"
        withLock(v1) { harness ->
            val vm = harness.open()
            assertEquals(null, withContext(main) { vm.verifyPinForSensitiveAction("4826") })
            withTimeout(5_000) {
                while (harness.repository.getSetting("app_pin")?.startsWith("pin:v2:") != true) delay(20)
            }
            assertTrue(vm.verifyPin("4826"))
            assertEquals(null, withContext(main) { vm.savePinConfiguration("9374", currentPin = "4826") })
            assertTrue("the new PIN verifies", vm.verifyPin("9374"))
            assertFalse("the old PIN no longer verifies", vm.verifyPin("4826"))
        }
    }

    private fun appString(resId: Int): String =
        ApplicationProvider.getApplicationContext<Application>().getString(resId)

    private suspend fun corruptStoredPin() {
        val db = AppDatabase.getDatabase(ApplicationProvider.getApplicationContext<Application>())
        db.appSettingDao().insertSetting(AppSettingEntity("app_pin", "enc:v1:AAAAcorruptAAAA"))
    }
}
