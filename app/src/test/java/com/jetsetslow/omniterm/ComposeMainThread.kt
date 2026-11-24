package com.jetsetslow.omniterm

import android.os.Looper
import androidx.compose.ui.platform.AndroidUiDispatcher
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.junit4.ComposeTestRule
import kotlinx.coroutines.CoroutineDispatcher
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

private class DrainingComposeRule(private val rule: ComposeContentTestRule) : ComposeContentTestRule by rule {
    override fun apply(base: Statement, description: Description): Statement = drained(rule.apply(base, description))
}

private class DrainingEmptyComposeRule(private val rule: ComposeTestRule) : ComposeTestRule by rule {
    override fun apply(base: Statement, description: Description): Statement = drained(rule.apply(base, description))
}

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
