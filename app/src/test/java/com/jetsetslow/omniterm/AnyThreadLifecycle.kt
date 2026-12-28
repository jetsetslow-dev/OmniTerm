package com.jetsetslow.omniterm

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalView
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.setViewTreeLifecycleOwner
import java.util.concurrent.ConcurrentHashMap

/**
 * A resumed lifecycle that may be observed from the test's own main thread, for Compose tests
 * that render a screen collecting ViewModel state with lifecycle awareness.
 *
 * Every observer is brought to RESUMED by the thread that adds it, and by no other. A
 * LifecycleRegistry does not keep to that, even an unsafe one: an observer added while another
 * thread is adding its own is left to that thread. The test's Main, starting to collect, could so
 * compose the dialog that the UI thread was just opening ("Only the original thread that created a
 * view hierarchy can touch its views"), and every later test in the sandbox failed after it.
 */
internal object AnyThreadLifecycle : LifecycleOwner {
    override val lifecycle: Lifecycle = object : Lifecycle() {
        private val observers = ConcurrentHashMap.newKeySet<LifecycleObserver>()

        override val currentState = State.RESUMED

        override fun addObserver(observer: LifecycleObserver) {
            if (!observers.add(observer)) return
            for (event in listOf(Event.ON_CREATE, Event.ON_START, Event.ON_RESUME)) {
                if (observer in observers) tell(observer, event) // it may remove itself on the way
            }
        }

        override fun removeObserver(observer: LifecycleObserver) {
            observers.remove(observer)
        }
    }

    private fun tell(observer: LifecycleObserver, event: Lifecycle.Event) {
        if (observer is DefaultLifecycleObserver) {
            when (event) {
                Lifecycle.Event.ON_CREATE -> observer.onCreate(this)
                Lifecycle.Event.ON_START -> observer.onStart(this)
                else -> observer.onResume(this)
            }
        }
        if (observer is LifecycleEventObserver) observer.onStateChanged(this, event)
    }
}

/** [content] on [AnyThreadLifecycle], the dialogs it opens included: a dialog takes the lifecycle of the view it opens from. */
@Composable
internal fun OnAnyThreadLifecycle(content: @Composable () -> Unit) {
    val view = LocalView.current
    remember(view) { view.also { it.setViewTreeLifecycleOwner(AnyThreadLifecycle) } }
    CompositionLocalProvider(LocalLifecycleOwner provides AnyThreadLifecycle, content = content)
}
