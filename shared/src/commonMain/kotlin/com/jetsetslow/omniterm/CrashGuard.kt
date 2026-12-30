package com.jetsetslow.omniterm

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlin.concurrent.Volatile

/**
 * The one safety net for the app's coroutines. Every long-lived scope comes from [scope], the view
 * model's launches and the screens' scopes carry [handler], and a screen's effects run inside
 * [guard]. In a release build an exception that a coroutine did not handle no longer ends the
 * process (and with it every SSH session, tunnel and transfer): the app's [Recorder] puts it into
 * Crash history in the crash report's own format, marked as kept running, so it can still be saved
 * and sent, and the person sees a short message when the work was something they asked for.
 *
 * Debug builds and test runs stay loud: they set no recorder, so the exception goes on to the
 * uncaught-exception handler, and a bug is never hidden where it would be found. Cancellation is
 * never an error and is passed through untouched. This is a net, not a fix: the throw behind a
 * recorded entry is still fixed where it starts, and CrashGuardSourceTest keeps every coroutine
 * scope in the app on this object.
 */
object CrashGuard {
    /** What the app does with an error the guard caught, so it can keep running. */
    fun interface Recorder {
        /** [where] names the work that failed; with [tellUser] the person sees a short message. It throws an error no app survives. */
        fun keptRunning(where: String, error: Throwable, tellUser: Boolean)
    }

    @Volatile
    private var recorder: Recorder? = null

    /** From now on errors go to [recorder] and the app keeps running; with null they are thrown on. */
    fun recordWith(recorder: Recorder?) {
        this.recorder = recorder
    }

    /** For coroutines started from [where]; [tellUser] shows a short message for work someone asked for. */
    fun handler(where: String, tellUser: Boolean = false): CoroutineExceptionHandler =
        CoroutineExceptionHandler { _, error -> caught(where, error, tellUser) }

    /** A scope that outlives a screen: [where] names it in Crash history. */
    fun scope(where: String, dispatcher: CoroutineDispatcher, tellUser: Boolean = false): CoroutineScope =
        CoroutineScope(SupervisorJob() + dispatcher + handler(where, tellUser))

    /**
     * Runs [block], a screen effect's body, and treats an error it lets out like [handler] does: a
     * failing effect would otherwise stop the whole screen's composition and end the app.
     */
    inline fun guard(where: String, tellUser: Boolean = false, block: () -> Unit) {
        try {
            block()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            caught(where, error, tellUser)
        }
    }

    @PublishedApi
    internal fun caught(where: String, error: Throwable, tellUser: Boolean) {
        if (error is CancellationException) return
        (recorder ?: throw error).keptRunning(where, error, tellUser)
    }
}
