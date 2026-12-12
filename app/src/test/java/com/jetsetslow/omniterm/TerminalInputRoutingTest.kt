package com.jetsetslow.omniterm

import com.jetsetslow.omniterm.ui.LocalPageDecision
import com.jetsetslow.omniterm.ui.MouseGestureRoute
import com.jetsetslow.omniterm.ui.decideLocalPage
import com.jetsetslow.omniterm.ui.mouseGestureRoute
import org.junit.Assert.assertEquals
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
