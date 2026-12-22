package com.jetsetslow.omniterm

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.widget.Toast
import com.jetsetslow.omniterm.data.CrashLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import java.util.concurrent.atomic.AtomicLong

/**
 * The one safety net for the app's coroutines. Every long-lived scope comes from [scope], the view
 * model's launches and the screens' scopes carry [handler], and a screen's effects run inside
 * [guard]. In a release build an exception that a coroutine did not handle no longer ends the
 * process (and with it every SSH session, tunnel and transfer): [CrashRecorder] puts it into Crash
 * history in the crash report's own format, marked as kept running, so it can still be saved and
 * sent, and the person sees a short message when the work was something they asked for.
 *
 * Debug builds and test runs stay loud: the exception goes on to the thread's uncaught-exception
 * handler exactly as it did before, so a bug is never hidden where it would be found. Cancellation
 * is never an error and is passed through untouched. This is a net, not a fix: the throw behind a
 * recorded entry is still fixed where it starts, and CrashGuardSourceTest keeps every coroutine
 * scope in the app on this object.
 */
object CrashGuard {
    private const val TAG = "CrashGuard"
    private const val MESSAGE_GAP_MS = 5_000L

    /** Rethrow instead of recording: debug builds and any test run, so failures stay visible. */
    @Volatile
    internal var loud: Boolean = BuildConfig.DEBUG || runningTests()

    private val lastMessageAt = AtomicLong(0L)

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
        if (loud) throw error
        Log.e(TAG, "Kept running after an error in $where", error)
        runCatching { CrashRecorder.recordKeptRunning(where, Thread.currentThread(), error) }
        // A fatal VM error leaves the process unusable: let Android's handler end it as a real crash.
        if (error is VirtualMachineError || error is ThreadDeath) throw error
        val context = CrashRecorder.context ?: return
        if (tellUser) tell(context, error)
    }

    /** The short message: what went wrong, and that the details are in Crash history. */
    internal fun message(context: Context, error: Throwable): String {
        val what = error.message?.lineSequence()?.firstOrNull()?.take(120)?.takeIf { it.isNotBlank() }
            ?: error.javaClass.simpleName
        return CrashLog.redactSensitive(context.getString(R.string.crash_guard_kept_running, what))
    }

    private fun tell(context: Context, error: Throwable) {
        val now = System.currentTimeMillis()
        val last = lastMessageAt.get()
        // A loop that keeps failing shows one message, not a stream of them.
        if (now - last < MESSAGE_GAP_MS || !lastMessageAt.compareAndSet(last, now)) return
        val text = runCatching { message(context, error) }.getOrNull() ?: return
        Handler(Looper.getMainLooper()).post {
            runCatching { Toast.makeText(context, text, Toast.LENGTH_LONG).show() }
        }
    }

    private fun runningTests(): Boolean = runCatching { Class.forName("org.junit.runner.Runner") }.isSuccess
}
