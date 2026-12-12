package com.jetsetslow.omniterm

import com.jetsetslow.omniterm.ui.LocalPageDecision
import com.jetsetslow.omniterm.ui.MouseGestureRoute
import com.jetsetslow.omniterm.ui.awaitDeferredBriefly
import com.jetsetslow.omniterm.ui.decideLocalPage
import com.jetsetslow.omniterm.ui.mouseGestureRoute
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The pure halves of two input-routing decisions: where a PageUp/PageDown press goes when the
 * tmux pane-alt cache may be stale, and which pointer gestures become mouse events.
 */
class TerminalInputRoutingTest {

    @Test
    fun freshCacheRoutesByPaneOwnership() {
        assertEquals(LocalPageDecision.REMOTE, decideLocalPage(cacheFresh = true, paneActive = true, answerKnown = false))
        assertEquals(LocalPageDecision.LOCAL, decideLocalPage(cacheFresh = true, paneActive = false, answerKnown = false))
    }

    @Test
    fun staleCacheAwaitedAnswerRoutesByPaneOwnership() {
        // The awaited answer arrived in time: the press is neither eaten nor trapped.
        assertEquals(LocalPageDecision.REMOTE, decideLocalPage(cacheFresh = false, paneActive = true, answerKnown = true))
        assertEquals(LocalPageDecision.LOCAL, decideLocalPage(cacheFresh = false, paneActive = false, answerKnown = true))
    }

    @Test
    fun staleCacheTimedOutPagesLocally() {
        // No answer within the window: local page (clamps to a no-op on a real alt screen)
        // rather than sending ESC[5~ into a shell pane and entering tmux copy-mode.
        assertEquals(LocalPageDecision.LOCAL, decideLocalPage(cacheFresh = false, paneActive = false, answerKnown = false))
    }

    /**
     * A slow (>120 ms) pane-alt answer: this press times out and pages locally, but the
     * refresh itself must still complete and stamp the cache for the next press — awaiting
     * the query inside the timeout used to cancel it, so the stamp never landed and every
     * press paid the stale wait again.
     */
    @Test
    fun aSlowAnswerTimesOutTheWaitButStillLandsTheRefresh() = runBlocking {
        val scope = CoroutineScope(Dispatchers.Default)
        var stamped: String? = null
        val refresh = scope.async {
            delay(300)
            stamped = "tui-active"
            stamped!!
        }
        // This press's brief await times out (local page, per decideLocalPage)…
        assertNull(awaitDeferredBriefly(refresh, 120L))
        // …but the refresh was not cancelled with the wait: it completes and stamps.
        withTimeout(5_000) { refresh.await() }
        assertEquals("tui-active", stamped)
        // And a fast answer within the window is delivered to the waiter.
        val fast = scope.async { "shell" }
        assertEquals("shell", awaitDeferredBriefly(fast, 120L))
    }

    @Test
    fun tapsBecomeMouseEventsOnlyWhenTheAppTracksTheMouse() {
        assertEquals(
            MouseGestureRoute.PRESS_RELEASE,
            mouseGestureRoute(normalTracking = true, buttonEventTracking = false, anyEventTracking = false, motion = false, pressed = true),
        )
        assertEquals(
            MouseGestureRoute.PRESS_RELEASE,
            mouseGestureRoute(normalTracking = false, buttonEventTracking = true, anyEventTracking = false, motion = false, pressed = true),
        )
        assertEquals(
            MouseGestureRoute.LOCAL,
            mouseGestureRoute(normalTracking = false, buttonEventTracking = false, anyEventTracking = false, motion = false, pressed = true),
        )
        // Alternate-scroll alone never turns taps into mouse events.
        assertEquals(
            MouseGestureRoute.LOCAL,
            mouseGestureRoute(normalTracking = false, buttonEventTracking = false, anyEventTracking = false, motion = false, pressed = false),
        )
    }

    @Test
    fun motionReportsUnderAnyEventAlwaysAndButtonEventOnlyWhilePressed() {
        assertEquals(
            MouseGestureRoute.MOTION,
            mouseGestureRoute(normalTracking = false, buttonEventTracking = false, anyEventTracking = true, motion = true, pressed = false),
        )
        assertEquals(
            MouseGestureRoute.MOTION,
            mouseGestureRoute(normalTracking = false, buttonEventTracking = true, anyEventTracking = false, motion = true, pressed = true),
        )
        assertEquals(
            MouseGestureRoute.LOCAL,
            mouseGestureRoute(normalTracking = false, buttonEventTracking = true, anyEventTracking = false, motion = true, pressed = false),
        )
        // ?1000 alone reports no motion at all.
        assertEquals(
            MouseGestureRoute.LOCAL,
            mouseGestureRoute(normalTracking = true, buttonEventTracking = false, anyEventTracking = false, motion = true, pressed = true),
        )
    }
}
