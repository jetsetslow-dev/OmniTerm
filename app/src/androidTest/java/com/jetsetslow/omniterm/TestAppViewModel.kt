package com.jetsetslow.omniterm

import android.app.Application
import androidx.test.platform.app.InstrumentationRegistry
import com.jetsetslow.omniterm.ui.AppViewModel

/**
 * A model of its own for a suite with no screen, built on the main thread as MainActivity builds it.
 * Built on the test's thread, its start-up work runs on the main thread while the constructor is
 * still going, and meets properties that are not set yet.
 */
internal fun newAppViewModel(app: Application): AppViewModel {
    var created: AppViewModel? = null
    InstrumentationRegistry.getInstrumentation().runOnMainSync { created = AppViewModel(app) }
    return requireNotNull(created)
}
