package com.jetsetslow.omniterm

import android.annotation.SuppressLint
import android.app.Application
import android.content.Context
import android.os.StrictMode
import com.jetsetslow.omniterm.data.CrashLog
import com.jetsetslow.omniterm.ui.AppLockGrace

/**
 * Starts first in every process the app runs: one opened from the launcher, and one Android starts
 * for a widget, a notification action, an automation broadcast, a scheduled job or the MCP service.
 * The crash recorder therefore starts here, not in MainActivity, so a crash in any of them reaches
 * Crash history too.
 */
class OmniTermApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        installStrictMode(BuildConfig.DEBUG)
        CrashRecorder.install(this)
        KeptRunning.install()
    }
}

/** Debug builds only: StrictMode reports every violation in the log and adds no other penalty. */
internal fun installStrictMode(debug: Boolean) {
    if (!debug) return
    StrictMode.setThreadPolicy(StrictMode.ThreadPolicy.Builder().detectAll().penaltyLog().build())
    StrictMode.setVmPolicy(StrictMode.VmPolicy.Builder().detectAll().penaltyLog().build())
}

/**
 * Records every uncaught crash for the next launch's crash screen and for About → Crash history,
 * then lets Android's own handler end the process as before.
 */
internal object CrashRecorder {
    /** The app's context once [install] ran: set at process start, before any screen, job or receiver. */
    @Volatile
    var context: Context? = null
        private set

    fun install(context: Context) {
        val app = context.applicationContext
        this.context = app
        val current = Thread.getDefaultUncaughtExceptionHandler()
        if (current is Handler) {
            current.context = app
            return
        }
        Thread.setDefaultUncaughtExceptionHandler(Handler(app, current))
    }

    /**
     * The crash report's text, redacted: build and device first (release traces are obfuscated, and
     * reading one needs the mapping of exactly that build), then [thread] and the whole trace.
     */
    fun report(thread: String, throwable: Throwable): String = CrashLog.redactSensitive(
        "${MainActivity.crashEnvironment()}\nThread: $thread\n${CrashLog.formatThrowable(throwable)}",
    )

    /**
     * An error [CrashGuard] caught in [where] so the app could keep running: it goes into Crash history
     * in the same report format, its thread line saying so, and the crash screen is not shown at the
     * next start. False before [install] ran (only in a test that never started the app).
     */
    fun recordKeptRunning(where: String, thread: Thread, throwable: Throwable): Boolean {
        val app = context ?: return false
        CrashLog.record(app, report("${thread.name} (kept running: caught in $where)", throwable))
        return true
    }

    internal class Handler(
        @Volatile var context: Context,
        private val previous: Thread.UncaughtExceptionHandler?,
    ) : Thread.UncaughtExceptionHandler {
        override fun uncaughtException(thread: Thread, throwable: Throwable) {
            runCatching { record(thread, throwable) }
            previous?.uncaughtException(thread, throwable)
        }

        /** Saves the [report] for the crash screen at the next start and for Crash history. */
        @SuppressLint("ApplySharedPref") // the process is about to end: the write must finish first
        fun record(thread: Thread, throwable: Throwable) {
            val report = CrashRecorder.report(thread.name, throwable)
            // The single key drives the crash screen at the next launch; the history keeps the last
            // few so a crash that does not recur at startup can still be read and sent later.
            context.getSharedPreferences(MainActivity.crashPrefsName, Context.MODE_PRIVATE)
                .edit()
                .putString(MainActivity.crashKey, report)
                .putLong(MainActivity.crashTimeKey, System.currentTimeMillis())
                .commit()
            runCatching { CrashLog.record(context, report) }
            // A crash never leaves App Lock's window open for the next start.
            AppLockGrace.forgetAfterCrash(context)
        }
    }
}
