package com.jetsetslow.omniterm

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.data.CrashLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * What [CrashGuard] does with an exception a coroutine did not handle: a release build records it
 * in Crash history in the crash report's format and keeps running; debug builds and tests still
 * crash on it; cancellation is never an error.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CrashGuardRobolectricTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val wasLoud = CrashGuard.loud

    @Before
    fun setUp() {
        // The app's own Application does this at every process start; the guard records through it.
        CrashRecorder.install(context)
        CrashLog.clear(context)
    }

    @After
    fun tearDown() {
        CrashGuard.loud = wasLoud
        CrashLog.clear(context)
    }

    @Test
    fun aReleaseBuildRecordsTheErrorAndKeepsRunning() {
        CrashGuard.loud = false
        val scope = CrashGuard.scope("Test work", Dispatchers.Default)
        runBlocking {
            scope.launch { error("the host sent something unexpected") }.join()
            // The scope still works after one of its coroutines failed.
            assertEquals(42, scope.async { 42 }.await())
        }
        val entries = CrashLog.all(context)
        assertEquals(1, entries.size)
        val report = entries.single().report
        assertTrue(report, report.startsWith("App version: "))
        assertTrue(report, report.contains("(kept running: caught in Test work)"))
        assertEquals("java.lang.IllegalStateException: the host sent something unexpected", entries.single().headline)
    }

    @Test
    fun mergeAndReplaceRedactAtTheStorageBoundary() {
        val raw = "java.lang.IllegalStateException: password=merge-secret-123 host 192.0.2.99\n\tat com.example.Frame.run(Frame.kt:7)"
        assertEquals(1, CrashLog.merge(context, listOf(CrashLog.Entry(System.currentTimeMillis() - 1_000, raw))))
        val merged = CrashLog.all(context).single().report
        assertTrue(merged, !merged.contains("merge-secret-123"))
        assertTrue(merged, !merged.contains("192.0.2.99"))
        assertTrue(merged, merged.contains("at com.example.Frame.run(Frame.kt:7)"))

        CrashLog.replace(context, listOf(CrashLog.Entry(System.currentTimeMillis(), raw)))
        val replaced = CrashLog.all(context).single().report
        assertTrue(replaced, !replaced.contains("merge-secret-123"))
        assertTrue(replaced, !replaced.contains("192.0.2.99"))
        assertTrue(replaced, replaced.contains("at com.example.Frame.run(Frame.kt:7)"))
    }

    @Test
    fun cancellationIsNeverRecorded() {
        CrashGuard.loud = false
        val scope = CrashGuard.scope("Cancelled work", Dispatchers.Default)
        runBlocking {
            scope.launch { throw CancellationException("stopped") }.join()
            val waiting = scope.launch { awaitCancellation() }
            waiting.cancel()
            waiting.join()
        }
        assertEquals(emptyList<CrashLog.Entry>(), CrashLog.all(context))
    }

    @Test
    fun debugBuildsAndTestsStillCrash() {
        assertTrue("tests run loud by default", wasLoud)
        val seen = AtomicReference<Throwable>()
        val crashed = CountDownLatch(1)
        val executor = Executors.newSingleThreadExecutor { work ->
            Thread(work).apply {
                setUncaughtExceptionHandler { _, error -> seen.set(error); crashed.countDown() }
            }
        }
        try {
            CrashGuard.scope("Loud work", executor.asCoroutineDispatcher()).launch { error("boom") }
            assertTrue("the error reached the thread's uncaught handler", crashed.await(5, TimeUnit.SECONDS))
            assertEquals("boom", seen.get().message)
            assertEquals(emptyList<CrashLog.Entry>(), CrashLog.all(context))
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun fatalErrorsReachTheUncaughtHandler() {
        CrashGuard.loud = false
        for (fatal in listOf(OutOfMemoryError("test out of memory"), ThreadDeath())) {
            val seen = AtomicReference<Throwable>()
            val crashed = CountDownLatch(1)
            val executor = Executors.newSingleThreadExecutor { work ->
                Thread(work).apply {
                    setUncaughtExceptionHandler { _, error -> seen.set(error); crashed.countDown() }
                }
            }
            try {
                CrashGuard.scope("Fatal work", executor.asCoroutineDispatcher()).launch { throw fatal }
                assertTrue("$fatal reached the thread's uncaught handler", crashed.await(5, TimeUnit.SECONDS))
                assertSame(fatal, seen.get())
            } finally {
                executor.shutdownNow()
            }
        }
    }

    @Test
    fun theMessageSaysWhatHappenedAndWhereTheDetailsAre() {
        assertEquals(
            "Something went wrong: Connection reset. OmniTerm kept running; the details are in About OmniTerm → Crash history.",
            CrashGuard.message(context, java.io.IOException("Connection reset\n\tmore detail")),
        )
        assertTrue(CrashGuard.message(context, NullPointerException()).contains("NullPointerException"))
        // The message goes through the same redaction as the report.
        assertTrue(CrashGuard.message(context, IllegalStateException("password=hunter2")).contains("password=<redacted>"))
    }
}
