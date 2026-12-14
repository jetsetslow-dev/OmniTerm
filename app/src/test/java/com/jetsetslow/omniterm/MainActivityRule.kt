package com.jetsetslow.omniterm

import android.os.Looper
import org.junit.rules.ExternalResource
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController

/**
 * Starts MainActivity as a cold start does, and destroys every one it started when the test ends.
 * Destroying it clears its AppViewModel: one left alive keeps probing every host the later tests
 * add to the shared database (see [failOnViewModelsLeftByEarlierTests]).
 */
class MainActivityRule : ExternalResource() {
    private val started = mutableListOf<ActivityController<MainActivity>>()

    fun start(): MainActivity = Robolectric.buildActivity(MainActivity::class.java).setup().also { started += it }.get()

    override fun after() {
        started.forEach { it.pause().stop().destroy() }
        started.clear()
        shadowOf(Looper.getMainLooper()).idle()
    }
}
