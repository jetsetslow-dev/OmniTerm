package com.jetsetslow.omniterm

import android.window.BackEvent
import android.window.OnBackAnimationCallback
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import androidx.navigationevent.NavigationEvent
import androidx.navigationevent.NavigationEventDispatcher
import androidx.navigationevent.NavigationEventHandler
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.OnBackInvokedOverlayInput
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * v0.9.300 crashed during a back gesture with "This input is not added to any dispatcher".
 *
 * Compose 1.13 gives every menu and other focusable popup its own back input
 * ([OnBackInvokedOverlayInput]), registered with Android while the popup is on screen and removed
 * when it leaves. When the popup closes during a predictive back gesture, Android still animates
 * the gesture's progress into the callback it was given, and navigationevent 1.1.x threw on that
 * progress because the input no longer had a dispatcher. 1.2.0 ignores it. This is that sequence,
 * step for step, with Android's own side recorded.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PopupBackGestureRobolectricTest {

    /** Stands in for the popup window's dispatcher: keeps what the input registers. */
    private class RecordingDispatcher : OnBackInvokedDispatcher {
        val registered = mutableListOf<OnBackInvokedCallback>()
        override fun registerOnBackInvokedCallback(priority: Int, callback: OnBackInvokedCallback) { registered += callback }
        override fun unregisterOnBackInvokedCallback(callback: OnBackInvokedCallback) { registered -= callback }
    }

    @Test
    fun progressAfterThePopupLeftDuringTheGestureIsIgnored() {
        val window = RecordingDispatcher()
        val popup = NavigationEventDispatcher()
        val seen = mutableListOf<String>()
        popup.addHandler(object : NavigationEventHandler<NavigationEventInfo>(NavigationEventInfo.None, true) {
            override fun onBackStarted(event: NavigationEvent) { seen += "started" }
            override fun onBackProgressed(event: NavigationEvent) { seen += "progress" }
            override fun onBackCancelled() { seen += "cancelled" }
            override fun onBackCompleted() { seen += "completed" }
        })
        val input = OnBackInvokedOverlayInput(window)
        popup.addInput(input)
        val callback = window.registered.single() as OnBackAnimationCallback

        // The finger starts the gesture over the open menu.
        callback.onBackStarted(BackEvent(10f, 900f, 0.1f, BackEvent.EDGE_LEFT))
        callback.onBackProgressed(BackEvent(60f, 900f, 0.3f, BackEvent.EDGE_LEFT))
        // The menu closes and its popup leaves the screen, as PopupLayout.onDetachedFromWindow does.
        popup.removeInput(input)
        assertTrue("the popup's callback is gone from the window", window.registered.isEmpty())

        // Android keeps animating the gesture into the callback it started with.
        callback.onBackProgressed(BackEvent(40f, 900f, 0.2f, BackEvent.EDGE_LEFT))
        callback.onBackProgressed(BackEvent(0f, 900f, 0f, BackEvent.EDGE_LEFT))
        callback.onBackCancelled()
        callback.onBackInvoked()

        assertEquals("only events from before the popup left reach it", listOf("started", "progress"), seen.take(2))
        assertTrue(seen.none { it == "completed" })
    }
}
