package com.jetsetslow.omniterm

import android.os.Looper
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.AndroidUiDispatcher
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.junit4.ComposeTestRule
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.runner.Description
import org.junit.runners.model.Statement
import org.robolectric.Shadows.shadowOf
import kotlin.coroutines.ContinuationInterceptor
import kotlin.coroutines.EmptyCoroutineContext
import androidx.compose.ui.test.junit4.v2.createComposeRule as composeUiCreateComposeRule
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule as composeUiCreateEmptyComposeRule

/*
 * Compose does its main-thread work (snapshot notices, a window's recomposer, a text field's
 * keyboard session) on one dispatcher that lives as long as the Robolectric sandbox, so it is
 * shared by every test class that runs there. It hands its queue to the main looper as one message
 * and posts no other until that message has run. Robolectric empties the main looper between
 * tests, so a test that ends with that message waiting leaves the dispatcher stuck for every later
 * test in the sandbox: a screen there draws once and never changes again. A Compose rule's own
 * teardown queues it (closing a focused text field does), after the test's last idle.
 */

/**
 * The project's Compose rule: [androidx.compose.ui.test.junit4.v2.createComposeRule], which also
 * runs what its teardown queued before Robolectric clears the main looper. Every test uses this one
 * (ComposeRuleTeardownRobolectricTest checks).
 */
fun createComposeRule(): ComposeContentTestRule = DrainingComposeRule(composeUiCreateComposeRule())

/**
 * The project's rule for a test that starts its own activity (MainActivityHarness launches
 * MainActivity, rotates it and closes it): [androidx.compose.ui.test.junit4.v2.createEmptyComposeRule]
 * with the same drain as [createComposeRule].
 */
fun createEmptyComposeRule(): ComposeTestRule = DrainingEmptyComposeRule(composeUiCreateEmptyComposeRule())

private class DrainingComposeRule(private val rule: ComposeContentTestRule) :
    ComposeContentTestRule, ComposeTestRule by DrainingEmptyComposeRule(rule) {
    override fun setContent(composable: @Composable () -> Unit) {
        withMainHeld { rule.setContent(composable) }
        waitForIdle()
    }
}

private class DrainingEmptyComposeRule(private val rule: ComposeTestRule) : ComposeTestRule by rule {
    override fun apply(base: Statement, description: Description): Statement = drained(rule.apply(base, description))

    /**
     * Idle on both threads. A screen's first idle can hand work to Main and need its answer:
     * collectAsStateWithLifecycle looks at the lifecycle there before it collects. On a phone that
     * runs within the same wait, so once Main has done what the first idle gave it (the second hold
     * waits its turn behind that), the screen takes the answer up.
     */
    override fun waitForIdle() = repeat(2) { withMainHeld { rule.waitForIdle() } }

    override fun waitUntil(timeoutMillis: Long, condition: () -> Boolean) =
        waitUntilHolding(timeoutMillis, "Condition still not satisfied after $timeoutMillis ms", condition)

    override fun waitUntil(conditionDescription: String, timeoutMillis: Long, condition: () -> Boolean) =
        waitUntilHolding(timeoutMillis, "Condition ($conditionDescription) still not satisfied after $timeoutMillis ms", condition)

    /**
     * Compose's own wait, with Main held for each look and frame and free to work in between. It
     * also runs what is due on the main looper, as a phone does by itself: a condition that only
     * looks at a flag never would, and an answer posted there meanwhile stayed queued.
     */
    private fun waitUntilHolding(timeoutMillis: Long, timedOut: String, condition: () -> Boolean) {
        val start = System.nanoTime()
        while (true) {
            val met = withMainHeld {
                condition().also { met ->
                    if (!met && rule.mainClock.autoAdvance) rule.mainClock.advanceTimeByFrame()
                    if (!met) shadowOf(Looper.getMainLooper()).idle()
                }
            }
            if (met) return
            Thread.sleep(10)
            if (System.nanoTime() - start > TimeUnit.MILLISECONDS.toNanos(timeoutMillis)) throw ComposeTimeoutException(timedOut)
        }
    }
}

