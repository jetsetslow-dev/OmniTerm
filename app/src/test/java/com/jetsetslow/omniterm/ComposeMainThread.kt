package com.jetsetslow.omniterm

import android.os.Looper
import androidx.compose.ui.platform.AndroidUiDispatcher
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import kotlinx.coroutines.CoroutineDispatcher
import org.junit.runner.Description
import org.junit.runners.model.Statement
import org.robolectric.Shadows.shadowOf
import kotlin.coroutines.ContinuationInterceptor
import kotlin.coroutines.EmptyCoroutineContext
import androidx.compose.ui.test.junit4.v2.createComposeRule as composeUiCreateComposeRule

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

private class DrainingComposeRule(private val rule: ComposeContentTestRule) : ComposeContentTestRule by rule {
    override fun apply(base: Statement, description: Description): Statement {
        val inner = rule.apply(base, description)
        return object : Statement() {
            override fun evaluate() {
                try {
                    inner.evaluate()
                } finally {
                    shadowOf(Looper.getMainLooper()).idle()
                }
            }
        }
    }
}

/** Whether Compose's main dispatcher still runs work it is given (call on the main thread). */
internal fun composeMainDispatcherRuns(): Boolean {
    var ran = false
    val dispatcher = AndroidUiDispatcher.Main[ContinuationInterceptor] as CoroutineDispatcher
    dispatcher.dispatch(EmptyCoroutineContext, Runnable { ran = true })
    shadowOf(Looper.getMainLooper()).idle()
    return ran
}
