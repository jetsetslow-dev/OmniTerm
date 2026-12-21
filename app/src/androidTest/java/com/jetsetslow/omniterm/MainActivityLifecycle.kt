package com.jetsetslow.omniterm

import android.app.Activity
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
