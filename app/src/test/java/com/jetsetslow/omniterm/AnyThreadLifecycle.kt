package com.jetsetslow.omniterm

import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry

/**
 * A resumed lifecycle that may be observed from the test's own main thread, for Compose tests
 * that render a screen collecting ViewModel state with lifecycle awareness.
 */
internal object AnyThreadLifecycle : LifecycleOwner {
    override val lifecycle: Lifecycle = LifecycleRegistry.createUnsafe(this).apply { currentState = Lifecycle.State.RESUMED }
}
