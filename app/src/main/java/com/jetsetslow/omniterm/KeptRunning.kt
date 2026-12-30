package com.jetsetslow.omniterm

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.widget.Toast
import com.jetsetslow.omniterm.data.CrashLog
import java.util.concurrent.atomic.AtomicLong

/**
 * What the app does with an error [CrashGuard] caught: [CrashRecorder] puts it into Crash history,
 * and the person sees a short message when the work was something they asked for.
 */
internal object KeptRunning : CrashGuard.Recorder {
    private const val TAG = "CrashGuard"
    private const val MESSAGE_GAP_MS = 5_000L

    private val lastMessageAt = AtomicLong(0L)

    /** At process start. [loud] (debug builds and any test run) leaves the guard throwing, so failures stay visible. */
    fun install(loud: Boolean = BuildConfig.DEBUG || runningTests()) = CrashGuard.recordWith(if (loud) null else this)

    override fun keptRunning(where: String, error: Throwable, tellUser: Boolean) {
        Log.e(TAG, "Kept running after an error in $where", error)
        runCatching { CrashRecorder.recordKeptRunning(where, Thread.currentThread(), error) }
        // A fatal VM error leaves the process unusable: let Android's handler end it as a real crash.
        if (error is VirtualMachineError || error is ThreadDeath) throw error
        val context = CrashRecorder.context ?: return
        if (tellUser) tell(context, error)
    }

    /** The short message: what went wrong, and that the details are in Crash history. */
    fun message(context: Context, error: Throwable): String {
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
