package com.jetsetslow.omniterm

import android.app.Application
import android.os.Looper
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.ui.LiveAppViewModels
import com.jetsetslow.omniterm.ui.TerminalSessionManager
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExecutorCoroutineDispatcher
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.robolectric.Shadows.shadowOf

/**
 * ViewModelStore.clear() cancels work but does not wait for IO continuations/finally blocks.
 * Keep the test's real Main dispatcher installed until both ViewModel and process-owned terminal
 * work are finished; resetMain racing a last dispatch can poison the next Robolectric test.
 */
internal suspend fun clearViewModelsAndAwaitTerminalJobs(
    store: ViewModelStore,
    main: CoroutineDispatcher,
) {
    withTimeout(5_000) {
        val modelJobs = withContext(main) {
            val jobs = store.keys().mapNotNull { store[it]?.viewModelScope?.coroutineContext?.get(Job) }
            store.clear()
            TerminalSessionManager.clearAll()
            jobs
        }
        modelJobs.joinAll()
        val terminalRoot = checkNotNull(TerminalSessionManager.scope.coroutineContext[Job])
        // Teardown may enqueue close/snapshot work in the process scope. Do not cancel its root:
        // later tests still need the singleton, just like a later Activity in the real process.
        while (true) {
            val children = terminalRoot.children.toList()
            if (children.isEmpty()) break
            children.forEach { it.cancel() }
            children.joinAll()
        }
    }
    failOnViewModelsLeftByEarlierTests()
}

/**
 * Fails when an AppViewModel made by an earlier test is still alive (Robolectric gives each test
 * its own Application, so one with another Application is not this test's). Every unit test runs
 * in one process against one database: a ViewModel nobody cleared keeps probing every host the
 * later tests add, and writes over their state (PR #205: two left by ColdStartRobolectricTest
 * wrote unknown health over TerminalEndHealthRobolectricTest's host). Construct a ViewModel in a
 * ViewModelStore the test clears, and start MainActivity through [MainActivityRule]. The leftovers
 * are stopped here, so only one test fails for them.
 */
internal fun failOnViewModelsLeftByEarlierTests() {
    val application = runCatching { ApplicationProvider.getApplicationContext<Application>() }.getOrNull() ?: return
    val leftovers = LiveAppViewModels.snapshot().filter { it.getApplication<Application>() !== application }
    if (leftovers.isEmpty()) return
    leftovers.forEach {
        it.viewModelScope.cancel()
        LiveAppViewModels.remove(it)
    }
    throw AssertionError(
        "${leftovers.size} AppViewModel(s) from an earlier test were never cleared; their poll loops " +
            "were writing over this test's hosts. Clear each ViewModel a test makes (a ViewModelStore " +
            "it clears) and start MainActivity through MainActivityRule, which destroys it.",
    )
}

/**
 * Waits while [condition] holds, reading it on [main] as the UI reads ViewModel state, and fails
 * after [timeoutMillis].
 *
 * The ViewModel sets related state together in one main-thread task: a message and its error flag,
 * a screen and its sessions. Polled from the test's own thread, a read can land between two of
 * those writes, see the first and then assert on the stale second; a release build failed that
 * way. Read on [main], the condition sees each task's writes all or none, and once it clears, the
 * test thread sees everything main wrote before it. `RealMainPollingPolicyTest` keeps tests on this.
 */
internal suspend fun waitWhileOnMain(
    main: CoroutineDispatcher,
    timeoutMillis: Long = 5_000,
    condition: () -> Boolean,
) {
    withTimeout(timeoutMillis) { pollOnMain(main, condition) }
}

/** [waitWhileOnMain] for a time limit that is itself the assertion: false if it did not clear. */
internal suspend fun clearsOnMainWithin(
    main: CoroutineDispatcher,
    timeoutMillis: Long,
    condition: () -> Boolean,
): Boolean = withTimeoutOrNull(timeoutMillis) { pollOnMain(main, condition); true } ?: false

/**
 * Runs [action] on the test's UI thread while this dispatcher, the test's Main, is held back.
 *
 * On a device the UI thread is Main, so work a tap or an effect launches with `job = launch { … }`
 * cannot finish before `job` is stored once it has waited for something, such as a host's answer.
 * With Main on its own thread it can: an instant fake host answers first, the job does not recognise
 * itself as the current one and its "loading" flag stays on for good. Holding Main until the UI step
 * is over restores the device's order.
 */
internal fun ExecutorCoroutineDispatcher.heldDuring(action: () -> Unit) {
    val held = CountDownLatch(1)
    val release = CountDownLatch(1)
    executor.execute {
        held.countDown()
        release.await()
    }
    try {
        check(held.await(10, TimeUnit.SECONDS)) { "The test's Main is busy and cannot be held" }
        action()
    } finally {
        release.countDown()
    }
}

private suspend fun pollOnMain(main: CoroutineDispatcher, condition: () -> Boolean) {
    while (withContext(main) { condition() }) delay(10)
}

/**
 * [waitWhileOnMain] for a test that keeps Robolectric's main looper, where the test's own thread is
 * the main thread: waiting there on work sent to main would block the thread that has to run it.
 * Runs main's queue until [done], which is read between whole tasks, and fails after [timeoutMs].
 */
internal fun idleMainUntil(what: String, timeoutMs: Long = 10_000, done: () -> Boolean) {
    check(Looper.myLooper() == Looper.getMainLooper()) { "Call idleMainUntil on the main thread" }
    val main = shadowOf(Looper.getMainLooper())
    val deadline = System.currentTimeMillis() + timeoutMs
    main.idle()
    while (!done()) {
        check(System.currentTimeMillis() < deadline) { "$what: not within $timeoutMs ms" }
        Thread.sleep(10)
        main.idle()
    }
}
