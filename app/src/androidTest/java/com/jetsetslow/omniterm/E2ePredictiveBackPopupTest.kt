package com.jetsetslow.omniterm

import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.navigationevent.NavigationEventDispatcher
import androidx.navigationevent.NavigationEventTransitionState
import androidx.navigationevent.findViewTreeNavigationEventDispatcherOwner
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * v0.9.300 crashed during a back gesture: "This input is not added to any dispatcher". A menu (any
 * focusable popup) that leaves the screen while a predictive back gesture is in progress leaves
 * Android animating the gesture into the menu's removed back input, and navigationevent 1.1.x threw
 * on it.
 *
 * Here a real Material menu is open, a real back swipe starts from the screen's left edge, the menu
 * leaves the screen mid-gesture, and the finger goes back and lifts, so Android cancels the gesture
 * with its progress animation. The app must still be running afterwards.
 *
 * Needs gesture navigation and predictive back on: on API 35 run, once,
 * `adb root; adb shell setprop persist.wm.debug.predictive_back_always_enforce 1;
 * adb shell cmd overlay enable com.android.internal.systemui.navbar.gestural`, then
 * `./scripts/test-hosts.sh suite E2ePredictiveBackPopupTest omniterm_e2e_predictive_back=yes`.
 * The test checks itself that the gesture reached the menu, so it cannot pass without trying.
 */
class E2ePredictiveBackPopupTest {
    @get:Rule val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test fun aMenuClosingDuringABackGestureDoesNotCrashTheApp() {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("omniterm_e2e_predictive_back") == "yes")
        var present by mutableStateOf(true)
        // Written by the UI thread, read by this one.
        val menuBack = AtomicReference<NavigationEventDispatcher?>(null)
        val menuGone = AtomicBoolean(false)
        composeRule.setContent {
            Box(Modifier.fillMaxSize()) {
                // The menu's owner leaves the screen (a list refreshed, a row went away), so the menu
                // goes at once, with no closing animation to wait for.
                if (present) {
                    DropdownMenu(expanded = true, onDismissRequest = {}) {
                        val owner = LocalView.current.findViewTreeNavigationEventDispatcherOwner()
                        DisposableEffect(owner) {
                            menuBack.set(owner?.navigationEventDispatcher)
                            onDispose { menuGone.set(true) }
                        }
                        DropdownMenuItem(text = { Text("Host actions") }, onClick = {})
                    }
                }
            }
        }
        composeRule.waitUntil(5_000) { menuBack.get() != null }

        val swipe = EdgeSwipe(composeRule.activity.window.decorView.height / 2f)
        swipe.down()
        swipe.moveTo(composeRule.activity.window.decorView.width * 0.35f, frames = 30)
        val started = waitFor(3_000) { menuBack.get()?.transitionState?.value is NavigationEventTransitionState.InProgress }
        assertTrue(
            "The back swipe never reached the menu as a predictive back gesture: turn on gesture navigation and predictive back (see this test's notes).",
            started,
        )

        // The menu leaves while the finger is still down.
        composeRule.runOnUiThread { present = false }
        // Waiting through the rule advances its frame clock, so the screen recomposes.
        composeRule.waitUntil(3_000) { menuGone.get() }

        // The finger keeps moving, comes back and lifts: Android cancels the gesture and animates its
        // progress back to zero, into the callback the gesture started with.
        swipe.moveTo(composeRule.activity.window.decorView.width * 0.4f, frames = 10)
        swipe.moveTo(4f, frames = 20)
        swipe.up()
        SystemClock.sleep(1_500)

        composeRule.waitForIdle()
        assertFalse("the app is still running", composeRule.activity.isFinishing || composeRule.activity.isDestroyed)
    }

    /** A finger on the left screen edge, moved frame by frame through UiAutomation. */
    private class EdgeSwipe(private val y: Float) {
        private val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        private var downAt = 0L
        private var x = 1f

        fun down() {
            downAt = SystemClock.uptimeMillis()
            inject(MotionEvent.ACTION_DOWN)
        }

        fun moveTo(targetX: Float, frames: Int) {
            val from = x
            for (frame in 1..frames) {
                x = from + (targetX - from) * frame / frames
                inject(MotionEvent.ACTION_MOVE)
                SystemClock.sleep(16)
            }
        }

        fun up() = inject(MotionEvent.ACTION_UP)

        private fun inject(action: Int) {
            val event = MotionEvent.obtain(downAt, SystemClock.uptimeMillis(), action, x, y, 0)
            event.source = InputDevice.SOURCE_TOUCHSCREEN
            check(automation.injectInputEvent(event, true)) { "could not inject the swipe" }
            event.recycle()
        }
    }

    private fun waitFor(timeoutMs: Long, condition: () -> Boolean): Boolean {
        val until = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < until) {
            if (condition()) return true
            SystemClock.sleep(16)
        }
        return condition()
    }
}
