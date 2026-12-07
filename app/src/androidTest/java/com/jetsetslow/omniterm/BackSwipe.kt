package com.jetsetslow.omniterm

import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import androidx.test.platform.app.InstrumentationRegistry

/**
 * A finger on the screen's left edge, moved frame by frame through UiAutomation, as a back gesture
 * under gesture navigation: Android sees it as a predictive back gesture when gesture navigation and
 * predictive back are on (see E2ePredictiveBackPopupTest's notes).
 */
internal class EdgeSwipe(private val y: Float) {
    private val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
    private var downAt = 0L
    private var x = 1f

    fun down() {
        downAt = SystemClock.uptimeMillis()
        x = 1f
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

    /** A back gesture that goes a third of the way in, comes back and lifts: Android cancels it. */
    fun cancelled(width: Float) {
        down()
        moveTo(width * 0.35f, frames = 30)
        moveTo(4f, frames = 20)
        up()
    }

    /** A back gesture that goes most of the way in and lifts there: Android goes back. */
    fun committed(width: Float) {
        down()
        moveTo(width * 0.6f, frames = 30)
        up()
    }

    private fun inject(action: Int) {
        val event = MotionEvent.obtain(downAt, SystemClock.uptimeMillis(), action, x, y, 0)
        event.source = InputDevice.SOURCE_TOUCHSCREEN
        check(automation.injectInputEvent(event, true)) { "could not inject the swipe" }
        event.recycle()
    }
}
