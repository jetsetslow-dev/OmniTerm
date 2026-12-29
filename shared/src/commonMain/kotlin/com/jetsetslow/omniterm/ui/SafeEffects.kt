package com.jetsetslow.omniterm.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.NonRestartableComposable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import com.jetsetslow.omniterm.CrashGuard
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.plus

/**
 * The screens' coroutines with [CrashGuard]'s safety net. A coroutine a screen starts runs under the
 * window's composition: an error one of them lets out used to end the app, and even when caught it
 * would cancel the composition's effect job and leave the whole window frozen. These two keep the
 * failure to the one piece of work: it is recorded (release builds) or still crashes (debug builds
 * and tests), and everything else on the screen carries on. CrashGuardSourceTest keeps the screens
 * on them.
 */

/**
 * `rememberCoroutineScope()` for work a tap starts, named [where] in Crash history. Its launches run
 * under their own supervisor, a child of the composition's scope: they stop when the screen leaves,
 * and one that fails does not cancel the others or the screen's effects.
 */
@Composable
fun rememberSafeCoroutineScope(where: String): CoroutineScope {
    val composition = rememberCoroutineScope()
    return remember(composition) {
        composition + SupervisorJob(composition.coroutineContext[Job]) + CrashGuard.handler(where, tellUser = true)
    }
}

/** `LaunchedEffect(keys) { ... }` whose body runs inside [CrashGuard.guard]. */
@Composable
@NonRestartableComposable
fun SafeLaunchedEffect(vararg keys: Any?, block: suspend CoroutineScope.() -> Unit) {
    LaunchedEffect(*keys) { CrashGuard.guard("Screen effect") { block() } }
}
