package com.jetsetslow.omniterm

import android.app.Activity
import android.content.res.Configuration
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleCallback
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import java.util.concurrent.atomic.AtomicReference

/**
 * The [MainActivity] on screen now, whichever instance it is: the one a test launched, or one
 * Android rebuilt after destroying a stopped screen (for memory, or Recents). Null while none is
 * resumed.
 */
internal fun resumedMainActivity(): MainActivity? {
    val result = AtomicReference<MainActivity?>()
    InstrumentationRegistry.getInstrumentation().runOnMainSync {
        result.set(
            ActivityLifecycleMonitorRegistry.getInstance()
                .getActivitiesInStage(Stage.RESUMED)
                .filterIsInstance<MainActivity>()
                .firstOrNull(),
        )
    }
    return result.get()
}

/**
 * Turns the screen with [turn] and returns once the [MainActivity] Android rebuilt for it is on
 * screen in [orientation] (a `Configuration.ORIENTATION_*`).
 *
 * It asks Android only, never the Compose rule: every wait of that rule (ui-test 1.13.1) hands its
 * "a frame was drawn" callback to the first window it finds and has no time limit. When the old
 * activity's window is taken away in between, the callback never runs and the test hangs for good.
 * So a test must not use the rule between asking for a turn and the new activity being up.
 */
internal fun turnScreen(orientation: Int, turn: () -> Unit) {
    val before = checkNotNull(resumedMainActivity()) { "no MainActivity on screen to turn" }
    val rebuilds = before.resources.configuration.orientation != orientation
    turn()
    val deadline = SystemClock.uptimeMillis() + TURN_TIMEOUT_MS
    while (!isShownIn(orientation, before.takeIf { rebuilds })) {
        check(SystemClock.uptimeMillis() < deadline) { "MainActivity did not come back in orientation $orientation" }
        SystemClock.sleep(50)
    }
}

/** Whether a [MainActivity] other than [replaced] is resumed and laid out in [orientation]. */
private fun isShownIn(orientation: Int, replaced: MainActivity?): Boolean {
    val shown = resumedMainActivity()?.takeIf { it !== replaced } ?: return false
    val decor = shown.window.decorView
    return shown.resources.configuration.orientation == orientation && decor.isAttachedToWindow &&
        decor.width > 0 && (decor.width > decor.height) == (orientation == Configuration.ORIENTATION_LANDSCAPE)
}

private const val TURN_TIMEOUT_MS = 20_000L

/**
 * Follows every [MainActivity] instance while [close] has not been called: the last lifecycle stage
 * each one reached, so a test can wait for "this screen stopped or was destroyed" without assuming
 * the instance it started with is the one that comes back. Each new instance is also shown over
 * the keyguard as soon as it is created, so one Android rebuilds behind the test's back can still
 * reach RESUMED on a device with a lock screen.
 */
internal class MainActivityStages : ActivityLifecycleCallback, AutoCloseable {
    private val stages = java.util.WeakHashMap<Activity, Stage>()

    init {
        ActivityLifecycleMonitorRegistry.getInstance().addLifecycleCallback(this)
    }

    override fun onActivityLifecycleChanged(activity: Activity, stage: Stage) {
        if (activity !is MainActivity) return
        if (stage == Stage.CREATED) {
            activity.setShowWhenLocked(true)
            activity.setTurnScreenOn(true)
        }
        synchronized(stages) { stages[activity] = stage }
    }

    /** The last stage [activity] reached; null when this has not seen it. */
    fun stageOf(activity: Activity): Stage? = synchronized(stages) { stages[activity] }

    override fun close() {
        ActivityLifecycleMonitorRegistry.getInstance().removeLifecycleCallback(this)
    }
}
