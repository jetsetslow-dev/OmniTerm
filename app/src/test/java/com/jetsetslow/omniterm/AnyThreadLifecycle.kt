package com.jetsetslow.omniterm

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.setViewTreeLifecycleOwner

/**
 * A resumed lifecycle that may be observed from the test's own main thread, for Compose tests
 * that render a screen collecting ViewModel state with lifecycle awareness.
 */
internal object AnyThreadLifecycle : LifecycleOwner {
    override val lifecycle: Lifecycle = LifecycleRegistry.createUnsafe(this).apply { currentState = Lifecycle.State.RESUMED }
}

/** [content] on [AnyThreadLifecycle], the dialogs it opens included: a dialog takes the lifecycle of the view it opens from. */
@Composable
internal fun OnAnyThreadLifecycle(content: @Composable () -> Unit) {
    val view = LocalView.current
    remember(view) { view.also { it.setViewTreeLifecycleOwner(AnyThreadLifecycle) } }
    CompositionLocalProvider(LocalLifecycleOwner provides AnyThreadLifecycle, content = content)
}
