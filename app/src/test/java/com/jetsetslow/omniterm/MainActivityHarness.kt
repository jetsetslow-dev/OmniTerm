package com.jetsetslow.omniterm

import android.app.Application
import android.os.Looper
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.ui.AppViewModel
import kotlinx.coroutines.runBlocking
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController

/**
 * Opens [MainActivity] the way Android does, on Robolectric's main looper, for tests about what an
 * Activity's own lifecycle does: a Back exit, a rotation, a new screen after the last one closed.
 *
 * The test thread is the main thread here, so ViewModel state read from it is read on main;
 * [idleUntil] runs the main looper's queued work until a condition holds. Every screen opened is
 * closed again by [closeAll], and every app setting written by [setting] is removed by [cleanUp].
 */
internal class MainActivityHarness {
    val application: Application = ApplicationProvider.getApplicationContext()
    val repository = AppRepository(AppDatabase.getDatabase(application))
    private val open = mutableListOf<ActivityController<MainActivity>>()
    private val settings = mutableSetOf<String>()

    init {
        // Below Android 13, AndroidX registers a not-exported receiver behind this signature
        // permission, which the app's merged manifest declares. A phone grants it to the app that
        // declares it; Robolectric does not, and the ViewModel would fail to start.
        shadowOf(application).grantPermissions("${application.packageName}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION")
    }

    fun setting(key: String, value: String) = runBlocking {
        settings += key
        repository.insertSetting(key, value)
    }

    /** A new screen, started and resumed, whose ViewModel has read its settings. */
    fun openScreen(saved: android.os.Bundle? = null): Screen {
        checkComposeMainDispatcherRuns()
        val builder = Robolectric.buildActivity(MainActivity::class.java)
        val controller = if (saved == null) builder.setup() else builder.setup(saved)
        open += controller
        val model = ViewModelProvider(controller.get())[AppViewModel::class.java]
        idleUntil("the new screen read its settings") { model.securitySettingsLoaded }
        return Screen(controller, model)
    }

    inner class Screen(val controller: ActivityController<MainActivity>, val model: AppViewModel) {
        val activity: MainActivity get() = controller.get()

        /** Back twice, or a swipe out of Recents while the process lives: the screen finishes. */
        fun exitByUser() {
            activity.finish()
            controller.pause().stop().destroy()
            open -= controller
        }

        /** Home or another app in front: the screen stops and stays. */
        fun leave() {
            controller.pause().stop()
        }

        /** Back in front after [leave]. */
        fun comeBack() {
            controller.restart().start().resume()
            idle()
        }

        /** Android drops a stopped screen ("Don't keep activities"); the process stays. */
        fun destroyedBySystem() {
            controller.destroy()
            open -= controller
        }

        /** Android drops a stopped screen, then rebuilds it from its saved state with a new ViewModel. */
        fun restoredAfterSystemKill(): Screen {
            val saved = android.os.Bundle()
            controller.pause().stop().saveInstanceState(saved).destroy()
            open -= controller
            return openScreen(saved)
        }

        /** A rotation: the screen is rebuilt over the same ViewModel. */
        fun rotate(): Screen {
            open -= controller
            val rebuilt = controller.recreate()
            open += rebuilt
            idle()
            return Screen(rebuilt, ViewModelProvider(rebuilt.get())[AppViewModel::class.java])
        }
    }

    fun idle() = shadowOf(Looper.getMainLooper()).idle()

    fun idleUntil(what: String, timeoutMs: Long = 10_000, done: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        idle()
        while (!done()) {
            check(System.currentTimeMillis() < deadline) { "$what: not within $timeoutMs ms" }
            Thread.sleep(10)
            idle()
        }
    }

    fun closeAll() {
        open.toList().forEach { controller ->
            runCatching { controller.get().finish() }
            runCatching { controller.pause().stop().destroy() }
        }
        open.clear()
        idle()
    }

    fun cleanUp() {
        closeAll()
        runBlocking { settings.forEach { repository.deleteSetting(it) } }
        settings.clear()
    }
}