private const val HOLD_SECONDS = 30L

/** The thread that holds the test's Main now, see [withMainHeld]. */
@Volatile private var mainHeldBy: Thread? = null

/**
 * Runs [step] on the calling (UI) thread while the test's Main, when it is another thread, is held
 * back. A step inside a step holds it once.
 *
 * On a phone the UI thread is Main: nothing the ViewModel does there can land while a screen is
 * composed or measured, or before a tap's handler has returned. With Main on a thread of its own it
 * can. A list whose content reads a "loading" flag took its rows twice in one measure, and the flag
 * changed in between ("Index 0, size 0" out of LazyColumn, on a one-processor CI run). And
 * after `job = launch { … }` an instant fake host answers before `job` is stored, so the job does
 * not know itself and its "loading" flag stays on for good. [step] must not wait for Main; it reads
 * ViewModel state directly or through [readOnMain].
 */
internal fun <T> withMainHeld(step: () -> T): T {
    val main = Dispatchers.Main
    // Robolectric's own main looper is this thread, and so has nothing to hold.
    val isThisThread = main.immediate !== main && !main.immediate.isDispatchNeeded(EmptyCoroutineContext)
    if (isThisThread || mainHeldBy === Thread.currentThread()) return step()
    val held = CountDownLatch(1)
    val release = CountDownLatch(1)
    val ranOut = AtomicBoolean()
    main.dispatch(EmptyCoroutineContext, Runnable {
        held.countDown()
        // Bounded, so a step that waits for Main fails and says so instead of hanging the run.
        if (!release.await(HOLD_SECONDS, TimeUnit.SECONDS)) ranOut.set(true)
    })
    try {
        check(held.await(HOLD_SECONDS, TimeUnit.SECONDS)) { "The test's Main is busy and cannot be held" }
        mainHeldBy = Thread.currentThread()
        val result = step()
        check(!ranOut.get()) { "A UI step held the test's Main for $HOLD_SECONDS s: does it wait for Main? Use readOnMain" }
        return result
    } finally {
        mainHeldBy = null
        release.countDown()
    }
}

/** [block]'s answer read on [main], or in place inside [withMainHeld], where Main is standing still. */
internal fun <T> readOnMain(main: CoroutineDispatcher, block: () -> T): T =
    if (mainHeldBy === Thread.currentThread()) block() else runBlocking { withContext(main) { block() } }

/**
 * Runs [inner], then what it queued on the main looper, before Robolectric clears the looper. A
 * dispatcher an earlier test left stuck fails here, saying so, rather than as a screen that never
 * updates and a wait that runs out.
 */
private fun drained(inner: Statement) = object : Statement() {
    override fun evaluate() {
        checkComposeMainDispatcherRuns()
        try {
            inner.evaluate()
        } finally {
            shadowOf(Looper.getMainLooper()).idle()
        }
    }
}

/** Fails when Compose's main dispatcher no longer runs work it is given (call on the main thread). */
internal fun checkComposeMainDispatcherRuns() = check(composeMainDispatcherRuns()) {
    "Compose's main dispatcher is stuck: an earlier test in this Robolectric sandbox ended with its work " +
        "still queued, so this screen would draw once and never update (see ComposeMainThread.kt)"
}

/** Whether Compose's main dispatcher still runs work it is given (call on the main thread). */
internal fun composeMainDispatcherRuns(): Boolean {
    var ran = false
    val dispatcher = AndroidUiDispatcher.Main[ContinuationInterceptor] as CoroutineDispatcher
    dispatcher.dispatch(EmptyCoroutineContext, Runnable { ran = true })
    shadowOf(Looper.getMainLooper()).idle()
    return ran
}
